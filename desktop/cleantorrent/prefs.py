"""User settings, stored as one small JSON file."""
import json
import os
import random
from dataclasses import asdict, dataclass, field, fields
from pathlib import Path


def _default_save_dir() -> str:
    return str(Path.home() / "Downloads" / "CleanTorrent")


@dataclass
class Prefs:
    save_dir: str = field(default_factory=_default_save_dir)
    down_limit_kb: int = 0  # 0 = no limit
    up_limit_kb: int = 0
    max_active: int = 5
    stop_when_done: bool = False
    notify_done: bool = True
    extra_trackers: bool = True
    keep_awake: bool = True
    close_to_tray: bool = True
    tray_hint_shown: bool = False
    theme: str = "system"  # system, light, dark
    # Kept between runs so the router's port mapping stays valid. The usual 6881 is
    # avoided because some internet providers slow it down.
    port: int = field(default_factory=lambda: random.randint(20000, 60000))

    @classmethod
    def load(cls, path: Path) -> "Prefs":
        try:
            raw = json.loads(path.read_text("utf-8"))
        except (OSError, ValueError):
            raw = {}
        prefs = cls()
        for f in fields(cls):
            value = raw.get(f.name) if isinstance(raw, dict) else None
            if type(value) is type(getattr(prefs, f.name)):
                setattr(prefs, f.name, value)
        return prefs

    def save(self, path: Path) -> None:
        write_atomic(path, json.dumps(asdict(self), indent=2).encode())


def write_atomic(path: Path, data: bytes) -> None:
    """Write so that a crash or power cut never leaves a half-written file."""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_bytes(data)
    os.replace(tmp, path)
