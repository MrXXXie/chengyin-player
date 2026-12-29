"""SAF grants and 10k-library UI on a disposable AOSP emulator; no hardware, sign-in or playback."""
import argparse
import json
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile

from probe_direct_android import PACKAGE, hybrid_fixtures


def prepare(tmp, wavpack):
    hybrid_fixtures(tmp, wavpack)
    docs = tmp / "docs"
    for name, source in (("", "pair"), ("正确 配对", "pair"), ("missing", None), ("changed", "pair"), ("moved", "pair"),
                         ("wrong", "other"), ("short", "cut"), ("broken", "first"), ("second", "second")):
        folder = docs / name
        folder.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(tmp / "pair.wv", folder / "pair.wv")
        if source:
            shutil.copyfile(tmp / (source + ".wvc"), folder / ("PAIR.WVC" if name == "正确 配对" else "pair.wvc"))
    (docs / "indexed").mkdir()
    shutil.copyfile(tmp / "pair.wvc", docs / "indexed" / "media.wvc")
    for item in ("pair.ref", "pair.wv", "pair.wvc"):
        shutil.copyfile(tmp / item, tmp / "private" / item)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("serial")
    ap.add_argument("--adb", default="adb")
    ap.add_argument("--wavpack", default="wavpack")
    ap.add_argument("--suite", choices=("saf", "library", "search", "all"), default="all")
    ap.add_argument("--rounds", type=int, default=3)
    ap.add_argument("--rows", type=int, choices=(10000, 30000, 50000), default=10000,
                    help="dedicated fresh emulator per size; larger runs require --suite library")
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()
    if args.rows != 10000 and args.suite != "library":
        ap.error("Use --suite library for a scaled benchmark")
    if not re.fullmatch(r"emulator-[0-9]+", args.serial) or not 1 <= args.rounds <= 20:
        ap.error("Specify emulator-N and 1..20 rounds")
    if args.output.exists():
        ap.error("Output already exists")

    def adb(*parts):
        return subprocess.check_output([args.adb, "-s", args.serial, *parts], text=True).strip()

    def sh(*parts):
        return adb("shell", *parts)

    if (sh("getprop", "ro.kernel.qemu") != "1" or adb("emu", "avd", "name").splitlines()[0] != "CyReliabilityQA"
            or sh("getprop", "ro.build.version.sdk") != "36"):
        ap.error("Requires a disposable API 36 CyReliabilityQA emulator")
    token = "cy-qa-" + secrets.token_hex(8)
    docs, remote, cache = "/sdcard/Documents/" + token, "/data/local/tmp/" + token, "cache/" + token
    results = {"serial_kind": "emulator", "build": sh("getprop", "ro.build.fingerprint"),
               "size": sh("wm", "size"), "density": sh("wm", "density"), "rounds": []}

    def run(test):
        out = sh("am", "instrument", "-w", "-r", "-e", "reliability", test, "-e", "token", token,
                 "-e", "rows", str(args.rows),
                 PACKAGE + ".test/dev.localaudio.player.OfflineTraceProbe")
        if not out.endswith("INSTRUMENTATION_CODE: -1") or "PASS " + test not in out.splitlines():
            raise SystemExit(out)
        source = re.search(r"^source=([0-9a-f]{40}|unknown) emulator only$", out, re.MULTILINE)
        if not source or source[1] != results.setdefault("source", source[1]):
            raise SystemExit("Missing or inconsistent test build")
        print("PASS", test, flush=True)
        return out

    with tempfile.TemporaryDirectory() as root:
        tmp = Path(root)
        (tmp / "private").mkdir()
        (tmp / "private" / "isolated").touch()
        saf = args.suite in ("saf", "all")
        if saf:
            prepare(tmp, args.wavpack)
        try:
            adb("push", str(tmp / "private"), remote)
            sh("run-as", PACKAGE, "cp", "-R", remote, cache)
            if saf:
                adb("push", str(tmp / "docs"), docs)
                results["saf"] = []
                try:
                    for test in ("grant", "saf", "released"):
                        if test == "saf":
                            sh("mv", docs + "/moved/pair.wvc", docs + "/moved/moved.wvc")
                            adb("push", str(tmp / "other.wvc"), docs + "/changed/pair.wvc")
                        log = run(test)
                        results["saf"].extend(line for line in log.splitlines() if line.startswith("PASS "))
                except BaseException as failure:
                    try:
                        run("release")
                    except BaseException as cleanup:
                        raise failure from cleanup
                    raise
            if args.suite != "saf":
                run("seed")
            if args.suite in ("library", "all"):
                for i in range(args.rounds):
                    cold = sh("am", "start", "-W", "-S", "-n", PACKAGE + "/dev.localaudio.player.MainActivity")
                    match = re.search(r"TotalTime: (\d+)", cold)
                    if "Status: ok" not in cold or "LaunchState: COLD" not in cold or not match:
                        raise SystemExit("No cold launch timing: " + cold)
                    measurement = run("library")
                    record = json.loads(next(line[8:] for line in measurement.splitlines() if line.startswith("LIBRARY ")))
                    record["cold_total_ms"] = int(match[1])
                    if (record["rows"] != args.rows or len(record["search_us"]) != 25
                            or "cycle30" not in record["samples"]):
                        raise SystemExit("Incomplete benchmark")
                    results["rounds"].append(record)
                    print("round", i + 1, "cold ms", record["cold_total_ms"], "frame p95 us", record["frame_p95_us"])
            if args.suite in ("search", "all"):
                proof = run("search")
                results["search"] = [s for s in proof.splitlines() if s.startswith("PASS search-")]
                results["extra"] = [s for s in proof.splitlines() if s.startswith(("PASS queue-", "PASS scale-"))]
                if results["extra"] != ["PASS scale-index 32768 32769 50000 65536 65537 ICU parity",
                                        "PASS queue-lookup corrections, DSD exclusion, missing, duplicate and resume"]:
                    raise SystemExit("Missing indexed search or system queue equivalence checks")
                if len(results["search"]) != 2 or "PASS search-latest-clear-albums" not in results["search"]:
                    raise SystemExit("Missing search regression evidence")
        finally:
            if saf:
                sh("rm", "-rf", docs)
            sh("run-as", PACKAGE, "rm", "-rf", cache)
            sh("rm", "-rf", remote)
    with args.output.open("x", encoding="utf-8") as dest:
        json.dump(results, dest, ensure_ascii=False, indent=2)
        dest.write("\n")


if __name__ == "__main__":
    main()
