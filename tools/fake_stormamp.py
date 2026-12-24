"""A stand-in for StormAmp, for trying StormLight's music section without a real one.

It answers what StormLight asks of StormAmp: finding it, the sign-in, the library (artists, albums, search),
playlists, mixes, music videos, audiobooks, covers, songs to play and how loud they are for the bars. The songs
are tones and the video is a test card, made with ffmpeg the first time. Nothing here is StormAmp's own code.

Usage: python tools/fake_stormamp.py <work folder> [port=8796] [bind=127.0.0.1]
In StormLight's PC test script:  stormamp 127.0.0.1:8796   then   stormamp yes
"""
import json
import math
import os
import re
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, unquote, urlparse

WORK = sys.argv[1]
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8796
BIND = sys.argv[3] if len(sys.argv) > 3 else "127.0.0.1"
COOKIE = "ppe_session=stand-in"
SONG_SECONDS = 24

ARTISTS = [("101", "The Sine Waves"), ("102", "Square Root"), ("103", "Saw Teeth")]
COLOURS = ["#c0392b", "#2980b9", "#27ae60", "#8e44ad", "#d35400", "#16a085"]
albums, tracks = [], []
for a, (artist_key, artist) in enumerate(ARTISTS):
    for b in range(2):
        album_key = str(200 + a * 10 + b)
        albums.append({"key": album_key, "title": f"{artist} Vol. {b + 1}", "artist": artist, "artistKey": artist_key,
                       "year": 2020 + a + b, "thumb": f"/library/metadata/{album_key}/thumb/1", "tracks": 3})
        for n in range(3):
            rk = str(1000 + len(tracks))
            tracks.append({"ratingKey": rk, "title": f"Tone {len(tracks) + 1} ({220 + 55 * len(tracks)} Hz)", "artist": artist,
                           "album": albums[-1]["title"], "albumKey": album_key, "artistKey": artist_key,
                           "duration": SONG_SECONDS * 1000, "track": n + 1, "disc": 1, "year": albums[-1]["year"],
                           "file": f"/music/{rk}.mp3"})
PLAYLISTS = [{"id": "p1", "title": "Odd Ones", "count": 0, "smart": False, "thumb": "/x/p1", "summary": "Every other tone."},
             {"id": "p2", "title": "All of Them", "count": 0, "smart": True, "thumb": "/x/p2", "summary": None}]
PLAYLIST_TRACKS = {"p1": tracks[::2], "p2": tracks}
for p in PLAYLISTS:
    p["count"] = len(PLAYLIST_TRACKS[p["id"]])
MIXES = [{"id": "daily1", "title": "Daily Mix 1", "subtitle": "The Sine Waves and more", "thumb": "/library/metadata/200/thumb/1"},
         {"id": "repeat", "title": "On Repeat", "subtitle": "What you play most", "thumb": "/library/metadata/211/thumb/1"}]
MIX_TRACKS = {"daily1": tracks[:5], "repeat": tracks[6:12]}
VIDEOS = {key: [{"ratingKey": f"v{key}{n}", "title": f"{name} Live {n + 1}", "song": tracks[0]["title"], "variant": "Live",
                 "live": True, "year": 2024, "duration": 12000, "thumb": "x", "container": "mp4", "videoCodec": "h264",
                 "audioCodec": "aac", "resolution": "720", "width": 1280, "height": 720} for n in range(2)]
          for key, name in ARTISTS[:2]}
BOOK_TRACKS = [{"ratingKey": f"abs-{n}-book1", "book": "book1", "start": n * SONG_SECONDS, "duration": SONG_SECONDS * 1000,
                "title": f"Part {n + 1}", "artist": "A. Writer", "album": "The Long Tone"} for n in range(2)]
BOOK = {"id": "book1", "title": "The Long Tone", "author": "A. Writer", "narrator": "A. Reader", "series": None,
        "audio": True, "ebook": None, "duration": 2 * SONG_SECONDS, "at": 30, "progress": 0.62, "ebookProgress": 0,
        "finished": False}
timelines = []

# A stand-in for StormAmp's visualiser-only page: it draws what it was last told, so a picture shows it works.
VIZ_PAGE = """<!doctype html><html><head><meta charset="utf-8"><title>Rings</title>
<style>html,body{margin:0;height:100%;background:#061018;overflow:hidden;color:#9fe;font:28px sans-serif}
canvas{position:fixed;inset:0;width:100%;height:100%}#t{position:fixed;left:24px;top:20px}</style></head>
<body><canvas id="c"></canvas><div id="t">waiting to be told</div><script>
const styles=['Rings','Bloom','Tunnel'];let at=0,told=null,when=0;
const themes={xmas:false,halo:true},shapes={star:true,heart:false};
function page(id){
 if(id==='theme')return{id:'theme',title:'Theme',parent:'',rows:[{id:'',label:'A heading can be a whole sentence, long enough that it has to wrap onto a second line of the menu.',kind:'heading'},{kind:'line'},{id:'h:games',label:'Games',kind:'heading'},
  {id:'t:halo',label:'Halo',kind:'check',on:themes.halo},{id:'t:xmas',label:'Christmas',kind:'check',on:themes.xmas,off:true,note:'Off'}]};
 if(id==='more:Bloom')return{id:id,title:'Bloom',parent:'',rows:[{id:'p:star',label:'Star',kind:'check',on:shapes.star,show:true},{id:'p:heart',label:'Heart',kind:'check',on:shapes.heart,show:true}].concat(Array.from({length:300},(x,i)=>({id:'p:n'+i,label:'Shape number '+i+' with a fairly long name to fill the answer',kind:'check',show:true})))};
 return{id:'',title:'Visualiser',rows:styles.map((s,i)=>({id:s==='Bloom'?'more:Bloom':'s:'+i,label:s,kind:'pick',on:i===at,more:s==='Bloom'}))
  .concat([{id:'theme',label:'Theme',kind:'more'}])};}
window.stormViz={set(s){told=s;when=performance.now()},next(){at=(at+1)%styles.length;document.title=styles[at]},
 prev(){at=(at+styles.length-1)%styles.length;document.title=styles[at]},
 menu(id){return page(id||'')},show(id){document.title='Showing '+id.slice(2);return page('more:Bloom')},
 pick(id){if(id.startsWith('s:')){at=+id.slice(2);document.title=styles[at];return page('')}
  if(id==='more:Bloom'){at=1;document.title=styles[at];return page('')}
  if(id.startsWith('t:')){themes[id.slice(2)]=!themes[id.slice(2)];return page('theme')}
  if(id.startsWith('p:')){shapes[id.slice(2)]=!shapes[id.slice(2)];return page('more:Bloom')}}};
const c=document.getElementById('c'),g=c.getContext('2d');
function draw(now){c.width=innerWidth;c.height=innerHeight;g.clearRect(0,0,c.width,c.height);
 if(told){const pos=told.positionMs+(told.playing?now-when:0);
  document.getElementById('t').textContent=styles[at]+' | '+told.title+' | rk '+told.rk+' | '+(pos/1000).toFixed(1)+'s | '+(told.playing?'playing':'paused')+' | '+innerWidth+'x'+innerHeight;
  for(let i=0;i<8;i++){g.strokeStyle=['#4fd','#f6c','#fd4'][at];g.lineWidth=6;g.beginPath();
   g.arc(c.width/2,c.height/2,40+i*45+30*Math.abs(Math.sin(pos/500+i/2)),0,7);g.stroke()}}
 requestAnimationFrame(draw)}
requestAnimationFrame(draw);
</script></body></html>"""


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", *args], check=True)


def song(key):
    path = os.path.join(WORK, f"song-{key}.mp3")
    if not os.path.exists(path):
        n = int(re.sub(r"\D", "", key) or 0) % 100
        # A tone that pulses twice a second, so the bars have something to move to.
        ffmpeg("-f", "lavfi", "-i", f"sine=frequency={220 + 55 * (n % 16)}:duration={SONG_SECONDS}",
               "-af", "tremolo=f=2:d=0.9", "-b:a", "128k", path)
    return path


def video():
    path = os.path.join(WORK, "video.mp4")
    if not os.path.exists(path):
        ffmpeg("-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=30:duration=12", "-f", "lavfi", "-i",
               "sine=frequency=440:duration=12", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
               "-movflags", "+faststart", path)
    return path


def cover(name, text):
    path = os.path.join(WORK, f"cover-{re.sub(r'[^a-zA-Z0-9]', '_', name)}.png")
    if not os.path.exists(path):
        colour = COLOURS[sum(map(ord, name)) % len(COLOURS)]
        ffmpeg("-f", "lavfi", "-i", f"color=c={colour}:s=480x480,drawgrid=w=120:h=120:t=4:c=white@0.25", "-frames:v", "1", path)
    return path


def levels(start, seconds):
    """Fifty frames a second of 64 bytes: a hump that sweeps the pitches and pulses twice a second."""
    out = bytearray()
    for frame in range(int(seconds * 50)):
        t = start + frame / 50
        beat = 0.35 + 0.65 * abs(math.sin(t * math.pi * 2))
        peak = 32 + 28 * math.sin(t * 0.9)
        for band in range(64):
            out.append(int(255 * beat * math.exp(-((band - peak) ** 2) / 90)))
    return bytes(out)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def send(self, body, kind="application/json", status=200):
        data = body if isinstance(body, bytes) else (body if isinstance(body, str) else json.dumps(body)).encode()
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def file(self, path, kind):
        size = os.path.getsize(path)
        start, end = 0, size - 1
        ranged = re.match(r"bytes=(\d*)-(\d*)", self.headers.get("Range") or "")
        if ranged:
            if ranged.group(1):
                start = int(ranged.group(1))
                if ranged.group(2):
                    end = min(int(ranged.group(2)), size - 1)
            elif ranged.group(2):
                start = max(0, size - int(ranged.group(2)))
        self.send_response(206 if ranged else 200)
        self.send_header("Content-Type", kind)
        self.send_header("Accept-Ranges", "bytes")
        if ranged:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        with open(path, "rb") as f:
            f.seek(start)
            try:
                self.wfile.write(f.read(end - start + 1))
            except (BrokenPipeError, ConnectionError):
                pass

    def signed_in(self):
        return COOKIE in (self.headers.get("Cookie") or "")

    def do_GET(self):
        url = urlparse(self.path)
        path, q = unquote(url.path), {k: v[0] for k, v in parse_qs(url.query).items()}
        if path == "/api/find":
            return self.send({"app": "StormAmp", "web": None})
        if path == "/api/session":
            on = self.signed_in()
            return self.send({"authRequired": True, "loggedIn": on, "plex": {"id": "fake-plex" if on else None}})
        if path == "/timelines":  # (for tests: what StormLight has reported)
            return self.send(timelines)
        if not self.signed_in():
            return self.send({"error": "Please log in"}, status=401)
        print("GET", self.path, flush=True)
        if path == "/viz.html":
            return self.send(VIZ_PAGE, "text/html; charset=utf-8")
        m = re.match(r"/api/browse/artist/(\w+)$", path)
        if path == "/api/browse/artists":
            return self.send([{"key": k, "title": t, "thumb": f"/library/metadata/{k}/thumb/1", "albums": 2} for k, t in ARTISTS])
        if m:
            name = dict(ARTISTS).get(m.group(1))
            if not name:
                return self.send({"error": "No such artist"}, status=404)
            mine = [a for a in albums if a["artistKey"] == m.group(1)]
            return self.send({"artist": {"key": m.group(1), "title": name, "thumb": f"/library/metadata/{m.group(1)}/thumb/1"},
                              "sections": [{"name": "Albums", "albums": mine[:1]}, {"name": "Singles & EPs", "albums": mine[1:]}]})
        m = re.match(r"/api/browse/album/(\w+)$", path)
        if m:
            album = next((a for a in albums if a["key"] == m.group(1)), None)
            if not album:
                return self.send({"error": "No such album"}, status=404)
            return self.send({"album": {**album, "duration": 3 * SONG_SECONDS * 1000},
                              "tracks": [t for t in tracks if t["albumKey"] == m.group(1)]})
        if path == "/api/browse/search":
            word = q.get("q", "").lower()
            return self.send({"artists": [{"key": k, "title": t, "thumb": None, "albums": 2} for k, t in ARTISTS if word in t.lower()],
                              "albums": [a for a in albums if word in a["title"].lower()],
                              "tracks": [t for t in tracks if word in t["title"].lower()], "totals": [0, 0, 0], "ignored": []})
        if path == "/api/playlists":
            return self.send(PLAYLISTS)
        m = re.match(r"/api/playlists/(\w+)$", path)
        if m and m.group(1) in PLAYLIST_TRACKS:
            items = [{**t, "itemId": i} for i, t in enumerate(PLAYLIST_TRACKS[m.group(1)])]
            items.insert(1, {"ratingKey": "", "title": "Not in the library", "artist": "Someone", "album": "", "extOnly": True})
            return self.send({"playlist": next(p for p in PLAYLISTS if p["id"] == m.group(1)), "items": items})
        if path == "/api/foryou":
            return self.send({"basis": "you", "mixes": MIXES, "years": [2026]})
        if path == "/api/foryou/mix" and q.get("id") in MIX_TRACKS:
            return self.send({"mix": next(x for x in MIXES if x["id"] == q["id"]), "tracks": MIX_TRACKS[q["id"]]})
        if path == "/api/videos/all":
            every = [{**v, "thumb": True, "artistKey": k, "artist": dict(ARTISTS)[k]} for k, vs in VIDEOS.items() for v in vs]
            start, limit = int(q.get("offset", 0)), max(1, min(int(q.get("limit", 1000)), 2000))
            return self.send({"ready": True, "missing": 0, "total": len(every), "offset": start,
                              "next": start + limit if start + limit < len(every) else None, "videos": every[start:start + limit]})
        m = re.match(r"/api/videos/(\w+)$", path)
        if m:
            mine = VIDEOS.get(m.group(1), [])
            first = next((t["ratingKey"] for t in tracks if t["artistKey"] == m.group(1)), None)
            return self.send({"videos": mine, "tracks": {first: [v["ratingKey"] for v in mine]} if mine and first else {}})
        m = re.match(r"/api/video/(\w+)/(\w+)(/thumb)?$", path)
        if m:
            if m.group(3):
                return self.file(cover("video" + m.group(2), "video"), "image/png")
            return self.file(video(), "video/mp4")
        if path == "/api/thumb":
            return self.file(cover(q.get("a") or q.get("u") or q.get("p") or "none", ""), "image/png")
        m = re.match(r"/api/stream/([\w-]+)$", path)
        if m:
            return self.file(song(m.group(1)), "audio/mpeg")
        m = re.match(r"/api/vizlevels/(\w+)$", path)
        if m:
            return self.send(levels(float(q.get("from", 0)), float(q.get("len", 20))), "application/octet-stream")
        if path == "/api/books":
            return self.send({"on": True, "url": True, "allowed": True, "owner": False, "user": "test", "audible": False})
        if path == "/api/books/home":
            return self.send({"user": "test", "admin": False, "libraries": [{"id": "lib1", "name": "Books"}], "going": [BOOK]})
        if path.startswith("/api/books/library/"):
            return self.send({"total": 1, "per": 50, "books": [BOOK] if q.get("page", "0") == "0" else []})
        if path == "/api/books/item/book1":
            return self.send({**BOOK, "description": "<p>Two long tones, read aloud.</p>", "year": 2025,
                              "chapters": [{"title": "One", "start": 0}, {"title": "Two", "start": 20}, {"title": "Three", "start": 40}],
                              "tracks": BOOK_TRACKS})
        self.send({"error": "Not found"}, status=404)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        if self.path in ("/api/stormlight/signin", "/api/marquee/signin"):
            return self.send({"loggedIn": True, "cookie": COOKIE + "; Path=/; HttpOnly"})
        if not self.signed_in():
            return self.send({"error": "Please log in"}, status=401)
        if self.headers.get("X-PPE") != "1":
            return self.send({"error": "Missing X-PPE"}, status=403)
        if self.path == "/api/timeline":
            timelines.append(json.loads(body or b"{}"))
            print("timeline", body.decode(), flush=True)
        elif self.path.startswith("/api/books/finished/"):
            print("finished", self.path, body.decode(), flush=True)
        self.send({})


os.makedirs(WORK, exist_ok=True)
print(f"stand-in StormAmp on http://{BIND}:{PORT}", flush=True)
ThreadingHTTPServer((BIND, PORT), Handler).serve_forever()
