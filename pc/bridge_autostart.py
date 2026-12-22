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


def is_antigravity_running() -> bool:
    if sys.platform != "win32":
        return True
    try:
        out = subprocess.check_output(
            ["tasklist", "/FO", "CSV", "/NH"],
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            text=True,
            errors="ignore",
            timeout=5,
        )
        for line in out.splitlines():
            name = line.split(",", 1)[0].strip().strip('"').lower()
            if name in ("antigravity.exe", "antigravity"):
                return True
        return False
    except Exception:
        return True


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


def _push_tunnel_url_via_fcm(tunnel_url: str) -> None:
    """Push the new Cloudflare Tunnel URL directly to each QR-paired device's FCM token (no shared topic)."""
    def _worker() -> None:
        try:
            # Give Cloudflare edge DNS ~6s to propagate before asking the phone to verify /health.
            time.sleep(6.0)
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
                return
            host = socket.gethostname()
            ts = str(int(time.time()))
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
                except Exception:
                    pass
        except Exception:
            pass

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
                try:
                    TUNNEL_URL_FILE.write_text(url + "\n", encoding="utf-8")
                except Exception:
                    pass
                if url != last_pushed:
                    last_pushed = url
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
    creation_flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    cloudflared_bin = "" if args.no_tunnel else _find_cloudflared()

    try:
        while True:
            ag_alive = is_antigravity_running()
            bridge_alive = bridge_proc is not None and bridge_proc.poll() is None
            tunnel_alive = tunnel_proc is not None and tunnel_proc.poll() is None

            if ag_alive:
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
