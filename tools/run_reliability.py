#!/usr/bin/env python3
"""Reproducible local QA gates. Default is host only; never targets a phone, release or remote."""
import argparse
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import sys
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
from analyze_audio_trace import analyze, render
from probe_direct_android import PACKAGE
from probe_reliability import EXPECTED_LIBRARY_CHECKS

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "tools"


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def read(*parts):
    return subprocess.check_output(list(map(str, parts)), cwd=ROOT, text=True).strip()


def digest(path):
    with path.open("rb") as f:
        return sha256(f.read()).hexdigest()


def summarize(rounds):
    values = []
    for record in rounds:
        samples = record["samples"]
        latencies = record["search_us"]
        require(len(latencies) == 25 and min(latencies) > 0 and record["frames"] >= 30,
                "Missing UI timings")
        warm = sorted(latencies[1:])
        scroll = [samples["scroll" + str(i)]["pss_kib"] for i in range(3, 25, 3)]
        values.append(dict(cold_ms=record["cold_total_ms"], launch_to_row_ms=record["launch_to_row_us"] / 1000,
                           first_search_ms=latencies[0] / 1000,
                           warm_search_p50_ms=statistics.median(warm) / 1000,
                           warm_search_p95_ms=warm[math.ceil(len(warm) * 0.95) - 1] / 1000,
                           frame_p95_ms=record["frame_p95_us"] / 1000,
                           frame_p99_ms=record["frame_p99_us"] / 1000,
                           scroll_peak_mib=max(scroll) / 1024,
                           cycle5_mib=samples["cycle5"]["pss_kib"] / 1024,
                           cycle30_mib=samples["cycle30"]["pss_kib"] / 1024,
                           resume_ms=record["resume_to_row_us"] / 1000))
    metrics = {}
    for name in values[0]:
        group = [row[name] for row in values]
        metrics[name] = {"median": round(statistics.median(group), 2), "max": round(max(group), 2)}
    return {"runs": values, "metrics": metrics, "search_target_ms": 150, "row_target_ms": 2000,
            "observed_row_over_target": any(v["launch_to_row_ms"] > 2000 for v in values),
            "observed_p95_over_target": any(v["warm_search_p95_ms"] > 150 for v in values)}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("gradle_home", type=Path)
    p.add_argument("output", type=Path, help="new directory for local artifacts")
    p.add_argument("--level", choices=("host", "build", "deep"), default="host")
    p.add_argument("--serial", help="deep only: disposable CyReliabilityQA API 36 AVD")
    p.add_argument("--stress", type=int, default=5, help="1..20 pressure rounds")
    p.add_argument("--rounds", type=int, default=3, help="1..20 library repetitions")
    p.add_argument("--joint-ui", action="store_true",
                   help="after deep checks, add 20 rounds with search, UI, artwork and app switching")
    p.add_argument("--ffmpeg", default="ffmpeg")
    p.add_argument("--wavpack", default="wavpack")
    args = p.parse_args()
    deep = args.level == "deep"
    if args.joint_ui and not deep:
        p.error("--joint-ui requires --level deep")
    if (deep != bool(args.serial) or (deep and not re.fullmatch("emulator-[0-9]+", args.serial))
            or not 1 <= args.stress <= 20 or not 1 <= args.rounds <= 20):
        p.error("Only --level deep requires --serial emulator-N; rounds must be 1..20")
    gradle = args.gradle_home.resolve()
    dest = args.output.resolve()
    dest.mkdir(parents=True, exist_ok=False)
    revision = read("git", "rev-parse", "HEAD")
    summary = {"revision": revision, "level": args.level, "status": "FAIL",
               "hardware": "NOT RUN", "completed": []}

    def save():
        (dest / "summary.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False) + "\n", encoding="utf8")

    def check_source():
        require(read("git", "rev-parse", "HEAD") == revision and not read(
            "git", "status", "--porcelain", "--", "app", "tools", "local-maven", "gradle",
            "*.gradle.kts", "gradle.properties", "server"), "Use one clean, committed candidate")

    def command(name, *cmd):
        print("Running", name, flush=True)
        with (dest / (name + ".log")).open("xb") as log, (dest / (name + ".stderr.log")).open("xb") as err:
            proc = subprocess.run(list(map(str, cmd)), cwd=ROOT, stdout=log, stderr=err)
        if proc.returncode:
            raise RuntimeError(f"{name} exit={proc.returncode}; see {name}.log and {name}.stderr.log")
        return (dest / (name + ".log")).read_text(encoding="utf8")

    def passed(name):
        summary["completed"].append(name)
        save()

    def adb(*cmd):
        return read("adb", "-s", args.serial, *cmd)

    def verify_device():
        require(adb("shell", "getprop", "ro.kernel.qemu") == "1"
                and adb("emu", "avd", "name").splitlines()[0] == "CyReliabilityQA"
                and adb("shell", "getprop", "ro.build.version.sdk") == "36"
                and adb("shell", "getprop", "ro.product.cpu.abi") == "arm64-v8a",
                "Only the disposable API 36 ARM64 CyReliabilityQA emulator is supported")

    py = [sys.executable, "-E", "-B"]
    try:
        check_source()
        if deep:
            verify_device()
            ffmpeg, wavpack = shutil.which(args.ffmpeg), shutil.which(args.wavpack)
            require(ffmpeg and wavpack, "Need both desktop ffmpeg and wavpack")
            codecs = ["--ffmpeg", Path(ffmpeg).resolve(), "--wavpack", Path(wavpack).resolve()]
        host = json.loads(command("host", *py, TOOLS / "check_host.py", gradle))
        require(host["status"] == "PASS" and not host["source_changed_during_run"], "Host tests failed")
        summary["host"] = host["counts"]
        passed("host")
        if args.level != "host":
            binary = gradle / "bin" / ("gradle.bat" if os.name == "nt" else "gradle")
            command("build", binary, "--offline", "--console=plain", "--max-workers=6",
                    "-Pqa=true", "-PqaAbi=arm64-v8a", "-PlosslessCodecs=true", "-PsourceSha=" + revision,
                    ":app:assembleDebug", ":app:assembleDebugAndroidTest", ":app:lintDebug")
            apk = ROOT / "app/build/outputs/apk"
            files = [apk / "debug/app-debug.apk", apk / "androidTest/debug/app-debug-androidTest.apk"]
            summary["apk_sha256"] = {f.name: digest(f) for f in files}
            lint = ET.parse(ROOT / "app/build/reports/lint-results-debug.xml").findall("issue")
            summary["lint"] = {s: sum(i.get("severity") == s for i in lint)
                               for s in ("Fatal", "Error", "Warning", "Hint")}
            require(not any(summary["lint"][s] for s in ("Fatal", "Error")), "Lint errors")
            check_source()
            passed("build")
        if deep:
            verify_device()
            # Never uninstall, clear, downgrade or silently replace a non-fixture library.
            installed = adb("shell", "pm", "list", "packages", "--user", "current", PACKAGE).splitlines()
            require(all(line.startswith("package:") for line in installed), "Cannot check QA packages")
            if "package:" + PACKAGE in installed:
                adb("shell", "run-as", PACKAGE, "sh", "-c",
                    "'test ! -f databases/localaudio.db || test -f files/cy-synthetic-10k-v1'")
            for f in files:
                require("Success" in adb("install", "--no-incremental", "-r", f), "QA install failed")
            adb("shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")
            direct = [*py, TOOLS / "probe_direct_android.py", args.serial, *codecs]
            trace = dest / "simulated.csv"
            command("worker", *direct, "--trace", trace)
            with trace.open(encoding="utf-8-sig", newline="") as stream:
                info = analyze(stream, revision)
            require(info["events"].get("DETACH", 0) > 0 and info["status"] == "REVIEW",
                    "Expected injected faults in the simulated trace")
            (dest / "trace.json").write_text(json.dumps(info, indent=2), encoding="utf8")
            (dest / "trace.txt").write_text("\n".join(render(info)) + "\n", encoding="utf8")
            passed("worker+trace")
            log = command("stress", *direct, "--stress", args.stress)
            counters = json.loads(next(line[13:] for line in log.splitlines() if line.startswith("STRESS_STATS ")))
            require(counters["source"] == revision, "Wrong stress build")
            summary["stress"] = counters
            passed("stress")
            report = dest / "library.json"
            command("saf-library", *py, TOOLS / "probe_reliability.py", args.serial, *codecs[2:],
                    "--rounds", args.rounds, "--output", report)
            data = json.loads(report.read_text(encoding="utf8"))
            require(len(data["rounds"]) == args.rounds and len(data["saf"]) == 19 and
                    data["source"] == revision and all(r["source"] == revision for r in data["rounds"]),
                    "Incomplete library or grant checks")
            summary["library"] = summarize(data["rounds"])
            require(len(data["search"]) == 2, "Missing search correctness checks")
            summary["search"] = data["search"]
            require(data["extra"] == EXPECTED_LIBRARY_CHECKS, "Incomplete or unexpected library checks")
            summary["extra"] = data["extra"]
            summary["performance"] = ("OVER_TARGET" if summary["library"]["observed_p95_over_target"]
                                      or summary["library"]["observed_row_over_target"] else "WITHIN_TARGET")
            passed("saf+baseline-captured")
            load = command("audio-search", *direct, "--stress", 1, "--search-load")
            extra = json.loads(next(line[13:] for line in load.splitlines() if line.startswith("STRESS_STATS ")))
            require(extra["source"] == revision, "Wrong concurrent stress build")
            summary["audio_search"] = {"stress": extra, "overlap": next(
                line for line in load.splitlines() if line.startswith("SEARCH_LOAD "))}
            passed("audio+search")
            if args.joint_ui:
                joint = command("joint", *direct, "--stress", 20, "--search-load", "--joint-ui")
                stats = json.loads(next(line[13:] for line in joint.splitlines() if line.startswith("STRESS_STATS ")))
                require(stats["source"] == revision and stats["rounds"] == 20, "Wrong joint soak build or length")
                summary["joint"] = {"stress": stats, "overlap": next(
                    line for line in joint.splitlines() if line.startswith("SEARCH_LOAD ")),
                    "ui": next(line for line in joint.splitlines() if line.startswith("JOINT_UI "))}
                passed("audio+search+UI")
        check_source()
        summary["status"] = "PASS"
    finally:
        save()
    print("PASS:", ", ".join(summary["completed"]), "— hardware NOT RUN")
    if summary.get("library", {}).get("observed_p95_over_target"):
        print("Baseline captured; emulator search p95 EXCEEDS 150 ms, not a performance pass.")
    if summary.get("library", {}).get("observed_row_over_target"):
        print("Baseline captured; first visible track EXCEEDS 2000 ms, not a performance pass.")


if __name__ == "__main__":
    main()
