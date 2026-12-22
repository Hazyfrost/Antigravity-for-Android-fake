#!/usr/bin/env python3
"""Convert a user-supplied Firebase google-services.json into the Android app's optional
runtime asset `app/src/main/assets/fcm-config.json` (gitignored; never commit either file).

Usage:
  python pc/make_fcm_config.py path/to/google-services.json
  python pc/make_fcm_config.py path/to/google-services.json --package com.antigravity.remoteapp
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

DEFAULT_OUTPUT = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "assets" / "fcm-config.json"
DEFAULT_PACKAGE = "com.antigravity.remoteapp"


def convert(data: dict, package: str) -> dict:
    project_info = data.get("project_info")
    if not isinstance(project_info, dict):
        raise ValueError("google-services.json missing project_info")
    project_id = str(project_info.get("project_id", "")).strip()
    project_number = str(project_info.get("project_number", "")).strip()
    if not project_id or not project_number:
        raise ValueError("google-services.json missing project_id/project_number")

    clients = data.get("client")
    if not isinstance(clients, list) or not clients:
        raise ValueError("google-services.json missing client list")
    chosen = None
    for client in clients:
        if not isinstance(client, dict):
            continue
        info = client.get("client_info") if isinstance(client.get("client_info"), dict) else {}
        android_info = info.get("android_client_info") if isinstance(info.get("android_client_info"), dict) else {}
        if android_info.get("package_name") == package:
            chosen = client
            break
    if chosen is None:
        chosen = next((c for c in clients if isinstance(c, dict)), None)
    if chosen is None:
        raise ValueError("No usable client entry in google-services.json")

    client_info = chosen.get("client_info") if isinstance(chosen.get("client_info"), dict) else {}
    mobilesdk_app_id = str(client_info.get("mobilesdk_app_id", "")).strip()
    api_keys = chosen.get("api_key")
    api_key = ""
    if isinstance(api_keys, list):
        current = [k for k in api_keys if isinstance(k, dict) and k.get("current_key")]
        pick = current[0] if current else next((k for k in api_keys if isinstance(k, dict) and k.get("api_key")), None)
        if pick:
            api_key = str(pick.get("current_key") or pick.get("api_key") or "").strip()
    if not mobilesdk_app_id or not api_key:
        raise ValueError("google-services.json missing mobilesdk_app_id or api_key")

    result = {
        "project_id": project_id,
        "mobilesdk_app_id": mobilesdk_app_id,
        "gcm_defaultSenderId": project_number,
        "api_key": api_key,
    }
    storage_bucket = str(project_info.get("storage_bucket", "")).strip()
    if storage_bucket:
        result["storage_bucket"] = storage_bucket
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate assets/fcm-config.json from google-services.json")
    parser.add_argument("input", help="Path to downloaded google-services.json")
    parser.add_argument("--output", default=str(DEFAULT_OUTPUT))
    parser.add_argument("--package", default=DEFAULT_PACKAGE)
    args = parser.parse_args()

    src = Path(args.input).expanduser()
    if not src.is_file():
        print(f"ERROR: input not found: {src}", file=sys.stderr)
        return 2
    try:
        data = json.loads(src.read_text(encoding="utf-8-sig"))
        if not isinstance(data, dict):
            raise ValueError("root must be an object")
        config = convert(data, args.package)
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    out = Path(args.output).expanduser()
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(config, indent=2), encoding="utf-8")
    # Never print api_key; only non-secret identifiers for confirmation.
    print(f"Wrote {out}")
    print(f"project_id={config['project_id']} sender_id={config['gcm_defaultSenderId']} "
          f"app_id={config['mobilesdk_app_id']}")
    print("Keep this file private; it is excluded by .gitignore.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
