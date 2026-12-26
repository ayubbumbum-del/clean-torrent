"""Real transfers between two engines on this machine; nothing leaves it."""
import os
import time

import libtorrent as lt
import pytest

from cleantorrent.engine import Engine
from cleantorrent.prefs import Prefs

LOCAL = {
    "enable_dht": False, "enable_lsd": False, "enable_upnp": False, "enable_natpmp": False,
    "allow_multiple_connections_per_ip": True,
}


@pytest.fixture(autouse=True)
def offline(monkeypatch):
    monkeypatch.setattr("cleantorrent.trackers.refresh_in_background", lambda cache: None)
    monkeypatch.setattr("cleantorrent.trackers.BUILT_IN", ["udp://127.0.0.1:9/announce"])


def make_engine(path, port, **prefs):
    settings = LOCAL | {"listen_interfaces": f"127.0.0.1:{port}"}
    return Engine(path, Prefs(save_dir=str(path / "dl"), port=port, **prefs), settings)


def make_torrent(folder, sizes, private=False):
    root = folder / "Demo – тест"
    root.mkdir(parents=True)
    for i, size in enumerate(sizes):
        (root / f"file{i}.bin").write_bytes(os.urandom(size))
    entries = lt.list_files(str(root))
    ct = lt.create_torrent(entries)
    ct.set_priv(private)
    lt.set_piece_hashes(ct, str(folder))
    return lt.bencode(ct.generate())


def wait(engines, condition, seconds=40):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        for e in engines:
            e.poll()
        if condition():
            return
        time.sleep(0.05)
    raise AssertionError([list(e.items.values()) for e in engines])


@pytest.fixture
def pair(tmp_path):
    engines = [make_engine(tmp_path / "a", 42101), make_engine(tmp_path / "b", 42102)]
    yield (*engines, tmp_path)
    for e in engines:
        if hasattr(e, "session"):
            e.stop()


def seed(engine, folder, sizes, **kw):
    data = make_torrent(folder, sizes, **kw)
    key = engine.add(lt.load_torrent_buffer(data), str(folder))
    wait([engine], lambda: engine.items[key].finished)
    return key, data


def connect(engine, key, port):
    engine._handles[key].connect_peer(("127.0.0.1", port))


def test_magnet_download_choose_and_delete(pair):
    a, b, tmp = pair
    done = []
    b.on_finished = done.append
    key, _ = seed(a, tmp / "src", [3_000_000, 50_000])
    assert b.add(lt.parse_magnet_uri(a.magnet(key)), str(tmp / "dst")) == key
    connect(b, key, 42101)
    wait([a, b], lambda: done)
    assert [i.hash for i in done] == [key]
    # "Finished" can come a moment before the last blocks reach the disk.
    same = lambda f: (tmp / "dst" / f.path).read_bytes() == (tmp / "src" / f.path).read_bytes()
    wait([a, b], lambda: all(map(same, b.files(key))), 10)
    with pytest.raises(RuntimeError, match="already"):
        b.add(lt.parse_magnet_uri(a.magnet(key)), str(tmp / "dst"))
    path = tmp / "dst" / b.files(key)[0].path
    b.remove(key, delete_files=True)
    wait([a, b], lambda: not path.exists())
    assert not b.items and not list(b.resume_dir.iterdir())


def test_only_wanted_files(pair):
    a, b, tmp = pair
    key, data = seed(a, tmp / "src", [2_000_000, 2_000_000, 2_000_000])
    first, second, third = (f.index for f in a.files(key))
    b.add(lt.load_torrent_buffer(data), str(tmp / "dst"), wanted={second})
    connect(b, key, 42101)
    wait([a, b], lambda: b.items[key].finished)
    files = b.files(key)
    assert [f.wanted for f in files] == [False, True, False]
    assert files[1].done == 2_000_000
    assert not (tmp / "dst" / files[2].path).exists()
    b.set_wanted(key, [first, third], True)
    connect(b, key, 42101)  # finished peers hang up on each other
    wait([a, b], lambda: all(f.done == f.size for f in b.files(key)))


def test_survives_restart(pair):
    a, b, tmp = pair
    key, data = seed(a, tmp / "src", [1_000_000])
    b.add(lt.load_torrent_buffer(data), str(tmp / "dst"))
    connect(b, key, 42101)
    wait([a, b], lambda: b.items[key].finished)
    b.set_sequential(key, True)
    b.pause(key)
    b.stop()
    again = make_engine(tmp / "b", 42102)
    done = []
    again.on_finished = done.append
    try:
        wait([again], lambda: again.items[key].state == "Done")
        assert again.items[key].paused and again.items[key].sequential
        again.resume(key)
        wait([again], lambda: again.items[key].state == "Sharing")
        assert not done  # no second "finished" notification
    finally:
        again.stop()


def test_queue_limit(tmp_path):
    e = make_engine(tmp_path / "q", 42103, max_active=1)
    e.session.apply_settings({"dont_count_slow_torrents": False, "auto_manage_interval": 1})
    try:
        for i in range(3):
            e.add(lt.parse_magnet_uri(f"magnet:?xt=urn:btih:{i + 1:040x}"), str(tmp_path))
        states = lambda: sorted(i.state for i in e.items.values())
        wait([e], lambda: states() == ["Looking for peers", "Waiting", "Waiting"] or
             states() == ["Getting info", "Waiting", "Waiting"])
        assert not any(i.paused for i in e.items.values())
    finally:
        e.stop()


@pytest.mark.parametrize("private", [True, False])
def test_private_torrents_get_no_extra_trackers(pair, private):
    a, _, tmp = pair
    key, _ = seed(a, tmp / "src", [100_000], private=private)
    assert bool(a._handles[key].trackers()) is not private


def test_stop_when_done(pair):
    a, b, tmp = pair
    b.prefs.stop_when_done = True
    key, data = seed(a, tmp / "src", [500_000])
    b.add(lt.load_torrent_buffer(data), str(tmp / "dst"))
    connect(b, key, 42101)
    wait([a, b], lambda: b.items[key].state == "Done")


def test_bad_settings_file_is_ignored(tmp_path):
    f = tmp_path / "p.json"
    f.write_text('{"max_active": "lots", "theme": "dark", "junk": 1}')
    p = Prefs.load(f)
    assert (p.max_active, p.theme) == (5, "dark")
    p.save(f)
    assert Prefs.load(f) == p
