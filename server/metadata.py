"""Optional loopback MusicBrainz candidate service. Python 3.11+, standard library."""
import json
import os
import re
import threading
import time
from collections import OrderedDict
from difflib import SequenceMatcher
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlencode
from urllib.request import Request, urlopen


def validate(payload):
    if not isinstance(payload, dict) or payload.keys() - {"title", "artist", "album", "durationMs"}:
        raise ValueError()
    parts = []
    for key in ("title", "artist", "album"):
        text = payload.get(key, "")
        if not isinstance(text, str) or len(text) > 180 or any(
            ord(c) < 32 or c in '/\\' for c in text
        ) or '://' in text:
            raise ValueError()
        parts.append(text.strip())
    length = payload.get("durationMs", 0)
    if not parts[0] or type(length) is not int or not 0 <= length <= 86400000:
        raise ValueError()
    return (*parts, length)


def search(key):
    contact = os.environ.get("MB_CONTACT", "")
    if not contact:
        raise OSError("MB_CONTACT missing")
    fields = ("recording", "artist", "release")
    query = " AND ".join(f'{field}:"{value.replace(chr(34), " ")}"'
                         for field, value in zip(fields, key) if value)
    url = "https://musicbrainz.org/ws/2/recording/?" + urlencode(
        {"query": query, "fmt": "json", "limit": 8})
    req = Request(url, headers={"User-Agent": f"Chengyin/1.2.4 ({contact})"})
    with urlopen(req, timeout=4) as response:
        return json.loads(response.read(1024 * 1024))["recordings"]


def rank(key, row):
    title = row.get("title", "")
    artist = "".join(c.get("name", "") + c.get("joinphrase", "")
                     for c in row.get("artist-credit", []))
    albums = [r.get("title", "") for r in row.get("releases", [])]
    def similarity(a, b):
        return SequenceMatcher(None, a.casefold(), b.casefold()).ratio()
    album = max(albums, key=lambda a: similarity(a, key[2]), default="")
    points = [(5, similarity(key[0], title))]
    if key[1]:
        points.append((3, similarity(key[1], artist)))
    if key[2]:
        points.append((1, similarity(key[2], album)))
    if key[3]:
        points.append((2, max(0, 1 - abs((row.get("length") or 0) - key[3])/10000)))
    score = round(100 * sum(w*x for w, x in points) / sum(w for w, _ in points))
    versions = r"\b(?:live|studio|remaster(?:ed)?|acoustic|remix|demo)\b|现场|伴奏|重制"
    def edition(t, a):
        return set(re.findall(versions, (t + " " + a).casefold()))
    if edition(title, album) != edition(key[0], key[2]) or (not key[2] and len(set(albums))>1):
        score = min(75,score)
    return dict(title=title, artist=artist, album=album, mbid=row["id"], durationMs=row.get("length") or 0,
                confidence=score, source="MusicBrainz")


class Busy(Exception):
    pass


class Catalog:
    def __init__(self, provider=search):
        self.provider = provider
        self.cache = OrderedDict()
        self.lock = threading.Lock()
        self.next_call = 0

    def lookup(self, payload):
        key = validate(payload)
        with self.lock:
            now = time.monotonic()
            if key in self.cache and self.cache[key][0] > now:
                return self.cache[key][1]
            if now < self.next_call:
                raise Busy()
            self.next_call = now + 1.1
        rows = sorted((rank(key, row) for row in self.provider(key)),
                      key=lambda r: -r["confidence"])[:5]
        with self.lock:
            self.cache[key] = (now + 600, rows)
            if len(self.cache) > 128:
                self.cache.popitem(last=False)
        return rows


class Handler(BaseHTTPRequestHandler):
    catalog = Catalog()

    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.path != "/v1/candidates":
            return self.reply(404, [])
        try:
            self.connection.settimeout(5)
            size = int(self.headers.get("Content-Length", "0"))
            if not 1 <= size <= 4096 or self.headers.get_content_type() != "application/json":
                raise ValueError()
            data = json.loads(self.rfile.read(size))
            self.reply(200, self.catalog.lookup(data))
        except Busy:
            self.reply(429, [])
        except ValueError:
            self.reply(400, [])
        except (OSError, KeyError, TypeError, AttributeError):
            self.reply(503, [])

    def reply(self, status, rows):
        data = json.dumps({"candidates": rows}).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", 8792), Handler).serve_forever()
