---
name: remote-bridge
description: Operate the PC-side Antigravity Remote Bridge (local bridge server, Cloudflare quick tunnel, pairing QR, FCM push setup). Use when the user asks to check, start, or stop the remote bridge, rotate the pairing code or QR, inspect the tunnel URL, or verify FCM push configuration.
---

# Antigravity Remote Bridge

Use the plugin MCP tools (all local, stdlib-only) instead of ad-hoc shell commands. Never print or echo private keys, bridge tokens, or FCM device tokens; tools return only sanitized fields.

## Tools

| Tool | Purpose |
| --- | --- |
| `ag_remote_status` | Bridge reachability, tunnel URL, FCM configured flag, device count, autostart state |
| `ag_remote_start` | Start the local bridge server / autostart |
| `ag_remote_stop` | Stop the local bridge server |
| `ag_remote_rotate_qr` | Generate a fresh pairing code/QR payload and URL |
| `ag_remote_tunnel_url` | Read the current Cloudflare quick tunnel URL and health |
| `ag_remote_fcm_check` | Check `setup_firebase.py --check` status without revealing secrets |

## Typical flow

1. Run `ag_remote_status` first. If the bridge is unreachable, run `ag_remote_start`, then re-check.
2. To pair the phone, run `ag_remote_rotate_qr` and let the user scan the returned QR payload; pairing codes expire quickly.
3. If the tunnel URL changed, run `ag_remote_tunnel_url` and confirm `/health` is ok.
4. For FCM troubleshooting, run `ag_remote_fcm_check`; the PC service account (`pc/fcm-service-account.json`) stays local and must never be committed, packaged, or echoed.
5. On the phone, choose Method 1 (runtime Firebase config fetched via authenticated `/fcm/client-config`), and have the user place their own `fcm-service-account.json` on the PC only.

## Troubleshooting

- Local bridge base: `http://127.0.0.1:8765` (health `/health`, authenticated APIs require `X-Bridge-Token`).
- Runtime state lives under `%LOCALAPPDATA%\AntigravityRemote\` and ignored `pc/` files.
- Do not run git rollback commands or expose tokens in replies or logs.
