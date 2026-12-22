#!/usr/bin/env python3
"""Windows PC usage presence detector for Antigravity Remote smart notifications.

Signals (all local, no network, no third-party accounts):
  - GetLastInputInfo idle time in seconds (keyboard/mouse inactivity).
  - Active input desktop check (OpenInputDesktop + UOI_NAME): lock screen / UAC /
    disconnected RDP desktop are not "Default".
  - WTS session connect state: disconnected/remote-disconnected sessions are not active.
  - Foreground fullscreen window check (games, presentations, fullscreen video) counts as
    active even without recent input; shell desktop windows are ignored.

State hysteresis:
  - idle < threshold                                  -> active
  - idle >= threshold + debounce                      -> inactive
  - in between: keep previous decision if state file is recent, otherwise inactive.
  - Locked screen or inactive WTS session             -> inactive immediately.

`python pc/presence.py` prints the full detection snapshot as JSON.
"""

from __future__ import annotations

import argparse
import ctypes
import ctypes.wintypes as wt
import json
import os
import sys
import time
from pathlib import Path

IS_WINDOWS = os.name == "nt"
SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_STATE_FILE = SCRIPT_DIR / ".presence_state.json"

if IS_WINDOWS:
    _user32 = ctypes.WinDLL("user32", use_last_error=True)
    _kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

    class _LASTINPUTINFO(ctypes.Structure):
        _fields_ = [("cbSize", wt.UINT), ("dwTime", wt.DWORD)]

    class _RECT(ctypes.Structure):
        _fields_ = [
            ("left", wt.LONG), ("top", wt.LONG),
            ("right", wt.LONG), ("bottom", wt.LONG),
        ]

    class _MONITORINFO(ctypes.Structure):
        _fields_ = [
            ("cbSize", wt.DWORD),
            ("rcMonitor", _RECT),
            ("rcWork", _RECT),
            ("dwFlags", wt.DWORD),
        ]

    _kernel32.GetTickCount64.restype = ctypes.c_ulonglong
    _user32.GetForegroundWindow.restype = wt.HWND
    _user32.GetShellWindow.restype = wt.HWND
    _user32.GetDesktopWindow.restype = wt.HWND
    _user32.OpenInputDesktop.restype = wt.HANDLE
    _user32.CloseDesktop.argtypes = [wt.HANDLE]
    _user32.GetWindowRect.argtypes = [wt.HWND, ctypes.POINTER(_RECT)]
    _user32.MonitorFromWindow.restype = wt.HANDLE
    _user32.MonitorFromWindow.argtypes = [wt.HWND, wt.DWORD]
    _user32.GetMonitorInfoW.argtypes = [wt.HANDLE, ctypes.POINTER(_MONITORINFO)]
    _user32.GetClassNameW.argtypes = [wt.HWND, wt.LPWSTR, ctypes.c_int]
    _user32.GetWindowThreadProcessId.argtypes = [wt.HWND, ctypes.POINTER(wt.DWORD)]
    _kernel32.OpenProcess.restype = wt.HANDLE
    _kernel32.OpenProcess.argtypes = [wt.DWORD, wt.BOOL, wt.DWORD]
    _kernel32.CloseHandle.argtypes = [wt.HANDLE]
    _kernel32.QueryFullProcessImageNameW.argtypes = [
        wt.HANDLE, wt.DWORD, wt.LPWSTR, ctypes.POINTER(wt.DWORD)
    ]
else:  # pragma: no cover - non-Windows fallback keeps imports/test usable
    _user32 = None
    _kernel32 = None


def idle_seconds() -> float:
    """Seconds since the last keyboard/mouse input in the current interactive session."""
    if not IS_WINDOWS:
        return 0.0
    try:
        info = _LASTINPUTINFO()
        info.cbSize = ctypes.sizeof(_LASTINPUTINFO)
        if not _user32.GetLastInputInfo(ctypes.byref(info)):
            return 0.0
        now_low = int(_kernel32.GetTickCount64()) & 0xFFFFFFFF
        delta = (now_low - int(info.dwTime)) & 0xFFFFFFFF
        return round(delta / 1000.0, 3)
    except Exception:
        return 0.0


def is_desktop_locked() -> bool:
    """True when the input desktop is not the normal interactive 'Default' desktop."""
    if not IS_WINDOWS:
        return False
    handle = None
    try:
        # DESKTOP_READOBJECTS = 0x0001
        handle = _user32.OpenInputDesktop(0, False, 0x0001)
        if not handle:
            # Secure desktop (lock screen / UAC / Winlogon) or no desktop access.
            return True
        needed = wt.DWORD(0)
        # UOI_NAME = 2
        _user32.GetUserObjectInformationW(
            handle, 2, None, 0, ctypes.byref(needed)
        )
        buf_len = max(2, int(needed.value) // 2 + 2)
        buf = ctypes.create_unicode_buffer(buf_len)
        ok = _user32.GetUserObjectInformationW(
            handle, 2, buf, ctypes.sizeof(buf), ctypes.byref(needed)
        )
        if not ok:
            return True
        return buf.value.strip().lower() != "default"
    except Exception:
        return False
    finally:
        if handle:
            try:
                _user32.CloseDesktop(handle)
            except Exception:
                pass


def is_session_active() -> bool:
    """True unless the current WTS session reports a non-active connect state."""
    if not IS_WINDOWS:
        return True
    try:
        wts = ctypes.WinDLL("wtsapi32", use_last_error=True)
        WTS_CURRENT_SERVER_HANDLE = 0
        WTS_CURRENT_SESSION = 0xFFFFFFFF
        WTS_CONNECT_STATE = 8
        WTS_ACTIVE = 0
        buffer_ptr = ctypes.c_void_p()
        bytes_returned = wt.DWORD(0)
        ok = wts.WTSQuerySessionInformationW(
            WTS_CURRENT_SERVER_HANDLE,
            WTS_CURRENT_SESSION,
            WTS_CONNECT_STATE,
            ctypes.byref(buffer_ptr),
            ctypes.byref(bytes_returned),
        )
        if not ok or not buffer_ptr.value:
            return True
        try:
            state = ctypes.cast(buffer_ptr, ctypes.POINTER(wt.DWORD)).contents.value
            return state == WTS_ACTIVE
        finally:
            wts.WTSFreeMemory(buffer_ptr)
    except Exception:
        return True


def _process_name_for_pid(pid: int) -> str:
    if not IS_WINDOWS or pid <= 0:
        return ""
    handle = None
    try:
        handle = _kernel32.OpenProcess(0x1000, False, pid)  # QUERY_LIMITED_INFORMATION
        if not handle:
            return ""
        size = wt.DWORD(1024)
        buf = ctypes.create_unicode_buffer(size.value)
        if not _kernel32.QueryFullProcessImageNameW(handle, 0, buf, ctypes.byref(size)):
            return ""
        return os.path.basename(buf.value)
    except Exception:
        return ""
    finally:
        if handle:
            try:
                _kernel32.CloseHandle(handle)
            except Exception:
                pass


def fullscreen_foreground() -> dict:
    """Returns details when a non-shell foreground window covers its monitor."""
    result = {"fullscreen": False, "process": ""}
    if not IS_WINDOWS:
        return result
    try:
        hwnd = _user32.GetForegroundWindow()
        if not hwnd or hwnd in (_user32.GetShellWindow(), _user32.GetDesktopWindow()):
            return result
        rect = _RECT()
        if not _user32.GetWindowRect(hwnd, ctypes.byref(rect)):
            return result
        monitor = _user32.MonitorFromWindow(hwnd, 2)  # MONITOR_DEFAULTTONEAREST
        if not monitor:
            return result
        info = _MONITORINFO()
        info.cbSize = ctypes.sizeof(_MONITORINFO)
        if not _user32.GetMonitorInfoW(monitor, ctypes.byref(info)):
            return result
        mon = info.rcMonitor
        covers = (
            rect.left <= mon.left + 2 and rect.top <= mon.top + 2 and
            rect.right >= mon.right - 2 and rect.bottom >= mon.bottom - 2
        )
        if not covers:
            return result
        class_buf = ctypes.create_unicode_buffer(256)
        _user32.GetClassNameW(hwnd, class_buf, 256)
        class_name = class_buf.value.lower()
        if class_name in ("progman", "workerw", "shell_traywnd", "shell_secondarytraywnd"):
            return result
        pid = wt.DWORD(0)
        _user32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        result["fullscreen"] = True
        result["process"] = _process_name_for_pid(int(pid.value))
        return result
    except Exception:
        return result


def _env_process_hints() -> set[str]:
    raw = os.environ.get("PC_PRESENCE_ACTIVE_PROCESSES", "")
    return {part.strip().lower() for part in raw.split(",") if part.strip()}


def optional_meeting_process() -> str:
    """Optional conferencing hint via env PC_PRESENCE_ACTIVE_PROCESSES (off by default)."""
    hints = _env_process_hints()
    if not hints or not IS_WINDOWS:
        return ""
    try:
        import psutil  # optional; already used on this host
        for proc in psutil.process_iter(["name"]):
            name = (proc.info.get("name") or "").lower()
            if name in hints:
                return name
    except Exception:
        return ""
    return ""


def _load_previous_state(state_file: Path) -> dict | None:
    try:
        if not state_file.exists():
            return None
        return json.loads(state_file.read_text(encoding="utf-8"))
    except Exception:
        return None


def _save_state(state_file: Path, using_pc: bool) -> None:
    try:
        state_file.write_text(
            json.dumps({"using_pc": using_pc, "updated_at": time.time()}),
            encoding="utf-8",
        )
    except Exception:
        pass


def get_presence(
    threshold_seconds: float = 60.0,
    debounce_seconds: float = 5.0,
    state_file: Path | None = DEFAULT_STATE_FILE,
    write_state: bool = True,
) -> dict:
    """Returns the full presence decision and underlying signals."""
    threshold = max(5.0, float(threshold_seconds))
    debounce = max(0.0, min(60.0, float(debounce_seconds)))
    idle = idle_seconds()
    locked = is_desktop_locked()
    session_active = is_session_active()
    fs = fullscreen_foreground()
    hint_process = optional_meeting_process()
    immersive = bool(fs.get("fullscreen")) or bool(hint_process)

    now = time.time()
    if not IS_WINDOWS:
        using_pc = True
        reason = "non-windows-fallback"
    elif not session_active:
        using_pc = False
        reason = "session-inactive"
    elif locked:
        using_pc = False
        reason = "screen-locked"
    elif immersive:
        using_pc = True
        reason = "fullscreen" if fs.get("fullscreen") else "meeting-process"
    elif idle < threshold:
        using_pc = True
        reason = "recent-input"
    elif idle >= threshold + debounce:
        using_pc = False
        reason = "idle"
    else:
        previous = _load_previous_state(state_file) if state_file else None
        if previous and isinstance(previous.get("using_pc"), bool) and \
                (now - float(previous.get("updated_at", 0))) <= max(30.0, threshold):
            using_pc = previous["using_pc"]
            reason = "hysteresis-hold"
        else:
            using_pc = False
            reason = "hysteresis-idle"

    if state_file and write_state:
        prev = _load_previous_state(state_file)
        if not prev or prev.get("using_pc") != using_pc:
            _save_state(state_file, using_pc)

    return {
        "using_pc": bool(using_pc),
        "reason": reason,
        "idle_seconds": round(idle, 2),
        "locked": bool(locked),
        "session_active": bool(session_active),
        "fullscreen": bool(fs.get("fullscreen")),
        "foreground_process": fs.get("process", ""),
        "meeting_process": hint_process,
        "threshold_seconds": threshold,
        "debounce_seconds": debounce,
        "timestamp": round(now, 3),
    }


def is_using_pc(threshold_seconds: float = 60.0) -> bool:
    return bool(get_presence(threshold_seconds=threshold_seconds).get("using_pc"))


def main() -> int:
    parser = argparse.ArgumentParser(description="Detect whether the Windows PC is in active use.")
    parser.add_argument("--threshold", type=float, default=60.0, help="Idle threshold in seconds (default 60)")
    parser.add_argument("--debounce", type=float, default=5.0, help="Idle hysteresis seconds (default 5)")
    parser.add_argument("--no-state", action="store_true", help="Do not read/write .presence_state.json")
    args = parser.parse_args()
    result = get_presence(
        threshold_seconds=args.threshold,
        debounce_seconds=args.debounce,
        state_file=None if args.no_state else DEFAULT_STATE_FILE,
    )
    print(json.dumps(result, ensure_ascii=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
