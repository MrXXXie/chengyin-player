import io
import json
import threading
import unittest
import unicodedata
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
from metadata import Catalog, Handler, MAX_RESPONSE_BYTES, clean_field, rank


class Sanitization(unittest.TestCase):
    def test_clean_field(self):
        raw = " A\u202e/B\\C\x00\x07\n " + "x" * 300
        out = clean_field(raw)
        self.assertLessEqual(len(out), 180)
        self.assertTrue(out.startswith("A B C"))
        self.assertNotIn("/", out)
        self.assertNotIn("\\", out)
        for ch in out:
            self.assertNotEqual(unicodedata.category(ch), "Cc")
            self.assertFalse(0x202A <= ord(ch) <= 0x202E)
            self.assertFalse(0x2066 <= ord(ch) <= 0x2069)
        self.assertEqual(clean_field(None), "")
        self.assertEqual(clean_field("\u2066\u2069\u0000"), "")

    def test_rank_cleans_remote_fields(self):
        row = dict(id="m1", title="Song\u202e/" + "x" * 200,
                   **{"artist-credit": [{"name": "Art\nist", "joinphrase": "/ "}]},
                   releases=[{"title": "Alb\u0000um\\"}])
        out = rank(("Song", "Artist", "Album", 0), row)
        self.assertTrue(out["title"].startswith("Song x"))
        self.assertLessEqual(len(out["title"]), 180)
        self.assertEqual(out["artist"], "Artist")
        self.assertEqual(out["album"], "Album")

    def test_reply_sanitizes_and_limits(self):
        class Capture(Handler):
            def __init__(self):
                self.wfile = io.BytesIO()
                self.headers_out = []

            def send_response(self, code, message=None):
                self.status = code

            def send_header(self, key, value):
                self.headers_out.append((key, value))

            def end_headers(self):
                pass

        h = Capture()
        h.reply(200, [{"title": "A/B\x00", "artist": "\u202eC", "album": "D\\"}])
        rows = json.loads(h.wfile.getvalue())["candidates"]
        self.assertEqual(rows[0]["title"], "A B")
        self.assertEqual(rows[0]["artist"], "C")
        self.assertEqual(rows[0]["album"], "D")
        h2 = Capture()
        h2.reply(200, [{"title": "A", "mbid": "x" * (MAX_RESPONSE_BYTES + 10)}])
        raw = h2.wfile.getvalue()
        self.assertLessEqual(len(raw), MAX_RESPONSE_BYTES)
        body = json.loads(raw)
        self.assertEqual(body["candidates"], [])
        self.assertIn("error", body)
        self.assertEqual(h2.status, 413)


class LocalIntegration(unittest.TestCase):
    def test_editions(self):
        for version in ("Live", "Remastered", "Studio"):
            row=dict(id="test", title="A", length=72000, releases=[{"title":version}])
            self.assertLess(rank(("A","","",72000),row)["confidence"],90)

    def test_lookup(self):
        requests = []
        def mock(key):
            requests.append(key)
            return [dict(id="1", title="B"), dict(id="2", title="A", length=2000)]
        Handler.catalog = Catalog(mock)
        with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            def post(data, expected):
                conn = HTTPConnection(*server.server_address, timeout=3)
                conn.request("POST","/v1/candidates",json.dumps(data),{"Content-Type":"application/json"})
                r = conn.getresponse()
                self.assertEqual(r.status,expected)
                result=json.loads(r.read())
                conn.close()
                return result["candidates"]
            try:
                data = dict(title="A", durationMs=2000)
                self.assertEqual(post(data,200)[0]["confidence"],100)
                post(data,200)
                self.assertEqual(len(requests),1)
                post({"title":"B"},429)
                for bad in [{"title":"A","path":"file"},{"title":"/Music/file"},{"title":""}]:
                    post(bad,400)
                Handler.catalog = Catalog(lambda _: (_ for _ in ()).throw(TimeoutError()))
                post(data,503)
            finally:
                server.shutdown()


if __name__ == "__main__":
    unittest.main()
