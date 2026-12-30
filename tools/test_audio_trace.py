"""Mutations of the actual AudioTrace v1 contract. No real trace or device required."""
import csv
import io
from pathlib import Path
import re
import unittest

from analyze_audio_trace import analyze, COLUMNS, EVENTS, render

SHA = "a" * 40
CLEAN = dict(position_ms=8500, underruns=0, lost_frames=0, feedback_errors=0, timeouts=0, clips=0)


def trace(*events):
    stream = io.StringIO()
    writer = csv.DictWriter(stream, COLUMNS)
    writer.writeheader()
    for i, event in enumerate(events):
        defaults = dict(seq=i, elapsed_us=i * 5000, epoch_ms=1000 + i * 5, wall_observed_ms=1000 + i * 5,
                        wall_shift_ms=0, source_sha=SHA, schema_version=1, versionCode=31, overwritten=0)
        defaults.update(dict(event=event) if isinstance(event, str) else event)
        writer.writerow(defaults)
    stream.seek(0)
    return stream


class TraceTest(unittest.TestCase):
    def test_schema_matches_exporter(self):
        source = (Path(__file__).resolve().parents[1] /
                  "app/src/main/java/dev/localaudio/player/audio/AudioTrace.kt").read_text(encoding="utf8")
        self.assertIn('out.write("' + ",".join(COLUMNS) + r'\n")', source)
        values = re.search(r"enum class Event\s*\{([^}]*)}", source).group(1)
        self.assertEqual(set(re.findall(r"[A-Z_]+", values)), EVENTS)

    def test_missing_is_not_zero(self):
        r = analyze(trace("START", {"event": "OPEN", "value": 48000}, "STOP"))
        self.assertEqual(r["status"], "INSUFFICIENT")
        self.assertIsNone(r["max_observed"]["underruns"])
        self.assertIn("未知", "\n".join(render(r)))
        self.assertEqual(r["physical_output"], "NOT RUN")

    def test_no_hardware_claims(self):
        sample = dict(event="SAMPLE", wire_hz=48000, transport="PCM", **CLEAN)
        r = analyze(trace("START", sample, sample, "STOP"), SHA)
        self.assertEqual(r["status"], "NO_ALERT_IN_SAMPLES")
        self.assertEqual(len(r["format_changes"]), 1)
        self.assertEqual(r["max_observed"]["lost_frames"], 0)
        self.assertIsNone(r["autoplay"])

    def test_detach(self):
        r = analyze(trace("START", dict(event="SAMPLE", **CLEAN), "DETACH",
                          "USB_SELECT", "SYSTEM_PLAY", "STOP"))
        self.assertEqual(r["status"], "REVIEW")
        self.assertEqual(r["detaches"][0], {"at_us": 10000, "last_sample_ms": 8500,
                         "sample_age_us": 5000, "next_activity": {"event": "SYSTEM_PLAY", "after_us": 10000}})
        self.assertIsNone(r["resume_position_ms"])
        self.assertIsNone(r["speaker_fallback"])

    def test_seek_drops_previous_position(self):
        r = analyze(trace("START", dict(event="SAMPLE", **CLEAN), "SEEK", "DETACH", "STOP"))
        self.assertIsNone(r["detaches"][0]["last_sample_ms"])

    def test_repeated_counters_and_error_codes(self):
        sample = dict(event="XRUN", lost_frames=16, feedback_errors=3)
        r = analyze(trace("START", sample, sample, {"event": "SYSTEM_ERROR", "value": -2}, "STOP"))
        self.assertEqual(r["alerts"]["XRUN"], 2)
        self.assertEqual(r["max_observed"]["lost_frames"], 16)
        self.assertEqual(r["system_errors"][0]["code"], -2)

    def test_bad_or_mixed_input(self):
        for extra in ({"seq": 0}, {"seq": 8}, {"elapsed_us": 99999}, {"source_sha": "b" * 40},
                      {"overwritten": 2}, {"schema_version": 2}, {"transport": "unknown"},
                      {"dsp": "yes"}, {"underruns": -1}, {"feedback_hz": "NaN"}, {"position_ms": "x"}):
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                analyze(trace("START", dict(event="SAMPLE", **extra), "STOP"))
        for bad in (trace("START"), trace("START", "START", "STOP"), trace("STOP"), trace(),
                    io.StringIO("seq,event\n0,START\n"), trace("START", "bogus", "STOP")):
            with self.assertRaises(ValueError):
                analyze(bad)
        with self.assertRaises(ValueError):
            analyze(trace("START", "STOP"), "b" * 40)

    def test_concurrent_order(self):
        r = analyze(trace("START", {"event": "SEGMENT", "seq": 2}, {"event": "SYNC", "seq": 1}, "STOP"))
        self.assertFalse(r["partial"])


if __name__ == "__main__":
    unittest.main()
