#!/usr/bin/env python3
"""One-click self-hosted Firebase setup for Antigravity Remote App.

What it does (when run normally):
  1. Uses an isolated local Google Cloud CLI (gcloud) config; signs in through
     the browser if needed. If gcloud is missing on Windows, optionally downloads
     the official portable archive into local app data (not the repository).
  2. Creates a dedicated Google Cloud / Firebase project (or reuses --project-id).
  3. Enables Firebase Management, FCM, Firebase Installations and IAM APIs.
  4. Adds Firebase to the project and creates Android app com.antigravity.remoteapp.
  5. Writes the sanitized public client config to:
       - app/src/main/assets/fcm-config.json (ignored; bundled if present at build)
       - <runtime config dir>/fcm-client-config.json (served to paired phones
         by GET /fcm/client-config; no rebuild required)
  6. Creates a minimal FCM sender service account with role
     roles/firebasecloudmessaging.admin and saves its JSON key to
     pc/fcm-service-account.json (ignored; never commit or send to phones).

Privacy / security:
  - No credentials are hardcoded or printed. The service-account private key stays
    in the local gitignored file above and is never included in the APK or repo.
  - Each user gets their own Firebase project; nothing is shared between users.
  - Use --dry-run to inspect the plan without network calls or file changes.

Usage:
  python pc/setup_firebase.py
  python pc/setup_firebase.py --project-id my-existing-project
  python pc/setup_firebase.py --dry-run
"""

from __future__ import annotations

import argparse
import base64
import io
import json
import os
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent
ASSET_OUTPUT = REPO_ROOT / "app" / "src" / "main" / "assets" / "fcm-config.json"
SERVICE_ACCOUNT_OUTPUT = SCRIPT_DIR / "fcm-service-account.json"

DEFAULT_PACKAGE = "com.antigravity.remoteapp"
PROJECT_PREFIX = "antigravity-remote-"
PROJECT_DISPLAY_NAME = "Antigravity Remote App"
APP_DISPLAY_NAME = "Antigravity Remote App"
SERVICE_ACCOUNT_ID = "antigravity-fcm"
SERVICE_ACCOUNT_DISPLAY = "Antigravity FCM Sender"
FCM_ROLE = "roles/firebasecloudmessaging.admin"

FIREBASE_API_BASE = "https://firebase.googleapis.com/v1beta1"
GCLOUD_PORTABLE_URL = (
    "https://dl.google.com/dl/cloudsdk/channels/rapid/downloads/"
    "google-cloud-cli-windows-x86_64-bundled-python.zip"
)
REQUIRED_APIS = (
    "firebase.googleapis.com",
    "fcm.googleapis.com",
    "fcmregistrations.googleapis.com",
    "firebaseinstallations.googleapis.com",
    "iam.googleapis.com",
)

_EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
_PLACEHOLDER_MARKERS = ("YOUR_", "REPLACE_ME", "PLACEHOLDER")


class SetupError(RuntimeError):
    pass


class ProjectIdTakenError(SetupError):
    pass


class ApiError(SetupError):
    def __init__(self, status: int, message: str, raw: str = ""):
        super().__init__(message)
        self.status = status
        self.raw = raw


def _sanitize_error(text: str) -> str:
    cleaned = _EMAIL_RE.sub("<account>", str(text or ""))
    lines = [line.strip() for line in cleaned.replace("\r", "\n").splitlines() if line.strip()]
    return " | ".join(lines[-4:])[:700]


def _runtime_config_dir() -> Path:
    override = os.environ.get("ANTIGRAVITY_REMOTE_CONFIG_DIR", "").strip()
    if override:
        return Path(override).expanduser()
    if os.name == "nt":
        base = os.environ.get("LOCALAPPDATA", "").strip()
        if base:
            return Path(base) / "AntigravityRemote"
    return Path.home() / ".antigravity_remote"


def _local_app_data_dir() -> Path:
    if os.name == "nt":
        base = os.environ.get("LOCALAPPDATA", "").strip()
        if base:
            return Path(base) / "AntigravityRemoteApp"
    xdg = os.environ.get("XDG_DATA_HOME", "").strip()
    if xdg:
        return Path(xdg) / "antigravity-remote-app"
    return Path.home() / ".local" / "share" / "antigravity-remote-app"


def _gcloud_config_dir() -> Path:
    override = os.environ.get("ANTIGRAVITY_FIREBASE_GCLOUD_CONFIG", "").strip()
    if override:
        return Path(override).expanduser()
    if os.name == "nt":
        base = os.environ.get("LOCALAPPDATA", "").strip()
        if base:
            return Path(base) / "AntigravityRemoteApp" / "gcloud-config"
    return Path.home() / ".config" / "antigravity-remote-app" / "gcloud-config"


def _restrict_file_permissions(path: Path) -> None:
    try:
        os.chmod(path, 0o600)
    except OSError:
        pass
    if os.name == "nt":
        user = os.environ.get("USERNAME", "").strip()
        if not user:
            return
        try:
            subprocess.run(
                ["icacls", str(path), "/inheritance:r", "/grant:r", f"{user}:(F)", "/Q"],
                capture_output=True,
                timeout=15,
                check=False,
            )
        except Exception:
            pass


def _write_private_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=str(path.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(text)
        os.replace(tmp_name, path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise
    _restrict_file_permissions(path)


def _gcloud_candidates() -> list[Path]:
    candidates: list[Path] = []
    env_bin = os.environ.get("GCLOUD_BIN", "").strip()
    if env_bin:
        candidates.append(Path(env_bin).expanduser())
    found = shutil.which("gcloud.cmd") or shutil.which("gcloud.bat") or shutil.which("gcloud")
    if found:
        candidates.append(Path(found))
    tools = _local_app_data_dir() / "tools"
    names = ("gcloud.cmd", "gcloud.bat", "gcloud") if os.name == "nt" else ("gcloud",)
    for rel in (
        Path("google-cloud-sdk") / "bin",
        Path("google-cloud-sdk"),
    ):
        for name in names:
            candidates.append(tools / "gcloud" / rel / name)
            candidates.append(tools / rel / name)
    return candidates


def _find_gcloud(explicit: str | None = None) -> Path | None:
    if explicit:
        path = Path(explicit).expanduser()
        return path if path.is_file() else None
    for candidate in _gcloud_candidates():
        if candidate.is_file():
            return candidate
    return None


def _extract_zip_safely(zip_path: Path, dest_dir: Path) -> None:
    dest_root = dest_dir.resolve()
    with zipfile.ZipFile(zip_path) as zf:
        for info in zf.infolist():
            member_path = (dest_root / info.filename).resolve()
            try:
                member_path.relative_to(dest_root)
            except ValueError as exc:
                raise SetupError("Refusing unsafe path in downloaded archive") from exc
        zf.extractall(dest_root)


def _download_gcloud(tools_dir: Path) -> Path:
    if os.name != "nt":
        raise SetupError(
            "gcloud was not found. Install Google Cloud CLI from "
            "https://cloud.google.com/sdk/docs/install and rerun, or pass --gcloud <path>."
        )
    tools_dir.mkdir(parents=True, exist_ok=True)
    archive = tools_dir / "google-cloud-cli-portable.zip"
    print("  Downloading official Google Cloud CLI portable archive (~108 MB)...")
    request = urllib.request.Request(
        GCLOUD_PORTABLE_URL,
        headers={"User-Agent": "antigravity-remote-firebase-setup/1.0"},
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response, open(archive, "wb") as out:
            shutil.copyfileobj(response, out, length=1024 * 1024)
    except Exception as exc:
        try:
            archive.unlink(missing_ok=True)
        except OSError:
            pass
        raise SetupError(f"Failed to download Google Cloud CLI: {_sanitize_error(str(exc))}") from exc

    final_dir = tools_dir / "google-cloud-sdk"
    if final_dir.exists():
        shutil.rmtree(final_dir, ignore_errors=True)
    try:
        _extract_zip_safely(archive, tools_dir)
    finally:
        try:
            archive.unlink(missing_ok=True)
        except OSError:
            pass

    installer = final_dir / "install.bat"
    gcloud_cmd = final_dir / "bin" / "gcloud.cmd"
    installer_detail = ""
    if installer.is_file():
        try:
            installed = subprocess.run(
                [
                    str(installer),
                    "--quiet",
                    "--usage-reporting=false",
                    "--command-completion=false",
                    "--path-update=false",
                    "--screen-reader=false",
                ],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=300,
                check=False,
            )
            if installed.returncode != 0:
                installer_detail = _sanitize_error(installed.stderr or installed.stdout or f"exit {installed.returncode}")
        except Exception as exc:
            installer_detail = _sanitize_error(str(exc))
    if not gcloud_cmd.is_file():
        alt = final_dir / "gcloud.cmd"
        if alt.is_file():
            gcloud_cmd = alt
    if not gcloud_cmd.is_file():
        detail = f": {installer_detail}" if installer_detail else ""
        raise SetupError(f"Downloaded Google Cloud CLI archive did not contain gcloud.cmd{detail}")
    return gcloud_cmd


def _ensure_gcloud(args: argparse.Namespace) -> Path:
    existing = _find_gcloud(args.gcloud)
    if existing:
        return existing
    if args.no_install_gcloud:
        raise SetupError(
            "gcloud not found. Install Google Cloud CLI or run without --no-install-gcloud."
        )
    if os.name != "nt":
        return _download_gcloud(_local_app_data_dir() / "tools")
    if not args.yes:
        try:
            answer = input(
                "Google Cloud CLI (gcloud) is required and will be downloaded to local app data "
                "(~108 MB). Continue? [Y/n] "
            ).strip().lower()
        except EOFError:
            answer = "n"
        if answer not in ("", "y", "yes"):
            raise SetupError("Aborted: gcloud is required.")
    return _download_gcloud(_local_app_data_dir() / "tools")


class Gcloud:
    def __init__(self, binary: Path):
        self.binary = binary
        self.config_dir = _gcloud_config_dir()
        self.config_dir.mkdir(parents=True, exist_ok=True)
        try:
            os.chmod(self.config_dir, 0o700)
        except OSError:
            pass
        self.env = os.environ.copy()
        self.env.update(
            {
                "CLOUDSDK_CONFIG": str(self.config_dir),
                "CLOUDSDK_CORE_DISABLE_PROMPTS": "1",
                "CLOUDSDK_COMPONENT_MANAGER_DISABLE_UPDATE_CHECK": "1",
                "PYTHONIOENCODING": "utf-8",
            }
        )
        bundled_python = self.binary.parent.parent / "platform" / "bundledpython" / "python.exe"
        if bundled_python.is_file() and not self.env.get("CLOUDSDK_PYTHON"):
            self.env["CLOUDSDK_PYTHON"] = str(bundled_python)

    def run(
        self,
        args: list[str],
        *,
        timeout: int = 180,
        check: bool = True,
        capture: bool = True,
    ) -> subprocess.CompletedProcess[str]:
        try:
            completed = subprocess.run(
                [str(self.binary), *args],
                capture_output=capture,
                text=True,
                encoding="utf-8",
                errors="replace",
                env=self.env,
                timeout=timeout,
            )
        except subprocess.TimeoutExpired as exc:
            raise SetupError(f"gcloud timed out after {timeout}s: {' '.join(args[:2])}") from exc
        except OSError as exc:
            raise SetupError(f"Unable to run gcloud: {_sanitize_error(str(exc))}") from exc
        if check and completed.returncode != 0:
            detail = _sanitize_error(completed.stderr or completed.stdout or f"exit {completed.returncode}")
            raise SetupError(f"gcloud {' '.join(args[:2])} failed: {detail}")
        return completed

    def ensure_signed_in(self) -> None:
        res = self.run(
            ["auth", "list", "--filter=status:ACTIVE", "--format=value(account)"],
            timeout=45,
            check=False,
        )
        if res.returncode == 0 and res.stdout.strip():
            return
        print("  Opening Google sign-in in your browser...")
        print("  (Credentials are stored only in this tool's isolated local gcloud config.)")
        login = self.run(["auth", "login", "--quiet"], timeout=600, check=False, capture=False)
        if login.returncode != 0:
            raise SetupError("Google sign-in did not complete.")
        res = self.run(
            ["auth", "list", "--filter=status:ACTIVE", "--format=value(account)"],
            timeout=45,
            check=False,
        )
        if res.returncode != 0 or not res.stdout.strip():
            raise SetupError("Google sign-in did not produce an active account.")
        print("  Signed in.")

    def access_token(self, *, refresh: bool = False) -> str:
        res = self.run(["auth", "print-access-token"], timeout=60)
        token = res.stdout.strip()
        if not token or any(ch.isspace() for ch in token):
            raise SetupError("Could not obtain a Google access token from gcloud.")
        return token


class FirebaseApi:
    def __init__(self, gcloud: Gcloud):
        self.gcloud = gcloud
        self._token = ""
        self._token_time = 0.0

    def _token(self, refresh: bool = False) -> str:
        now = time.time()
        if refresh or not self._token or now - self._token_time > 2700:
            self._token = self.gcloud.access_token(refresh=refresh)
            self._token_time = now
        return self._token

    def request(
        self,
        method: str,
        url_or_path: str,
        body: dict | None = None,
        *,
        timeout: int = 60,
        retries: int = 6,
    ) -> dict:
        url = url_or_path if url_or_path.startswith("https://") else FIREBASE_API_BASE + url_or_path
        payload = json.dumps(body if body is not None else {}).encode("utf-8") if body is not None else None
        last_error = "request failed"
        for attempt in range(retries):
            headers = {
                "Authorization": f"Bearer {self._token()}",
                "User-Agent": "antigravity-remote-firebase-setup/1.0",
                "Accept": "application/json",
            }
            if payload is not None:
                headers["Content-Type"] = "application/json; charset=utf-8"
            request = urllib.request.Request(url, data=payload, headers=headers, method=method)
            try:
                with urllib.request.urlopen(request, timeout=timeout) as response:
                    raw = response.read(2 * 1024 * 1024).decode("utf-8", errors="replace")
                    if not raw.strip():
                        return {}
                    parsed = json.loads(raw)
                    return parsed if isinstance(parsed, dict) else {"value": parsed}
            except urllib.error.HTTPError as exc:
                raw = exc.read(8192).decode("utf-8", errors="replace")
                message = raw
                try:
                    parsed = json.loads(raw)
                    err = parsed.get("error") if isinstance(parsed, dict) else None
                    if isinstance(err, dict):
                        message = str(err.get("message") or raw)
                except Exception:
                    pass
                last_error = f"Google API {method} {urllib.parse.urlparse(url).path} -> HTTP {exc.code}: {_sanitize_error(message)}"
                if exc.code == 401 and attempt == 0:
                    self._token(refresh=True)
                    continue
                disabled = exc.code == 403 and (
                    "SERVICE_DISABLED" in raw or "has not been used" in raw
                )
                if exc.code in (429, 500, 502, 503, 504) or disabled:
                    if attempt + 1 < retries:
                        time.sleep(min(2 ** attempt, 10))
                        continue
                raise ApiError(exc.code, last_error, raw) from exc
            except urllib.error.URLError as exc:
                last_error = f"Network error calling Google API: {_sanitize_error(str(exc.reason))}"
                if attempt + 1 < retries:
                    time.sleep(min(2 ** attempt, 10))
                    continue
                raise SetupError(last_error) from exc
        raise SetupError(last_error)


def _quote_segment(value: str, safe: str = "") -> str:
    return urllib.parse.quote(value, safe=safe)


def _resolve_operation(api: FirebaseApi, data: dict, timeout: int = 180) -> dict:
    operation_name = str(data.get("name", "")).strip()
    if data.get("appId") or not operation_name.startswith("operations/"):
        return data
    url = f"{FIREBASE_API_BASE}/{operation_name}"
    deadline = time.time() + timeout
    while time.time() < deadline:
        status = api.request("GET", url)
        if status.get("done"):
            if isinstance(status.get("error"), dict):
                message = str(status["error"].get("message") or "Firebase operation failed")
                raise SetupError(_sanitize_error(message))
            response = status.get("response")
            return response if isinstance(response, dict) else {}
        time.sleep(2.5)
    raise SetupError("Timed out waiting for a Firebase operation.")


def _create_project(gcloud: Gcloud, project_id: str, display_name: str) -> None:
    res = gcloud.run(
        ["projects", "create", project_id, f"--name={display_name}", "--quiet"],
        timeout=180,
        check=False,
    )
    if res.returncode != 0:
        detail = _sanitize_error(res.stderr or res.stdout or f"exit {res.returncode}")
        if "already exists" in (res.stderr or "").lower() or "requested entity already exists" in detail.lower():
            raise ProjectIdTakenError(detail)
        raise SetupError(f"Could not create project: {detail}")


def _wait_for_project(gcloud: Gcloud, project_id: str) -> None:
    last = ""
    for attempt in range(15):
        res = gcloud.run(
            ["projects", "describe", project_id, "--format=value(projectId)"],
            timeout=45,
            check=False,
        )
        if res.returncode == 0 and res.stdout.strip() == project_id:
            return
        last = _sanitize_error(res.stderr or res.stdout)
        time.sleep(2.0 + attempt * 0.5)
    raise SetupError(f"Project {project_id} was created but is not accessible yet: {last}")


def _enable_apis(gcloud: Gcloud, project_id: str) -> None:
    gcloud.run(
        ["services", "enable", *REQUIRED_APIS, f"--project={project_id}", "--quiet"],
        timeout=300,
    )


def _ensure_firebase(api: FirebaseApi, project_id: str) -> None:
    try:
        api.request("GET", f"/projects/{_quote_segment(project_id)}")
        return
    except ApiError as exc:
        if exc.status not in (404, 400):
            raise
    try:
        operation = api.request(
            "POST",
            f"/projects/{_quote_segment(project_id)}:addFirebase",
            {},
            timeout=90,
            retries=8,
        )
        _resolve_operation(api, operation, timeout=240)
    except ApiError as exc:
        if "already" in str(exc).lower() or "ALREADY_EXISTS" in exc.raw:
            return
        raise


def _ensure_android_app(api: FirebaseApi, project_id: str, package_name: str) -> str:
    listing = api.request(
        "GET",
        f"/projects/{_quote_segment(project_id)}/androidApps?pageSize=100",
    )
    for app in listing.get("apps", []) or []:
        if isinstance(app, dict) and str(app.get("packageName", "")).strip() == package_name:
            app_id = str(app.get("appId", "")).strip()
            if app_id:
                return app_id
    created = api.request(
        "POST",
        f"/projects/{_quote_segment(project_id)}/androidApps",
        {"displayName": APP_DISPLAY_NAME, "packageName": package_name},
        timeout=90,
    )
    resolved = _resolve_operation(api, created, timeout=180)
    app_id = str(resolved.get("appId", "")).strip()
    if not app_id:
        listing = api.request(
            "GET",
            f"/projects/{_quote_segment(project_id)}/androidApps?pageSize=100",
        )
        for app in listing.get("apps", []) or []:
            if isinstance(app, dict) and str(app.get("packageName", "")).strip() == package_name:
                app_id = str(app.get("appId", "")).strip()
                break
    if not app_id:
        raise SetupError("Android app was created but appId was not returned.")
    return app_id


def _decode_google_services(payload: dict) -> dict:
    raw = payload.get("configFileContents")
    if isinstance(raw, dict):
        return raw
    if not isinstance(raw, str) or not raw.strip():
        raise SetupError("Firebase API response did not include configFileContents.")
    try:
        decoded = base64.b64decode(raw)
    except Exception as exc:
        raise SetupError("Could not decode google-services.json from Firebase API.") from exc
    if decoded.startswith(b"PK\x03\x04"):
        try:
            with zipfile.ZipFile(io.BytesIO(decoded)) as zf:
                names = [n for n in zf.namelist() if n.endswith("google-services.json")]
                if not names:
                    raise SetupError("SDK config archive did not contain google-services.json.")
                decoded = zf.read(names[0])
        except zipfile.BadZipFile as exc:
            raise SetupError("Invalid zip in SDK config response.") from exc
    try:
        parsed = json.loads(decoded.decode("utf-8-sig"))
    except Exception as exc:
        raise SetupError("Invalid google-services.json from Firebase API.") from exc
    if not isinstance(parsed, dict):
        raise SetupError("google-services.json root is not an object.")
    return parsed


def _get_client_config(api: FirebaseApi, project_id: str, app_id: str, package_name: str) -> dict:
    if str(SCRIPT_DIR) not in sys.path:
        sys.path.insert(0, str(SCRIPT_DIR))
    import make_fcm_config  # noqa: PLC0415

    errors: list[str] = []
    for attempt in range(10):
        try:
            payload = api.request(
                "GET",
                f"/projects/{_quote_segment(project_id)}/androidApps/"
                f"{_quote_segment(app_id, safe=':')}/config",
                retries=4,
            )
            google_services = _decode_google_services(payload)
            return make_fcm_config.convert(google_services, package_name)
        except ApiError as exc:
            errors.append(str(exc))
            if exc.status in (400, 404, 409) and attempt < 9:
                time.sleep(2.5)
                continue
            raise
    raise SetupError("Could not fetch Android SDK config: " + (errors[-1] if errors else "unknown error"))


def _ensure_service_account(gcloud: Gcloud, project_id: str) -> str:
    email = f"{SERVICE_ACCOUNT_ID}@{project_id}.iam.gserviceaccount.com"
    desc = gcloud.run(
        ["iam", "service-accounts", "describe", email, f"--project={project_id}", "--format=value(email)"],
        timeout=60,
        check=False,
    )
    if desc.returncode != 0:
        last = ""
        for attempt in range(5):
            res = gcloud.run(
                [
                    "iam",
                    "service-accounts",
                    "create",
                    SERVICE_ACCOUNT_ID,
                    f"--display-name={SERVICE_ACCOUNT_DISPLAY}",
                    f"--project={project_id}",
                    "--quiet",
                ],
                timeout=90,
                check=False,
            )
            if res.returncode == 0:
                break
            detail = _sanitize_error(res.stderr or res.stdout or f"exit {res.returncode}")
            if "already exists" in (res.stderr or "").lower():
                break
            last = detail
            if attempt == 4:
                raise SetupError(f"Could not create service account: {detail}")
            time.sleep(2.0 + attempt * 2.0)
    role_bound = False
    last = ""
    for attempt in range(5):
        res = gcloud.run(
            [
                "projects",
                "add-iam-policy-binding",
                project_id,
                f"--member=serviceAccount:{email}",
                f"--role={FCM_ROLE}",
                "--condition=None",
                "--quiet",
            ],
            timeout=90,
            check=False,
        )
        if res.returncode == 0:
            role_bound = True
            break
        last = _sanitize_error(res.stderr or res.stdout or f"exit {res.returncode}")
        time.sleep(2.0 + attempt * 2.0)
    if not role_bound:
        raise SetupError(f"Could not grant {FCM_ROLE} to the service account: {last}")
    return email


def _create_service_account_key(gcloud: Gcloud, project_id: str, email: str, output: Path) -> None:
    with tempfile.TemporaryDirectory(prefix="agy-fcm-key-") as tmp:
        key_path = Path(tmp) / "service-account.json"
        res = gcloud.run(
            [
                "iam",
                "service-accounts",
                "keys",
                "create",
                str(key_path),
                f"--iam-account={email}",
                f"--project={project_id}",
                "--quiet",
            ],
            timeout=120,
            check=False,
        )
        if res.returncode != 0:
            raw_err = res.stderr or res.stdout or ""
            detail = _sanitize_error(raw_err)
            if "disableServiceAccountKeyCreation" in raw_err or "key creation is not allowed" in raw_err.lower():
                detail += (
                    " | Organization policy blocks service-account key creation; "
                    "use a personal project or ask an org admin to allow it."
                )
            raise SetupError(f"Could not create service-account key: {detail}")
        try:
            data = json.loads(key_path.read_text(encoding="utf-8-sig"))
        except Exception as exc:
            raise SetupError("Generated service-account key JSON is unreadable.") from exc
        if not isinstance(data, dict) or data.get("type") != "service_account":
            raise SetupError("Generated service-account key JSON has an unexpected shape.")
        for field in ("project_id", "private_key", "client_email", "token_uri"):
            if not isinstance(data.get(field), str) or not data[field].strip():
                raise SetupError(f"Generated service-account key is missing {field}.")
        if str(data.get("project_id")) != project_id:
            raise SetupError("Generated service-account key belongs to an unexpected project.")
        _write_private_text(output, json.dumps(data, indent=2, ensure_ascii=True) + "\n")


def _write_file_atomic(path: Path, text: str, *, private: bool = False) -> None:
    if private:
        _write_private_text(path, text)
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=path.name + ".", suffix=".tmp", dir=str(path.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(text)
        os.replace(tmp_name, path)
    except Exception:
        try:
            os.unlink(tmp_name)
        except OSError:
            pass
        raise


def _new_project_id() -> str:
    return PROJECT_PREFIX + secrets.token_hex(4)


def _print_plan(args: argparse.Namespace, asset_out: Path, runtime_out: Path, sa_out: Path) -> None:
    print("Antigravity Remote App — Firebase one-click setup (dry run)")
    print("  1. Locate (or optionally download to local app data) Google Cloud CLI.")
    print("  2. Sign in through a browser using an isolated local gcloud config.")
    if args.project_id:
        print(f"  3. Reuse Google Cloud project: {args.project_id}")
    else:
        print(f"  3. Create a dedicated Google Cloud project: {PROJECT_PREFIX}<random>")
    print(f"  4. Enable APIs: {', '.join(REQUIRED_APIS)}")
    print("  5. Add Firebase and register Android app package: " + args.package)
    print("  6. Write sanitized client config (no private key) to:")
    print(f"       - {asset_out}")
    print(f"       - {runtime_out}")
    print("  7. Create FCM sender service account with role " + FCM_ROLE + " and save key to:")
    print(f"       - {sa_out}")
    print("No network calls or file changes were made in --dry-run mode.")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="One-click self-hosted Firebase project setup for Antigravity Remote App."
    )
    parser.add_argument("--project-id", default="", help="Reuse an existing Google Cloud project ID.")
    parser.add_argument("--project-name", default=PROJECT_DISPLAY_NAME, help="Display name for a new project.")
    parser.add_argument("--package", default=DEFAULT_PACKAGE, help="Android package name.")
    parser.add_argument("--gcloud", default="", help="Path to an existing gcloud executable.")
    parser.add_argument("--service-account-output", default=str(SERVICE_ACCOUNT_OUTPUT))
    parser.add_argument("--no-install-gcloud", action="store_true", help="Never download Google Cloud CLI.")
    parser.add_argument("--yes", "-y", action="store_true", help="Skip confirmation prompts.")
    parser.add_argument("--dry-run", action="store_true", help="Show the plan without network calls or changes.")
    parser.add_argument("--check", action="store_true", help="Report redacted local config status; no network or values.")
    parser.add_argument("--export-client", action="store_true", help="Export public client config to pc/fcm-client-config.json.")
    args = parser.parse_args(argv)

    if args.check or args.export_client:
        runtime_dir = _runtime_config_dir()
        runtime_out = runtime_dir / "fcm-client-config.json"
        script_out = SCRIPT_DIR / "fcm-client-config.json"
        sa_out = Path(args.service_account_output).expanduser()
        client_paths = (
            ("app_asset", ASSET_OUTPUT),
            ("runtime_config", runtime_out),
            ("script_dir", script_out),
        )

        def _load_json(path: Path) -> dict | None:
            try:
                data = json.loads(path.read_text(encoding="utf-8"))
            except Exception:
                return None
            return data if isinstance(data, dict) else None

        def _sa_status(path: Path) -> str:
            data = _load_json(path)
            if not data:
                return "missing" if not path.is_file() else "invalid"
            required = ("type", "project_id", "private_key", "client_email")
            if data.get("type") != "service_account":
                return "invalid"
            if any(not isinstance(data.get(k), str) or not data[k].strip() for k in required):
                return "invalid"
            return "ok"

        if args.check:
            sa_state = _sa_status(sa_out)
            client_states = [(name, "ok" if _load_json(path) is not None else "missing") for name, path in client_paths]
            print(f"service_account: {sa_state}")
            for name, state in client_states:
                print(f"client_config({name}): {state}")
            ok = sa_state == "ok" and any(state == "ok" for _, state in client_states)
            print(f"check: {'ok' if ok else 'missing'}")
            return 0 if ok else 1

        whitelist = ("project_id", "application_id", "api_key", "messaging_sender_id", "storage_bucket")
        aliases = {
            "project_id": ("project_id",),
            "application_id": ("application_id", "mobilesdk_app_id"),
            "api_key": ("api_key",),
            "messaging_sender_id": ("messaging_sender_id", "gcm_defaultSenderId", "sender_id", "firebase_sender_id", "project_number"),
            "storage_bucket": ("storage_bucket",),
        }

        def _extract_public(data: dict) -> dict:
            found: dict[str, str] = {}

            def put(key: str, value: object) -> None:
                if key in found or key not in whitelist or not isinstance(value, str):
                    return
                cleaned = value.strip()
                if cleaned and not any(marker in cleaned.upper() for marker in _PLACEHOLDER_MARKERS):
                    found[key] = cleaned

            for key, candidates in aliases.items():
                for cand in candidates:
                    put(key, data.get(cand))
            info = data.get("project_info")
            if isinstance(info, dict):
                put("project_id", info.get("project_id"))
                put("storage_bucket", info.get("storage_bucket"))
                put("messaging_sender_id", info.get("project_number"))
            clients = data.get("client")
            if isinstance(clients, list):
                for client in clients:
                    if not isinstance(client, dict):
                        continue
                    ci = client.get("client_info")
                    if isinstance(ci, dict):
                        put("application_id", ci.get("mobilesdk_app_id"))
                    keys = client.get("api_key")
                    if isinstance(keys, list):
                        for item in keys:
                            if isinstance(item, dict):
                                put("api_key", item.get("current_key"))
            keys = data.get("api_key")
            if isinstance(keys, list):
                for item in keys:
                    if isinstance(item, dict):
                        put("api_key", item.get("current_key"))
            return {k: found[k] for k in whitelist if k in found}

        sources = [
            ASSET_OUTPUT,
            runtime_out,
            script_out,
            ASSET_OUTPUT.parent / "google-services.json",
            runtime_dir / "google-services.json",
            SCRIPT_DIR / "google-services.json",
        ]
        public: dict[str, str] = {}
        for path in sources:
            data = _load_json(path)
            if data is None:
                continue
            extracted = _extract_public(data)
            if len(extracted) > len(public):
                public = extracted
        if not public or "project_id" not in public:
            print("ERROR: no usable public client config found; run setup or provide fcm-config.json / google-services.json.", file=sys.stderr)
            return 1
        _write_file_atomic(script_out, json.dumps(public, indent=2, ensure_ascii=True) + "\n")
        print(f"export_client: ok ({', '.join(public.keys())}) -> {script_out}")
        return 0

    if not re.match(r"^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$", args.package):
        print("ERROR: invalid Android package name.", file=sys.stderr)
        return 2

    runtime_dir = _runtime_config_dir()
    runtime_out = runtime_dir / "fcm-client-config.json"
    sa_out = Path(args.service_account_output).expanduser()

    if args.dry_run:
        _print_plan(args, ASSET_OUTPUT, runtime_out, sa_out)
        return 0

    try:
        if not args.yes:
            existing = [p for p in (ASSET_OUTPUT, runtime_out, sa_out) if p.exists()]
            if existing:
                try:
                    answer = input(
                        "Existing local Firebase setup file(s) will be replaced. Continue? [y/N] "
                    ).strip().lower()
                except EOFError:
                    answer = "n"
                if answer not in ("y", "yes"):
                    raise SetupError("Aborted: existing files were left unchanged.")

        print("[1/7] Preparing Google Cloud CLI and sign-in...")
        gcloud_path = _ensure_gcloud(args)
        gcloud = Gcloud(gcloud_path)
        version = gcloud.run(["--version"], timeout=45, check=False)
        if version.returncode != 0:
            raise SetupError("Google Cloud CLI is not runnable.")
        gcloud.ensure_signed_in()

        print("[2/7] Preparing Google Cloud project...")
        project_id = args.project_id.strip()
        if project_id:
            if not re.match(r"^[a-z][a-z0-9-]{4,28}[a-z0-9]$", project_id):
                raise SetupError("Invalid --project-id (use 6-30 lowercase letters/digits/hyphens).")
            _wait_for_project(gcloud, project_id)
            print(f"  Using project: {project_id}")
        else:
            for attempt in range(3):
                candidate = _new_project_id()
                try:
                    _create_project(gcloud, candidate, args.project_name)
                    project_id = candidate
                    break
                except ProjectIdTakenError:
                    if attempt == 2:
                        raise SetupError("Could not allocate a unique project ID; pass --project-id.")
            print(f"  Created project: {project_id}")
            _wait_for_project(gcloud, project_id)

        print("[3/7] Enabling Firebase, FCM and IAM APIs...")
        _enable_apis(gcloud, project_id)

        print("[4/7] Adding Firebase and creating Android app...")
        api = FirebaseApi(gcloud)
        _ensure_firebase(api, project_id)
        app_id = _ensure_android_app(api, project_id, args.package)
        print(f"  Registered Android app: {app_id}")

        print("[5/7] Writing sanitized FCM client configuration...")
        client_config = _get_client_config(api, project_id, app_id, args.package)
        client_text = json.dumps(client_config, indent=2, ensure_ascii=True) + "\n"
        _write_file_atomic(ASSET_OUTPUT, client_text)
        _write_file_atomic(runtime_out, client_text)
        print(f"  Wrote {ASSET_OUTPUT}")
        print(f"  Wrote {runtime_out}")

        print("[6/7] Creating minimal FCM sender service account and key...")
        email = _ensure_service_account(gcloud, project_id)
        _create_service_account_key(gcloud, project_id, email, sa_out)
        print(f"  Wrote {sa_out} (private; gitignored)")

        print("[7/7] Verifying local integration...")
        try:
            import google.auth  # noqa: F401, PLC0415
            google_auth_ok = True
        except Exception:
            google_auth_ok = False
        if not google_auth_ok:
            print("  NOTE: pc/fcm_push.py needs google-auth. Install with:")
            print("        python -m pip install google-auth")

        print("")
        print("Firebase setup complete.")
        print(f"  project_id={client_config['project_id']} sender_id={client_config['gcm_defaultSenderId']}")
        print("  Next steps:")
        print("    1. Start or restart PC Bridge (python pc\\bridge_autostart.py).")
        print("    2. Pair the phone with the PC Bridge via QR or bridge settings.")
        print("       The app fetches /fcm/client-config automatically and registers its FCM token.")
        print("    3. Test push: python pc\\fcm_push.py --title \"Test\" --body \"FCM ready\"")
        print("    4. Rebuild the APK if you want the client config bundled as an asset.")
        print("  Keep app/src/main/assets/fcm-config.json and pc/fcm-service-account.json local.")
        print("  Never commit or share the service-account JSON.")
        return 0
    except SetupError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\nAborted.", file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())
