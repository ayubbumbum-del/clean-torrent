"""Extra public trackers: more trackers means more people found, so faster downloads.

A fresh list is fetched once a day; the built-in list is used until then.
"""
import logging
import threading
import time
import urllib.request
from pathlib import Path

from .prefs import write_atomic

log = logging.getLogger(__name__)
LIST_URL = "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_best.txt"
BUILT_IN = [
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.demonii.com:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://tracker.torrent.eu.org:451/announce",
    "udp://exodus.desync.com:6969/announce",
    "udp://explodie.org:6969/announce",
    "udp://tracker.dler.org:6969/announce",
    "udp://opentracker.io:6969/announce",
    "udp://tracker.theoks.net:6969/announce",
    "udp://tracker.qu.ax:6969/announce",
    "http://tracker.opentrackr.org:1337/announce",
]


def _parse(text: str) -> list[str]:
    schemes = ("udp://", "http://", "https://")
    return [line.strip() for line in text.splitlines() if line.strip().startswith(schemes)]


def load(cache: Path) -> list[str]:
    try:
        saved = _parse(cache.read_text("utf-8"))
    except (OSError, ValueError):
        saved = []
    return list(dict.fromkeys(saved + BUILT_IN))


def refresh_in_background(cache: Path) -> None:
    try:
        if time.time() - cache.stat().st_mtime < 24 * 3600:
            return
    except OSError:
        pass

    def fetch():
        try:
            with urllib.request.urlopen(LIST_URL, timeout=10) as r:
                urls = _parse(r.read(200_000).decode("utf-8", "replace"))
            if len(urls) >= 5:
                write_atomic(cache, "\n".join(urls).encode())
        except Exception as e:  # offline is fine, the built-in list still works
            log.info("tracker list not refreshed: %s", e)

    threading.Thread(target=fetch, daemon=True).start()
