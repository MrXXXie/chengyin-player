import json
import threading
import unittest
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
from metadata import Catalog, Handler, rank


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
