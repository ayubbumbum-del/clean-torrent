"""Wraps libtorrent. Knows nothing about the window, so it can be tested on its own.

Call `poll()` a few times a second; it handles libtorrent's events and refreshes `items`.
"""
import logging
import os
import time
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

import libtorrent as lt

from . import __version__, trackers
from .prefs import Prefs, write_atomic

log = logging.getLogger(__name__)
F = lt.torrent_flags
S = lt.torrent_status.states
SAVE_INFO = lt.save_resume_flags_t.save_info_dict

BOOTSTRAP = (
    "dht.libtorrent.org:25401,router.bittorrent.com:6881,"
    "router.utorrent.com:6881,dht.transmissionbt.com:6881"
)


@dataclass(frozen=True)
class Item:
    hash: str
    name: str
    progress: float
    done: int
    total: int
    down: int
    up: int
    peers: int
    seeds: int
    state: str
    paused: bool
    finished: bool
    error: str
    save_path: str
    added: int
    sequential: bool
    uploaded: int
    downloaded: int
    has_metadata: bool


@dataclass(frozen=True)
class FileRow:
    index: int
    path: str
    size: int
    done: int
    wanted: bool


@dataclass(frozen=True)
class PeerRow:
    ip: str
    client: str
    down: int
    up: int
    progress: float


def fast_settings(prefs: Prefs) -> dict:
    """Tuned for a laptop: many peers, quick connecting, large buffers, every way of finding people."""
    cpus = os.cpu_count() or 4
    port = prefs.port
    return {
        "user_agent": f"CleanTorrent/{__version__}",
        "listen_interfaces": f"0.0.0.0:{port},[::]:{port}",
        "dht_bootstrap_nodes": BOOTSTRAP,
        "alert_mask": lt.alert_category.status | lt.alert_category.storage | lt.alert_category.error,
        # finding and reaching people
        "connections_limit": 800,
        "connection_speed": 100,
        "torrent_connect_boost": 80,
        "smooth_connects": False,
        "peer_connect_timeout": 7,
        "min_reconnect_time": 20,
        "max_peerlist_size": 8000,
        "announce_to_all_trackers": True,
        "announce_to_all_tiers": True,
        "enable_dht": True,
        "enable_lsd": True,
        "enable_upnp": True,
        "enable_natpmp": True,
        # keeping fast connections full
        "max_out_request_queue": 3000,
        "max_allowed_in_request_queue": 4000,
        "request_queue_time": 5,
        "unchoke_slots_limit": 24,
        # (send buffers stay at the default: larger ones made uTP transfers several times slower)
        "max_queued_disk_bytes": 256 * 1024 * 1024,
        "aio_threads": max(8, min(16, cpus * 2)),
        "hashing_threads": max(1, min(4, cpus // 2)),
        "low_prio_disk": False,
        # queue: finished torrents and stalled ones never hold back a download
        "active_downloads": prefs.max_active,
        "active_seeds": 50,
        "active_limit": 200,
        "active_dht_limit": 200,
        "active_tracker_limit": 200,
        "active_lsd_limit": 200,
        "dont_count_slow_torrents": True,
        "auto_manage_interval": 5,
        "download_rate_limit": prefs.down_limit_kb * 1024,
        "upload_rate_limit": prefs.up_limit_kb * 1024,
    }


def hash_of(info_hashes) -> str:
    return str(info_hashes.get_best())


def real_files(ti: lt.torrent_info) -> list[tuple[int, str, int]]:
    """(index, path, size) of each file, leaving out the invisible padding between files."""
    fs = ti.layout()
    return [
        (i, fs.file_path(i), fs.file_size(i))
        for i in range(fs.num_files())
        if not fs.file_flags(i) & lt.file_storage.flag_pad_file
    ]


class Engine:
    def __init__(self, data_dir: Path, prefs: Prefs, overrides: dict | None = None):
        self.dir = Path(data_dir)
        self.resume_dir = self.dir / "resume"
        self.resume_dir.mkdir(parents=True, exist_ok=True)
        self.prefs = prefs
        self.items: dict[str, Item] = {}
        self.on_finished: Callable[[Item], None] = lambda item: None
        self.on_error: Callable[[str], None] = lambda text: None

        self._overrides = overrides or {}
        self._handles: dict[str, lt.torrent_handle] = {}
        self._was_finished: dict[str, bool] = {}
        self._pending_saves = 0
        self._last_save = time.monotonic()
        self._tracker_cache = self.dir / "trackers.txt"
        trackers.refresh_in_background(self._tracker_cache)

        self.session = lt.session(self._session_params())
        self._restore()

    # ---------- start and stop ----------

    def _session_params(self) -> lt.session_params:
        # Remembering the DHT network lets magnet links start in seconds rather than a minute.
        params = lt.session_params()
        try:
            params = lt.read_session_params(
                (self.dir / "session.dat").read_bytes(), lt.save_state_flags_t.save_dht_state
            )
        except (OSError, RuntimeError):
            pass
        params.settings = fast_settings(self.prefs) | self._overrides
        return params

    def _restore(self) -> None:
        for f in self.resume_dir.glob("*.resume"):
            try:
                params = lt.read_resume_data(f.read_bytes())
                self._was_finished[f.stem] = False
                self._register(self.session.add_torrent(params), restored=True)
            except (OSError, RuntimeError) as e:
                log.warning("could not restore %s: %s", f.name, e)

    def stop(self, timeout: float = 8) -> None:
        """Save everything, then shut down."""
        self.session.pause()
        for h in self._handles.values():
            self._save(h, only_if_needed=False)
        deadline = time.monotonic() + timeout
        while self._pending_saves > 0 and time.monotonic() < deadline:
            self.session.wait_for_alert(200)
            self._handle_alerts()
        try:
            state = self.session.session_state(lt.save_state_flags_t.save_dht_state)
            write_atomic(self.dir / "session.dat", lt.write_session_params_buf(state))
        except (OSError, RuntimeError) as e:
            log.warning("session state not saved: %s", e)
        self._handles.clear()
        del self.session

    def apply_prefs(self) -> None:
        self.session.apply_settings(fast_settings(self.prefs) | self._overrides)

    # ---------- adding ----------

    def add(
        self, params: lt.add_torrent_params, save_dir: str, wanted: set[int] | None = None
    ) -> str:
        """Start a download. Returns its id. Raises RuntimeError/OSError with a readable message."""
        key = hash_of(params.ti.info_hashes() if params.ti else params.info_hashes)
        if key in self._handles:
            raise RuntimeError("That torrent is already in your list.")
        Path(save_dir).mkdir(parents=True, exist_ok=True)
        params.save_path = str(save_dir)
        params.flags |= F.auto_managed | F.update_subscribe
        params.flags &= ~F.paused
        if wanted is not None and params.ti:
            params.file_priorities = [4 if i in wanted else 0 for i in range(params.ti.num_files())]
        h = self.session.add_torrent(params)
        self._was_finished[key] = False
        self._register(h)
        self._save(h, only_if_needed=False)
        return key

    def _register(self, h: lt.torrent_handle, restored: bool = False) -> None:
        st = h.status()
        key = hash_of(st.info_hashes)
        self._handles[key] = h
        if restored:
            self._was_finished[key] = st.is_finished or st.is_seeding or st.progress >= 1
        if st.has_metadata:
            self._boost(h)
        elif self.prefs.extra_trackers:
            # A magnet link can't say whether it's private, but private ones don't work without
            # their own tracker's file, so extra trackers only help here.
            self._add_trackers(h)
        self.items[key] = self._to_item(st)

    def _boost(self, h: lt.torrent_handle) -> None:
        """Add the extra trackers, except to private torrents, which forbid it."""
        ti = h.torrent_file()
        if self.prefs.extra_trackers and ti and not ti.priv():
            self._add_trackers(h)

    def _add_trackers(self, h: lt.torrent_handle) -> None:
        have = {t["url"] for t in h.trackers()}
        for url in trackers.load(self._tracker_cache):
            if url not in have:
                h.add_tracker({"url": url, "tier": 0})

    # ---------- controls ----------

    def pause(self, key: str) -> None:
        if h := self._handles.get(key):
            h.unset_flags(F.auto_managed)
            h.pause()
            self._save(h, only_if_needed=False)

    def resume(self, key: str) -> None:
        if h := self._handles.get(key):
            h.clear_error()
            h.set_flags(F.auto_managed)
            h.resume()
            self._save(h, only_if_needed=False)

    def remove(self, key: str, delete_files: bool) -> None:
        h = self._handles.pop(key, None)
        self.items.pop(key, None)
        self._was_finished.pop(key, None)
        (self.resume_dir / f"{key}.resume").unlink(missing_ok=True)
        if h:
            self.session.remove_torrent(h, lt.session.delete_files if delete_files else 0)

    def set_sequential(self, key: str, on: bool) -> None:
        if h := self._handles.get(key):
            (h.set_flags if on else h.unset_flags)(F.sequential_download)
            self._save(h, only_if_needed=False)

    def set_wanted(self, key: str, indexes: list[int], wanted: bool) -> None:
        if h := self._handles.get(key):
            prios = h.get_file_priorities()
            for i in indexes:
                prios[i] = 4 if wanted else 0
            h.prioritize_files(prios)
            self._save(h, only_if_needed=False)

    def recheck(self, key: str) -> None:
        if h := self._handles.get(key):
            h.force_recheck()

    def find_more_peers(self, key: str) -> None:
        if h := self._handles.get(key):
            h.force_reannounce()
            ti = h.torrent_file()
            if not (ti and ti.priv()):
                h.force_dht_announce()

    # ---------- details ----------

    def magnet(self, key: str) -> str:
        h = self._handles.get(key)
        return lt.make_magnet_uri(h) if h else ""

    def files(self, key: str) -> list[FileRow]:
        h = self._handles.get(key)
        ti = h.torrent_file() if h else None
        if not ti:
            return []
        done = h.file_progress(lt.torrent_handle.piece_granularity)
        prios = h.get_file_priorities()
        return [
            FileRow(i, path, size, done[i] if i < len(done) else 0, prios[i] != 0 if i < len(prios) else True)
            for i, path, size in real_files(ti)
        ]

    def peers(self, key: str) -> list[PeerRow]:
        h = self._handles.get(key)
        if not h:
            return []
        rows = [
            PeerRow(p.ip[0], p.client.decode("utf-8", "replace") or "Unknown",
                    p.payload_down_speed, p.payload_up_speed, p.progress)
            for p in h.get_peer_info()
            if not p.flags & (lt.peer_info.connecting | lt.peer_info.handshake)
        ]
        return sorted(rows, key=lambda p: -p.down)

    # ---------- events ----------

    def poll(self) -> None:
        self._handle_alerts()
        self.session.post_torrent_updates()
        if time.monotonic() - self._last_save > 30:
            self._last_save = time.monotonic()
            for h in self._handles.values():
                self._save(h)

    def _handle_alerts(self) -> None:
        for a in self.session.pop_alerts():
            if isinstance(a, lt.state_update_alert):
                for st in a.status:
                    self._update(st)
            elif isinstance(a, lt.save_resume_data_alert):
                self._pending_saves -= 1
                key = hash_of(a.params.info_hashes)
                if key in self._handles:  # it may have been removed in the meantime
                    try:
                        write_atomic(self.resume_dir / f"{key}.resume", lt.write_resume_data_buf(a.params))
                    except OSError as e:
                        log.warning("resume data not saved: %s", e)
            elif isinstance(a, lt.save_resume_data_failed_alert):
                self._pending_saves -= 1
            elif isinstance(a, lt.metadata_received_alert):
                self._save(a.handle, only_if_needed=False)
            elif isinstance(a, lt.torrent_finished_alert):
                self._save(a.handle, only_if_needed=False)
            elif isinstance(a, lt.torrent_delete_failed_alert):
                self.on_error("Some files couldn't be deleted. They may be open in another app.")

    def _update(self, st: lt.torrent_status) -> None:
        key = hash_of(st.info_hashes)
        if key not in self._handles:
            return
        item = self.items[key] = self._to_item(st)
        checking = st.state in (S.checking_files, S.checking_resume_data)
        if checking or not item.has_metadata:
            return
        newly_done = item.finished and not self._was_finished.get(key, False)
        self._was_finished[key] = item.finished
        if newly_done:
            self.on_finished(item)
        if item.finished and not item.paused and self.prefs.stop_when_done:
            self.pause(key)

    def _save(self, h: lt.torrent_handle, only_if_needed: bool = True) -> None:
        flags = SAVE_INFO | (lt.save_resume_flags_t.only_if_modified if only_if_needed else 0)
        try:
            h.save_resume_data(flags)
            self._pending_saves += 1
        except RuntimeError:
            pass  # the torrent was just removed

    @staticmethod
    def _to_item(st: lt.torrent_status) -> Item:
        paused = bool(st.flags & F.paused)
        queued = paused and bool(st.flags & F.auto_managed)
        finished = st.is_finished or st.is_seeding
        error = st.errc.message() if st.errc.value() else ""
        if error:
            state = "Error"
        elif st.state in (S.checking_files, S.checking_resume_data):
            state = "Checking"
        elif finished:
            state = "Done" if paused else "Sharing"
        elif queued:
            state = "Waiting"
        elif paused:
            state = "Paused"
        elif st.state == S.downloading_metadata:
            state = "Getting info"
        elif st.num_peers == 0:
            state = "Looking for peers"
        else:
            state = "Downloading"
        return Item(
            hash=hash_of(st.info_hashes),
            name=st.name or "Getting info…",
            progress=st.progress,
            done=st.total_wanted_done,
            total=st.total_wanted,
            down=st.download_payload_rate,
            up=st.upload_payload_rate,
            peers=st.num_peers,
            seeds=st.num_seeds,
            state=state,
            paused=paused and not queued,
            finished=finished,
            error=error,
            save_path=st.save_path,
            added=st.added_time,
            sequential=bool(st.flags & F.sequential_download),
            uploaded=st.all_time_upload,
            downloaded=st.all_time_download,
            has_metadata=st.has_metadata,
        )
