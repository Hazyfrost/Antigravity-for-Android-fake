#!/usr/bin/env python3
"""Local PC bridge for Antigravity Remote (stdlib only except optional FCM script).

Endpoints (all require X-Bridge-Token when a token is configured, including /health;
/health, /fcm/register, /status, /pair/create added in v1.2; /fcm/client-config added in
v1.3; /pair/exchange is the only unauthenticated endpoint and requires a short-lived
one-time pair code):
  GET  /health
  GET  /presence
  GET  /context?conversationId=<uuid>&modelName=<name>
  GET  /conversation/recent?conversationId=<uuid>&limit=30
  GET  /status
  GET  /fcm/client-config      sanitized public Firebase client config (never private keys)
  POST /notify                 {title, body, using_pc?, deep_link?, session_id?, event_type?}
  POST /fcm/register           {token, device_id?, device_name?, app_version?}
  POST /pair/exchange          {pair_code, device_id?, device_name?}
  POST /pair/create            loopback + auth only (or CLI --pair)
  GET  /terminal/list
  POST /terminal/new           {shell?: "powershell"|"cmd", cwd?: "..."}
  POST /terminal/input         {session_id, data}
  GET  /terminal/output?session_id=<id>&since=<offset>
  GET  /terminal/stream?session_id=<id>&since=<offset>   (SSE)
  POST /terminal/close         {session_id}
Security model:
  - Bind loopback by default. For phone access, run on LAN/Tailscale IP with a long
    random token (--token or BRIDGE_TOKEN / pc/bridge-token.txt). Never expose publicly
    without TLS + authentication.
  - Only http/https bridge clients with the token are accepted; no token is hardcoded.
  - Terminal input is not written to the audit log; only action metadata is logged.
  - --no-terminal disables all terminal endpoints (global switch).
  - /fcm/client-config only serves validated public client fields for a paired phone;
    the service-account private key is never returned or logged by the bridge.
"""

from __future__ import annotations

import argparse
import codecs
import hmac
import ipaddress
import json
import math
import os
import re
import secrets
import sqlite3
import subprocess
import sys
import threading
import time
import traceback
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

SCRIPT_DIR = Path(__file__).resolve().parent
UUID_RE = re.compile(r"^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$", re.IGNORECASE)
SESSION_ID_RE = re.compile(r"^[a-f0-9]{8,32}$")
MAX_TRANSCRIPT_BYTES = 64 * 1024 * 1024
MAX_OUTPUT_CHARS = 200_000
MAX_CONTEXT_CACHE = 100
MAX_TERMINAL_SESSIONS_DEFAULT = 4
TERMINAL_IDLE_TIMEOUT_DEFAULT = 1800.0
VERSION = "1.3.0"
PROTOCOL_VERSION = 2
SERVER_STARTED_AT = time.time()
MAX_SSE_STREAMS = 4
SSE_HEARTBEAT_SECONDS = max(0.2, float(os.environ.get("BRIDGE_SSE_HEARTBEAT_SECONDS", "15") or 15))
PAIR_TTL_SECONDS = max(5.0, float(os.environ.get("BRIDGE_PAIR_TTL_SECONDS", "60") or 60))
PAIR_RATE_LIMIT = max(1, int(os.environ.get("BRIDGE_PAIR_RATE_LIMIT", "5") or 5))
PAIR_RATE_WINDOW_SECONDS = 60.0
KEEPALIVE_FRESH_SECONDS = max(5.0, float(os.environ.get("BRIDGE_KEEPALIVE_FRESH_SECONDS", "90") or 90))
MAX_RECENT_MESSAGES = 50
MAX_RECENT_MESSAGE_CHARS = 2000
MAX_RECENT_RESPONSE_BYTES = 200 * 1024
FCM_CLIENT_CONFIG_MAX_BYTES = 64 * 1024
FCM_PROJECT_ID_RE = re.compile(r"[a-z][a-z0-9-]{4,28}[a-z0-9]")
FCM_APP_ID_RE = re.compile(r"[A-Za-z0-9:_-]{8,256}")
FCM_SENDER_ID_RE = re.compile(r"[0-9]{6,20}")
FCM_API_KEY_RE = re.compile(r"[A-Za-z0-9_-]{20,256}")
FCM_BUCKET_RE = re.compile(r"[a-z0-9][a-z0-9._-]{2,127}")

# ---- Globals configured in main() ------------------------------------------

DATA_DIR: Path = Path.home() / ".gemini" / "antigravity"
MODELS_FILE: Path | None = None
TOKEN: str = ""
ALLOW_NO_TOKEN: bool = False
TERMINAL_ENABLED: bool = True
AUDIT_LOG: Path | None = None
NOTIFY_COOLDOWN_SECONDS: float = 2.0
MANAGER: "TerminalManager | None" = None
AUDIT_LOCK = threading.Lock()

_sse_lock = threading.Lock()
_sse_active = 0
_pair_lock = threading.Lock()
_pair_state: dict = {"code": "", "expires_at": 0.0, "fails": 0}
_pair_rate_lock = threading.Lock()
_pair_rate_events: list[tuple[float, str]] = []
_ag_proc_lock = threading.Lock()
_ag_proc_cache: dict = {"at": 0.0, "value": None}


class ApiError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


def audit(action: str, **fields) -> None:
    if AUDIT_LOG is None:
        return
    try:
        entry = {"ts": round(time.time(), 3), "action": action}
        for key, value in fields.items():
            if value is not None:
                entry[key] = value
        line = json.dumps(entry, ensure_ascii=True)
        with AUDIT_LOCK:
            AUDIT_LOG.parent.mkdir(parents=True, exist_ok=True)
            with AUDIT_LOG.open("a", encoding="utf-8") as handle:
                handle.write(line + "\n")
    except Exception:
        pass


# ---- Context usage (mirrors desktop chatContext.js) ------------------------

def _label(value) -> str:
    if not isinstance(value, str):
        return ""
    cleaned = re.sub(r"[▾▲▼◂▸◀▶]", "", value)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned.lower()


def _model_key(value) -> str:
    label = _label(value)
    label = re.sub(r"^models/", "", label)
    return re.sub(r"[^a-z0-9]", "", label)


def find_context_model(name: str, models: list[dict]) -> dict | None:
    name_label = _label(name)
    if not name_label:
        return None
    for field in ("displayName", "name", "externalModelName"):
        matches = [m for m in models if isinstance(m, dict) and _label(m.get(field, "")) == name_label]
        if len(matches) == 1:
            return matches[0]
        if len(matches) > 1:
            return None
    key = _model_key(name)
    if not key:
        return None
    matches = []
    for model in models:
        if not isinstance(model, dict):
            continue
        for field in ("displayName", "name", "externalModelName"):
            value = model.get(field)
            if value and _model_key(value) == key:
                matches.append(model)
                break
    return matches[0] if len(matches) == 1 else None


_models_cache_lock = threading.Lock()
_models_cache: dict = {"mtime": None, "models": []}


def load_models() -> list[dict]:
    path = MODELS_FILE if MODELS_FILE is not None else (DATA_DIR / "custom_models.json")
    try:
        stat = path.stat()
        with _models_cache_lock:
            if _models_cache["mtime"] == (stat.st_mtime_ns, stat.st_size):
                return list(_models_cache["models"])
        raw = json.loads(path.read_text(encoding="utf-8"))
        data = raw.get("models", []) if isinstance(raw, dict) else []
        models = [m for m in data if isinstance(m, dict)] if isinstance(data, list) else []
        with _models_cache_lock:
            _models_cache["mtime"] = (stat.st_mtime_ns, stat.st_size)
            _models_cache["models"] = models
        return list(models)
    except Exception:
        return []


_transcript_lock = threading.Lock()
_transcript_cache: dict[str, dict] = {}


def _js_length(value: str) -> int:
    # JS String.length counts UTF-16 code units; Python len() counts Unicode code points.
    return len(value.encode("utf-16-le")) // 2


def _is_positive_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool) and 0 < value <= 2**53 - 1


def get_chat_context_usage(conversation_id: str) -> dict:
    cid = conversation_id if isinstance(conversation_id, str) and UUID_RE.match(conversation_id) else ""
    unavailable = {"conversationId": cid, "source": "unavailable"}
    if not cid:
        return unavailable
    try:
        brain_root = (DATA_DIR / "brain").resolve()
        filename = (brain_root / cid / ".system_generated" / "logs" / "transcript.jsonl").resolve()
        if brain_root != filename.parent and brain_root not in filename.parents:
            return unavailable
        stat = filename.stat()
        if not filename.is_file() or stat.st_size > MAX_TRANSCRIPT_BYTES:
            return unavailable
        stamp = (stat.st_mtime_ns, stat.st_ctime_ns, stat.st_size)
        with _transcript_lock:
            cached = _transcript_cache.get(str(filename))
            if cached and cached.get("stamp") == stamp:
                return dict(cached["result"])

        characters = 0
        entries = 0
        malformed = False
        checkpoints = 0
        with filename.open("r", encoding="utf-8", errors="replace", newline=None) as handle:
            for raw_line in handle:
                line = raw_line.rstrip("\r\n")
                if not line.strip():
                    continue
                try:
                    entry = json.loads(line)
                except Exception:
                    malformed = True
                    continue
                if (not isinstance(entry, dict) or
                        not isinstance(entry.get("type"), str) or
                        not isinstance(entry.get("source"), str)):
                    malformed = True
                    continue
                if entry.get("type") == "CHECKPOINT" and entry.get("source") == "SYSTEM":
                    characters = 0
                    checkpoints += 1
                content = entry.get("content")
                if isinstance(content, str):
                    characters += _js_length(content)
                thinking = entry.get("thinking")
                if isinstance(thinking, str):
                    characters += _js_length(thinking)
                tool_calls = entry.get("tool_calls")
                if isinstance(tool_calls, list):
                    try:
                        characters += _js_length(
                            json.dumps(tool_calls, ensure_ascii=False, separators=(",", ":"))
                        )
                    except Exception:
                        characters += _js_length("[]")
                entries += 1

        after = filename.stat()
        if (malformed or after.st_size != stat.st_size or
                after.st_mtime_ns != stat.st_mtime_ns or entries == 0):
            return unavailable
        result = {
            "conversationId": cid,
            "source": "estimated",
            "currentTokens": int(math.ceil(characters / 4.0)),
            "checkpoints": checkpoints,
            "compacted": checkpoints > 0,
        }
        with _transcript_lock:
            if len(_transcript_cache) >= MAX_CONTEXT_CACHE:
                oldest = next(iter(_transcript_cache))
                _transcript_cache.pop(oldest, None)
            _transcript_cache[str(filename)] = {"stamp": stamp, "result": result}
        return dict(result)
    except Exception:
        return unavailable


def get_context_information(conversation_id: str = "", model_name: str = "", title: str = "") -> dict:
    cid = conversation_id or find_conversation_id_by_title(title)
    result = get_chat_context_usage(cid)
    name = model_name if isinstance(model_name, str) and len(model_name) <= 512 else ""
    if result.get("source") == "estimated" and name:
        configured = find_context_model(name, load_models())
        if configured and _is_positive_int(configured.get("contextWindow")):
            limit = int(configured["contextWindow"])
            result["maxTokens"] = limit
            result["contextWindow"] = limit
            result["limitSource"] = "configured"
    return result


def find_conversation_id_by_title(title: str) -> str:
    if not isinstance(title, str) or not title.strip() or len(title) > 512:
        return ""
    db_path = DATA_DIR / "conversation_summaries.db"
    if not db_path.is_file():
        return ""
    try:
        uri = db_path.resolve().as_uri() + "?mode=ro"
        conn = sqlite3.connect(uri, uri=True, timeout=2.0)
        try:
            rows = conn.execute(
                "SELECT conversation_id FROM conversation_summaries WHERE title = ? LIMIT 2",
                (title.strip(),),
            ).fetchall()
            if len(rows) == 1 and isinstance(rows[0][0], str) and UUID_RE.match(rows[0][0]):
                return rows[0][0]
        finally:
            conn.close()
    except Exception:
        return ""
    return ""


# ---- Terminal session manager ----------------------------------------------

class TerminalSession:
    def __init__(self, session_id: str, shell: str, cwd: str):
        self.id = session_id
        self.shell = shell
        self.cwd = cwd
        self.created_at = time.time()
        self.last_used_at = self.created_at
        self.lock = threading.RLock()
        self.cond = threading.Condition(self.lock)
        self.proc: subprocess.Popen | None = None
        self._buffer = ""
        self._base_offset = 0
        self._total_offset = 0
        self._reader_active = False
        self.running = False
        self.closed = False
        self.exit_code: int | None = None
        self.last_output_at = self.created_at
        with self.lock:
            self._spawn_locked()

    def _args(self) -> list[str]:
        if self.shell == "cmd":
            return ["cmd.exe", "/Q", "/K", "chcp 65001>nul"]
        return [
            "powershell.exe", "-NoLogo", "-NoProfile",
            "-ExecutionPolicy", "Bypass", "-Command", "-",
        ]

    def _spawn_locked(self) -> None:
        env = os.environ.copy()
        env["PYTHONIOENCODING"] = "utf-8"
        env["PYTHONUTF8"] = "1"
        env["TERM"] = "dumb"
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
        proc = subprocess.Popen(
            self._args(),
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            bufsize=0,
            cwd=self.cwd,
            env=env,
            creationflags=creationflags,
        )
        self.proc = proc
        self.running = True
        self.exit_code = None
        self._reader_active = True
        if self.shell == "powershell":
            try:
                proc.stdin.write(
                    "[Console]::OutputEncoding=[Console]::InputEncoding="
                    "[System.Text.Encoding]::UTF8; $OutputEncoding="
                    "[System.Text.Encoding]::UTF8\r\n".encode("utf-8")
                )
                proc.stdin.flush()
            except Exception:
                pass
        thread = threading.Thread(
            target=self._read_loop, args=(proc,), name=f"terminal-{self.id}", daemon=True
        )
        thread.start()

    def _read_loop(self, proc: subprocess.Popen) -> None:
        decoder = codecs.getincrementaldecoder("utf-8")("replace")
        try:
            fd = proc.stdout.fileno()
            while not self.closed:
                try:
                    chunk = os.read(fd, 4096)
                except OSError:
                    break
                if not chunk:
                    break
                text = decoder.decode(chunk)
                if text and proc is self.proc:
                    self._append_output(text)
            tail = decoder.decode(b"", final=True)
            if tail and proc is self.proc:
                self._append_output(tail)
        except Exception:
            pass
        finally:
            try:
                code = proc.poll()
            except Exception:
                code = 1
            with self.cond:
                if proc is self.proc:
                    self.running = False
                    self._reader_active = False
                    self.exit_code = code if code is not None else None
                    self.cond.notify_all()

    def _append_output(self, text: str) -> None:
        if not text:
            return
        with self.cond:
            self._buffer += text
            self._total_offset += len(text)
            self.last_output_at = time.time()
            overflow = len(self._buffer) - MAX_OUTPUT_CHARS
            if overflow > 0:
                self._buffer = self._buffer[overflow:]
                self._base_offset += overflow
            self.cond.notify_all()

    def send(self, data: str) -> None:
        if data == "\x03":
            self._interrupt_and_restart()
            return
        if not data:
            return
        with self.lock:
            self.last_used_at = time.time()
            proc = self.proc
            if proc is None or proc.poll() is not None:
                raise ApiError(409, "session_exited")
            try:
                proc.stdin.write(data.encode("utf-8"))
                proc.stdin.flush()
            except Exception as exc:
                raise ApiError(409, "session_input_failed") from exc

    def _terminate_proc(self, proc: subprocess.Popen | None) -> None:
        if proc is None:
            return
        if os.name == "nt":
            try:
                subprocess.run(
                    ["taskkill", "/F", "/T", "/PID", str(proc.pid)],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=3,
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                )
            except Exception:
                try:
                    proc.kill()
                except Exception:
                    pass
        else:
            try:
                proc.kill()
            except Exception:
                pass
        try:
            proc.wait(timeout=2)
        except Exception:
            pass

    def _interrupt_and_restart(self) -> None:
        old: subprocess.Popen | None = None
        with self.cond:
            self.last_used_at = time.time()
            if self.closed:
                raise ApiError(409, "session_closed")
            self._append_output("\r\n^C\r\n[已中断当前命令并重启会话]\r\n")
            old = self.proc
            self.proc = None
            self.running = False
            self._reader_active = False
            try:
                self._spawn_locked()
            except Exception as exc:
                raise ApiError(500, "session_restart_failed") from exc
            self.cond.notify_all()
        self._terminate_proc(old)

    def get_output(self, since: int, peer: str = "") -> dict:
        with self.lock:
            self.last_used_at = time.time()
            try:
                since_val = max(0, int(since))
            except Exception:
                since_val = 0
            truncated = since_val < self._base_offset
            start = max(since_val, self._base_offset) - self._base_offset
            if start > len(self._buffer):
                start = len(self._buffer)
            output = self._buffer[start:]
            proc = self.proc
            if proc is not None and proc.poll() is not None and not self._reader_active:
                self.running = False
            return {
                "ok": True,
                "session_id": self.id,
                "output": output,
                "next": self._total_offset,
                "truncated": truncated,
                "running": self.running and not self.closed,
                "closed": self.closed,
                "exit_code": self.exit_code,
                "shell": self.shell,
                "cwd": self.cwd,
            }

    def wait_for_change(self, last_total: int, timeout: float) -> bool:
        """Wait until new output/state arrives or timeout; returns True if state changed."""
        with self.cond:
            if (self._total_offset != last_total or not self.running or
                    self.closed or not self._reader_active):
                return True
            self.cond.wait(timeout=max(0.05, float(timeout)))
            return (self._total_offset != last_total or not self.running or
                    self.closed or not self._reader_active)

    def metadata(self) -> dict:
        with self.lock:
            proc = self.proc
            if proc is not None and proc.poll() is not None and not self._reader_active:
                self.running = False
            return {
                "session_id": self.id,
                "shell": self.shell,
                "cwd": self.cwd,
                "created_at": round(self.created_at, 3),
                "last_used_at": round(self.last_used_at, 3),
                "last_output_at": round(self.last_output_at, 3),
                "pty_echo": False,
                "running": self.running and not self.closed,
            }

    def close(self) -> None:
        with self.cond:
            if self.closed:
                return
            self.closed = True
            proc = self.proc
            self.proc = None
            self.running = False
            self._reader_active = False
            self.cond.notify_all()
        self._terminate_proc(proc)


class TerminalManager:
    def __init__(self, max_sessions: int = MAX_TERMINAL_SESSIONS_DEFAULT,
                 idle_timeout: float = TERMINAL_IDLE_TIMEOUT_DEFAULT):
        self.max_sessions = max(1, int(max_sessions))
        self.idle_timeout = max(30.0, float(idle_timeout))
        self.lock = threading.RLock()
        self.sessions: dict[str, TerminalSession] = {}

    def _cleanup_idle_locked(self) -> None:
        now = time.time()
        expired = [
            sid for sid, sess in self.sessions.items()
            if now - sess.last_used_at > self.idle_timeout
        ]
        for sid in expired:
            sess = self.sessions.pop(sid, None)
            if sess is not None:
                sess.close()
            audit("terminal_timeout", session_id=sid)

    def create(self, shell: str = "powershell", cwd: str = "", peer: str = "") -> TerminalSession:
        normalized = (shell or "powershell").strip().lower()
        if normalized in ("pwsh", "ps", "powershell.exe"):
            normalized = "powershell"
        if normalized in ("cmd.exe", "command"):
            normalized = "cmd"
        if normalized not in ("powershell", "cmd"):
            raise ApiError(400, "unsupported_shell")
        workdir = (cwd or "").strip()
        if not workdir:
            workdir = str(Path.home())
        try:
            resolved = str(Path(workdir).expanduser().resolve())
        except Exception:
            raise ApiError(400, "invalid_cwd")
        if not os.path.isdir(resolved):
            raise ApiError(400, "invalid_cwd")
        with self.lock:
            self._cleanup_idle_locked()
            if len(self.sessions) >= self.max_sessions:
                raise ApiError(429, "too_many_sessions")
            sid = secrets.token_hex(6)
            try:
                session = TerminalSession(sid, normalized, resolved)
            except Exception as exc:
                raise ApiError(500, "spawn_failed") from exc
            self.sessions[sid] = session
        audit("terminal_create", session_id=sid, shell=normalized, peer=peer)
        return session

    def _get(self, session_id: str) -> TerminalSession:
        if not isinstance(session_id, str) or not SESSION_ID_RE.match(session_id):
            raise ApiError(400, "invalid_session_id")
        with self.lock:
            self._cleanup_idle_locked()
            session = self.sessions.get(session_id)
        if session is None:
            raise ApiError(404, "session_not_found")
        return session

    def get_session(self, session_id: str) -> TerminalSession:
        return self._get(session_id)

    def input(self, session_id: str, data: str, peer: str = "") -> TerminalSession:
        session = self._get(session_id)
        if not isinstance(data, str):
            raise ApiError(400, "invalid_data")
        if len(data.encode("utf-8")) > 16384:
            raise ApiError(413, "input_too_large")
        session.send(data)
        audit("terminal_input", session_id=session_id, peer=peer, bytes=len(data.encode("utf-8")))
        return session

    def output(self, session_id: str, since: int = 0, peer: str = "") -> dict:
        session = self._get(session_id)
        return session.get_output(since, peer)

    def list_sessions(self) -> list[dict]:
        with self.lock:
            self._cleanup_idle_locked()
            return [sess.metadata() for sess in sorted(
                self.sessions.values(), key=lambda item: item.created_at
            )]

    def close(self, session_id: str, peer: str = "") -> None:
        if not isinstance(session_id, str) or not SESSION_ID_RE.match(session_id):
            raise ApiError(400, "invalid_session_id")
        with self.lock:
            session = self.sessions.pop(session_id, None)
        if session is None:
            raise ApiError(404, "session_not_found")
        session.close()
        audit("terminal_close", session_id=session_id, peer=peer)

    def close_all(self) -> None:
        with self.lock:
            sessions = list(self.sessions.values())
            self.sessions.clear()
        for session in sessions:
            session.close()


# ---- HTTP handler ----------------------------------------------------------

def _is_official_url(url: str) -> bool:
    try:
        parsed = urlparse(url.strip())
        if parsed.scheme.lower() != "https" or parsed.username or parsed.password:
            return False
        if parsed.port not in (None, 443):
            return False
        host = (parsed.hostname or "").lower()
        return host == "antigravity.google.com" or host.endswith(".antigravity.google.com")
    except Exception:
        return False


def _authorized(handler: BaseHTTPRequestHandler, query: dict) -> bool:
    if ALLOW_NO_TOKEN:
        return True
    supplied = handler.headers.get("X-Bridge-Token", "").strip()
    if not supplied:
        supplied = (query.get("token") or [""])[0].strip()
    if not supplied:
        return False
    return hmac.compare_digest(supplied.encode("utf-8"), TOKEN.encode("utf-8"))


def _first(query: dict, *keys: str) -> str:
    for key in keys:
        values = query.get(key)
        if values:
            return values[0]
    return ""


def _config_dir() -> Path:
    try:
        import fcm_push
        return fcm_push.config_dir()
    except Exception:
        override = os.environ.get("ANTIGRAVITY_REMOTE_CONFIG_DIR", "").strip()
        if override:
            return Path(override)
        if os.name == "nt":
            base = os.environ.get("LOCALAPPDATA", "").strip()
            if base:
                return Path(base) / "AntigravityRemote"
        return Path.home() / ".antigravity_remote"


def _fcm_health_info() -> tuple[bool, str]:
    try:
        import fcm_push
        sa_path = Path(
            os.environ.get("FCM_SERVICE_ACCOUNT", "").strip()
            or str(SCRIPT_DIR / "fcm-service-account.json")
        )
        configured = sa_path.is_file() and fcm_push_available()
        try:
            token = fcm_push._read_device_token()
        except Exception:
            token = ""
        return bool(configured), fcm_push.token_suffix(token)
    except Exception:
        return False, ""


def _fcm_placeholder(value: str) -> bool:
    upper = value.upper()
    return (
        upper.startswith("YOUR_")
        or "REPLACE_ME" in upper
        or "PLACEHOLDER" in upper
        or upper == "TODO"
        or upper.startswith("TODO_")
    )


def _pick_fcm_value(raw: dict, pattern: re.Pattern[str], *keys: str) -> str:
    for key in keys:
        value = raw.get(key)
        if not isinstance(value, str):
            continue
        text = value.strip()
        if not text or _fcm_placeholder(text):
            continue
        if pattern.fullmatch(text):
            return text
    return ""


def _sanitize_fcm_client_config(raw: object) -> dict | None:
    if not isinstance(raw, dict):
        return None
    project_id = _pick_fcm_value(raw, FCM_PROJECT_ID_RE, "project_id", "projectId")
    app_id = _pick_fcm_value(
        raw, FCM_APP_ID_RE, "mobilesdk_app_id", "application_id", "app_id"
    )
    sender_id = _pick_fcm_value(
        raw,
        FCM_SENDER_ID_RE,
        "gcm_defaultSenderId",
        "gcmSenderId",
        "sender_id",
        "project_number",
    )
    api_key = _pick_fcm_value(raw, FCM_API_KEY_RE, "api_key", "apiKey", "current_key")
    if not (project_id and app_id and sender_id and api_key):
        return None
    clean = {
        "project_id": project_id,
        "mobilesdk_app_id": app_id,
        "gcm_defaultSenderId": sender_id,
        "api_key": api_key,
    }
    bucket = _pick_fcm_value(raw, FCM_BUCKET_RE, "storage_bucket", "storageBucket")
    if bucket:
        clean["storage_bucket"] = bucket
    return clean


def _fcm_client_config_candidates() -> list[Path]:
    candidates: list[Path] = []
    override = os.environ.get("FCM_CLIENT_CONFIG", "").strip()
    if override:
        candidates.append(Path(override).expanduser())
    candidates.append(_config_dir() / "fcm-client-config.json")
    candidates.append(SCRIPT_DIR.parent / "app" / "src" / "main" / "assets" / "fcm-config.json")
    return candidates


def _load_fcm_client_config() -> dict | None:
    for path in _fcm_client_config_candidates():
        try:
            if not path.is_file() or path.stat().st_size > FCM_CLIENT_CONFIG_MAX_BYTES:
                continue
            raw = json.loads(path.read_text(encoding="utf-8-sig"))
        except Exception:
            continue
        clean = _sanitize_fcm_client_config(raw)
        if clean is not None:
            return clean
    return None


def _fcm_client_config_available() -> bool:
    return _load_fcm_client_config() is not None


def _sse_count() -> int:
    with _sse_lock:
        return _sse_active


def _sse_acquire() -> bool:
    global _sse_active
    with _sse_lock:
        if _sse_active >= MAX_SSE_STREAMS:
            return False
        _sse_active += 1
        return True


def _sse_release() -> None:
    global _sse_active
    with _sse_lock:
        if _sse_active > 0:
            _sse_active -= 1


def _health_payload() -> dict:
    fcm_configured, fcm_token_suffix = _fcm_health_info()
    try:
        active_terminals = len(MANAGER.list_sessions()) if MANAGER is not None else 0
    except Exception:
        active_terminals = 0
    return {
        "ok": True,
        "service": "antigravity-pc-bridge",
        "version": VERSION,
        "protocol_version": PROTOCOL_VERSION,
        "auth": "token" if TOKEN else "none",
        "terminal": bool(TERMINAL_ENABLED),
        "sse_supported": True,
        "active_terminals": active_terminals,
        "active_sse_streams": _sse_count(),
        "fcm_configured": fcm_configured,
        "fcm_token_suffix": fcm_token_suffix,
        "fcm_client_config_available": _fcm_client_config_available(),
        "pair_supported": True,
        "time": round(time.time(), 3),
        "uptime_sec": round(max(0.0, time.time() - SERVER_STARTED_AT), 1),
    }


def _clean_user_text(text: str) -> str:
    value = text.strip()
    match = re.search(r"<USER_REQUEST>\s*(.*?)\s*</USER_REQUEST>", value, re.DOTALL)
    if match:
        value = match.group(1).strip()
    return value


def _truncate_message_text(text: str, limit: int = MAX_RECENT_MESSAGE_CHARS) -> str:
    value = str(text or "").strip()
    if len(value) <= limit:
        return value
    return value[: max(0, limit - 1)] + "…"


def _recent_unavailable(cid: str) -> dict:
    return {
        "ok": True,
        "conversationId": cid,
        "source": "unavailable",
        "messages": [],
        "count": 0,
    }


def get_recent_conversation(conversation_id: str, limit: int = 30) -> dict:
    cid = conversation_id.strip() if isinstance(conversation_id, str) else ""
    if not cid or not UUID_RE.match(cid):
        raise ApiError(400, "invalid_conversation_id")
    try:
        limit_val = max(1, min(MAX_RECENT_MESSAGES, int(limit)))
    except Exception:
        limit_val = 30
    try:
        brain_root = (DATA_DIR / "brain").resolve()
        filename = (brain_root / cid / ".system_generated" / "logs" / "transcript.jsonl").resolve()
        if brain_root not in filename.parents:
            return _recent_unavailable(cid)
        stat = filename.stat()
        if not filename.is_file() or stat.st_size > MAX_TRANSCRIPT_BYTES:
            return _recent_unavailable(cid)
        extracted: list[dict] = []
        with filename.open("r", encoding="utf-8", errors="replace", newline=None) as handle:
            for raw_line in handle:
                line = raw_line.rstrip("\r\n")
                if not line.strip():
                    continue
                try:
                    entry = json.loads(line)
                except Exception:
                    continue
                if not isinstance(entry, dict):
                    continue
                content = entry.get("content")
                if not isinstance(content, str) or not content.strip():
                    continue
                entry_type = entry.get("type")
                source = entry.get("source")
                if source == "USER_EXPLICIT" or entry_type == "USER_INPUT":
                    text = _clean_user_text(content)
                    role = "user"
                elif source == "MODEL" and entry_type in (
                    "PLANNER_RESPONSE", "ASSISTANT_RESPONSE", "MODEL_RESPONSE", "TEXT"
                ):
                    text = content.strip()
                    role = "assistant"
                else:
                    continue
                if text:
                    extracted.append({
                        "role": role,
                        "text": _truncate_message_text(text),
                    })
        selected: list[dict] = []
        for item in reversed(extracted[-limit_val:]):
            candidate = [item] + selected
            payload = {
                "ok": True,
                "conversationId": cid,
                "source": "transcript",
                "messages": candidate,
                "count": len(candidate),
                "updated_at": round(stat.st_mtime, 3),
            }
            if len(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")) > MAX_RECENT_RESPONSE_BYTES:
                break
            selected = candidate
        return {
            "ok": True,
            "conversationId": cid,
            "source": "transcript",
            "messages": selected,
            "count": len(selected),
            "updated_at": round(stat.st_mtime, 3),
            "truncated": len(extracted) > len(selected),
        }
    except ApiError:
        raise
    except Exception:
        return _recent_unavailable(cid)


def _pid_alive(pid) -> bool:
    try:
        pid_val = int(pid)
    except Exception:
        return False
    if pid_val <= 0:
        return False
    try:
        import psutil
        return bool(psutil.pid_exists(pid_val))
    except Exception:
        pass
    if os.name == "nt":
        try:
            import ctypes
            from ctypes import wintypes
            kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
            kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
            kernel32.OpenProcess.restype = wintypes.HANDLE
            kernel32.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
            kernel32.GetExitCodeProcess.restype = wintypes.BOOL
            kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
            handle = kernel32.OpenProcess(0x1000, False, pid_val)
            if not handle:
                return False
            try:
                code = wintypes.DWORD(0)
                ok = kernel32.GetExitCodeProcess(handle, ctypes.byref(code))
                return bool(ok and code.value == 259)
            finally:
                kernel32.CloseHandle(handle)
        except Exception:
            return False
    try:
        os.kill(pid_val, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except Exception:
        return False


def _keepalive_info() -> dict:
    path = _config_dir() / "keepalive_heartbeat.json"
    result = {"running": False, "age_sec": None, "mode": "", "healthy": None}
    try:
        if not path.is_file():
            return result
        data = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(data, dict) or data.get("stopped"):
            return result
        ts = float(data.get("ts") or 0)
        age = max(0.0, time.time() - ts)
        pid = data.get("pid")
        alive = _pid_alive(pid)
        fresh = ts > 0 and age < KEEPALIVE_FRESH_SECONDS
        if data.get("mode"):
            result["mode"] = str(data.get("mode"))[:64]
        if isinstance(data.get("healthy"), bool):
            result["healthy"] = bool(data.get("healthy"))
        result["age_sec"] = round(age, 1) if ts > 0 else None
        result["running"] = bool(fresh and alive)
    except Exception:
        return result
    return result


def _detect_antigravity_processes() -> dict:
    now = time.time()
    with _ag_proc_lock:
        cached = _ag_proc_cache.get("value")
        if cached is not None and now - float(_ag_proc_cache.get("at") or 0) < 5.0:
            return dict(cached)
    raw_names = os.environ.get(
        "AG_PROCESS_NAMES",
        "antigravity.exe,antigravity,agy.exe,agy,antigravity-ide.exe",
    )
    names = {part.strip().lower() for part in raw_names.split(",") if part.strip()}
    names |= {name + ".exe" for name in list(names) if not name.endswith(".exe")}
    value: dict
    try:
        import psutil
        count = 0
        for proc in psutil.process_iter(["name"]):
            try:
                name = (proc.info.get("name") or "").strip().lower()
            except Exception:
                continue
            if name and name in names:
                count += 1
        value = {"process_running": count > 0, "process_count": count}
    except Exception:
        value = {"process_running": None, "process_count": None}
    with _ag_proc_lock:
        _ag_proc_cache["at"] = now
        _ag_proc_cache["value"] = value
    return dict(value)


def _status_payload() -> dict:
    now = time.time()
    try:
        import presence
        p = presence.get_presence()
        presence_info = {
            "using_pc": bool(p.get("using_pc")),
            "idle_sec": round(float(p.get("idle_seconds") or 0.0), 1),
            "locked": bool(p.get("locked")),
            "reason": str(p.get("reason") or ""),
        }
    except Exception:
        presence_info = {"using_pc": False, "idle_sec": None, "locked": None, "reason": "unavailable"}
    try:
        active_terminals = len(MANAGER.list_sessions()) if MANAGER is not None else 0
    except Exception:
        active_terminals = 0
    return {
        "ok": True,
        "ts": round(now, 3),
        "bridge": {
            "version": VERSION,
            "uptime_sec": round(max(0.0, now - SERVER_STARTED_AT), 1),
            "active_terminals": active_terminals,
            "active_streams": _sse_count(),
        },
        "presence": presence_info,
        "keepalive": _keepalive_info(),
        "antigravity": _detect_antigravity_processes(),
    }


def _is_loopback_peer(peer: str) -> bool:
    if not peer:
        return False
    try:
        return bool(ipaddress.ip_address(peer).is_loopback)
    except Exception:
        return peer in ("localhost", "::1")


def _create_pair_state() -> dict:
    if not TOKEN:
        raise ApiError(409, "token_not_configured")
    code = secrets.token_urlsafe(32)
    expires_at = time.time() + PAIR_TTL_SECONDS
    with _pair_lock:
        _pair_state["code"] = code
        _pair_state["expires_at"] = expires_at
        _pair_state["fails"] = 0
    return {"pair_code": code, "expires_at": int(round(expires_at))}


def _pair_rate_allow(peer: str) -> bool:
    now = time.time()
    cutoff = now - PAIR_RATE_WINDOW_SECONDS
    with _pair_rate_lock:
        while _pair_rate_events and _pair_rate_events[0][0] < cutoff:
            _pair_rate_events.pop(0)
        peer_count = sum(1 for _, p in _pair_rate_events if p == peer)
        if len(_pair_rate_events) >= PAIR_RATE_LIMIT or peer_count >= PAIR_RATE_LIMIT:
            return False
        _pair_rate_events.append((now, peer))
        return True


def _pair_exchange(pair_code: str, device_id: str, device_name: str, peer: str) -> dict:
    with _pair_lock:
        code = str(_pair_state.get("code") or "")
        expires_at = float(_pair_state.get("expires_at") or 0.0)
        fails = int(_pair_state.get("fails") or 0)
        if code and time.time() > expires_at:
            _pair_state.update(code="", expires_at=0.0, fails=0)
            audit("pair_exchange_expired", peer=peer)
            raise ApiError(410, "pair_code_expired")
        if not code:
            audit("pair_exchange_invalid", peer=peer, reason="no_active_code")
            raise ApiError(401, "invalid_pair_code")
        supplied = str(pair_code or "")
        if not hmac.compare_digest(supplied.encode("utf-8"), code.encode("utf-8")):
            fails += 1
            if fails >= 3:
                _pair_state.update(code="", expires_at=0.0, fails=0)
            else:
                _pair_state["fails"] = fails
            audit("pair_exchange_invalid", peer=peer, fails=min(fails, 3))
            raise ApiError(401, "invalid_pair_code")
        if not TOKEN:
            raise ApiError(409, "token_not_configured")
        _pair_state.update(code="", expires_at=0.0, fails=0)
    audit("pair_exchange_ok", peer=peer, device_id=device_id or None)
    return {
        "ok": True,
        "token": TOKEN,
        "token_id": "primary",
        "server_version": VERSION,
    }


class BridgeHandler(BaseHTTPRequestHandler):
    server_version = f"AntigravityBridge/{VERSION}"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt: str, *args) -> None:  # suppress noisy default access log
        return

    def do_GET(self) -> None:
        self._dispatch("GET")

    def do_POST(self) -> None:
        self._dispatch("POST")

    def do_OPTIONS(self) -> None:
        self._send_json(405, {"ok": False, "error": "method_not_allowed"})

    def _peer(self) -> str:
        try:
            return str(self.client_address[0])
        except Exception:
            return ""

    def _send_json(self, status: int, obj: dict) -> None:
        try:
            data = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        except Exception:
            data = b'{"ok":false,"error":"encode_failed"}'
        try:
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionAbortedError, ConnectionResetError, OSError):
            pass

    def _read_json(self, max_bytes: int = 65536) -> dict:
        raw_len = self.headers.get("Content-Length", "0").strip() or "0"
        try:
            length = int(raw_len)
        except ValueError:
            raise ApiError(400, "invalid_content_length")
        if length < 0 or length > max_bytes:
            raise ApiError(413, "payload_too_large")
        if length == 0:
            return {}
        body = self.rfile.read(length)
        try:
            obj = json.loads(body.decode("utf-8"))
        except Exception:
            raise ApiError(400, "invalid_json")
        if not isinstance(obj, dict):
            raise ApiError(400, "json_object_required")
        return obj

    def _dispatch(self, method: str) -> None:
        parsed = urlparse(self.path)
        path = parsed.path.rstrip("/") or "/"
        query = parse_qs(parsed.query, keep_blank_values=True)
        peer = self._peer()
        try:
            if path == "/health" and method == "GET":
                if not _authorized(self, query):
                    audit("auth_failed", peer=peer, path=path)
                    self._send_json(401, {"ok": False, "error": "unauthorized"})
                    return
                self._send_json(200, _health_payload())
                return
            if path == "/pair/exchange" and method == "POST":
                self._handle_pair_exchange(peer)
                return
            if not _authorized(self, query):
                audit("auth_failed", peer=peer, path=path)
                self._send_json(401, {"ok": False, "error": "unauthorized"})
                return

            if path == "/presence" and method == "GET":
                import presence
                result = presence.get_presence()
                result["ok"] = True
                self._send_json(200, result)
                return

            if path == "/context" and method == "GET":
                conversation_id = _first(query, "conversationId", "conversation_id").strip()
                title = _first(query, "title").strip()
                model_name = _first(query, "modelName", "model_name").strip()
                if not conversation_id and not title:
                    raise ApiError(400, "conversationId_required")
                result = get_context_information(conversation_id, model_name, title)
                self._send_json(200, result)
                return

            if path == "/conversation/recent" and method == "GET":
                conversation_id = _first(query, "conversationId", "conversation_id").strip()
                if not conversation_id:
                    raise ApiError(400, "conversationId_required")
                raw_limit = _first(query, "limit").strip() or "30"
                try:
                    limit = int(raw_limit)
                except ValueError:
                    raise ApiError(400, "invalid_limit")
                self._send_json(200, get_recent_conversation(conversation_id, limit))
                return

            if path == "/status" and method == "GET":
                self._send_json(200, _status_payload())
                return

            if path == "/fcm/register" and method == "POST":
                self._handle_fcm_register(peer)
                return

            if path == "/fcm/client-config" and method == "GET":
                config = _load_fcm_client_config()
                self._send_json(
                    200,
                    {"ok": True, "configured": config is not None, "config": config},
                )
                return

            if path == "/pair/create" and method == "POST":
                bound_host = ""
                try:
                    bound_host = str(self.server.server_address[0])
                except Exception:
                    bound_host = ""
                if not (_is_loopback_peer(peer) or (bound_host and peer == bound_host)):
                    raise ApiError(403, "loopback_only")
                result = _create_pair_state()
                result["ok"] = True
                audit("pair_create", peer=peer)
                self._send_json(200, result)
                return

            if path == "/pair/rotate" and method == "POST":
                global TOKEN
                body = self._read_json(optional=True) or {}
                rotate_token = bool(body.get("rotate_token", False))
                new_token = ""
                if rotate_token:
                    new_token = secrets.token_hex(32)
                    TOKEN = new_token
                    try:
                        (SCRIPT_DIR / "bridge-token.txt").write_text(new_token + "\n", encoding="utf-8")
                    except Exception:
                        pass
                result = _create_pair_state()
                tunnel_file = SCRIPT_DIR / "bridge-tunnel-url.txt"
                adv_url = (
                    tunnel_file.read_text(encoding="utf-8", errors="ignore").strip()
                    if tunnel_file.is_file() else ""
                )
                result["ok"] = True
                result["url"] = adv_url
                result["token_rotated"] = rotate_token
                if rotate_token and new_token:
                    result["new_token"] = new_token
                audit("pair_rotate", peer=peer, token_rotated=rotate_token)
                self._send_json(200, result)
                return

            if path == "/notify" and method == "POST":
                self._handle_notify(peer)
                return

            if path.startswith("/terminal/"):
                self._handle_terminal(method, path, query, peer)
                return

            self._send_json(404, {"ok": False, "error": "not_found"})
        except ApiError as exc:
            self._send_json(exc.status, {"ok": False, "error": exc.message})
        except (BrokenPipeError, ConnectionAbortedError, ConnectionResetError):
            pass
        except Exception:
            traceback.print_exc(file=sys.stderr)
            self._send_json(500, {"ok": False, "error": "internal_error"})

    def _handle_fcm_register(self, peer: str) -> None:
        body = self._read_json(4096)
        token = body.get("token")
        if not isinstance(token, str) or not token.strip():
            raise ApiError(400, "invalid_fcm_token")
        for field in ("device_id", "device_name", "app_version"):
            value = body.get(field)
            if value is not None and not isinstance(value, str):
                raise ApiError(400, "invalid_fields")
        try:
            import fcm_push
            result = fcm_push.register_token(
                token,
                device_id=body.get("device_id") or "",
                device_name=body.get("device_name") or "",
                app_version=body.get("app_version") or "",
            )
        except ValueError as exc:
            raise ApiError(400, str(exc) or "invalid_fcm_token")
        except ApiError:
            raise
        except Exception:
            raise ApiError(500, "fcm_register_failed")
        audit(
            "fcm_register",
            peer=peer,
            token_suffix=result.get("token_suffix"),
            device_id=(body.get("device_id") or "")[:64] or None,
        )
        response = {"ok": True}
        response.update(result)
        self._send_json(200, response)

    def _handle_pair_exchange(self, peer: str) -> None:
        if not _pair_rate_allow(peer):
            audit("pair_exchange_rate_limited", peer=peer)
            raise ApiError(429, "rate_limited")
        body = self._read_json(4096)
        pair_code = body.get("pair_code")
        if not isinstance(pair_code, str) or not pair_code.strip() or len(pair_code) > 256:
            raise ApiError(400, "invalid_payload")
        pair_code = pair_code.strip()
        if any(ord(ch) < 32 or ord(ch) == 127 for ch in pair_code):
            raise ApiError(400, "invalid_payload")
        device_id = body.get("device_id", "")
        device_name = body.get("device_name", "")
        if device_id is None:
            device_id = ""
        if device_name is None:
            device_name = ""
        if (not isinstance(device_id, str) or not isinstance(device_name, str) or
                len(device_id) > 128 or len(device_name) > 128):
            raise ApiError(400, "invalid_payload")
        result = _pair_exchange(pair_code, device_id.strip(), device_name.strip(), peer)
        self._send_json(200, result)

    def _handle_notify(self, peer: str) -> None:
        body = self._read_json()
        title = body.get("title", "Antigravity 提醒")
        text = body.get("body", "")
        if not isinstance(title, str) or len(title) > 200:
            raise ApiError(400, "invalid_title")
        if not isinstance(text, str) or len(text) > 2000:
            raise ApiError(400, "invalid_body")
        raw_using = body.get("using_pc", None)
        if raw_using is None:
            using_pc = None
        elif isinstance(raw_using, bool):
            using_pc = raw_using
        elif isinstance(raw_using, str) and raw_using.strip().lower() in ("auto", ""):
            using_pc = None
        elif isinstance(raw_using, str) and raw_using.strip().lower() in ("true", "1", "yes"):
            using_pc = True
        elif isinstance(raw_using, str) and raw_using.strip().lower() in ("false", "0", "no"):
            using_pc = False
        elif isinstance(raw_using, int):
            using_pc = bool(raw_using)
        else:
            raise ApiError(400, "invalid_using_pc")
        deep_link = body.get("deep_link", "")
        if deep_link is None:
            deep_link = ""
        if not isinstance(deep_link, str) or len(deep_link) > 2048:
            raise ApiError(400, "invalid_deep_link")
        deep_link = deep_link.strip()
        if deep_link and not _is_official_url(deep_link):
            raise ApiError(400, "deep_link_must_be_official")
        session_id = body.get("session_id", "")
        if session_id is None:
            session_id = ""
        if not isinstance(session_id, str) or len(session_id) > 128:
            raise ApiError(400, "invalid_session_id")
        session_id = session_id.strip()
        event_type = body.get("event_type", "")
        if event_type is None:
            event_type = ""
        if not isinstance(event_type, str) or len(event_type) > 32:
            raise ApiError(400, "invalid_event_type")
        event_type = event_type.strip()

        dedupe_key = json.dumps([title, text, using_pc, deep_link, session_id, event_type], ensure_ascii=False)
        now = time.time()
        with _notify_lock:
            last = _notify_dedupe.get(dedupe_key)
            if last is not None and now - last["at"] < NOTIFY_COOLDOWN_SECONDS:
                result = dict(last["result"])
                result["deduped"] = True
                self._send_json(200, result)
                return

        try:
            import fcm_push
            result = fcm_push.push(
                title=title,
                body=text,
                using_pc=using_pc,
                deep_link=deep_link,
                session_id=session_id,
                event_type=event_type,
            )
        except Exception as exc:
            audit("notify_failed", peer=peer, error=exc.__class__.__name__)
            self._send_json(503, {"ok": False, "error": "push_failed", "detail": str(exc)[:200]})
            return

        with _notify_lock:
            _notify_dedupe[dedupe_key] = {"at": now, "result": result}
            if len(_notify_dedupe) > 128:
                cutoff = now - 300
                for key in [k for k, v in _notify_dedupe.items() if v["at"] < cutoff]:
                    _notify_dedupe.pop(key, None)
        audit("notify", peer=peer, using_pc=result.get("using_pc"), session_id=session_id or None,
              event_type=event_type or None)
        self._send_json(200, result)

    def _handle_terminal(self, method: str, path: str, query: dict, peer: str) -> None:
        if not TERMINAL_ENABLED or MANAGER is None:
            raise ApiError(403, "terminal_disabled")
        if path == "/terminal/list" and method == "GET":
            self._send_json(200, {"ok": True, "sessions": MANAGER.list_sessions()})
            return
        if path == "/terminal/new" and method == "POST":
            body = self._read_json()
            shell = body.get("shell", "powershell")
            cwd = body.get("cwd", "")
            if not isinstance(shell, str) or not isinstance(cwd, str):
                raise ApiError(400, "invalid_fields")
            session = MANAGER.create(shell=shell, cwd=cwd, peer=peer)
            self._send_json(200, {
                "ok": True,
                "session_id": session.id,
                "shell": session.shell,
                "cwd": session.cwd,
                "running": True,
                "pty_echo": False,
                "last_output_at": round(session.last_output_at, 3),
            })
            return
        if path == "/terminal/input" and method == "POST":
            body = self._read_json()
            session_id = body.get("session_id", "")
            data = body.get("data", "")
            if not isinstance(session_id, str) or not isinstance(data, str):
                raise ApiError(400, "invalid_fields")
            session = MANAGER.input(session_id, data, peer=peer)
            self._send_json(200, {
                "ok": True,
                "session_id": session.id,
                "bytes": len(data.encode("utf-8")),
            })
            return
        if path == "/terminal/output" and method == "GET":
            session_id = _first(query, "session_id", "session").strip()
            raw_since = _first(query, "since").strip() or "0"
            try:
                since = int(raw_since)
            except ValueError:
                since = 0
            result = MANAGER.output(session_id, since, peer=peer)
            self._send_json(200, result)
            return
        if path == "/terminal/stream" and method == "GET":
            self._handle_terminal_stream(query, peer)
            return
        if path == "/terminal/close" and method == "POST":
            body = self._read_json()
            session_id = body.get("session_id", "")
            if not isinstance(session_id, str):
                raise ApiError(400, "invalid_fields")
            MANAGER.close(session_id, peer=peer)
            self._send_json(200, {"ok": True, "session_id": session_id})
            return
        raise ApiError(404, "not_found")

    def _handle_terminal_stream(self, query: dict, peer: str) -> None:
        session_id = _first(query, "session_id", "session").strip()
        raw_since = _first(query, "since").strip() or "0"
        try:
            since = max(0, int(raw_since))
        except ValueError:
            since = 0
        if not session_id or not SESSION_ID_RE.match(session_id):
            raise ApiError(400, "invalid_session_id")
        session = MANAGER.get_session(session_id)
        if not _sse_acquire():
            raise ApiError(429, "too_many_streams")
        self.close_connection = True

        def send_event(event: str, data: dict, event_id: int | None = None) -> None:
            parts = [f"event: {event}\n"]
            if event_id is not None:
                parts.append(f"id: {int(event_id)}\n")
            payload = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
            parts.append(f"data: {payload}\n\n")
            self.wfile.write("".join(parts).encode("utf-8"))
            self.wfile.flush()

        try:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "close")
            self.send_header("X-Accel-Buffering", "no")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()
            while True:
                result = session.get_output(since, peer=peer)
                output = result.get("output") or ""
                last_total = int(result.get("next") or 0)
                running = bool(result.get("running")) and not bool(result.get("closed"))
                if output:
                    since = last_total
                    send_event(
                        "chunk",
                        {
                            "output": output,
                            "next": since,
                            "running": running,
                            "truncated": bool(result.get("truncated")),
                        },
                        event_id=since,
                    )
                if not running:
                    if not output:
                        since = last_total
                    send_event(
                        "exit",
                        {
                            "next": since,
                            "running": False,
                            "closed": bool(result.get("closed")),
                            "exit_code": result.get("exit_code"),
                        },
                        event_id=since,
                    )
                    break
                changed = session.wait_for_change(last_total, SSE_HEARTBEAT_SECONDS)
                if not changed:
                    send_event("ping", {"ts": round(time.time(), 3)})
        except (BrokenPipeError, ConnectionAbortedError, ConnectionResetError, OSError):
            pass
        finally:
            _sse_release()


_notify_lock = threading.Lock()
_notify_dedupe: dict[str, dict] = {}


class QuietThreadingHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def _resolve_data_dir(explicit: str | None) -> Path:
    if explicit and explicit.strip():
        return Path(explicit).expanduser().resolve()
    env_dir = os.environ.get("ANTIGRAVITY_DATA_DIR", "").strip()
    if env_dir:
        return Path(env_dir).expanduser().resolve()
    return (Path.home() / ".gemini" / "antigravity").resolve()


def _resolve_token(args) -> str:
    token = (args.token or "").strip()
    if token:
        return token
    env_token = os.environ.get("BRIDGE_TOKEN", "").strip()
    if env_token:
        return env_token
    token_file = SCRIPT_DIR / "bridge-token.txt"
    if token_file.is_file():
        return token_file.read_text(encoding="utf-8").strip()
    return ""


def _run_pair_cli(args, token: str) -> int:
    import urllib.error
    import urllib.request

    call_host = str(args.host or "127.0.0.1")
    if call_host in ("0.0.0.0", "::", "", "localhost", "::1"):
        call_host = "127.0.0.1"
    if ":" in call_host:
        call_host = f"[{call_host}]"
    local_url = f"http://{call_host}:{int(args.port)}".rstrip("/")
    tunnel_url_file = SCRIPT_DIR / "bridge-tunnel-url.txt"
    tunnel_url = (
        tunnel_url_file.read_text(encoding="utf-8", errors="ignore").strip()
        if tunnel_url_file.is_file() else ""
    )
    advertised = (
        args.pair_url
        or os.environ.get("BRIDGE_PUBLIC_URL", "").strip()
        or tunnel_url
        or local_url
    ).strip().rstrip("/")
    headers = {"Content-Type": "application/json"}
    if token:
        headers["X-Bridge-Token"] = token
    rotate_token = bool(getattr(args, "rotate_token", False))
    endpoint = "/pair/rotate" if rotate_token else "/pair/create"
    req_data = json.dumps({"rotate_token": rotate_token}).encode("utf-8") if rotate_token else b"{}"
    candidate_urls = [local_url]
    for fallback_port in (8765, 51002):
        fb = f"http://127.0.0.1:{fallback_port}"
        if fb not in candidate_urls:
            candidate_urls.append(fb)
    result = None
    last_exc = None
    for target_local in candidate_urls:
        request = urllib.request.Request(
            target_local + endpoint, data=req_data, headers=headers, method="POST"
        )
        try:
            with urllib.request.urlopen(request, timeout=5) as response:
                result = json.loads(response.read().decode("utf-8"))
            local_url = target_local
            break
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", errors="replace")[:300]
            print(f"ERROR: /pair/create HTTP {exc.code}: {detail}", file=sys.stderr)
            return 2
        except Exception as exc:
            last_exc = exc
            continue
    if result is None:
        print(
            f"ERROR: cannot reach local bridge at {local_url} ({last_exc.__class__.__name__ if last_exc else 'URLError'}). "
            "Start pc/bridge_server.py first.",
            file=sys.stderr,
        )
        return 2
    if not isinstance(result, dict) or not result.get("ok") or not result.get("pair_code"):
        print(f"ERROR: unexpected response: {json.dumps(result, ensure_ascii=True)}", file=sys.stderr)
        return 2
    payload = {
        "type": "ag_bridge_pair",
        "v": 1,
        "url": advertised,
        "pair_code": str(result.get("pair_code")),
        "expires_at": int(result.get("expires_at") or 0),
    }
    payload_text = json.dumps(payload, ensure_ascii=True, separators=(",", ":"))
    print(payload_text)
    if advertised == local_url and call_host in ("127.0.0.1", "[::1]"):
        print(
            "提示: 当前二维码地址为回环地址，手机无法直接访问；请加 --pair-url https://<tailscale域名> "
            "或 http://<PC局域网IP>:<端口>。",
            file=sys.stderr,
        )
    try:
        import qrcode
        qr = qrcode.QRCode(border=1)
        qr.add_data(payload_text)
        qr.make(fit=True)
        qr.print_ascii(invert=True)
    except Exception:
        print(
            "提示: 未安装 qrcode 库；可复制上方 JSON，或运行 pip install qrcode 后重试在终端显示二维码。",
            file=sys.stderr,
        )
    return 0


def main() -> int:
    global DATA_DIR, MODELS_FILE, TOKEN, ALLOW_NO_TOKEN, TERMINAL_ENABLED
    global AUDIT_LOG, NOTIFY_COOLDOWN_SECONDS, MANAGER

    parser = argparse.ArgumentParser(description="Antigravity Remote PC bridge server")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=51002)
    parser.add_argument("--token", default=None, help="Shared token (or BRIDGE_TOKEN / pc/bridge-token.txt)")
    parser.add_argument("--allow-no-token", action="store_true",
                        help="Loopback-only development mode without token")
    parser.add_argument("--data-dir", default=None,
                        help="Antigravity data directory (default ~/.gemini/antigravity)")
    parser.add_argument("--models-file", default=None,
                        help="Path to custom_models.json (default <data-dir>/custom_models.json)")
    parser.add_argument("--no-terminal", action="store_true", help="Disable all terminal endpoints")
    parser.add_argument("--max-sessions", type=int, default=MAX_TERMINAL_SESSIONS_DEFAULT)
    parser.add_argument("--idle-timeout", type=float, default=TERMINAL_IDLE_TIMEOUT_DEFAULT)
    parser.add_argument("--audit-log", default=str(SCRIPT_DIR / "bridge-audit.log"))
    parser.add_argument("--notify-cooldown", type=float, default=2.0)
    parser.add_argument("--no-audit", action="store_true")
    parser.add_argument("--pair", action="store_true",
                        help="Generate a fresh one-time pairing QR/payload via the running local bridge and exit (invalidates previous QR)")
    parser.add_argument("--rotate-token", action="store_true",
                        help="Invalidate previous QR AND rotate the PC Bridge master token (use with --pair or standalone)")
    parser.add_argument("--pair-url", default="",
                        help="Advertised bridge URL embedded in pairing payload (default: BRIDGE_PUBLIC_URL or local URL)")
    parser.add_argument("--lan-auto-pair", action="store_true",
                        help="Respond to UDP LAN discovery (port 45876) and issue one-time pair codes to private LAN devices")
    args = parser.parse_args()

    if args.pair or args.rotate_token:
        return _run_pair_cli(args, _resolve_token(args))

    DATA_DIR = _resolve_data_dir(args.data_dir)
    MODELS_FILE = Path(args.models_file).expanduser().resolve() if args.models_file else None
    TOKEN = _resolve_token(args)
    loopback = args.host in ("127.0.0.1", "localhost", "::1")
    if not TOKEN:
        if loopback:
            ALLOW_NO_TOKEN = True
            print("WARNING: no token configured; loopback only. Use --token for phone access.",
                  file=sys.stderr)
        else:
            print("ERROR: --token is required when binding a non-loopback host.", file=sys.stderr)
            return 2
    else:
        ALLOW_NO_TOKEN = False
    if not loopback:
        print("NOTICE: LAN exposure enabled; ensure firewall + long random token + trusted "
              "network/Tailscale. Prefer TLS reverse proxy outside loopback.", file=sys.stderr)

    TERMINAL_ENABLED = not args.no_terminal
    AUDIT_LOG = None if args.no_audit else Path(args.audit_log).expanduser().resolve()
    NOTIFY_COOLDOWN_SECONDS = max(0.0, float(args.notify_cooldown))
    MANAGER = TerminalManager(max_sessions=args.max_sessions, idle_timeout=args.idle_timeout)
    if not fcm_push_available():
        print("NOTICE: pc/fcm_push.py or its dependencies unavailable; /notify may be disabled.",
              file=sys.stderr)

    server = QuietThreadingHTTPServer((args.host, args.port), BridgeHandler)
    if not loopback:
        _start_lan_discovery_responder(args.port, lan_auto_pair=bool(args.lan_auto_pair))
    print(
        f"Antigravity PC bridge listening on http://{args.host}:{args.port} "
        f"(auth={'token' if TOKEN else 'none'}, terminal={'on' if TERMINAL_ENABLED else 'off'}, "
        f"data_dir={DATA_DIR})",
        flush=True,
    )
    try:
        server.serve_forever(poll_interval=0.5)
    except KeyboardInterrupt:
        print("\nShutting down bridge...", flush=True)
    finally:
        try:
            MANAGER.close_all()
        except Exception:
            pass
        server.server_close()
    return 0


def _is_private_lan_ip(ip_str: str) -> bool:
    try:
        ip = ipaddress.ip_address(ip_str)
        return ip.is_private or ip.is_loopback or (
            isinstance(ip, ipaddress.IPv4Address) and ip in ipaddress.ip_network("100.64.0.0/10")
        )
    except Exception:
        return False


def _local_ip_for_peer(peer_ip: str) -> str:
    import socket
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.connect((peer_ip, 9))
            return probe.getsockname()[0]
    except Exception:
        try:
            return socket.gethostbyname(socket.gethostname())
        except Exception:
            return "127.0.0.1"


def _start_lan_discovery_responder(http_port: int, lan_auto_pair: bool = False) -> None:
    import socket

    def _loop() -> None:
        sock = None
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind(("0.0.0.0", 45876))
        except Exception as exc:
            print(f"NOTICE: LAN UDP discovery bind failed on 45876: {exc}", file=sys.stderr)
            if sock:
                try:
                    sock.close()
                except Exception:
                    pass
            return

        hostname = socket.gethostname()
        while True:
            try:
                data, addr = sock.recvfrom(1024)
                peer_ip = addr[0]
                if not _is_private_lan_ip(peer_ip):
                    continue
                msg = data.decode("utf-8", errors="ignore").strip()
                if not msg.startswith("AG_BRIDGE_DISCOVER"):
                    continue
                lan_ip = _local_ip_for_peer(peer_ip)
                payload: dict = {
                    "type": "ag_bridge_announce",
                    "url": f"http://{lan_ip}:{http_port}",
                    "host": hostname,
                    "version": VERSION,
                }
                if lan_auto_pair and TOKEN:
                    pair_info = _create_pair_state()
                    payload["pair_code"] = pair_info.get("pair_code") or pair_info.get("code") or ""
                sock.sendto(json.dumps(payload).encode("utf-8"), addr)
            except Exception:
                time.sleep(0.2)

    threading.Thread(target=_loop, name="lan-udp-discovery", daemon=True).start()


def fcm_push_available() -> bool:
    try:
        import importlib.util
        if importlib.util.find_spec("google.auth") is None:
            return False
        if not (SCRIPT_DIR / "fcm_push.py").is_file():
            return False
        return True
    except Exception:
        return False


if __name__ == "__main__":
    sys.exit(main())
