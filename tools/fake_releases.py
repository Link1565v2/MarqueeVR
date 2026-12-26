"""A stand-in for GitHub's releases, for testing updates without publishing one.

Usage: python fake_releases.py <folder of release files> <version> [port] [--bad]

Offers the folder's StormLight-*-<version> files as release <version>. With --bad, the SHA-256 it gives is wrong, so the
app must refuse the download. Point the PC app at it with --updates http://127.0.0.1:<port> (or STORMLIGHT_UPDATES),
and a debug build of the phone app with: adb shell am start -n app.stormlight.phone.debug/app.stormlight.phone.PhoneActivity
--es updates http://10.0.2.2:<port>
"""

import hashlib
import json
import pathlib
import shutil
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BAD = "--bad" in sys.argv
ARGS = [a for a in sys.argv[1:] if a != "--bad"]
FOLDER, VERSION = pathlib.Path(ARGS[0]).resolve(), ARGS[1]
PORT = int(ARGS[2]) if len(ARGS) > 2 else 8798


def sha256(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


FILES = {p.name: p for p in FOLDER.glob(f"StormLight-*-{VERSION}.*") if p.is_file()}
LATEST = json.dumps({
    "tag_name": f"v{VERSION}", "draft": False, "prerelease": False,
    "assets": [
        {"name": name, "state": "uploaded", "size": path.stat().st_size,
         "digest": "sha256:" + ("0" * 64 if BAD else sha256(path))}
        for name, path in FILES.items()
    ],
}).encode()


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        print(self.path, dict(self.headers), flush=True)
        if self.path == "/latest":
            self.reply(200, len(LATEST))
            self.wfile.write(LATEST)
        elif self.path.startswith(f"/download/v{VERSION}/") and self.path.rsplit("/", 1)[1] in FILES:
            path = FILES[self.path.rsplit("/", 1)[1]]
            self.reply(200, path.stat().st_size)
            with path.open("rb") as file:
                shutil.copyfileobj(file, self.wfile, 1 << 20)
        else:
            self.reply(404, 0)

    def reply(self, status, length):
        self.send_response(status)
        self.send_header("Content-Length", str(length))
        self.end_headers()

    def log_message(self, *args):
        pass


print(f"Offering {VERSION} on port {PORT}: {', '.join(FILES) or 'no files'}", flush=True)
ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
