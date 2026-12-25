#!/usr/bin/env python3
"""Stdlib-only lightweight Stdio MCP server for Antigravity Remote Bridge."""

from __future__ import annotations

import json
import os
import re
import signal
import subprocess
import sys
import urllib.error
import urllib.request
from functools import lru_cache
from pathlib import Path
from typing import Any

SERVER_NAME = "antigravity-remote-bridge"
SERVER_VERSION = "1.0.0"
PROTOCOL_VERSION = "2024-11-05"
BRIDGE_BASE = "http://127.0.0.1:8765"

SAFE_HEALTH_KEYS = frozenset({
    "ok", "service", "version", "protocol_version", "auth", "terminal",
    "sse_supported", "active_terminals", "fcm_configured", "device_count",
    "tunnel_url", "mode", "status", "uptime_sec",
})
SAFE_ROTATE_KEYS = frozenset({
    "ok", "url", "pair_code", "pairing_code", "expires_at",
    "bridge_url", "tunnel_url", "code", "message", "status",
})
SAFE_TUNNEL_KEYS = frozenset({
    "status", "state", "tunnel_url", "updated_at", "mode", "message", "error",
})
SENSITIVE_KEY_RE = re.compile(r"(token|secret|private|key|password|credential|auth)", re.I)


def log(message: str) -> None:
    print(f"[remote-bridge-mcp] {message}", file=sys.stderr, flush=True)


def send(payload: dict[str, Any]) -> None:
    sys.stdout.write(json.dumps(payload, ensure_ascii=False) + "\n")
    sys.stdout.flush()


@lru_cache(maxsize=1)
def find_repo_root() -> Path:
    override = os.environ.get("AG_REMOTE_REPO_ROOT", "").strip()
    candidates: list[Path] = []
    if override:
        candidates.append(Path(override).expanduser())
    here = Path(__file__).resolve().parent
    candidates.extend([here, *here.parents])
    try:
        cwd = Path.cwd().resolve()
        candidates.extend([cwd, *cwd.parents])
    except OSError:
        pass

    def is_repo_root(candidate: Path) -> bool:
        pc = candidate / "pc"
        return (pc / "bridge_server.py").is_file() and (pc / "bridge_autostart.py").is_file()

    for candidate in candidates:
        if is_repo_root(candidate):
            return candidate

    # Installed copy mode lives under ~/.gemini/config/plugins while the bridge repo
    # usually lives under ~/.gemini/antigravity/scratch (or ~/antigravity-remote-app).
    # Search those generic locations without hardcoding any user-specific path.
    home = Path.home()
    search_roots = [
        home / ".gemini" / "antigravity" / "scratch",
        home / ".gemini" / "antigravity" / "workspaces",
        home / ".gemini" / "antigravity",
    ]
    skip_dirs = {".git", "build", "node_modules", "__pycache__", ".gradle", ".kotlin"}
    for root in search_roots:
        if not root.is_dir():
            continue
        root_depth = len(root.parts)
        for cur, dirs, files in os.walk(root):
            rel_depth = len(Path(cur).parts) - root_depth
            dirs[:] = [
                d for d in dirs
                if d not in skip_dirs and not d.startswith(".") and rel_depth < 4
            ]
            if "bridge_server.py" in files and "bridge_autostart.py" in files and Path(cur).name == "pc":
                repo = Path(cur).parent
                if is_repo_root(repo):
                    return repo

    raise RuntimeError(
        "repo root not found: set AG_REMOTE_REPO_ROOT or place pc/bridge_server.py "
        "and pc/bridge_autostart.py in an ancestor directory"
    )


def pc_file(name: str) -> Path:
    return find_repo_root() / "pc" / name


def read_token() -> str:
    path = pc_file("bridge-token.txt")
    if not path.is_file():
        return ""
    return path.read_text(encoding="utf-8", errors="replace").strip()


def whitelist(data: Any, allowed: frozenset[str]) -> dict[str, Any]:
    if not isinstance(data, dict):
        return {}
    out: dict[str, Any] = {}
    for key, value in data.items():
        if key in allowed and not SENSITIVE_KEY_RE.search(key):
            if value is None or isinstance(value, (str, int, float, bool)):
                out[key] = value
            else:
                out[key] = type(value).__name__
    return out


def http_json(
    method: str,
    path: str,
    body: dict[str, Any] | None = None,
    timeout: float = 1.5,
) -> dict[str, Any]:
    headers = {"Accept": "application/json"}
    token = read_token()
    if token:
        headers["X-Bridge-Token"] = token
    payload = None
    if body is not None:
        payload = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(BRIDGE_BASE + path, data=payload, headers=headers, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read(65536).decode("utf-8", "replace")
    data = json.loads(raw)
    if not isinstance(data, dict):
        raise RuntimeError("unexpected bridge response")
    return data


def read_tunnel_url() -> str:
    path = pc_file("bridge-tunnel-url.txt")
    if not path.is_file():
        return ""
    text = path.read_text(encoding="utf-8", errors="replace").strip()
    return text.splitlines()[0].strip() if text else ""


def service_account_valid() -> bool:
    path = pc_file("fcm-service-account.json")
    if not path.is_file():
        return False
    try:
        data = json.loads(path.read_text(encoding="utf-8", errors="replace"))
    except (OSError, ValueError):
        return False
    return isinstance(data, dict) and all(
        isinstance(data.get(k), str) and data.get(k).strip()
        for k in ("project_id", "client_email", "private_key")
    )


def device_count() -> int:
    path = pc_file("fcm_devices.json")
    if not path.is_file():
        return 0
    try:
        data = json.loads(path.read_text(encoding="utf-8", errors="replace"))
    except (OSError, ValueError):
        return 0
    if isinstance(data, list):
        return len(data)
    if isinstance(data, dict):
        devices = data.get("devices")
        if isinstance(devices, (list, dict)):
            return len(devices)
    return 0


def autostart_pid() -> int | None:
    path = pc_file("bridge-autostart.pid")
    if not path.is_file():
        return None
    text = path.read_text(encoding="utf-8", errors="replace").strip()
    if not text.isdigit():
        return None
    pid = int(text)
    return pid if pid > 0 else None


def pid_alive(pid: int) -> bool:
    try:
        if os.name == "nt":
            cmd = ["tasklist", "/FI", f"PID eq {pid}", "/FO", "CSV", "/NH"]
            res = subprocess.run(cmd, capture_output=True, text=True, timeout=5)
            return str(pid) in (res.stdout or "")
        os.kill(pid, 0)
        return True
    except (OSError, subprocess.SubprocessError):
        return False


def pid_command_line(pid: int) -> str:
    if os.name == "nt":
        cmd = [
            "powershell", "-NoProfile", "-NonInteractive", "-Command",
            f"(Get-CimInstance Win32_Process -Filter 'ProcessId={pid}').CommandLine",
        ]
        res = subprocess.run(cmd, capture_output=True, text=True, timeout=5)
        return res.stdout or ""
    proc_cmd = Path(f"/proc/{pid}/cmdline")
    if proc_cmd.is_file():
        return proc_cmd.read_bytes().replace(b"\x00", b" ").decode("utf-8", "replace")
    res = subprocess.run(["ps", "-p", str(pid), "-o", "args="], capture_output=True, text=True, timeout=5)
    return res.stdout or ""


def is_autostart_process(pid: int) -> bool:
    return pid_alive(pid) and "bridge_autostart.py" in pid_command_line(pid)


def tool_status(_args: dict[str, Any]) -> dict[str, Any]:
    token_exists = pc_file("bridge-token.txt").is_file()
    health: dict[str, Any] | None = None
    http_error: str | None = None
    try:
        health = http_json("GET", "/health", timeout=1.5)
    except (urllib.error.URLError, OSError, ValueError, RuntimeError) as exc:
        http_error = type(exc).__name__
    safe_health = whitelist(health, SAFE_HEALTH_KEYS)
    fcm_ok = safe_health.get("fcm_configured")
    if not isinstance(fcm_ok, bool):
        fcm_ok = service_account_valid()
    count = safe_health.get("device_count")
    if not isinstance(count, int):
        count = device_count()
    return {
        "bridge_reachable": health is not None,
        "token_configured": token_exists,
        "tunnel_url": safe_health.get("tunnel_url") or read_tunnel_url(),
        "fcm_configured": fcm_ok,
        "device_count": count,
        "autostart_pid": autostart_pid(),
        "status_file": "pc/bridge-autostart.pid",
        "health": safe_health,
        "http_error": http_error,
    }


def tool_start(_args: dict[str, Any]) -> dict[str, Any]:
    pid = autostart_pid()
    if pid is not None and is_autostart_process(pid):
        return {"already_running": True, "pid": pid}
    script = pc_file("bridge_autostart.py")
    kwargs: dict[str, Any] = {
        "cwd": str(find_repo_root()),
        "stdin": subprocess.DEVNULL,
        "stdout": subprocess.DEVNULL,
        "stderr": subprocess.DEVNULL,
    }
    if os.name == "nt":
        kwargs["creationflags"] = (
            getattr(subprocess, "DETACHED_PROCESS", 0)
            | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
        )
    else:
        kwargs["start_new_session"] = True
    proc = subprocess.Popen([sys.executable, str(script)], **kwargs)
    return {"started": True, "pid": proc.pid}


def tool_stop(_args: dict[str, Any]) -> dict[str, Any]:
    pid = autostart_pid()
    if pid is None or not is_autostart_process(pid):
        return {"stopped": False, "status": "not_running"}
    if os.name == "nt":
        res = subprocess.run(
            ["taskkill", "/PID", str(pid), "/F"],
            capture_output=True, text=True, timeout=10,
        )
        ok = res.returncode == 0
    else:
        os.kill(pid, signal.SIGTERM)
        ok = True
    try:
        pc_file("bridge-autostart.pid").unlink(missing_ok=True)
    except OSError:
        pass
    return {"stopped": ok, "status": "stopped" if ok else "terminate_failed", "pid": pid}


def tool_rotate_qr(_args: dict[str, Any]) -> dict[str, Any]:
    if not read_token():
        raise RuntimeError("bridge token missing: pc/bridge-token.txt")
    try:
        data = http_json("POST", "/pair/rotate", body={}, timeout=5.0)
    except (urllib.error.URLError, OSError, ValueError, RuntimeError) as exc:
        raise RuntimeError(f"bridge unreachable or rotate failed: {type(exc).__name__}") from None
    safe = whitelist(data, SAFE_ROTATE_KEYS)
    if not safe.get("ok"):
        raise RuntimeError("pair/rotate rejected by bridge")
    return safe


def tool_tunnel_url(_args: dict[str, Any]) -> dict[str, Any]:
    url = read_tunnel_url()
    details: dict[str, Any] = {}
    status_path = pc_file("bridge-tunnel-status.json")
    if status_path.is_file():
        try:
            parsed = json.loads(status_path.read_text(encoding="utf-8", errors="replace"))
            details = whitelist(parsed, SAFE_TUNNEL_KEYS)
        except (OSError, ValueError):
            details = {}
    if not url:
        url = str(details.get("tunnel_url") or "")
    return {
        "available": bool(url),
        "tunnel_url": url,
        "status": str(details.get("status") or details.get("state") or ""),
        "status_details": details,
        "url_file": "pc/bridge-tunnel-url.txt",
        "status_file": "pc/bridge-tunnel-status.json",
    }


def tool_fcm_check(_args: dict[str, Any]) -> dict[str, Any]:
    return {
        "service_account_valid": service_account_valid(),
        "device_count": device_count(),
        "client_config_exists": pc_file("fcm-client-config.json").is_file(),
    }


TOOLS: list[dict[str, Any]] = [
    {"name": "ag_remote_status", "description": "脱敏摘要：桥接可达性、隧道 URL、FCM 配置、设备数、自启动 PID；绝不返回凭据。", "handler": tool_status},
    {"name": "ag_remote_start", "description": "分离启动 pc/bridge_autostart.py；已有存活 PID 时返回 already_running。", "handler": tool_start},
    {"name": "ag_remote_stop", "description": "校验 PID 命令行后仅终止 bridge_autostart.py 进程并清理 pid 文件。", "handler": tool_stop},
    {"name": "ag_remote_rotate_qr", "description": "POST /pair/rotate 轮换配对二维码，仅返回白名单字段。", "handler": tool_rotate_qr},
    {"name": "ag_remote_tunnel_url", "description": "读取 tunnel URL 与隧道状态文件摘要。", "handler": tool_tunnel_url},
    {"name": "ag_remote_fcm_check", "description": "只检查 FCM 配置文件存在性/结构与设备数量，不返回 token 或私钥。", "handler": tool_fcm_check},
]


def call_result(data: dict[str, Any], is_error: bool) -> dict[str, Any]:
    return {
        "content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}],
        "isError": is_error,
    }


def handle_message(msg: Any) -> dict[str, Any] | None:
    if not isinstance(msg, dict):
        return {"jsonrpc": "2.0", "id": None, "error": {"code": -32600, "message": "invalid request"}}
    req_id = msg.get("id")
    method = msg.get("method")
    if not isinstance(method, str):
        return {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32600, "message": "invalid request"}}
    if req_id is None or method.startswith("notifications/"):
        return None
    try:
        if method == "initialize":
            result: Any = {
                "protocolVersion": PROTOCOL_VERSION,
                "capabilities": {"tools": {}},
                "serverInfo": {"name": SERVER_NAME, "version": SERVER_VERSION},
            }
        elif method == "ping":
            result = {}
        elif method == "tools/list":
            result = {
                "tools": [
                    {
                        "name": tool["name"],
                        "description": tool["description"],
                        "inputSchema": {"type": "object", "properties": {}},
                    }
                    for tool in TOOLS
                ]
            }
        elif method == "tools/call":
            params = msg.get("params") or {}
            if not isinstance(params, dict):
                params = {}
            name = params.get("name")
            args = params.get("arguments") or {}
            if not isinstance(args, dict):
                args = {}
            handler = next((tool["handler"] for tool in TOOLS if tool["name"] == name), None)
            if handler is None:
                result = call_result({"error": f"unknown tool: {name}"}, True)
            else:
                try:
                    result = call_result(handler(args), False)
                except Exception as exc:
                    log(f"tool {name} failed: {type(exc).__name__}: {exc}")
                    result = call_result({"error": f"{type(exc).__name__}: {exc}"}, True)
        else:
            return {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": "method not found"}}
        return {"jsonrpc": "2.0", "id": req_id, "result": result}
    except Exception as exc:
        log(f"dispatch failed: {type(exc).__name__}: {exc}")
        return {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32603, "message": "internal error"}}


def main() -> int:
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except ValueError:
            send({"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "parse error"}})
            continue
        response = handle_message(msg)
        if response is not None:
            send(response)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
