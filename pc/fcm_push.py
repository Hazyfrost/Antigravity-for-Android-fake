#!/usr/bin/env python3
"""Self-hosted FCM HTTP v1 push hook (no hardcoded credentials).

Prerequisites (see README):
  1. Put a Firebase service-account JSON (Firebase Console -> Project settings ->
     Service accounts -> Generate new private key) at pc/fcm-service-account.json
     or set FCM_SERVICE_ACCOUNT to its path. NEVER commit this file.
  2. Register the phone's FCM device token through the bridge (`POST /fcm/register`
     from the Android app) or keep legacy pc/device_token.txt, or set FCM_DEVICE_TOKEN.
  3. Optional: set PC_PRESENCE_THRESHOLD (seconds, default 60).

Example:
  python pc/fcm_push.py --title "构建完成" --body "任务已结束" --deep-link "https://antigravity.google.com/c/<uuid>"
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import tempfile
import time
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_SERVICE_ACCOUNT = SCRIPT_DIR / "fcm-service-account.json"
DEFAULT_DEVICE_TOKEN = SCRIPT_DIR / "device_token.txt"
SCOPES = ["https://www.googleapis.com/auth/firebase.messaging"]
CHANNEL_LOUD = "alert_loud_channel"
CHANNEL_SILENT = "alert_silent_channel"
MAX_REGISTERED_DEVICES = 8
TOKEN_RE = re.compile(r"^[A-Za-z0-9._:~+\-/=]{16,512}$")


class FcmPushError(RuntimeError):
    pass


def config_dir() -> Path:
    """Shared config directory for runtime state (registry, heartbeat, presence)."""
    override = os.environ.get("ANTIGRAVITY_REMOTE_CONFIG_DIR", "").strip()
    if override:
        return Path(override)
    if os.name == "nt":
        base = os.environ.get("LOCALAPPDATA", "").strip()
        if base:
            return Path(base) / "AntigravityRemote"
    return Path.home() / ".antigravity_remote"


def registry_path() -> Path:
    return config_dir() / "fcm_devices.json"


def legacy_device_token_path() -> Path:
    override = os.environ.get("FCM_DEVICE_TOKEN_FILE", "").strip()
    return Path(override) if override else DEFAULT_DEVICE_TOKEN


def validate_token(token: str) -> str:
    value = str(token or "").strip()
    if not TOKEN_RE.match(value):
        raise ValueError("invalid_fcm_token")
    return value


def load_registry() -> list[dict]:
    path = registry_path()
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return []
    devices = data.get("devices") if isinstance(data, dict) else None
    if not isinstance(devices, list):
        return []
    cleaned: list[dict] = []
    for item in devices:
        if not isinstance(item, dict):
            continue
        token = str(item.get("token", "")).strip()
        if not TOKEN_RE.match(token):
            continue
        cleaned.append(
            {
                "token": token,
                "device_id": str(item.get("device_id", ""))[:128],
                "device_name": str(item.get("device_name", ""))[:128],
                "app_version": str(item.get("app_version", ""))[:32],
                "updated_at": int(item.get("updated_at") or 0),
            }
        )
    return cleaned


def _atomic_write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=str(path.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            handle.write(text)
        os.replace(tmp_name, path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def save_registry(devices: list[dict]) -> None:
    payload = {"updated_at": int(time.time()), "devices": devices[:MAX_REGISTERED_DEVICES]}
    _atomic_write_text(registry_path(), json.dumps(payload, ensure_ascii=True, indent=2))


def register_token(
    token: str,
    device_id: str = "",
    device_name: str = "",
    app_version: str = "",
) -> dict:
    value = validate_token(token)
    now = int(time.time())
    entry = {
        "token": value,
        "device_id": str(device_id or "")[:128],
        "device_name": str(device_name or "")[:128],
        "app_version": str(app_version or "")[:32],
        "updated_at": now,
    }
    existing = [d for d in load_registry() if d.get("token") != value]
    devices = [entry] + existing
    save_registry(devices)
    # Keep legacy file in sync for tools that still read pc/device_token.txt.
    try:
        _atomic_write_text(legacy_device_token_path(), value + "\n")
    except Exception:
        pass
    return {
        "token_suffix": value[-6:],
        "updated_at": now,
        "device_count": len(devices[:MAX_REGISTERED_DEVICES]),
    }


def latest_registered_token() -> str:
    devices = load_registry()
    if not devices:
        return ""
    devices.sort(key=lambda item: int(item.get("updated_at") or 0), reverse=True)
    return str(devices[0].get("token") or "")


def token_suffix(token: str) -> str:
    value = str(token or "")
    return value[-6:] if value else ""


def _read_device_token(explicit: str | None = None) -> str:
    if explicit and explicit.strip():
        return explicit.strip()
    env_token = os.environ.get("FCM_DEVICE_TOKEN", "").strip()
    if env_token:
        return env_token
    registered = latest_registered_token()
    if registered:
        return registered
    legacy = legacy_device_token_path()
    if legacy.exists():
        token = legacy.read_text(encoding="utf-8").strip()
        if token:
            return token
    raise FcmPushError("Missing FCM device token (register in app, set FCM_DEVICE_TOKEN or pc/device_token.txt)")


def _resolve_prefs(service_account: str | None, device_token: str | None) -> tuple[Path, str]:
    sa_path = Path(
        service_account
        or os.environ.get("FCM_SERVICE_ACCOUNT", "").strip()
        or DEFAULT_SERVICE_ACCOUNT
    )
    if not sa_path.is_file():
        raise FcmPushError(
            f"Missing Firebase service account JSON: {sa_path} "
            "(set FCM_SERVICE_ACCOUNT or place pc/fcm-service-account.json)"
        )
    return sa_path, _read_device_token(device_token)


def push(
    title: str,
    body: str,
    using_pc: bool | None = None,
    deep_link: str = "",
    session_id: str = "",
    extra_data: dict | None = None,
    service_account: str | None = None,
    device_token: str | None = None,
    event_type: str = "",
    dry_run: bool = False,
) -> dict:
    """Send one high-priority FCM data message; returns minimal result metadata.

    dry_run=True builds and returns the payload without requiring google-auth or
    contacting FCM (useful for diagnostics/tests).
    """
    sa_path = Path(
        service_account
        or os.environ.get("FCM_SERVICE_ACCOUNT", "").strip()
        or DEFAULT_SERVICE_ACCOUNT
    )
    if dry_run:
        try:
            token = _read_device_token(device_token)
        except FcmPushError:
            token = ""
    else:
        sa_path, token = _resolve_prefs(service_account, device_token)

    project_id = ""
    sa_info: dict = {}
    if sa_path.is_file():
        try:
            sa_info = json.loads(sa_path.read_text(encoding="utf-8"))
            project_id = str(sa_info.get("project_id", "")).strip()
        except Exception as exc:
            if not dry_run:
                raise FcmPushError("Invalid service account JSON") from exc
    elif not dry_run:
        raise FcmPushError(
            f"Missing Firebase service account JSON: {sa_path} "
            "(set FCM_SERVICE_ACCOUNT or place pc/fcm-service-account.json)"
        )
    if not dry_run and not project_id:
        raise FcmPushError("Service account JSON is missing project_id")

    if using_pc is None:
        try:
            import presence
            using_pc = bool(presence.get_presence().get("using_pc"))
        except Exception:
            using_pc = False
    channel_id = CHANNEL_SILENT if using_pc else CHANNEL_LOUD

    event_type_clean = str(event_type or "").strip()[:32]
    data = {
        "title": str(title or "Antigravity 提醒"),
        "body": str(body or ""),
        "using_pc": "true" if using_pc else "false",
        "channel_id": channel_id,
        "deep_link": str(deep_link or ""),
        "session_id": str(session_id or ""),
        "event_type": event_type_clean,
    }
    if extra_data:
        for key, value in extra_data.items():
            if key not in data and value is not None:
                data[str(key)] = str(value)

    if dry_run:
        return {
            "ok": True,
            "dry_run": True,
            "using_pc": bool(using_pc),
            "channel_id": channel_id,
            "event_type": event_type_clean,
            "token_present": bool(token),
            "token_suffix": token_suffix(token),
            "service_account_configured": sa_path.is_file(),
            "project_id": project_id,
            "data": data,
        }

    from google.auth.transport.requests import AuthorizedSession
    from google.oauth2 import service_account as sa

    message = {
        "token": token,
        "data": data,
        "android": {"priority": "HIGH", "ttl": "600s"},
    }
    creds = sa.Credentials.from_service_account_info(sa_info, scopes=SCOPES)
    url = f"https://fcm.googleapis.com/v1/projects/{project_id}/messages:send"
    try:
        response = AuthorizedSession(creds).post(url, json={"message": message}, timeout=15)
    except Exception as exc:
        raise FcmPushError(f"FCM request failed: {exc.__class__.__name__}") from exc
    if response.status_code >= 400:
        detail = (response.text or "")[:300]
        raise FcmPushError(f"FCM HTTP {response.status_code}: {detail}")
    try:
        name = response.json().get("name", "")
    except Exception:
        name = ""
    return {
        "ok": True,
        "message_id": name,
        "using_pc": bool(using_pc),
        "channel_id": channel_id,
        "event_type": event_type_clean,
        "token_suffix": token_suffix(token),
    }


def _parse_bool_choice(value: str) -> bool | None:
    if value == "true":
        return True
    if value == "false":
        return False
    return None


def main() -> int:
    parser = argparse.ArgumentParser(description="Push an Antigravity alert via FCM HTTP v1.")
    parser.add_argument("--title", default="Antigravity 提醒")
    parser.add_argument("--body", default="")
    parser.add_argument(
        "--using-pc", choices=["auto", "true", "false"], default="auto",
        help="auto = detect on this Windows PC; true = silent popup; false = ring/vibrate",
    )
    parser.add_argument("--deep-link", default="")
    parser.add_argument("--session-id", default="")
    parser.add_argument("--event", default="", help="Event type (takes precedence over --event-type)")
    parser.add_argument("--event-type", default="")
    parser.add_argument("--url", default="", help="bridge_url for event=bridge_url_update")
    parser.add_argument("--service-account", default=None)
    parser.add_argument("--device-token", default=None)
    parser.add_argument("--dry-run", action="store_true", help="Print payload preview without sending")
    parser.add_argument("--presence", action="store_true", help="Print presence JSON and exit")
    args = parser.parse_args()

    if args.presence:
        import presence
        print(json.dumps(presence.get_presence(), ensure_ascii=True))
        return 0
    event = (args.event or args.event_type or "").strip()
    extra_data: dict[str, str] = {}
    if event == "bridge_url_update":
        if not args.device_token:
            legacy = legacy_device_token_path()
            try:
                legacy_has_token = bool(legacy.is_file() and legacy.read_text(encoding="utf-8", errors="ignore").strip())
            except OSError:
                legacy_has_token = False
            if not load_registry() and not legacy_has_token:
                print(json.dumps({"ok": False, "code": "NO_REGISTERED_DEVICE", "error": "NO_REGISTERED_DEVICE"}, ensure_ascii=True))
                return 1
        import time
        extra_data = {"bridge_url": str(args.url or "").strip(), "ts": str(int(time.time()))}
    try:
        result = push(
            title=args.title,
            body=args.body,
            using_pc=_parse_bool_choice(args.using_pc),
            deep_link=args.deep_link,
            session_id=args.session_id,
            extra_data=extra_data,
            event_type=event,
            service_account=args.service_account,
            device_token=args.device_token,
            dry_run=args.dry_run,
        )
        print(json.dumps(result, ensure_ascii=True))
        return 0
    except (FcmPushError, ValueError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
