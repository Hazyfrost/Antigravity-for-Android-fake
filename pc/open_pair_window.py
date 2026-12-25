#!/usr/bin/env python3
"""Open a short LAN pairing window for the Antigravity Remote bridge.

While the window is open, the bridge answers UDP LAN discovery with a one-time pair code,
so a phone on the same network can pair automatically. The window closes after the first
successful pairing or when it expires (default 120 seconds). Outside the window, discovery
only reveals the bridge URL, never a pair code.

Usage:  python open_pair_window.py [seconds]
"""

from __future__ import annotations

import sys
import time
from pathlib import Path

PAIR_WINDOW_FILE = Path(__file__).resolve().parent / "pair-window.flag"
MAX_SECONDS = 600


def main() -> int:
    seconds = 120
    if len(sys.argv) > 1:
        try:
            seconds = int(sys.argv[1])
        except ValueError:
            print("seconds must be an integer", file=sys.stderr)
            return 2
    seconds = max(10, min(MAX_SECONDS, seconds))
    PAIR_WINDOW_FILE.write_text(str(time.time() + seconds), encoding="utf-8")
    print(f"LAN pairing window open for {seconds}s. Open the app on your phone now to pair.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
