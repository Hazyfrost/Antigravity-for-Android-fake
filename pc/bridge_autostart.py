#!/usr/bin/env python3
"""Silent auto-start watcher for Antigravity PC Bridge + Cloudflare Tunnel (cloudflared).

Monitors whether Antigravity is running on Windows:
- When Antigravity is running:
  1. Automatically starts pc/bridge_server.py on 0.0.0.0:8765 with --lan-auto-pair
     and a persistent random token stored in pc/bridge-token.txt.
  2. Automatically starts `cloudflared tunnel --url http://127.0.0.1:8765` (HTTPS)
     and writes the live public tunnel URL to pc/bridge-tunnel-url.txt so the phone
     can connect from ANY network (4G/5G/different Wi-Fi) with full token auth.
- When Antigravity exits, cleanly stops both bridge_server.py and cloudflared.
- Run with `--install-startup` once to register a silent logon entry in Windows Startup.
- Run with `--status` to check running state and current Cloudflare Tunnel URL.
"""
from __future__ import annotations

import argparse
import os
import re
import secrets
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
BRIDGE_SCRIPT = SCRIPT_DIR / "bridge_server.py"
TOKEN_FILE = SCRIPT_DIR / "bridge-token.txt"
TUNNEL_URL_FILE = SCRIPT_DIR / "bridge-tunnel-url.txt"
TUNNEL_STATUS_FILE = SCRIPT_DIR / "bridge-tunnel-status.json"
PUBLIC_URL_FILE = SCRIPT_DIR / "bridge-public-url.txt"
CF_TOKEN_FILE = SCRIPT_DIR / "cloudflared-token.txt"
PID_FILE = SCRIPT_DIR / "bridge-autostart.pid"
POLL_SECONDS = 6.0
BRIDGE_PORT = 8765
TRY_CF_RE = re.compile(r"https://[a-z0-9-]+\.trycloudflare\.com", re.IGNORECASE)


def ensure_token() -> str:
    if TOKEN_FILE.is_file():
        existing = TOKEN_FILE.read_text(encoding="utf-8", errors="ignore").strip()
        if len(existing) >= 24:
            return existing
    token = secrets.token_hex(32)
    TOKEN_FILE.write_text(token + "\n", encoding="utf-8")
    return token


def _antigravity_instance_id() -> str:
    """Return a stable identity for the current Antigravity process: min PID + start ticks."""
    if sys.platform != "win32":
        return "non-win32"
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    try:
        ps_cmd = (
            "Get-Process -Name Antigravity -ErrorAction SilentlyContinue | "
            "Sort-Object Id | Select-Object -First 1 | "
            "ForEach-Object { '{0}:{1}' -f $_.Id, $_.StartTime.ToUniversalTime().Ticks }"
        )
        out = subprocess.check_output(
            ["powershell", "-NoProfile", "-NonInteractive", "-Command", ps_cmd],
            creationflags=flags,
            text=True,
            errors="ignore",
            timeout=5,
            stderr=subprocess.DEVNULL,
        ).strip().splitlines()
        if out:
            ident = out[0].strip()
            parts = ident.split(":")
            if len(parts) == 2 and parts[0].isdigit() and parts[1].isdigit() and parts[0] != "0":
                return ident
    except Exception:
        pass
    try:
        out = subprocess.check_output(
            ["tasklist", "/FO", "CSV", "/NH"],
            creationflags=flags,
            text=True,
            errors="ignore",
            timeout=5,
        )
        pids = []
        for line in out.splitlines():
            parts = line.split(",")
            if not parts:
                continue
            name = parts[0].strip().strip('"').lower()
            if name in ("antigravity.exe", "antigravity") and len(parts) >= 2:
                pid = parts[1].strip().strip('"')
                if pid.isdigit():
                    pids.append(int(pid))
        if pids:
            return f"pid:{min(pids)}"
    except Exception:
        pass
    return ""


def is_antigravity_running() -> bool:
    return sys.platform != "win32" or bool(_antigravity_instance_id())


def _find_python_console() -> str:
    exe = Path(sys.executable)
    py = exe.with_name("python.exe")
    return str(py) if py.is_file() else str(exe)


def _find_pythonw() -> str:
    exe = Path(sys.executable)
    pw = exe.with_name("pythonw.exe")
    return str(pw) if pw.is_file() else str(exe)


def _find_cloudflared() -> str:
    found = shutil.which("cloudflared")
    if found:
        return found
    candidates = [
        Path(r"C:\Program Files (x86)\cloudflared\cloudflared.exe"),
        Path(r"C:\Program Files\cloudflared\cloudflared.exe"),
    ]
    for c in candidates:
        if c.is_file():
            return str(c)
    return ""


def _terminate_proc(proc: subprocess.Popen | None) -> None:
    if proc is None or proc.poll() is not None:
        return
    try:
        proc.terminate()
        proc.wait(timeout=5)
    except Exception:
        try:
            proc.kill()
        except Exception:
            pass


def _wait_tunnel_ready(url: str, timeout: float = 18) -> bool:
    """Poll /health until the quick tunnel answers (any HTTP response counts as ready)."""
    import urllib.request

    health = url.rstrip("/") + "/health"
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            with urllib.request.urlopen(urllib.request.Request(health), timeout=3) as resp:
                resp.read(1)
            return True
        except Exception as exc:
            if getattr(exc, "code", None) is not None:
                return True
            time.sleep(0.8)
    return False


def _write_tunnel_status(status: str, tunnel_url: str) -> None:
    import json

    payload = {
        "status": status,
        "tunnel_url": tunnel_url,
        "updated_at": int(time.time()),
        "event": "bridge_url_update",
    }
    tmp = TUNNEL_STATUS_FILE.with_suffix(".json.tmp")
    try:
        tmp.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
        os.replace(tmp, TUNNEL_STATUS_FILE)
    except Exception:
        pass


def _push_tunnel_url_via_fcm(tunnel_url: str) -> None:
    """Push the new Cloudflare Tunnel URL directly to each QR-paired device's FCM token."""
    def _worker() -> None:
        try:
            if str(SCRIPT_DIR) not in sys.path:
                sys.path.insert(0, str(SCRIPT_DIR))
            import socket
            import fcm_push

            devices = fcm_push.load_registry()
            tokens = [str(d.get("token", "")).strip() for d in devices if d.get("token")]
            if not tokens:
                legacy = fcm_push.legacy_device_token_path()
                if legacy.is_file():
                    t = legacy.read_text(encoding="utf-8", errors="ignore").strip()
                    if t:
                        tokens = [t]
            if not tokens:
                _write_tunnel_status("PENDING_NO_DEVICE", tunnel_url)
                return
            host = socket.gethostname()
            ts = str(int(time.time()))
            sent = 0
            for tok in tokens:
                try:
                    fcm_push.push(
                        title="Antigravity Bridge",
                        body="",
                        using_pc=True,
                        event_type="bridge_url_update",
                        extra_data={
                            "bridge_url": tunnel_url,
                            "pc_host": host,
                            "ts": ts,
                        },
                        device_token=tok,
                    )
                    sent += 1
                except Exception:
                    pass
            _write_tunnel_status("SENT" if sent else "FAILED", tunnel_url)
        except Exception:
            _write_tunnel_status("FAILED", tunnel_url)

    threading.Thread(target=_worker, name="fcm-tunnel-sync", daemon=True).start()


def _watch_tunnel_output(proc: subprocess.Popen) -> None:
    stream = proc.stderr
    if stream is None:
        return
    last_pushed = ""
    try:
        for raw_line in stream:
            line = raw_line if isinstance(raw_line, str) else raw_line.decode("utf-8", errors="ignore")
            m = TRY_CF_RE.search(line)
            if m:
                url = m.group(0).rstrip("/")
                if url != last_pushed and _wait_tunnel_ready(url):
                    last_pushed = url
                    try:
                        TUNNEL_URL_FILE.write_text(url + "\n", encoding="utf-8")
                    except Exception:
                        pass
                    _push_tunnel_url_via_fcm(url)
    except Exception:
        pass


def install_startup_task() -> int:
    if sys.platform != "win32":
        print("Startup install is only supported on Windows.")
        return 1
    appdata = os.environ.get("APPDATA", "").strip()
    if not appdata:
        print("APPDATA not set.", file=sys.stderr)
        return 1
    startup_dir = Path(appdata) / "Microsoft" / "Windows" / "Start Menu" / "Programs" / "Startup"
    startup_dir.mkdir(parents=True, exist_ok=True)
    pythonw = _find_pythonw()
    script = str(Path(__file__).resolve())
    vbs_path = startup_dir / "AntigravityBridgeAutoStart.vbs"
    vbs = (
        'Set WshShell = CreateObject("WScript.Shell")\n'
        f'WshShell.Run """{pythonw}"" ""{script}""", 0, False\n'
    )
    vbs_path.write_text(vbs, encoding="utf-8")
    print(f"Installed silent logon startup entry: {vbs_path}")
    return 0


def _read_named_tunnel_token() -> str:
    env_tok = os.environ.get("CLOUDFLARE_TUNNEL_TOKEN", "").strip()
    if env_tok:
        return env_tok
    if CF_TOKEN_FILE.is_file():
        return CF_TOKEN_FILE.read_text(encoding="utf-8", errors="ignore").strip()
    return ""


def _read_permanent_public_url() -> str:
    env_url = os.environ.get("BRIDGE_PUBLIC_URL", "").strip()
    if env_url:
        return env_url.rstrip("/")
    if PUBLIC_URL_FILE.is_file():
        return PUBLIC_URL_FILE.read_text(encoding="utf-8", errors="ignore").strip().rstrip("/")
    return ""


def print_status() -> int:
    named_tok = _read_named_tunnel_token()
    perm_url = _read_permanent_public_url()
    quick_url = TUNNEL_URL_FILE.read_text(encoding="utf-8", errors="ignore").strip() if TUNNEL_URL_FILE.is_file() else ""
    cf = _find_cloudflared()
    print(f"antigravity_running={is_antigravity_running()}")
    print(f"cloudflared={cf or 'NOT_FOUND'}")
    print(f"tunnel_mode={'named_permanent' if named_tok else 'quick_ephemeral'}")
    print(f"tunnel_url={perm_url or quick_url or 'NONE'}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Auto-start Antigravity PC Bridge + Cloudflare Tunnel alongside Antigravity."
    )
    parser.add_argument("--install-startup", action="store_true",
                        help="Register silent Windows logon Startup entry and exit")
    parser.add_argument("--status", action="store_true",
                        help="Print current watcher and Cloudflare Tunnel status")
    parser.add_argument("--no-tunnel", action="store_true",
                        help="Disable Cloudflare Tunnel (LAN only)")
    parser.add_argument("--port", type=int, default=BRIDGE_PORT)
    args = parser.parse_args()

    if args.install_startup:
        return install_startup_task()
    if args.status:
        return print_status()

    ensure_token()
    PID_FILE.write_text(str(os.getpid()), encoding="utf-8")
    bridge_proc: subprocess.Popen | None = None
    tunnel_proc: subprocess.Popen | None = None
    last_instance = ""
    creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    cloudflared_bin = "" if args.no_tunnel else _find_cloudflared()

    try:
        while True:
            inst = _antigravity_instance_id() if sys.platform == "win32" else ""
            ag_alive = sys.platform != "win32" or bool(inst)
            bridge_alive = bridge_proc is not None and bridge_proc.poll() is None
            tunnel_alive = tunnel_proc is not None and tunnel_proc.poll() is None

            if ag_alive:
                if inst and inst != last_instance:
                    if cloudflared_bin and not _read_named_tunnel_token() and tunnel_alive:
                        _terminate_proc(tunnel_proc)
                        tunnel_proc = None
                        tunnel_alive = False
                        try:
                            TUNNEL_URL_FILE.unlink(missing_ok=True)
                        except Exception:
                            pass
                    last_instance = inst
                if not bridge_alive:
                    token = ensure_token()
                    bridge_proc = subprocess.Popen(
                        [
                            _find_python_console(),
                            str(BRIDGE_SCRIPT),
                            "--host", "0.0.0.0",
                            "--port", str(args.port),
                            "--token", token,
                            "--lan-auto-pair",
                        ],
                        cwd=str(SCRIPT_DIR),
                        creationflags=creation_flags,
                        stdout=subprocess.DEVNULL,
                        stderr=subprocess.DEVNULL,
                    )
                if cloudflared_bin and not tunnel_alive:
                    named_tok = _read_named_tunnel_token()
                    perm_url = _read_permanent_public_url()
                    if named_tok:
                        if perm_url:
                            try:
                                TUNNEL_URL_FILE.write_text(perm_url + "\n", encoding="utf-8")
                            except Exception:
                                pass
                        tunnel_proc = subprocess.Popen(
                            [
                                cloudflared_bin,
                                "tunnel",
                                "--protocol", "http2",
                                "--no-autoupdate",
                                "run",
                                "--token", named_tok,
                            ],
                            cwd=str(SCRIPT_DIR),
                            creationflags=creation_flags,
                            stdout=subprocess.DEVNULL,
                            stderr=subprocess.DEVNULL,
                        )
                    else:
                        try:
                            TUNNEL_URL_FILE.unlink(missing_ok=True)
                        except Exception:
                            pass
                        tunnel_proc = subprocess.Popen(
                            [
                                cloudflared_bin,
                                "tunnel",
                                "--protocol", "http2",
                                "--url", f"http://127.0.0.1:{args.port}",
                                "--no-autoupdate",
                            ],
                            cwd=str(SCRIPT_DIR),
                            creationflags=creation_flags,
                            stdout=subprocess.DEVNULL,
                            stderr=subprocess.PIPE,
                            text=True,
                            encoding="utf-8",
                            errors="ignore",
                        )
                        threading.Thread(
                            target=_watch_tunnel_output,
                            args=(tunnel_proc,),
                            name="cloudflared-stderr",
                            daemon=True,
                        ).start()
            else:
                last_instance = ""
                if tunnel_alive:
                    _terminate_proc(tunnel_proc)
                    tunnel_proc = None
                    try:
                        TUNNEL_URL_FILE.unlink(missing_ok=True)
                    except Exception:
                        pass
                if bridge_alive:
                    _terminate_proc(bridge_proc)
                    bridge_proc = None

            time.sleep(POLL_SECONDS)
    except KeyboardInterrupt:
        pass
    finally:
        _terminate_proc(tunnel_proc)
        _terminate_proc(bridge_proc)
        try:
            TUNNEL_URL_FILE.unlink(missing_ok=True)
        except Exception:
            pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
