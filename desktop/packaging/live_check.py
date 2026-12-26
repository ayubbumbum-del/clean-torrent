import sys,time,urllib.request,re,tempfile
from pathlib import Path
sys.path.insert(0,'.')
import libtorrent as lt
from cleantorrent.engine import Engine; from cleantorrent.prefs import Prefs
u='https://cdimage.debian.org/debian-cd/current/amd64/bt-cd/'
n=re.search(r'debian-[\d.]+-amd64-netinst\.iso\.torrent',urllib.request.urlopen(u).read().decode())[0]
p=lt.load_torrent_buffer(urllib.request.urlopen(u+n).read())
m=lt.parse_magnet_uri(lt.make_magnet_uri(p.ti))
d=Path(tempfile.mkdtemp()); e=Engine(d,Prefs(save_dir=str(d)))
s=time.time(); k=e.add(m,str(d)); meta=None; peak=0
while time.time()-s<75:
    e.poll(); i=e.items[k]; peak=max(peak,i.down)
    if i.has_metadata and meta is None: meta=time.time()-s
    if i.finished: break
    time.sleep(.3)
print(f"::notice title=live::magnet info after {meta and round(meta,1)}s, state {i.state}, {i.progress:.0%} of {i.total/1e6:.0f} MB in {time.time()-s:.0f}s, peak {peak/1e6:.1f} MB/s, peers {i.peers}")
e.stop()
