"""Protocol checks independent of APKs, the SDK, and actual elapsed times."""
from collections import Counter
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from p16_pairs import plan
from p16_report import SIZES, collect, stats


class ProtocolTest(unittest.TestCase):
    def test_nearest_rank_never_drops_worst_or_first_warm_value(self):
        for n in (2, 3, 6, 24, 48, 144, 222):
            values = list(range(n, 0, -1))
            result = stats(values)
            self.assertEqual(result["n"], n)
            self.assertEqual(result["max"], n)
            for p in (50, 95, 99):
                q = result[f"p{p}"]
                self.assertLess(sum(x < q for x in values) * 100, n * p)
                self.assertGreaterEqual(sum(x <= q for x in values) * 100, n * p)

    def test_dual_entry_pair_balance(self):
        for n in SIZES:
            runs = list(plan(n, False))
            self.assertEqual(runs, list(plan(n, True))[:len(runs)])
            pairs = 6 if n in (10000, 30000, 50000) else 2
            self.assertEqual(len(runs), 2 * pairs)
            self.assertEqual(Counter(arm for _, arm, _ in runs[::2]), {"A": pairs // 2, "B": pairs // 2})
            for (i, arm, routes), (j, other, same) in zip(runs[::2], runs[1::2]):
                self.assertEqual(i, j)
                self.assertNotEqual(arm, other)
                self.assertCountEqual(routes, ["home", "library"])
                self.assertEqual(routes, same)

    def test_failed_or_interrupted_attempt_counts_and_source_mismatch_rejected(self):
        with TemporaryDirectory() as root:
            n = 10000
            folder = Path(root) / str(n)
            folder.mkdir()
            i, arm, routes = next(plan(n, True))
            manifest = {"rows": n, "attempts": [
                {"key": f"{i}-{arm}-{r}", "status": "FAIL", "code": 1, "revision": "baseline"}
                for r in routes
            ]}
            index = folder / "index.json"
            index.write_text(json.dumps(manifest))
            rejected = collect(Path(root), n)
            self.assertFalse(rejected["complete_and_valid_probes"])
            self.assertEqual(rejected["attempts"], manifest["attempts"])
            home = next(a for a in manifest["attempts"] if a["key"].endswith("-home"))
            home.update(status="PASS")
            del home["code"]
            index.write_text(json.dumps(manifest))
            f = folder / (home["key"] + ".json")
            raw = {"launch_to_row_us": 2000000, "search_us": [3000000] + [150000] * 23 + [2000000]}
            f.write_text(json.dumps({"source": "other", "rounds": [raw]}))
            with self.assertRaises(ValueError):
                collect(Path(root), n)
            f.write_text(json.dumps({"source": "baseline", "rounds": [raw]}))
            partial = collect(Path(root), n)
            self.assertFalse(partial["complete_and_valid_probes"])
            result = partial["summary"]["home-" + arm]
            self.assertEqual(result["row_ge_2s"], 1)
            self.assertEqual(result["warm_round_gt_150ms"], 0)
            self.assertEqual(result["warm_us"]["max"], 2000000)
            self.assertEqual(result["warm_us"]["n"], 24)


if __name__ == "__main__":
    unittest.main()
