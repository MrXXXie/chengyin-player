"""Summarize tools/p16_pairs.py --extra output. No logs, paths or device IDs.

Usage: python3 -B tools/p16_report.py <directory of five row-count subdirectories>
       > docs/P16_PERFORMANCE_RESULTS.json
Each attempt contains the unrounded probe round. FAIL entries are retained and
produce nonzero exit, like a missing or interrupted part of the protocol.
"""
import argparse
from collections import defaultdict
import json
from pathlib import Path

from p16_pairs import plan

SIZES = (1000, 10000, 30000, 50000, 100000)


def stats(values):
    ordered = sorted(values)
    result = {"n": len(values)}
    for p in (50, 95, 99):
        result[f"p{p}"] = ordered[(len(values) * p - 1) // 100]
    result["max"] = ordered[-1]
    return result


def sample_metrics(samples, last):
    first = samples["loaded"]
    for field in ("allocated", "freed", "gc_ms", "blocking_gc_ms", "gc_count", "apply_passes"):
        if field in first:
            yield "delta_" + field, samples[last][field] - first[field]
    for field in ("pss_kib", "java_used_kib", "native_used_kib", "graphics_kib", "max_main_lag_ms"):
        if field in first:
            yield "peak_" + field, max(x[field] for x in samples.values())
    for name, data in samples.items():
        yield name + "_pss_kib", data["pss_kib"]
    if last == "resumed":
        yield "scroll_peak_pss_kib", max(v["pss_kib"] for k, v in samples.items() if k.startswith("scroll"))
    yield "retained_delta_pss_kib", samples[last]["pss_kib"] - first["pss_kib"]


def metrics(route, raw):
    if route in ("home", "library"):
        for field, value in raw.items():
            if field not in ("rows", "source", "samples", "search_us"):
                yield field, value
        queries = raw["search_us"]
        if len(queries) != 25:
            raise ValueError("Expected 1 first and 24 warm edits")
        yield "first_us", queries[0]
        yield "warm_round_p95_us", stats(queries[1:])["p95"]
        for v in queries[1:]:
            yield "warm_us", v
        if route == "library":
            yield from sample_metrics(raw["samples"], "resumed")
    elif route.endswith("-memory"):
        yield from sample_metrics(raw, "closed")
    elif route == "home-complete":
        for name in ("song_us", "complete_us"):
            yield name + "_first", raw[name][0]
            for value in raw[name][1:]:
                yield name + "_warm", value
        yield "peak_pss_kib", max(s["pss_kib"] for s in raw["samples"])
    elif route in ("cost", "home-routes"):
        for field in ("us", "allocated"):
            for key, value in raw.get(field, {}).items():
                yield key + "_" + field, value
    else:
        raise ValueError("Unknown route")


def collect(root, rows):
    folder = root / str(rows)
    manifest = json.loads((folder / "index.json").read_text())
    expected = [f"{i}-{arm}-{route}" for i, arm, routes in plan(rows, True) for route in routes]
    attempts = manifest["attempts"]
    observed = [a["key"] for a in attempts]
    if manifest["rows"] != rows or observed != expected[:len(observed)]:
        raise ValueError(f"Unexpected plan/order at {rows}")
    passed = len(observed) == len(expected)
    groups = defaultdict(lambda: defaultdict(list))
    for attempt in attempts:
        key = attempt["key"]
        if attempt["status"] != "PASS":
            passed = False
            continue
        _, arm, route = key.split("-", 2)
        doc = json.loads((folder / (key + ".json")).read_text())
        raw, = doc["rounds"]
        if (doc["source"] != attempt["revision"] or raw.get("source", doc["source"]) != doc["source"]
                or raw.get("rows", rows) != rows):
            raise ValueError(f"Unexpected source/size at {rows}/{key}")
        attempt["raw"] = raw
        for name, v in metrics(route, raw):
            groups[route + "-" + arm][name].append(v)

    summary = {}
    for group, columns in groups.items():
        result = summary[group] = {k: stats(col) for k, col in columns.items()}
        if "launch_to_row_us" in columns:
            result["row_ge_2s"] = sum(v >= 2000000 for v in columns["launch_to_row_us"])
            result["warm_round_gt_150ms"] = sum(v > 150000 for v in columns["warm_round_p95_us"])
    manifest["summary"] = summary
    manifest["complete_and_valid_probes"] = passed
    return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    args = parser.parse_args()
    runs = [collect(args.root, n) for n in SIZES]
    if any(r["settings"] != runs[0]["settings"] or r["sha256"] != runs[0]["sha256"] for r in runs):
        raise ValueError("Different settings or inputs across runs")
    for arm in ("A", "B"):
        sources = {a["revision"] for r in runs for a in r["attempts"] if a["key"].split("-")[1] == arm}
        if len(sources) > 1:
            raise ValueError(f"Inconsistent source revisions for {arm}")
    # One attempt per line, and one aggregate per line, for reviewable diffs.
    print('{"percentiles":"nearest rank","runs":[')
    for i, run in enumerate(runs):
        summary = run.pop("summary")
        attempts = run.pop("attempts")
        print(json.dumps(run)[:-1] + ', "attempts":[')
        print(",\n".join(map(json.dumps, attempts)))
        print('], "summary":{')
        print(",\n".join(json.dumps(k) + ":" + json.dumps(v) for k, v in summary.items()))
        print("}}" + ("," if i + 1 < len(runs) else ""))
    print("]}")
    if not all(r["complete_and_valid_probes"] for r in runs):
        raise SystemExit("Incomplete or failed attempts: see raw results")


if __name__ == "__main__":
    main()
