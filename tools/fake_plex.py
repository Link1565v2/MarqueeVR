"""A stand-in for plex.tv and a Plex server, for testing without a real account.

Usage: python fake_plex.py <work folder> [port] [--home]

With --home the account has a Plex Home of three, each with their own libraries, progress and tokens:
Tester (the account itself, PIN 1234: everything), Alex (PIN 4321: TV Shows only) and Robin (a restricted
managed user with no PIN: a few films only). As with the real ones, a person's own token is good at plex.tv
and another one at the server, and neither is good at the other place.

Needs ffmpeg. Test films are generated into the work folder on first run. Every request is logged,
and requests that should carry a token but don't are refused, just like the real thing.
"""

import colorsys
import json
import pathlib
import re
import struct
import subprocess
import sys
import time
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

HOME = "--home" in sys.argv
ARGS = [a for a in sys.argv[1:] if a != "--home"]
WORK = pathlib.Path(ARGS[0]).resolve()
PORT = int(ARGS[1]) if len(ARGS) > 1 else 8799
TOKEN, SERVER_ID, SECONDS = "test-token", "fake-server", 90
pin_polls = 0
selected = {}


class Person:
    """Someone in the Plex Home. [libraries] and [films] are what they may see; None is everything."""

    def __init__(self, id, name, pin=None, restricted=False, libraries=None, films=None):
        self.id, self.name, self.pin, self.restricted, self.libraries, self.films = id, name, pin, restricted, libraries, films
        self.uuid = f"{name.lower()}-uuid"
        main = id == 1
        self.account_token = TOKEN if main else f"{name.lower()}-account-token"
        self.server_token = TOKEN if main else f"{name.lower()}-server-token"
        self.progress, self.watched = {}, set()

    def may_see(self, key):
        number = int(key)
        library = "2" if number in (800, 801) or 900 < number < 910 else "3" if number in (700, 750) or number > 9000 else "1"
        return (self.libraries is None or library in self.libraries) and (self.films is None or library != "1" or number in self.films)

    def listed(self):
        return {"id": self.id, "uuid": self.uuid, "title": self.name, "username": None if self.restricted else self.name,
                "friendlyName": None, "thumb": f"http://localhost:{PORT}/users/{self.uuid}/avatar", "restricted": self.restricted,
                "admin": self.id == 1, "guest": False, "protected": self.pin is not None}


MAIN = Person(1, "Tester", pin="1234" if HOME else None)
PEOPLE = [MAIN] + ([Person(2, "Alex", pin="4321", libraries={"2"}),
                    Person(3, "Robin", restricted=True, libraries={"1"}, films={1, 2, *range(10, 16)})] if HOME else [])

SUBTITLES = "".join(
    f"{i + 1}\n00:{i * 5 // 60:02}:{i * 5 % 60:02},000 --> 00:{(i * 5 + 4) // 60:02}:{(i * 5 + 4) % 60:02},000\n"
    f"Subtitle line {i + 1}\n\n"
    for i in range(SECONDS // 5)
)


def make_media():
    WORK.mkdir(parents=True, exist_ok=True)
    (WORK / "sub.srt").write_text(SUBTITLES)

    def run(output, *args):
        if not (WORK / output).exists():
            print("generating", output, flush=True)
            subprocess.run(["ffmpeg", "-v", "error", "-y", *args, output], cwd=WORK, check=True)

    video = ["-f", "lavfi", "-i", f"testsrc2=size=1280x720:rate=24:duration={SECONDS}"]
    tones = [x for f in (330, 550) for x in ("-f", "lavfi", "-i", f"sine=frequency={f}:duration={SECONDS}")]
    h264 = ["-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-g", "48"]
    run("direct.mkv", *video, *tones, "-i", "sub.srt", "-map", "0", "-map", "1", "-map", "2", "-map", "3",
        *h264, "-c:a", "aac", "-c:s", "srt")
    run("dolby.mkv", *video, *tones[:4], *h264, "-c:a", "truehd", "-strict", "-2")
    run("hls.m3u8", "-i", "dolby.mkv", "-c:v", "copy", "-c:a", "aac", "-ac", "2", "-f", "hls",
        "-hls_time", "4", "-hls_playlist_type", "vod", "-hls_segment_filename", "seg%03d.ts")
    # The shape and sound of a typical film.
    run("wide.mkv", "-f", "lavfi", "-i", f"testsrc2=size=1920x800:rate=24000/1001:duration={SECONDS}", *tones[:4],
        "-filter_complex", "[0]noise=alls=12:allf=t[v];[1]pan=5.1|FL=0.2*c0|FR=0.2*c0|FC=0.5*c0|LFE=0.1*c0|BL=0.1*c0|BR=0.1*c0[a]",
        "-map", "[v]", "-map", "[a]", *h264, "-b:v", "12M", "-c:a", "aac", "-b:a", "384k")
    run("sbs.mp4", *video, *tones[:4], "-filter_complex", "[0:v]scale=640:720,split[a][b];[a][b]hstack",
        *h264, "-c:a", "aac")
    # A phone video: upright, with an edit list that starts between key frames, as some phones write.
    run("phonefull.mp4", "-f", "lavfi", "-i", f"testsrc2=size=720x1280:rate=30:duration={SECONDS}", *tones[:4],
        "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-g", "150", "-c:a", "aac")
    # Photos: upright, wide, small, one the size cameras take, and one only the server can read.
    for n, size in enumerate(("1200x1600", "3000x1000", "320x240", "6000x4000", "1600x1200"), 1):
        run(f"photo{n}.jpg", "-f", "lavfi", "-i", f"testsrc2=size={size}:rate=1", "-vf", f"hue=h={n * 60}", "-frames:v", "1", "-update", "1", "-q:v", "3")
    run("phone.mp4", "-i", "phonefull.mp4", "-ss", "2.3", "-copyinkf", "-c", "copy")


def streams(key, kind):
    audio = {
        "direct": [(2, "aac", "English (AAC Stereo)"), (3, "aac", "Commentary (AAC Stereo)")],
        "dolby": [(2, "truehd", "English (TrueHD)")],
        "sbs": [(2, "aac", "English (AAC)")],
        "wide": [(2, "aac", "English (AAC 5.1)")],
        "phone": [(2, "aac", "AAC Stereo")],
    }[kind]
    chosen = selected.get(key, {"audio": 2, "sub": 0})
    result = [{"id": 1, "streamType": 1, "index": 0, "codec": "h264", "bitDepth": 8,
               "width": {"wide": 1920, "phone": 720}.get(kind, 1280), "height": {"wide": 800, "phone": 1280}.get(kind, 720)}]
    for sid, codec, title in audio:
        result.append({"id": sid, "streamType": 2, "index": sid - 1, "codec": codec, "channels": 6 if kind == "wide" else 2,
                       "displayTitle": title, "selected": sid == chosen["audio"]})
    if kind == "direct":
        result.append({"id": 4, "streamType": 3, "index": 3, "codec": "srt", "displayTitle": "English (SRT)",
                       "selected": chosen["sub"] == 4})
        result.append({"id": 5, "streamType": 3, "codec": "srt", "key": "/library/streams/5",
                       "displayTitle": "English (external file)", "selected": chosen["sub"] == 5})
    return result


def item(who, key, title, kind=None, **extra):
    out = {"ratingKey": key, "type": "movie", "title": title, "year": 2000 + int(key) % 25,
           "summary": f"{title} is a generated test film used to check the app.", "contentRating": "PG",
           "rating": 7.5, "duration": SECONDS * 1000, "thumb": f"/thumb/{key}", "art": f"/art/{key}", **extra}
    if kind:
        name = {"direct": "direct.mkv", "dolby": "dolby.mkv", "sbs": "sbs.mp4", "wide": "wide.mkv", "phone": "phone.mp4"}[kind]
        label = "Test.3D.HSBS.mp4" if kind == "sbs" else name
        out["Media"] = [{"id": 1, "container": name[-3:], "width": 1280, "height": 720, "bitrate": 30000 if kind == "dolby" else 3000,
                         "videoResolution": "720",
                         "Part": [{"id": int(key), "key": f"/library/parts/{key}/1/{name}", "file": f"/films/{label}",
                                   "container": name[-3:], "Stream": streams(key, kind)}]}]
    if key in who.progress:
        out["viewOffset"] = who.progress[key]
    if key in who.watched:
        out["viewCount"] = 1
    return out


def catalogue(who):
    films = [item(who, "1", "Direct Play", "direct", Marker=[{"type": "intro", "startTimeOffset": 0, "endTimeOffset": 20000}]),
             item(who, "2", "Dolby Sound", "dolby"), item(who, "3", "Side By Side", "sbs")]
    return films + [item(who, str(i), f"Library Film {i}", "direct" if i < 100 else "wide") for i in range(10, 160)]


def episode(who, n):
    return item(who, f"90{n}", f"Episode {n}", "direct", type="episode", index=n, parentIndex=1, grandparentTitle="Test Show",
                parentRatingKey="801", grandparentRatingKey="800")


SHOW = item(MAIN, "800", "Test Show", type="show", leafCount=3, viewedLeafCount=0)
PHONE = item(MAIN, "700", "Phone Video", "phone", type="clip", librarySectionID=3)
ALBUM = {"ratingKey": "750", "key": "/library/metadata/750/children", "type": "photo", "title": "Holiday", "composite": "/thumb/750", "librarySectionID": 3}


def photo(n):
    kind = "heic" if n % 5 == 0 else "jpg"
    return {"ratingKey": str(9000 + n), "key": f"/library/metadata/{9000 + n}", "type": "photo", "title": f"Photo {n}", "librarySectionID": 3,
            "originallyAvailableAt": f"2024-05-{n % 28 + 1:02}", "thumb": f"/thumb/{9000 + n}",
            "Media": [{"id": n, "container": kind, "width": 100, "height": 100,
                       "Part": [{"id": 9000 + n, "key": f"/library/parts/{9000 + n}/1/photo{(n - 1) % 5 + 1}.{kind}", "file": f"/photos/IMG_{n}.{kind}", "container": kind}]}]}


PHOTOS = [photo(n) for n in range(1, 151)]
SEASON = item(MAIN, "801", "Season 1", type="season", index=1, parentTitle="Test Show", leafCount=3)


def poster(key, width=32, height=48):
    r, g, b = (int(c * 255) for c in colorsys.hsv_to_rgb(int(key) * 0.137 % 1, 0.55, 0.6))
    rows = b"".join(b"\0" + bytes(int(c * (1 - y / height * 0.7)) for c in (r, g, b)) * width for y in range(height))

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def reply(self, body, kind="application/json", status=200, headers=()):
        if not isinstance(body, bytes):
            body = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for name, value in headers:
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def container(self, **fields):
        self.reply({"MediaContainer": {"size": len(fields.get("Metadata", [])), **fields}})

    def file(self, name):
        path = WORK / name
        size = path.stat().st_size
        start, end, status, headers = 0, size - 1, 200, [("Accept-Ranges", "bytes")]
        match = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if match:
            start, end = int(match[1]), int(match[2] or size - 1)
            status = 206
            headers.append(("Content-Range", f"bytes {start}-{end}/{size}"))
        self.send_response(status)
        self.send_header("Content-Length", str(end - start + 1))
        for name, value in headers:
            self.send_header(name, value)
        self.end_headers()
        try:
            with path.open("rb") as f:
                f.seek(start)
                left = end - start + 1
                while left > 0 and (data := f.read(min(left, 1 << 18))):
                    self.wfile.write(data)
                    left -= len(data)
        except OSError:
            self.close_connection = True

    def route(self):
        global pin_polls
        url = urlparse(self.path)
        path, q = url.path, {k: v[0] for k, v in parse_qs(url.query).items()}
        if not path.startswith(("/photo", "/identity")):
            shown = {k: v for k, v in q.items() if k in ("state", "time", "subtitles", "offset", "audioStreamID",
                                                        "subtitleStreamID", "query", "X-Plex-Container-Start")}
            print(time.strftime("%H:%M:%S"), self.command, path, shown or "", flush=True)

        if path == "/api/v2/pins":
            pin_polls = 0
            return self.reply({"id": 1, "code": "T3ST", "expiresIn": 900, "authToken": None}, status=201)
        if path.startswith("/api/v2/pins/"):
            pin_polls += 1
            return self.reply({"id": 1, "code": "T3ST", "authToken": TOKEN if pin_polls > 4 else None})
        if path == "/identity":
            return self.container(machineIdentifier=SERVER_ID)
        token = self.headers.get("X-Plex-Token")
        if path.startswith("/users/"):
            # (a picture of someone: anyone may have it, and no sign-in should come with the request)
            if token:
                print("  LEAK: a sign-in was sent for a picture on plex.tv", flush=True)
            return self.reply(poster(next(p.id for p in PEOPLE if p.uuid in path), 64, 64), "image/png")
        tv = path.startswith("/api/")
        who = next((p for p in PEOPLE if token == (p.account_token if tv else p.server_token)), None)
        if who is None:
            print("  refused: no token", flush=True)
            return self.reply({"errors": [{"code": 1001, "message": "User could not be authenticated", "status": 401}]}, status=401)
        if HOME and not path.startswith("/photo"):
            print("  as", who.name, flush=True)
        if path == "/api/v2/user":
            return self.reply({"id": who.id, "uuid": who.uuid, "username": "" if who.restricted else who.name, "title": who.name})
        if path == "/api/v2/home/users":
            return self.reply({"id": 1, "name": "Test Home", "users": [p.listed() for p in PEOPLE]})
        if match := re.fullmatch(r"/api/v2/home/users/([\w-]+)/switch", path):
            other = next((p for p in PEOPLE if match[1] in (p.uuid, str(p.id))), None)
            if self.command != "POST" or other is None:
                return self.reply({"errors": [{"code": 1002, "message": "Not found", "status": 404}]}, status=404)
            if other.pin is not None and q.get("pin") != other.pin:
                print("  wrong PIN", flush=True)
                return self.reply({"errors": [{"code": 1041, "message": "Invalid PIN", "status": 403}]}, status=403)
            return self.reply({"id": other.id, "uuid": other.uuid, "title": other.name, "authToken": other.account_token}, status=201)
        if "/shared_servers" in path and who is not MAIN:
            return self.reply(b"", status=403)
        if path == f"/api/servers/{SERVER_ID}/shared_servers":
            # Who the test server is shared with. Alex's token is the test account's own, so a second
            # copy of the app signed in as the tester counts as Alex.
            return self.reply(b'<?xml version="1.0" encoding="UTF-8"?>\n<MediaContainer friendlyName="myPlex">'
                              b'<SharedServer id="11" username="Alex" email="alex@example.com" userID="7" accessToken="' + TOKEN.encode() + b'" name="Test Server"/>'
                              b'<SharedServer id="12" username="Sam" email="sam@example.com" userID="8" accessToken="sams-token" name="Test Server"/>'
                              b'</MediaContainer>', kind="application/xml")
        if path == "/api/v2/resources":
            return self.reply([{"name": "Test Server", "provides": "server", "clientIdentifier": SERVER_ID, "accessToken": who.server_token, "owned": who is MAIN,
                                "connections": [{"uri": f"http://{self.headers['Host']}", "local": True, "address": ""}]}])

        def seen(items):
            return [i for i in items if who.may_see(i["ratingKey"])]

        progress, watched, films = who.progress, who.watched, seen(catalogue(who))
        everything = {i["ratingKey"]: i for i in seen([*films, SHOW, SEASON, *(episode(who, n) for n in (1, 2, 3)), PHONE, ALBUM, *PHOTOS])}
        # Whatever they ask for by its number, they get only what they may see.
        asked = re.match(r"/library/(?:metadata|parts)/(\d+)", path) or re.match(r"/(?:thumb|art)/(\d+)", q.get("url", ""))
        if asked and not who.may_see(asked[1]):
            print("  refused: not for", who.name, flush=True)
            return self.reply(b"", status=404)
        if path == "/library/sections":
            return self.container(Directory=[d for d in ({"key": "1", "type": "movie", "title": "Films"},
                                                         {"key": "2", "type": "show", "title": "TV Shows"},
                                                         {"key": "3", "type": "photo", "title": "Camera Roll"})
                                             if who.libraries is None or d["key"] in who.libraries])
        if path == "/hubs/continueWatching":
            items = [everything[k] for k in progress if k in everything]
            return self.container(Hub=[{"title": "Continue Watching", "Metadata": items}])
        if path == "/actions/removeFromContinueWatching":
            progress.pop(q["ratingKey"], None)
            return self.reply(b"")
        if path == "/hubs/promoted":
            return self.container(Hub=[{"title": "Recently Added Films", "Metadata": films[:12]},
                                       {"title": "Recently Added TV", "Metadata": seen([SHOW])},
                                       {"title": "Recently Added Photos", "Metadata": seen([PHONE, ALBUM, *PHOTOS[:6]])}])
        if path == "/hubs/search":
            hits = [i for i in everything.values() if q["query"].lower() in i["title"].lower()]
            return self.container(Hub=[{"title": "Results", "Metadata": hits[:30]}])
        if match := re.fullmatch(r"/library/sections/(\d)/all", path):
            items = {"1": films, "2": seen([SHOW]), "3": {"12": [PHONE], "13": PHOTOS, "14": [ALBUM]}[q.get("type", "12")] if match[1] == "3" else None}[match[1]]
            start, size = int(q["X-Plex-Container-Start"]), int(q["X-Plex-Container-Size"])
            return self.container(totalSize=len(items), offset=start, Metadata=items[start:start + size])
        if match := re.fullmatch(r"/library/metadata/(\d+)", path):
            return self.container(Metadata=[everything[match[1]]])
        if re.fullmatch(r"/library/metadata/800/children", path):
            return self.container(Metadata=[SEASON])
        if path == "/library/metadata/750/children":
            return self.container(Metadata=[*PHOTOS[:7], PHONE])
        if path.startswith("/library/metadata/80"):
            return self.container(Metadata=[episode(who, n) for n in (1, 2, 3)])
        if match := re.fullmatch(r"/library/parts/(\d+)", path):
            chosen = selected.setdefault(match[1], {"audio": 2, "sub": 0})
            chosen["audio"] = int(q.get("audioStreamID", chosen["audio"]))
            chosen["sub"] = int(q.get("subtitleStreamID", chosen["sub"]))
            return self.reply(b"")
        if match := re.fullmatch(r"/library/parts/\d+/1/(\w+\.\w+)", path):
            return self.file(match[1])
        if path == "/library/streams/5":
            return self.reply(SUBTITLES.replace("Subtitle", "External").encode(), "text/plain")
        if path == "/photo/:/transcode":
            if "/parts/" in q["url"]:
                print("  made a JPEG of", q["url"], q["width"], flush=True)
                return self.file(q["url"].rsplit("/", 1)[1].split(".")[0] + ".jpg")
            return self.reply(poster(q["url"].rsplit("/", 1)[1]), "image/png")
        if path == "/:/timeline":
            if int(q["time"]) > 1000:
                progress[q["ratingKey"]] = int(q["time"])
            return self.container()
        if path in ("/:/scrobble", "/:/unscrobble"):
            (watched.add if path == "/:/scrobble" else watched.discard)(q["key"])
            return self.reply(b"")
        if path.endswith("/decision"):
            return self.container(generalDecisionCode=1001, transcodeDecisionCode=1001)
        if path.endswith("/start.m3u8"):
            return self.reply((WORK / "hls.m3u8").read_bytes(), "application/vnd.apple.mpegurl")
        if match := re.fullmatch(r"/video/:/transcode/universal/(seg\d+\.ts)", path):
            return self.file(match[1])
        if path.endswith(("/ping", "/stop")):
            return self.reply(b"")
        return self.reply(b"", status=404)

    do_GET = do_POST = do_PUT = do_HEAD = route


make_media()
print(f"ready on port {PORT}", flush=True)
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
