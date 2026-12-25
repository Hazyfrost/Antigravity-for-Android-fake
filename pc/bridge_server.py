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
  GET  /files/recent?conversation_id=<uuid>&limit=50
  GET  /session/tree?conversation_id=<uuid>&path=&cwd=
  GET  /status
  GET  /commands               slash commands (builtins + plugin/command/skill metadata)
  GET  /mentions               @ mention candidates (Browse + plugins + skills)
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
import mimetypes
import os
import re
import secrets
import sqlite3
import subprocess
import sys
import threading
import time
import traceback
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlparse

SCRIPT_DIR = Path(__file__).resolve().parent
UUID_RE = re.compile(r"^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$", re.IGNORECASE)
SESSION_ID_RE = re.compile(r"^[a-f0-9]{8,32}$")
MAX_TRANSCRIPT_BYTES = 64 * 1024 * 1024
MAX_FILE_READ_BYTES = 64 * 1024 * 1024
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


# ---- Public models & quota usage -------------------------------------------

_DEFAULT_THINKING_LEVELS = [
    {"id": "low", "label": "Low"},
    {"id": "medium", "label": "Medium"},
    {"id": "high", "label": "High"},
]
_SAFE_TEXT_STRIP_RE = re.compile(r"[\x00-\x1f\x7f]+")
_SAFE_TEXT_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
_SAFE_TEXT_URL_RE = re.compile(r"(?:https?://|ftp://|file://|wss?://)\S+", re.IGNORECASE)
_SAFE_TEXT_SECRET_RE = re.compile(
    r"(?i)\b(?:api[_-]?key|access[_-]?token|auth[_-]?token|bearer|secret|password|authorization)\s*[:=]\s*\S+"
    r"|\b(?:sk-[A-Za-z0-9_-]{12,}|AIza[0-9A-Za-z_-]{20,}|gh[pousr]_[A-Za-z0-9_]{16,})\b"
)
_PROVIDER_PREFIXES = (
    "gemini", "claude", "gpt", "o1", "o3", "o4", "deepseek", "qwen", "llama",
    "mistral", "groq", "openai", "anthropic", "google", "xai", "grok", "kimi",
)


def _safe_model_text(value, limit: int = 160) -> str:
    """Allow-listed plain text for public model/usage payloads; never emit secrets or endpoints."""
    if isinstance(value, bool) or value is None:
        return ""
    text = str(value)
    text = _SAFE_TEXT_URL_RE.sub("", text)
    text = _SAFE_TEXT_EMAIL_RE.sub("", text)
    text = _SAFE_TEXT_SECRET_RE.sub("", text)
    text = _SAFE_TEXT_STRIP_RE.sub(" ", text)
    text = re.sub(r"\s+", " ", text).strip()
    if len(text) > limit:
        text = text[:limit].rstrip()
    return text


def _flag(value) -> bool:
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)):
        return value != 0
    if isinstance(value, str):
        return value.strip().lower() in ("1", "true", "yes", "on")
    return False


def _finite_number(value):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    val = float(value)
    if not math.isfinite(val):
        return None
    return val


def _normalize_thinking_levels(raw) -> list[dict]:
    if isinstance(raw, dict):
        raw = list(raw.values())
    if not isinstance(raw, list):
        return []
    levels: list[dict] = []
    seen: set[str] = set()
    for item in raw[:16]:
        if isinstance(item, dict):
            level_id = _safe_model_text(
                item.get("id") or item.get("value") or item.get("key") or item.get("name"), 40
            )
            label = _safe_model_text(item.get("label") or item.get("displayName") or level_id, 60)
        else:
            level_id = _safe_model_text(item, 40)
            label = level_id
        if not level_id or level_id in seen:
            continue
        seen.add(level_id)
        levels.append({"id": level_id, "label": label or level_id})
    return levels


def _infer_provider(identifier: str) -> str:
    low = identifier.lower()
    for prefix in _PROVIDER_PREFIXES:
        if low.startswith(prefix) or f"/{prefix}" in low or f"-{prefix}" in low:
            return prefix
    for sep in ("/", ":", "-"):
        if sep in identifier:
            head = identifier.split(sep, 1)[0].strip()
            if head and len(head) <= 40:
                return head
    return ""


def _public_models_payload() -> dict:
    models = [m for m in load_models() if isinstance(m, dict)]
    enabled = [m for m in models if bool(m.get("enabled"))]
    if not enabled:
        enabled = models
    out: list[dict] = []
    for model in enabled:
        raw_id = (
            model.get("id") or model.get("slug") or model.get("model")
            or model.get("externalModelName") or model.get("name") or model.get("displayName")
        )
        model_id = _safe_model_text(raw_id, 160)
        if not model_id:
            continue
        display = _safe_model_text(
            model.get("displayName") or model.get("name") or model.get("title") or raw_id, 160
        ) or model_id
        description = _safe_model_text(model.get("description") or model.get("desc"), 400)
        provider = _safe_model_text(model.get("provider") or model.get("vendor"), 80) or _infer_provider(model_id)
        subtitle = description or provider
        family = _safe_model_text(model.get("family"), 80) or provider
        supports_vision = _flag(model.get("supportsImages") or model.get("supportsVision") or model.get("vision"))
        supports_thinking = _flag(model.get("supportsThinking") or model.get("thinking"))
        levels: list[dict] = []
        default_level = ""
        if supports_thinking:
            levels = _normalize_thinking_levels(
                model.get("thinkingLevels") or model.get("thinking_levels") or model.get("reasoningEfforts")
            )
            if not levels:
                levels = [dict(item) for item in _DEFAULT_THINKING_LEVELS]
            explicit_default = _safe_model_text(
                model.get("defaultThinkingLevel") or model.get("default_thinking_level"), 40
            )
            valid_ids = {item["id"] for item in levels}
            if explicit_default in valid_ids:
                default_level = explicit_default
            elif levels == _DEFAULT_THINKING_LEVELS:
                default_level = "high"
        out.append({
            "id": model_id,
            "name": display,
            "displayName": display,
            "subtitle": subtitle,
            "description": description,
            "provider": provider,
            "family": family,
            "supportsVision": supports_vision,
            "supportsThinking": supports_thinking,
            "thinkingLevels": levels,
            "defaultThinkingLevel": default_level,
        })
    return {"ok": True, "models": out}


def _public_usage_payload() -> dict:
    unavailable = {"ok": True, "available": False, "observedAt": None, "groups": []}
    path = DATA_DIR / "plugin_data" / "agy-powertools" / "quota-snapshots.json"
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return unavailable
    if isinstance(raw, dict):
        candidates = [raw] if "groups" in raw else list(raw.values())
    elif isinstance(raw, list):
        candidates = raw
    else:
        return unavailable

    best: dict | None = None
    best_at = -1.0
    for snap in candidates:
        if not isinstance(snap, dict) or not isinstance(snap.get("groups"), (list, dict)):
            continue
        observed = _finite_number(snap.get("observedAt", snap.get("observed_at", 0))) or 0.0
        if observed >= best_at:
            best_at = observed
            best = snap
    if best is None:
        return unavailable

    groups_raw = best["groups"]
    if isinstance(groups_raw, dict):
        groups_raw = list(groups_raw.values())
    if not isinstance(groups_raw, list):
        return unavailable

    groups: list[dict] = []
    for group in groups_raw:
        if not isinstance(group, dict):
            continue
        display_name = _safe_model_text(group.get("displayName") or group.get("name"), 120) or "Quota"
        buckets_raw = group.get("buckets")
        if isinstance(buckets_raw, dict):
            buckets_raw = list(buckets_raw.values())
        if not isinstance(buckets_raw, list):
            buckets_raw = []
        buckets: list[dict] = []
        for bucket in buckets_raw:
            if not isinstance(bucket, dict):
                continue
            fraction = _finite_number(bucket.get("remainingFraction"))
            percent = _finite_number(bucket.get("remainingPercent"))
            if percent is None and fraction is not None:
                percent = fraction * 100.0
            if percent is None:
                continue
            percent = round(percent, 1)
            if fraction is None:
                fraction = round(percent / 100.0, 4)
            item = {
                "bucketId": _safe_model_text(bucket.get("bucketId") or bucket.get("id"), 120),
                "window": _safe_model_text(bucket.get("window"), 60),
                "remainingPercent": percent,
                "remainingFraction": round(fraction, 4),
            }
            reset = _finite_number(bucket.get("resetAt", bucket.get("resetTimeMs")))
            if reset is not None and reset > 0:
                item["resetAt"] = int(reset * 1000) if reset < 1e11 else int(reset)
            buckets.append(item)
        if buckets:
            groups.append({"displayName": display_name, "buckets": buckets})
    if not groups:
        return unavailable
    observed_at = int(best_at) if best_at > 0 else None
    return {"ok": True, "available": True, "observedAt": observed_at, "groups": groups}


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


def infer_context_window(model_name: str) -> int:
    """Infer a model's context window when custom_models.json has no explicit value."""
    key = _model_key(model_name or "")
    if "deepseek" in key:
        return 128000
    if "claude" in key:
        return 200000
    if "gemini" in key:
        return 1000000
    if re.search(r"(?:gpt[45]|o[1345])", key):
        return 128000
    return 128000


def get_context_information(conversation_id: str = "", model_name: str = "", title: str = "") -> dict:
    cid = conversation_id or find_conversation_id_by_title(title)
    result = get_chat_context_usage(cid)
    name = model_name if isinstance(model_name, str) and len(model_name) <= 512 else ""
    configured = find_context_model(name, load_models()) if name else None
    limit = 0
    if configured and _is_positive_int(configured.get("contextWindow")):
        limit = int(configured["contextWindow"])
        result["maxTokens"] = limit
        result["contextWindow"] = limit
        result["limitSource"] = "configured"
    else:
        limit = infer_context_window(name)
        result["maxTokens"] = limit
        result["limitSource"] = "inferred"
    current = result.get("currentTokens")
    if limit > 0 and isinstance(current, (int, float)) and not isinstance(current, bool):
        result["pct"] = round(current / limit * 100, 1)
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


def _uri_to_local_path(value: str) -> str:
    raw = (value or "").strip()
    if raw.lower().startswith("file:"):
        try:
            parsed = urlparse(raw)
            path = unquote(parsed.path)
            if path.startswith("/") and len(path) > 3 and path[2] == ":":
                path = path[1:]
            if parsed.netloc and parsed.netloc.lower() not in ("localhost", ""):
                path = "//" + parsed.netloc + path
            raw = path or unquote(raw[5:])
        except Exception:
            return ""
    return raw


def _extract_path_candidates(raw: str) -> list[str]:
    if not isinstance(raw, str) or not raw.strip():
        return []
    cleaned = raw.strip()
    values: list[str] = []
    try:
        parsed = json.loads(cleaned)
        stack = [parsed]
        while stack:
            item = stack.pop()
            if isinstance(item, str):
                values.append(item)
            elif isinstance(item, dict):
                for key in ("uri", "path", "cwd", "workspaceUri", "workspace_uri", "folder"):
                    if isinstance(item.get(key), str):
                        values.append(item[key])
                stack.extend(item.values())
            elif isinstance(item, list):
                stack.extend(item)
    except Exception:
        values = [piece.strip() for piece in re.split(r"[\r\n;]+", cleaned)]
    out: list[str] = []
    for item in values:
        path = _uri_to_local_path(item)
        if path and path not in out:
            out.append(path)
    return out


def _workspace_uris_from_db(cid: str) -> list[str]:
    db_path = DATA_DIR / "conversation_summaries.db"
    if not db_path.is_file() or not UUID_RE.match(cid):
        return []
    values: list[str] = []
    try:
        conn = sqlite3.connect(db_path.resolve().as_uri() + "?mode=ro", uri=True, timeout=2.0)
        try:
            tables = [row[0] for row in conn.execute(
                "SELECT name FROM sqlite_master WHERE type='table'"
            ).fetchall()]
            for table in tables:
                if not table.replace("_", "").isalnum():
                    continue
                cols = [row[1] for row in conn.execute(f'PRAGMA table_info("{table}")')]
                uri_col = next(
                    (c for c in cols if "workspace" in c.lower() and "uri" in c.lower()), None
                )
                id_col = next(
                    (c for c in cols if c.lower() in ("conversation_id", "conversationid", "id")),
                    None,
                )
                if not uri_col or not id_col:
                    continue
                rows = conn.execute(
                    f'SELECT "{uri_col}" FROM "{table}" WHERE "{id_col}" = ? LIMIT 5',
                    (cid,),
                ).fetchall()
                for row in rows:
                    if isinstance(row[0], str):
                        values.append(row[0])
        finally:
            conn.close()
    except Exception:
        pass
    return values


def _cwd_from_transcript(cid: str) -> str:
    if not UUID_RE.match(cid):
        return ""
    try:
        brain_root = (DATA_DIR / "brain").resolve()
        filename = (brain_root / cid / ".system_generated" / "logs" / "transcript.jsonl").resolve()
        if brain_root not in filename.parents or not filename.is_file():
            return ""
        if filename.stat().st_size > MAX_TRANSCRIPT_BYTES:
            return ""
        found: list[str] = []

        def _walk(obj, depth: int = 0) -> None:
            if depth > 4 or found:
                return
            if isinstance(obj, dict):
                for key, value in obj.items():
                    if (key.lower() in ("cwd", "workingdirectory", "working_dir", "workspaceuri", "workspace_uri")
                            and isinstance(value, str) and value.strip()):
                        found.append(value)
                        return
                    if isinstance(value, (dict, list)):
                        _walk(value, depth + 1)
            elif isinstance(obj, list):
                for value in obj:
                    if isinstance(value, (dict, list)):
                        _walk(value, depth + 1)
                    if found:
                        return

        with filename.open("r", encoding="utf-8", errors="replace", newline=None) as handle:
            for index, raw_line in enumerate(handle):
                if index >= 200:
                    break
                try:
                    entry = json.loads(raw_line)
                except Exception:
                    continue
                _walk(entry)
                if found:
                    break
        return found[0] if found else ""
    except Exception:
        return ""


def _infer_workspace_cwd(conversation_id: str = "") -> str:
    cid = (conversation_id or "").strip()
    if not UUID_RE.match(cid):
        return ""
    raw_values = _workspace_uris_from_db(cid)
    raw_values.append(_cwd_from_transcript(cid))
    for raw in raw_values:
        for path in _extract_path_candidates(raw):
            try:
                resolved = Path(path).expanduser().resolve(strict=False)
                if resolved.is_absolute() and resolved.is_dir():
                    parts_low = {part.lower() for part in resolved.parts}
                    if not (parts_low & {".ssh", ".gemini", ".aws", ".kube", ".gnupg"}):
                        return str(resolved)
            except Exception:
                continue
    return ""


def _resolve_safe_file(path_raw: str, cwd_raw: str = "", conversation_id: str = "") -> Path:
    """Resolve a requested workspace file while refusing credentials and private config files."""
    raw = (path_raw or "").strip()
    if not raw or "\x00" in raw:
        raise ApiError(400, "path_required")
    if raw.startswith("file://"):
        raw = unquote(raw[7:])
        if raw.startswith("/") and len(raw) > 3 and raw[2] == ":":
            raw = raw[1:]
    cwd = (cwd_raw or "").strip()
    if "\x00" in cwd:
        raise ApiError(400, "invalid_cwd")
    if not cwd and not os.path.isabs(raw):
        cwd = _infer_workspace_cwd(conversation_id)
    try:
        if os.path.isabs(raw):
            target = Path(raw).expanduser().resolve(strict=False)
        else:
            if not cwd:
                raise ApiError(400, "cwd_required")
            base = Path(cwd).expanduser()
            if not base.is_absolute():
                raise ApiError(400, "invalid_cwd")
            target = (base / raw).resolve(strict=False)
    except ApiError:
        raise
    except Exception:
        raise ApiError(400, "invalid_path")
    parts_low = {part.lower() for part in target.parts}
    sensitive_dirs = {".ssh", ".gemini", ".aws", ".kube", ".gnupg"}
    if parts_low & sensitive_dirs:
        raise ApiError(403, "path_not_allowed")
    low_name = target.name.lower()
    sensitive_names = {
        ".env", "id_rsa", "id_ed25519", "credentials", "keystore", "keystore.properties",
    }
    if low_name in sensitive_names or low_name.startswith(".env.") or any(
        token in low_name
        for token in ("bridge-token", "bridge-tunnel", "service-account", "service_account", "keystore")
    ):
        raise ApiError(403, "path_not_allowed")
    return target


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


_FCM_UNSAFE_KEYS = frozenset({
    "private_key", "private_key_id", "service_account", "client_secret",
    "client_email", "private_key_pkcs8", "private_key_pkcs1",
})


def _contains_unsafe_fcm_key(obj: object) -> bool:
    if isinstance(obj, dict):
        for key, value in obj.items():
            if str(key).lower() in _FCM_UNSAFE_KEYS or _contains_unsafe_fcm_key(value):
                return True
    elif isinstance(obj, list):
        return any(_contains_unsafe_fcm_key(item) for item in obj)
    return False


def _load_fcm_client_config() -> dict | None:
    for path in _fcm_client_config_candidates():
        try:
            if not path.is_file() or path.stat().st_size > FCM_CLIENT_CONFIG_MAX_BYTES:
                continue
            text = path.read_text(encoding="utf-8-sig")
            raw = json.loads(text)
        except Exception:
            continue
        lowered = text.lower()
        if ("private_key" in lowered or "service_account" in lowered
                or _contains_unsafe_fcm_key(raw)):
            raise ApiError(500, "fcm_config_unsafe")
        clean = _sanitize_fcm_client_config(raw)
        if clean is not None:
            return clean
    return None


def _fcm_client_config_available() -> bool:
    try:
        return _load_fcm_client_config() is not None
    except ApiError:
        return False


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


def _identity_mac(nonce: str) -> str:
    if not TOKEN or not (16 <= len(nonce) <= 128) or not re.fullmatch(r"[A-Za-z0-9_-]+", nonce):
        return ""
    return hmac.new(TOKEN.encode("utf-8"), ("ag-bridge-identity:" + nonce).encode("utf-8"), "sha256").hexdigest()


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
    _close_lan_pair_window()
    audit("pair_exchange_ok", peer=peer, device_id=device_id or None)
    return {
        "ok": True,
        "token": TOKEN,
        "token_id": "primary",
        "server_version": VERSION,
    }


# ---- Slash commands and @ mentions ---------------------------------------

_BUILTIN_COMMANDS = [
    ("btw", "Ask a quick question without interrupting the main conversation.", "message"),
    ("goal", "Run until the specified goal is completely finished.", "target"),
    ("compact", "Compact the conversation now (summarize history to free up the context window).", "compress"),
    ("schedule", "Run an instruction on a recurring schedule or as a one-time timer.", "clock"),
    ("browser", "Invoke a browser agent for web tasks.", "globe"),
    ("plan", "Plan carefully before executing a task.", "list"),
    ("grill-me", "Interview me to align on a plan.", "help"),
    ("teamwork", "Invoke a team of agents to autonomously tackle large projects.", "team"),
]
_BROWSE_MENTIONS = [
    ("rules", "Rules", "Browse and attach workspace rules.", "rules"),
    ("conversation", "Conversation", "Mention another conversation.", "chat"),
    ("google-drive", "Google Drive", "Browse files from Google Drive.", "drive"),
]
_ID_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._:-]*$")


def _clean_short(value, limit: int = 240) -> str:
    text = value if isinstance(value, str) else ""
    return re.sub(r"\s+", " ", text).strip()[:limit]


def _clean_command_name(value) -> str:
    name = _clean_short(value, 80).lstrip("/").strip()
    return name if _ID_RE.match(name) else ""


def _read_text_limited(path: Path, max_bytes: int = 64 * 1024) -> str:
    try:
        if not path.is_file() or path.stat().st_size > max_bytes:
            return ""
        return path.read_text(encoding="utf-8", errors="replace")
    except Exception:
        return ""


def _read_json_meta(path: Path) -> dict | None:
    text = _read_text_limited(path)
    if not text:
        return None
    try:
        data = json.loads(text)
        return data if isinstance(data, dict) else None
    except Exception:
        return None


def _parse_frontmatter(text: str) -> dict:
    lines = text.splitlines()
    if not lines or lines[0].strip() != "---":
        return {}
    meta: dict[str, str] = {}
    for line in lines[1:]:
        stripped = line.strip()
        if stripped == "---":
            break
        if ":" not in stripped:
            continue
        key, value = stripped.split(":", 1)
        key = key.strip().lower()
        value = value.strip().strip('"').strip("'")
        if key and value and key not in meta:
            meta[key] = value
    return meta


def _gemini_config_root() -> Path:
    return Path.home() / ".gemini" / "config"


def _plugin_dirs() -> list[tuple[str, Path, dict]]:
    root = _gemini_config_root() / "plugins"
    if not root.is_dir():
        return []
    result: list[tuple[str, Path, dict]] = []
    try:
        entries = sorted(root.iterdir(), key=lambda p: p.name.lower())
    except Exception:
        return []
    for entry in entries:
        try:
            if not entry.is_dir():
                continue
            meta: dict = {}
            for name in ("plugin.json", ".gemini-plugin.json", "manifest.json", "package.json"):
                data = _read_json_meta(entry / name)
                if data:
                    meta = data
                    break
            pid = _clean_short(meta.get("id") or meta.get("name") or entry.name, 80)
            if not _ID_RE.match(pid):
                pid = entry.name
            result.append((pid, entry, meta))
        except Exception:
            continue
    return result


def _iter_skill_entries(root: Path, source: str, plugin: str = "") -> list[dict]:
    if not root.is_dir():
        return []
    entries: list[dict] = []
    try:
        children = sorted(root.iterdir(), key=lambda p: p.name.lower())
    except Exception:
        return []
    for entry in children:
        try:
            meta: dict = {}
            if entry.is_dir():
                skill_md = entry / "SKILL.md"
                if not skill_md.is_file():
                    skill_md = entry / "skill.md"
                text = _read_text_limited(skill_md)
                meta = _parse_frontmatter(text)
                entry_id = entry.name
                name = meta.get("name") or meta.get("displayname") or entry.name
                description = meta.get("description") or ""
                icon = meta.get("icon") or ""
            elif entry.is_file() and entry.suffix.lower() in (".md", ".txt", ".json", ".yaml", ".yml"):
                text = _read_text_limited(entry)
                entry_id = entry.stem
                if entry.suffix.lower() == ".json":
                    meta = _read_json_meta(entry) or {}
                    name = meta.get("name") or meta.get("displayName") or entry.stem
                    description = meta.get("description") or ""
                    icon = meta.get("icon") or ""
                else:
                    meta = _parse_frontmatter(text)
                    name = meta.get("name") or meta.get("displayname") or entry.stem
                    description = meta.get("description") or ""
                    icon = meta.get("icon") or ""
                    if not description:
                        body = text.split("---", 2)[-1] if text.startswith("---") else text
                        for line in body.splitlines():
                            snippet = line.strip()
                            if snippet and not snippet.startswith("#"):
                                description = snippet
                                break
            else:
                continue
            if not _ID_RE.match(entry_id):
                continue
            entries.append({
                "id": entry_id,
                "name": _clean_short(name, 80) or entry_id,
                "description": _clean_short(description),
                "icon": _clean_short(icon, 40) or ("plugin" if plugin else source),
                "source": source,
                "plugin": plugin,
            })
        except Exception:
            continue
    return entries


def _load_commands() -> list[dict]:
    commands: list[dict] = []
    seen: set[str] = set()

    def add(name, description, icon, source, plugin: str = "") -> None:
        clean = _clean_command_name(name)
        if not clean or clean in seen:
            return
        seen.add(clean)
        commands.append({
            "name": clean,
            "description": _clean_short(description),
            "icon": _clean_short(icon, 40) or "command",
            "source": source,
            "plugin": plugin,
            "insert": "/" + clean,
        })

    for name, description, icon in _BUILTIN_COMMANDS:
        add(name, description, icon, "builtin")
    for pid, pdir, meta in _plugin_dirs():
        raw_commands = meta.get("commands")
        if isinstance(raw_commands, list):
            for item in raw_commands:
                if isinstance(item, str):
                    add(item, "", "plugin", "plugin", pid)
                elif isinstance(item, dict):
                    add(item.get("name") or item.get("command"), item.get("description"),
                        item.get("icon") or "plugin", "plugin", pid)
        elif isinstance(raw_commands, dict):
            for cmd_name, spec in raw_commands.items():
                desc = spec.get("description") if isinstance(spec, dict) else (spec if isinstance(spec, str) else "")
                icon = spec.get("icon") if isinstance(spec, dict) else ""
                add(cmd_name, desc, icon, "plugin", pid)
        for sub in ("commands", "skills"):
            for item in _iter_skill_entries(pdir / sub, "plugin", pid):
                add(item["name"], item["description"], item["icon"], "plugin", pid)
    config = _gemini_config_root()
    for source, sub in (("command", "commands"), ("skill", "skills")):
        for item in _iter_skill_entries(config / sub, source):
            add(item["name"], item["description"], item["icon"], source)
    return commands


def _load_mentions() -> list[dict]:
    mentions: list[dict] = []
    seen: set[tuple[str, str]] = set()

    def add(group: str, mid: str, label, description, insert: str, icon) -> None:
        key = (group, mid)
        if not mid or key in seen:
            return
        seen.add(key)
        mentions.append({
            "group": group,
            "id": mid,
            "label": _clean_short(label, 80) or mid,
            "description": _clean_short(description),
            "insert": insert,
            "icon": _clean_short(icon, 40) or "item",
        })

    for mid, label, description, icon in _BROWSE_MENTIONS:
        add("Browse", mid, label, description, "@[" + mid + "]", icon)
    for pid, _pdir, meta in _plugin_dirs():
        label = meta.get("displayName") or meta.get("name") or pid
        add("Plugins", pid, label, meta.get("description") or "",
            "@[plugin:" + pid + "]", meta.get("icon") or "plugin")
    for root in (Path.home() / ".gemini" / "antigravity" / "builtin" / "skills",
                 _gemini_config_root() / "skills"):
        for item in _iter_skill_entries(root, "skill"):
            add("Skills", item["id"], item["name"], item["description"],
                "@[skill:" + item["id"] + "]", item["icon"])
    return mentions


_SENSITIVE_NAME_TOKENS = (".env", "token", "key", "secret", "keystore", ".ssh", ".gemini", "credentials", "id_rsa")
_EDIT_TOOL_WORDS = ("edit", "write", "create", "patch", "save")
_PATH_VALUE_KEYS = ("path", "file_path", "filePath", "absolute_path", "absolutePath",
                    "target", "uri", "old_path", "new_path", "file")
_EDIT_CONTAINER_KEYS = ("args", "arguments", "input", "parameters", "files", "edits",
                        "changes", "operations", "patch", "apply_patch")
_SKIP_CONTENT_KEYS = {"content", "text", "body", "output", "result", "message", "prompt",
                      "description", "query", "command", "old_string", "new_string", "summary"}
_FILE_KINDS = {
    "code": {".py", ".js", ".jsx", ".ts", ".tsx", ".java", ".kt", ".c", ".cpp", ".h", ".hpp",
             ".cs", ".go", ".rs", ".rb", ".php", ".swift", ".m", ".sql", ".sh", ".ps1", ".bat",
             ".vue", ".svelte", ".dart", ".lua", ".r", ".scala", ".pl", ".gradle"},
    "web": {".html", ".htm", ".css", ".scss", ".less"},
    "config": {".json", ".yaml", ".yml", ".toml", ".ini", ".cfg", ".xml", ".properties"},
    "doc": {".md", ".markdown", ".txt", ".rst", ".pdf", ".docx", ".adoc"},
    "image": {".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".bmp"},
    "data": {".csv", ".tsv", ".sqlite", ".db"},
}
MAX_RECENT_FILES = 200
MAX_TREE_ENTRIES = 500
MAX_TRANSCRIPT_SCAN = 40
MAX_TRANSCRIPT_SCAN_LINES = 4000


def _is_sensitive_name(name: str) -> bool:
    low = (name or "").lower()
    return bool(low) and any(tok in low for tok in _SENSITIVE_NAME_TOKENS)


def _is_sensitive_rel(rel: Path) -> bool:
    try:
        return any(_is_sensitive_name(part) for part in rel.parts)
    except Exception:
        return True


def _file_kind(path: Path, is_dir: bool = False) -> str:
    if is_dir:
        return "dir"
    ext = path.suffix.lower()
    for kind, exts in _FILE_KINDS.items():
        if ext in exts:
            return kind
    return "file"


def _looks_like_path(raw: str) -> bool:
    s = (raw or "").strip()
    if not s or len(s) > 1000 or "\x00" in s or "\n" in s or "\r" in s:
        return False
    if s.lower().startswith(("http://", "https://", "data:", "blob:")):
        return False
    return "/" in s or "\\" in s or "." in s


def _patch_paths(text: str, out: list[str]) -> None:
    for match in re.finditer(r"^\*\*\*\s*(?:Add|Update|Delete)\s+File:\s*(.+)$", text, re.M):
        candidate = _uri_to_local_path(match.group(1).strip())
        if _looks_like_path(candidate):
            out.append(candidate)


def _path_strings_from_value(value, out: list[str], depth: int = 0) -> None:
    if depth > 6 or len(out) >= MAX_RECENT_FILES * 20:
        return
    if isinstance(value, str):
        s = value.strip().strip("`\"'")
        if s.startswith(("{", "[")):
            try:
                value = json.loads(s)
            except Exception:
                pass
        if isinstance(value, str):
            _patch_paths(s, out)
            candidate = _uri_to_local_path(s)
            if _looks_like_path(candidate):
                out.append(candidate)
            return
    if isinstance(value, dict):
        for key, item in value.items():
            if isinstance(item, str) and key.lower() in _SKIP_CONTENT_KEYS and "*** " not in item:
                continue
            if isinstance(item, (str, dict, list)):
                _path_strings_from_value(item, out, depth + 1)
    elif isinstance(value, list):
        for item in value:
            _path_strings_from_value(item, out, depth + 1)


def _edit_paths_from_entry(entry, out: list[str], depth: int = 0) -> None:
    if depth > 6 or len(out) >= MAX_RECENT_FILES * 20:
        return
    if isinstance(entry, list):
        for item in entry:
            _edit_paths_from_entry(item, out, depth + 1)
        return
    if not isinstance(entry, dict):
        return
    name = ""
    for key in ("name", "tool", "tool_name", "toolName", "function", "action", "operation", "type"):
        val = entry.get(key)
        if isinstance(val, str):
            name = val.lower()
            break
        if isinstance(val, dict) and isinstance(val.get("name"), str):
            name = val["name"].lower()
            break
    is_edit = any(word in name for word in _EDIT_TOOL_WORDS)
    has_files = any(key in entry for key in ("files", "edits", "changes", "operations", "apply_patch"))
    if is_edit or has_files:
        for key in _EDIT_CONTAINER_KEYS + _PATH_VALUE_KEYS:
            if key in entry:
                _path_strings_from_value(entry[key], out)
        content = entry.get("content")
        if isinstance(content, str) and "*** " in content:
            _patch_paths(content, out)
    for val in entry.values():
        if isinstance(val, (dict, list)):
            _edit_paths_from_entry(val, out, depth + 1)


def _workspace_roots_from_db(cid: str) -> list[Path]:
    roots: list[Path] = []
    seen: set[str] = set()
    for raw in _workspace_uris_from_db(cid) + [_cwd_from_transcript(cid)]:
        for path in _extract_path_candidates(raw):
            try:
                resolved = Path(path).expanduser().resolve(strict=False)
                key = os.path.normcase(str(resolved))
                if not resolved.is_absolute() or not resolved.is_dir() or key in seen:
                    continue
                if _is_sensitive_name(resolved.name):
                    continue
                seen.add(key)
                roots.append(resolved)
            except Exception:
                continue
    return roots


def _transcript_files(preferred_cid: str = "") -> list[Path]:
    brain_root = (DATA_DIR / "brain").resolve()
    if not brain_root.is_dir():
        return []
    found: list[tuple[float, str, Path]] = []
    try:
        for child in brain_root.iterdir():
            if not child.is_dir() or not UUID_RE.match(child.name):
                continue
            transcript = child / ".system_generated" / "logs" / "transcript.jsonl"
            try:
                stat = transcript.stat()
            except OSError:
                continue
            if transcript.is_file() and 0 < stat.st_size <= MAX_TRANSCRIPT_BYTES:
                found.append((stat.st_mtime, child.name, transcript))
    except OSError:
        return []
    preferred = preferred_cid.lower() if UUID_RE.match(preferred_cid) else ""
    found.sort(key=lambda item: (item[1].lower() == preferred, item[0]), reverse=True)
    return [item[2] for item in found[:MAX_TRANSCRIPT_SCAN]]


def _resolve_transcript_file(raw: str, cwds: list[Path]) -> tuple[Path, str] | None:
    clean = _uri_to_local_path((raw or "").strip().strip("`\"'"))
    if not clean or "\x00" in clean or clean.lower().startswith(("http://", "https://")):
        return None
    candidates: list[tuple[Path, str]] = []
    try:
        if os.path.isabs(clean):
            candidates.append((Path(clean).expanduser().resolve(strict=False), ""))
        else:
            for base in cwds:
                candidates.append(((base / clean).resolve(strict=False), str(base)))
                candidates.append(((base.parent / clean).resolve(strict=False), str(base.parent)))
    except Exception:
        return None
    if not candidates:
        return None
    for target, base_str in candidates:
        if not target.is_file():
            continue
        if _is_sensitive_name(target.name):
            continue
        matching_base = next(
            (base for base in cwds if base == target or base in target.parents), None
        )
        if matching_base is not None:
            if _is_sensitive_rel(target.relative_to(matching_base)):
                continue
            return target, str(matching_base)
        if _is_sensitive_name(target.parent.name):
            continue
        return target, base_str or str(target.parent)
    return None


def get_recent_files(conversation_id: str = "", limit=50) -> dict:
    cid = (conversation_id or "").strip()
    if cid and not UUID_RE.match(cid):
        raise ApiError(400, "invalid_conversation_id")
    try:
        limit_val = max(1, min(MAX_RECENT_FILES, int(limit)))
    except Exception:
        limit_val = 50
    found: dict[str, dict] = {}
    for transcript in _transcript_files(cid):
        cwds = _workspace_roots_from_db(transcript.parent.name)
        raw_paths: list[str] = []
        try:
            with transcript.open("r", encoding="utf-8", errors="replace", newline=None) as handle:
                for index, raw_line in enumerate(handle):
                    if index >= MAX_TRANSCRIPT_SCAN_LINES:
                        break
                    try:
                        entry = json.loads(raw_line)
                    except Exception:
                        continue
                    _edit_paths_from_entry(entry, raw_paths)
                    if len(raw_paths) >= limit_val * 20:
                        break
        except OSError:
            continue
        for raw in raw_paths:
            resolved = _resolve_transcript_file(raw, cwds)
            if resolved is None:
                continue
            target, cwd = resolved
            key = os.path.normcase(str(target))
            if key in found:
                continue
            try:
                stat = target.stat()
            except OSError:
                continue
            found[key] = {
                "path": str(target),
                "name": target.name,
                "cwd": cwd,
                "dir": str(target.parent),
                "size": stat.st_size,
                "mtime": round(stat.st_mtime, 3),
                "ext": target.suffix.lower().lstrip("."),
                "kind": _file_kind(target),
            }
            if len(found) >= limit_val * 4:
                break
        if len(found) >= limit_val * 4:
            break
    files = sorted(found.values(), key=lambda item: item["mtime"], reverse=True)[:limit_val]
    return {"ok": True, "files": files}


def get_session_insights(conversation_id: str) -> dict:
    cid = (conversation_id or "").strip()
    if cid and not UUID_RE.match(cid):
        raise ApiError(400, "invalid_conversation_id")

    try:
        modifiedFiles = get_recent_files(cid, 100).get("files", [])
    except Exception:
        modifiedFiles = []
    if not isinstance(modifiedFiles, list):
        modifiedFiles = []

    brain_root = (DATA_DIR / "brain").resolve()

    uploads: list[dict] = []
    if cid:
        for upload_dir in (brain_root / cid / ".user_uploaded",
                           brain_root / cid / ".user_uploaded" / "media"):
            try:
                if not upload_dir.is_dir():
                    continue
                for entry in upload_dir.iterdir():
                    if not entry.is_file():
                        continue
                    try:
                        stat = entry.stat()
                    except OSError:
                        continue
                    uploads.append({
                        "name": entry.name,
                        "path": str(entry),
                        "size": stat.st_size,
                        "mtime": round(stat.st_mtime, 3),
                    })
            except OSError:
                continue
    uploads.sort(key=lambda item: item["mtime"], reverse=True)
    uploads = uploads[:100]

    skill_names: set[str] = set()
    for root in (DATA_DIR / "builtin" / "skills",
                 Path.home() / ".gemini" / "config" / "skills"):
        try:
            if not root.is_dir():
                continue
            for child in root.iterdir():
                if child.is_dir():
                    skill_names.add(child.name)
                elif child.is_file() and child.name == "SKILL.md":
                    skill_names.add(child.parent.name)
        except OSError:
            continue

    used_skills: set[str] = set()
    if skill_names:
        transcripts = _transcript_files(cid) if cid else _transcript_files("")[:3]
        for transcript in transcripts:
            try:
                with transcript.open("r", encoding="utf-8", errors="replace") as fh:
                    for raw_line in fh:
                        try:
                            entry = json.loads(raw_line)
                        except Exception:
                            continue
                        if not isinstance(entry, dict):
                            continue
                        if str(entry.get("type") or "") == "SYSTEM_MESSAGE":
                            continue
                        parts = []
                        for key in ("content", "thinking", "tool_calls", "tool_results", "input", "args"):
                            val = entry.get(key)
                            if isinstance(val, str):
                                parts.append(val)
                            elif val is not None:
                                try:
                                    parts.append(json.dumps(val, ensure_ascii=False, default=str))
                                except Exception:
                                    pass
                        text = "\n".join(parts)
                        if not text:
                            continue
                        for name in skill_names:
                            if name in used_skills:
                                continue
                            if (("@[skill:" + name + "]") in text
                                    or ("skills/" + name + "/SKILL.md") in text
                                    or ("skills\\" + name + "\\SKILL.md") in text
                                    or ("@[skill:" + name) in text):
                                used_skills.add(name)
            except OSError:
                continue
    skillsUsed = [{"name": name} for name in sorted(used_skills)[:30]]

    try:
        tasks = _load_subagents(cid, 30)
    except Exception:
        tasks = []
    backgroundTasks = [
        {
            "id": str(task.get("id", "") or ""),
            "title": str(task.get("title", "") or ""),
            "status": str(task.get("status", "") or ""),
        }
        for task in tasks
    ][:30]

    return {
        "ok": True,
        "backgroundTasks": backgroundTasks,
        "modifiedFiles": modifiedFiles,
        "uploads": uploads,
        "skillsUsed": skillsUsed,
    }


def _resolve_tree_dir(raw: str, base: str = "") -> Path:
    clean = _uri_to_local_path((raw or "").strip().strip("`\"'"))
    if not clean or "\x00" in clean:
        raise ApiError(400, "path_required")
    try:
        if os.path.isabs(clean):
            target = Path(clean).expanduser().resolve(strict=False)
        elif base:
            target = (Path(base).expanduser() / clean).resolve(strict=False)
        else:
            raise ApiError(400, "cwd_required")
    except ApiError:
        raise
    except Exception:
        raise ApiError(400, "invalid_path")
    if not target.is_absolute():
        raise ApiError(400, "invalid_path")
    return target


def get_session_tree(conversation_id: str = "", path_raw: str = "", cwd_raw: str = "") -> dict:
    cid = (conversation_id or "").strip()
    if cid and not UUID_RE.match(cid):
        raise ApiError(400, "invalid_conversation_id")
    path_clean = (path_raw or "").strip()
    cwd_clean = (cwd_raw or "").strip()
    roots = _workspace_roots_from_db(cid) if cid else []
    root = roots[0] if roots else None
    if root is None:
        if path_clean:
            root = _resolve_tree_dir(path_clean, cwd_clean)
        elif cwd_clean:
            root = _resolve_tree_dir(cwd_clean)
        else:
            raise ApiError(400, "cwd_required")
    if not root.is_dir():
        raise ApiError(400, "invalid_root")
    dir_raw = path_clean or cwd_clean
    target = _resolve_tree_dir(dir_raw, str(root)) if dir_raw else root
    if target != root and root not in target.parents:
        raise ApiError(403, "path_not_allowed")
    if _is_sensitive_rel(target.relative_to(root)):
        raise ApiError(403, "path_not_allowed")
    if not target.is_dir():
        raise ApiError(404, "not_found")
    entries: list[dict] = []
    try:
        children = list(target.iterdir())
    except OSError:
        raise ApiError(403, "path_not_allowed")
    for child in children:
        name = child.name
        if name.startswith(".") or _is_sensitive_name(name):
            continue
        try:
            if child.is_symlink():
                resolved = child.resolve(strict=False)
                if resolved != root and root not in resolved.parents:
                    continue
            stat = child.stat()
        except OSError:
            continue
        is_dir = child.is_dir()
        entries.append({
            "path": str(child),
            "name": name,
            "isDir": is_dir,
            "size": 0 if is_dir else stat.st_size,
            "mtime": round(stat.st_mtime, 3),
            "ext": "" if is_dir else child.suffix.lower().lstrip("."),
            "kind": _file_kind(child, is_dir),
        })
        if len(entries) >= MAX_TREE_ENTRIES:
            break
    entries.sort(key=lambda item: (not item["isDir"], item["name"].lower()))
    return {"ok": True, "root": str(root), "path": str(target), "entries": entries}


# ---- Subagent task helpers -------------------------------------------------

def _open_summaries_ro() -> "sqlite3.Connection | None":
    db_path = DATA_DIR / "conversation_summaries.db"
    if not db_path.is_file():
        return None
    try:
        conn = sqlite3.connect(db_path.resolve().as_uri() + "?mode=ro", uri=True, timeout=2.0)
        conn.row_factory = sqlite3.Row
        return conn
    except Exception:
        return None


def _rv(row, key: str, default=None):
    try:
        value = row[key]
    except Exception:
        return default
    return default if value is None else value


def _subagent_status(value) -> str:
    text = str(value or "").upper()
    if "RUNNING" in text:
        return "running"
    if any(token in text for token in ("CANCEL", "KILL", "ERROR", "TERMINAT")):
        return "terminated"
    return "stopped"


def _epoch_seconds(value) -> float:
    try:
        if isinstance(value, bool):
            return 0.0
        if isinstance(value, (int, float)):
            number = float(value)
        elif isinstance(value, str):
            raw = value.strip()
            if not raw:
                return 0.0
            try:
                number = float(raw)
            except ValueError:
                iso = raw[:-1] + "+00:00" if raw.endswith("Z") else raw
                iso = re.sub(r"(\.\d{6})\d+", r"\1", iso)
                dt = datetime.fromisoformat(iso)
                if dt.tzinfo is None:
                    dt = dt.replace(tzinfo=timezone.utc)
                return round(dt.timestamp(), 3)
        else:
            return 0.0
    except Exception:
        return 0.0
    if number > 1e12:
        number /= 1000.0
    return round(number, 3)


def _task_from_row(row) -> dict:
    cid = str(_rv(row, "conversation_id", "") or "")
    preview = str(_rv(row, "preview", "") or "")
    agent = str(_rv(row, "agent_name", "") or "").strip()
    source = str(_rv(row, "source", "") or "").strip()
    title = (str(_rv(row, "title", "") or "").strip() or preview.strip()
             or agent or "(subagent)")
    timestamp = _epoch_seconds(_rv(row, "last_modified_time", 0))
    return {
        "id": cid,
        "title": title,
        "role": agent or source,
        "status": _subagent_status(_rv(row, "status", "")),
        "parentId": str(_rv(row, "parent_conversation_id", "") or ""),
        "conversationId": cid,
        "startedAt": timestamp,
        "updatedAt": timestamp,
        "summary": preview,
    }


def _load_subagents(cid: str, limit: int) -> list[dict]:
    conn = _open_summaries_ro()
    if conn is None:
        return []
    try:
        if cid:
            rows = conn.execute(
                "SELECT * FROM conversation_summaries WHERE parent_conversation_id = ? "
                "ORDER BY last_modified_time DESC LIMIT ?",
                (cid, limit),
            ).fetchall()
        else:
            rows = conn.execute(
                "SELECT * FROM conversation_summaries "
                "WHERE parent_conversation_id IS NOT NULL AND parent_conversation_id != '' "
                "ORDER BY last_modified_time DESC LIMIT ?",
                (limit,),
            ).fetchall()
        return [_task_from_row(row) for row in rows]
    except Exception:
        return []
    finally:
        conn.close()


def _load_one_task(cid: str):
    conn = _open_summaries_ro()
    if conn is None:
        return None
    try:
        row = conn.execute(
            "SELECT * FROM conversation_summaries WHERE conversation_id = ? LIMIT 1", (cid,)
        ).fetchone()
        return _task_from_row(row) if row is not None else None
    except Exception:
        return None
    finally:
        conn.close()


def _summary_status(cid: str) -> str:
    conn = _open_summaries_ro()
    if conn is None:
        return ""
    try:
        row = conn.execute(
            "SELECT status FROM conversation_summaries WHERE conversation_id = ? LIMIT 1", (cid,)
        ).fetchone()
        return str(row[0] or "") if row is not None else ""
    except Exception:
        return ""
    finally:
        conn.close()


_THINK_KEYS = {"thinking", "reasoning", "thought", "contentsummary", "content_summary", "summary"}


def _json_maybe(value):
    if isinstance(value, (dict, list)):
        return value
    if not isinstance(value, str) or not value.strip():
        return None
    try:
        return json.loads(value)
    except Exception:
        return None


def _collect_thinking(obj, out: list, budget: dict, depth: int = 0) -> None:
    if budget["left"] <= 0 or depth > 8:
        return
    if isinstance(obj, dict):
        for key, value in obj.items():
            k = str(key).lower()
            if isinstance(value, str) and k in _THINK_KEYS and value.strip():
                text = value.strip()[:3000]
                out.append(text)
                budget["left"] -= len(text)
                if budget["left"] <= 0:
                    return
            elif isinstance(value, (dict, list)):
                _collect_thinking(value, out, budget, depth + 1)
                if budget["left"] <= 0:
                    return
    elif isinstance(obj, list):
        for item in obj:
            _collect_thinking(item, out, budget, depth + 1)
            if budget["left"] <= 0:
                return


def _find_string(obj, keys: set, depth: int = 0) -> str:
    if depth > 8:
        return ""
    if isinstance(obj, dict):
        for key, value in obj.items():
            if isinstance(value, str) and str(key).lower() in keys and value.strip():
                return value.strip()
        for value in obj.values():
            if isinstance(value, (dict, list)):
                found = _find_string(value, keys, depth + 1)
                if found:
                    return found
    elif isinstance(obj, list):
        for item in obj:
            found = _find_string(item, keys, depth + 1)
            if found:
                return found
    return ""


def _load_subagent_detail(cid: str) -> dict:
    task = _load_one_task(cid)
    thinking: list[str] = []
    steps: list[dict] = []
    budget = {"left": MAX_OUTPUT_CHARS}
    db_path = DATA_DIR / "conversations" / f"{cid}.db"
    if db_path.is_file():
        try:
            conn = sqlite3.connect(db_path.resolve().as_uri() + "?mode=ro", uri=True, timeout=2.0)
            conn.row_factory = sqlite3.Row
            try:
                rows = conn.execute(
                    "SELECT idx, step_type, status, metadata, error_details, task_details, "
                    "render_info, step_payload, step_format FROM steps ORDER BY idx LIMIT 80"
                ).fetchall()
            finally:
                conn.close()
            text_keys = {"text", "content", "message", "prompt", "input", "output"}
            role_keys = {"role", "agent_name", "agent", "author", "from"}
            for row in rows:
                parsed = []
                for key in ("metadata", "render_info", "task_details", "step_payload"):
                    value = _json_maybe(_rv(row, key, None))
                    if value is not None:
                        parsed.append(value)
                for obj in parsed:
                    _collect_thinking(obj, thinking, budget)
                    if budget["left"] <= 0:
                        break
                text = ""
                for obj in parsed:
                    text = _find_string(obj, text_keys)
                    if text:
                        break
                if not text:
                    text = str(_rv(row, "error_details", "") or "").strip()
                text = text[:3000]
                budget["left"] -= len(text)
                role = ""
                for obj in parsed:
                    role = _find_string(obj, role_keys)
                    if role:
                        break
                steps.append({
                    "idx": _rv(row, "idx", 0),
                    "type": str(_rv(row, "step_type", "") or ""),
                    "role": role[:200],
                    "status": str(_rv(row, "status", "") or ""),
                    "text": text,
                })
                if budget["left"] <= 0:
                    break
        except Exception:
            pass

    transcript_path = DATA_DIR / "brain" / cid / ".system_generated" / "logs" / "transcript.jsonl"
    if transcript_path.is_file():
        t_thinking: list[str] = []
        t_steps: list[dict] = []
        try:
            with transcript_path.open("r", encoding="utf-8", errors="ignore") as fh:
                for line in fh:
                    if len(t_thinking) >= 30 and len(t_steps) >= 80:
                        break
                    line = line.strip()
                    if not line:
                        continue
                    entry = json.loads(line)
                    if not isinstance(entry, dict):
                        continue
                    think = entry.get("thinking")
                    think_text = think.strip() if isinstance(think, str) else ""
                    if think_text and len(t_thinking) < 30:
                        t_thinking.append(think_text[:2000])
                    if len(t_steps) >= 80:
                        continue
                    etype = str(entry.get("type") or "")
                    content = entry.get("content")
                    content = content.strip() if isinstance(content, str) else ""
                    if etype == "SYSTEM_MESSAGE" and len(content) > 2000:
                        continue
                    tool_calls = entry.get("tool_calls")
                    tool_text = ""
                    if isinstance(tool_calls, list) and tool_calls:
                        parts = []
                        for call in tool_calls:
                            if not isinstance(call, dict):
                                continue
                            name = str(call.get("name") or "")
                            args = call.get("args")
                            args_s = (args if isinstance(args, str)
                                      else json.dumps(args, ensure_ascii=False, default=str)
                                      if args is not None else "")
                            parts.append(f"{name}({args_s})"[:500])
                        tool_text = ", ".join(parts)
                    elif isinstance(tool_calls, str):
                        tool_text = tool_calls.strip()
                    text = (content or tool_text or think_text)[:2000]
                    if not text:
                        continue
                    try:
                        idx = int(entry.get("step_index") or 0)
                    except (TypeError, ValueError):
                        idx = 0
                    t_steps.append({
                        "idx": idx,
                        "type": etype,
                        "role": str(entry.get("source") or "")[:200],
                        "status": str(entry.get("status") or ""),
                        "text": text,
                    })
        except Exception:
            pass
        for item in t_thinking:
            if len(thinking) >= 30:
                break
            if item not in thinking:
                thinking.append(item)
        if t_steps:
            if not any(str(s.get("text") or "").strip() for s in steps):
                steps = []
            for item in t_steps:
                if len(steps) >= 80:
                    break
                steps.append(item)
    if task is None:
        task = {
            "id": cid,
            "title": "(subagent)",
            "role": "",
            "status": _subagent_status(_summary_status(cid)),
            "parentId": "",
            "conversationId": cid,
            "startedAt": 0,
            "updatedAt": 0,
            "summary": "",
        }
    return {"ok": True, "task": task, "thinking": thinking, "steps": steps}


def _win_process_snapshot():
    ps = (
        "$ErrorActionPreference='SilentlyContinue';"
        "Get-CimInstance Win32_Process | "
        "Select-Object ProcessId,ParentProcessId,CommandLine | "
        "ConvertTo-Json -Compress -Depth 3"
    )
    try:
        proc = subprocess.run(
            ["powershell", "-NoProfile", "-NonInteractive", "-Command", ps],
            capture_output=True, timeout=20,
        )
        raw = proc.stdout
        if isinstance(raw, bytes):
            raw = raw.decode("utf-8", "ignore")
        raw = raw.strip()
        data = json.loads(raw) if raw else []
        if isinstance(data, dict):
            data = [data]
        return [d for d in data if isinstance(d, dict)], {proc.pid}
    except Exception:
        return [], set()


def _stop_subagent(cid: str) -> tuple[bool, bool]:
    if os.name != "nt":
        return False, False
    processes, extra_protected = _win_process_snapshot()
    protected = {os.getpid(), os.getppid()} | extra_protected
    by_pid: dict[int, dict] = {}
    for item in processes:
        try:
            pid = int(item.get("ProcessId") or 0)
        except Exception:
            continue
        if pid > 0:
            by_pid[pid] = item
    current = os.getpid()
    visited = set()
    while current and current not in visited:
        visited.add(current)
        protected.add(current)
        item = by_pid.get(current)
        if not item:
            break
        try:
            current = int(item.get("ParentProcessId") or 0)
        except Exception:
            break
    candidates = []
    for pid, item in by_pid.items():
        if pid in protected:
            continue
        command = str(item.get("CommandLine") or "")
        if "bridge_server" in command.lower():
            continue
        if cid in command:
            candidates.append(pid)
    if not candidates:
        return False, False
    stopped = False
    for pid in candidates:
        try:
            result = subprocess.run(
                ["taskkill", "/PID", str(pid), "/T", "/F"],
                capture_output=True, timeout=15,
            )
            if result.returncode == 0:
                stopped = True
        except Exception:
            continue
    return True, stopped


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

    def _send_bytes(self, status: int, data: bytes, content_type: str = "application/octet-stream") -> None:
        try:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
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
            if path == "/identity/challenge" and method == "GET":
                # Proves this server holds TOKEN without the client ever sending it:
                # returns HMAC-SHA256(TOKEN, "ag-bridge-identity:" + nonce). Used by the
                # phone to verify a pushed tunnel URL before trusting it.
                mac = _identity_mac(_first(query, "nonce").strip())
                if not mac:
                    self._send_json(400, {"ok": False, "error": "invalid_nonce"})
                    return
                self._send_json(200, {"ok": True, "mac": mac})
                return
            if path == "/pair/exchange" and method == "POST":
                self._handle_pair_exchange(peer)
                return
            if not _authorized(self, query):
                audit("auth_failed", peer=peer, path=path)
                self._send_json(401, {"ok": False, "error": "unauthorized"})
                return

            if path == "/file/stat" and method == "GET":
                conversation_id = _first(query, "conversationId", "conversation_id").strip()
                target = _resolve_safe_file(_first(query, "path"), _first(query, "cwd"), conversation_id)
                if not target.exists():
                    self._send_json(200, {"ok": True, "exists": False, "is_file": False, "size": 0, "name": target.name})
                    return
                if not target.is_file():
                    raise ApiError(400, "not_a_file")
                stat = target.stat()
                self._send_json(200, {
                    "ok": True,
                    "exists": True,
                    "is_file": True,
                    "size": stat.st_size,
                    "mtime": stat.st_mtime,
                    "name": target.name,
                })
                return

            if path == "/file/read" and method == "GET":
                conversation_id = _first(query, "conversationId", "conversation_id").strip()
                target = _resolve_safe_file(_first(query, "path"), _first(query, "cwd"), conversation_id)
                if not target.exists():
                    raise ApiError(404, "not_found")
                if not target.is_file():
                    raise ApiError(400, "not_a_file")
                if target.stat().st_size > MAX_FILE_READ_BYTES:
                    raise ApiError(413, "file_too_large")
                data = target.read_bytes()
                ctype = mimetypes.guess_type(target.name)[0] or "application/octet-stream"
                self._send_bytes(200, data, ctype)
                return

            if path == "/presence" and method == "GET":
                import presence
                result = presence.get_presence()
                result["ok"] = True
                self._send_json(200, result)
                return

            if path == "/commands" and method == "GET":
                self._send_json(200, {"ok": True, "commands": _load_commands()})
                return

            if path == "/models" and method == "GET":
                self._send_json(200, _public_models_payload())
                return

            if path == "/usage" and method == "GET":
                self._send_json(200, _public_usage_payload())
                return

            if path == "/mentions" and method == "GET":
                self._send_json(200, {"ok": True, "mentions": _load_mentions()})
                return

            if path == "/files/recent" and method == "GET":
                cid = _first(query, "conversation_id", "conversationId").strip()
                raw_limit = _first(query, "limit").strip() or "50"
                try:
                    limit = int(raw_limit)
                except ValueError:
                    limit = 50
                self._send_json(200, get_recent_files(cid, limit))
                return

            if path == "/session/tree" and method == "GET":
                cid = _first(query, "conversation_id", "conversationId").strip()
                self._send_json(200, get_session_tree(cid, _first(query, "path"), _first(query, "cwd")))
                return

            if path == "/subagents" and method == "GET":
                cid = _first(query, "conversation_id", "conversationId").strip()
                raw_limit = _first(query, "limit").strip() or "30"
                try:
                    limit = int(raw_limit)
                except ValueError:
                    limit = 30
                limit = max(1, min(limit, 200))
                self._send_json(200, {"ok": True, "tasks": _load_subagents(cid, limit)})
                return

            if path == "/subagents/detail" and method == "GET":
                cid = _first(query, "id", "conversation_id", "conversationId").strip()
                if not cid or not re.fullmatch(r"[A-Za-z0-9_-]+", cid):
                    raise ApiError(400, "invalid_id")
                self._send_json(200, _load_subagent_detail(cid))
                return

            if path == "/session/insights" and method == "GET":
                cid = _first(query, "conversation_id", "conversationId").strip()
                self._send_json(200, get_session_insights(cid))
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
                if not _authorized(self, query):
                    raise ApiError(401, "unauthorized")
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

            if path == "/subagents/stop" and method == "POST":
                body = self._read_json(4096)
                cid = body.get("id")
                if (not isinstance(cid, str) or not cid.strip() or
                        not re.fullmatch(r"[A-Za-z0-9_-]+", cid.strip())):
                    raise ApiError(400, "invalid_id")
                cid = cid.strip()
                if "RUNNING" not in str(_summary_status(cid) or "").upper():
                    self._send_json(200, {"ok": False, "error": "not_running"})
                    return
                found, stopped = _stop_subagent(cid)
                audit("subagent_stop", peer=peer, cid=cid, found=found, stopped=stopped)
                if not found:
                    self._send_json(200, {"ok": False, "error": "process_not_found"})
                    return
                self._send_json(200, {"ok": True, "stopped": stopped})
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
        tunnel_url = ""
        tunnel_file = SCRIPT_DIR / "bridge-tunnel-url.txt"
        try:
            if tunnel_file.is_file():
                candidate = tunnel_file.read_text(encoding="utf-8", errors="ignore").strip()
                if candidate.startswith("https://"):
                    tunnel_url = candidate
        except Exception:
            pass
        response["tunnel_url"] = tunnel_url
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
                        help="Respond to UDP LAN discovery (port 45876); one-time pair codes are only issued while a pairing window is open (see open_pair_window.py)")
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


PAIR_WINDOW_FILE = SCRIPT_DIR / "pair-window.flag"


def _lan_pair_window_open() -> bool:
    """True only while a user-opened pairing window (epoch seconds in PAIR_WINDOW_FILE) is active."""
    try:
        until = float(PAIR_WINDOW_FILE.read_text(encoding="utf-8").strip() or "0")
    except Exception:
        return False
    if time.time() < until:
        return True
    try:
        PAIR_WINDOW_FILE.unlink(missing_ok=True)
    except Exception:
        pass
    return False


def _close_lan_pair_window() -> None:
    try:
        PAIR_WINDOW_FILE.unlink(missing_ok=True)
    except Exception:
        pass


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
                # Security: never hand out pair codes to anyone who asks. A code is only
                # included while the user has explicitly opened a pairing window on this PC
                # (open_pair_window.py), and the window closes after the first exchange.
                if lan_auto_pair and TOKEN and _lan_pair_window_open():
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
