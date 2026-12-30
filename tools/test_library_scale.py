"""Host-only fixtures for the scale and concurrent UI gates."""
import unittest

from probe_direct_android import validate_joint
from run_reliability import summarize


def sample(search, row):
    return dict(search_us=[999999] + [10000] * 22 + [search, 999999],
                launch_to_row_us=row, cold_total_ms=500, frames=50,
                frame_p95_us=17000, frame_p99_us=23000, resume_to_row_us=200000,
                samples={key: {"pss_kib": 102400} for key in
                         ["cycle5", "cycle30"] + ["scroll" + str(n) for n in range(3, 25, 3)]})


class LibraryGateTest(unittest.TestCase):
    def test_boundaries(self):
        gate = summarize([sample(150000, 2000000)])
        self.assertFalse(gate["observed_p95_over_target"])
        self.assertFalse(gate["observed_row_over_target"])
        self.assertEqual(gate["runs"][0]["warm_search_p95_ms"], 150)
        self.assertEqual(gate["runs"][0]["first_search_ms"], 999.999)

    def test_outlier_round_is_not_hidden_by_median_or_rounding(self):
        group = [sample(100000, 1700000)] * 2 + [sample(150001, 2000001)]
        gate = summarize(group)
        self.assertTrue(gate["observed_p95_over_target"])
        self.assertTrue(gate["observed_row_over_target"])
        self.assertEqual(gate["metrics"]["warm_search_p95_ms"]["median"], 100)

    def test_partial_run(self):
        rec = sample(150000, 2000000)
        rec["search_us"].pop()
        with self.assertRaises(RuntimeError):
            summarize([rec])

    def test_must_overlap_and_cover_the_whole_session(self):
        ok = "JOINT_UI rows=10000 queries=51 active=20 covers=51 returns=10 active_returns=2"
        validate_joint(ok, 10000, 20)
        for bad in ["", ok + "\n" + ok, ok.replace("10000", "50000"), ok.replace("active=20", "active=0"),
                    ok.replace("covers=51", "covers=0"), ok.replace("returns=10", "returns=9"),
                    ok.replace("active_returns=2", "active_returns=0"), ok.replace("queries=51", "queries=5")]:
            with self.subTest(bad=bad), self.assertRaises(SystemExit):
                validate_joint(bad, 10000, 20)
