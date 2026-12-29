"""Exercise the actual USB playback worker on a QA emulator. No audio output or USB device."""
import argparse
import json
from pathlib import Path
import re
import secrets
from struct import pack, unpack_from
import subprocess
import sys
import tempfile
import wave

PACKAGE = "dev.localaudio.player.qa.integration"


def hybrid_fixtures(folder, wavpack):
    """Generate the same synthetic hybrid/correction cases used by the direct probe."""
    if not wavpack:
        raise ValueError("wavpack executable required")
    # The same sample count but different PCM makes the second correction file a mismatch.
    for name, stride in (("pair", 113), ("other", 179)):
        raw = b"".join(((i * stride + i // 43) % 137 - 68).to_bytes(2, "little", signed=True)
                       for i in range(2 * 44100))
        with wave.open(str(folder / (name + ".wav")), "wb") as wav:
            wav.setparams((2, 2, 44100, 0, "NONE", "none"))
            wav.writeframes(raw)
        subprocess.run([wavpack, "-q", "-b2.0", "-c", "--blocksize=4096",
                        str(folder / (name + ".wav")), "-o", str(folder / (name + ".wv"))],
                       check=True, timeout=30)
        if name == "pair":
            (folder / "pair.ref").write_bytes(raw)
    original = (folder / "pair.wvc").read_bytes()
    second = 8 + unpack_from("<I", original, 4)[0]
    assert original[second:second+4] == b"wvpk" and unpack_from("<I", original, second+16)[0] == 4096
    (folder / "cut.wvc").write_bytes(original[:second+45])
    for name, offset in (("first", 0), ("second", second)):
        data = bytearray(original)
        data[offset+48] ^= 1
        (folder / (name + ".wvc")).write_bytes(data)
    for name in ("pair.wv", "pair.wvc"):
        data = (folder / name).read_bytes()
        (folder / ("region-" + name)).write_bytes(bytes(17) + data + bytes(23))


def fixtures(folder, ffmpeg, wavpack, stress=False):
    # Signed, low-level non-musical data; the reference comes from the input, not a decoder.
    def pcm(name, rate, bits, frames, seed=0):
        width = bits // 8
        span = 31 << (bits - 16)
        data = b"".join(((i * 9973 + i // 43 + seed) % span - span // 2).to_bytes(
            width, "little", signed=True) for i in range(frames * 2))
        path = folder / name
        if path.suffix == ".wav":
            with wave.open(str(path), "wb") as wav:
                wav.setparams((2, width, rate, 0, "NONE", "none"))
                wav.writeframes(data)
        else:
            codec = {".flac": "flac", ".m4a": "alac", ".wv": "wavpack"}[path.suffix]
            subprocess.run([ffmpeg, "-v", "error", "-f", f"s{bits}le", "-ar", str(rate),
                            "-ac", "2", "-i", "pipe:0", "-c:a", codec, str(path)],
                           input=data, check=True, timeout=30)
        if bits == 24:  # The fake endpoint offers only 32-bit slots for 24-bit sources.
            data = b"".join(b"\0" + data[i:i+3] for i in range(0, len(data), 3))
        (folder / (name + ".ref")).write_bytes(data)

    pcm("ten.wav", 44100, 16, 441000)
    for i, ext in enumerate(("wav", "flac", "m4a", "wv")):
        pcm("same." + ext, 44100, 16, 20001 + i * 103)
    pcm("hi.flac", 96000, 24, 24007)
    pcm("wide.wav", 48000, 32, 18003)
    pcm("hi.m4a", 192000, 24, 48011)
    flac = bytearray((folder / "same.flac").read_bytes())
    assert flac[:4] == b"fLaC" and not flac[4] & 127
    flac[-1] ^= 1
    (folder / "bad.flac").write_bytes(flac)
    flac[21] &= 0xf0
    flac[22:26] = bytes(4)
    (folder / "bad-unknown.flac").write_bytes(flac)

    def chunk(tag, payload):
        return tag + pack(">Q", len(payload)) + payload + bytes(len(payload) % 2)

    if wavpack:
        hybrid_fixtures(folder, wavpack)
    if stress:
        # Short but distinct sources keep a thousand real decoder handoffs affordable.
        pcm("stress-a.wav", 44100, 16, 2048, 0)
        pcm("stress-b.wav", 44100, 16, 2051, 19)

    reverse = bytes(int(f"{i:08b}"[::-1], 2) for i in range(256))
    for multiple in (64, 128, 256, 512):
        rate = 44100 * multiple
        for index, (suffix, frames) in enumerate((("a.dsf", 65537), ("b.dff", 65539), ("c.dsf", 65541))):
            data = bytes((i * 23 + index * 17 + i // 503) % 256 for i in range(frames * 2))
            name = str(multiple) + suffix
            (folder / (name + ".ref")).write_bytes(data)
            if suffix.endswith("dsf"):
                order = 1 if not index else 8
                planar = b"".join(data[i+c:i+8192:2].ljust(4096, b"\0")
                                  for i in range(0, len(data), 8192) for c in range(2))
                if order == 1:
                    planar = planar.translate(reverse)
                fmt = pack("<4sQ6IQ2I", b"fmt ", 52, 1, 0, 2, 2, rate, order, frames*8, 4096, 0)
                file = (pack("<4sQQQ", b"DSD ", 28, len(planar)+92, 0) + fmt +
                        pack("<4sQ", b"data", len(planar)+12) + planar)
            else:
                props = (b"SND " + chunk(b"FS  ", pack(">I", rate)) +
                         chunk(b"CHNL", b"\0\2SLFTSRGT") + chunk(b"CMPR", b"DSD \0\0"))
                file = chunk(b"FRM8", b"DSD " + chunk(b"PROP", props) + chunk(b"DSD ", data))
            (folder / name).write_bytes(file)


def validate_stress(result, rounds):
    """Require a complete, internally consistent report, not a substring or partial run."""
    lines = result.splitlines()
    if lines.count("STRESS PASS") != 1 or not result.endswith("INSTRUMENTATION_CODE: -1"):
        raise SystemExit("USB stress worker checks failed")
    records = [line.removeprefix("STRESS_STATS ") for line in lines if line.startswith("STRESS_STATS ")]
    if len(records) != 1:
        raise SystemExit("Missing or duplicate stress statistics")
    try:
        s = json.loads(records[0])
        required = ("rounds", "continuous_tracks", "controls", "losses", "focus_stale",
                    "verified_tracks", "sessions_open", "sessions_closed", "streams_open",
                    "streams_closed", "invalid_closes", "bytes_written")
        if any(type(s.get(key)) is not int or s[key] < 0 for key in required):
            raise ValueError("missing or invalid integer counters")
        if not re.fullmatch(r"[0-9a-f]{40}|unknown", s.get("source", "")):
            raise ValueError("invalid source SHA")
        if (s["rounds"] != rounds or s["continuous_tracks"] != 1024 * rounds or
                s["controls"] != 3072 * rounds or s["losses"] != 2 * rounds or
                s["focus_stale"] != 49 * rounds or s["verified_tracks"] != 8 + 1043 * rounds or
                not s["sessions_open"] or s["sessions_open"] != s["sessions_closed"] or
                not s["streams_open"] or s["streams_open"] != s["streams_closed"] or
                s["invalid_closes"] or not s["bytes_written"]):
            raise ValueError("counter invariants failed")
        def records_with(prefix):
            return [json.loads(line[len(prefix):]) for line in lines if line.startswith(prefix)]

        samples = records_with("STRESS_SAMPLE ")
        stages = records_with("STRESS_STAGE ")
        sample_keys = [(v["round"], v["stage"]) for v in samples]
        stage_keys = [(v["round"], v["stage"]) for v in stages]
        required_samples = [(0, "warm"), (rounds, "settled")] + [
            (r, stage) for r in range(1, rounds + 1) for stage in
            ("continuous-start", "continuous-done", "controls-done", "loss-done", "formats-done")]
        required_stages = [(0, "warm"), (rounds, "settle")] + [
            (r, stage) for r in range(1, rounds + 1) for stage in ("continuous", "controls", "loss", "formats")]
        if (any(sample_keys.count(key) != 1 for key in required_samples) or
                len(stage_keys) != len(required_stages) or set(stage_keys) != set(required_stages)):
            raise ValueError("missing or duplicate stage evidence")
        for v in samples:
            for key in ("fd", "fixture_fd", "threads", "java_bytes", "native_bytes", "pss_kib"):
                if type(v.get(key)) is not int or v[key] < 0:
                    raise ValueError("invalid memory sample")
        for v in stages:
            if type(v.get("elapsed_ms")) is not int or v["elapsed_ms"] < 0:
                raise ValueError("invalid stage duration")
        warm = next(v for v in samples if (v["round"], v["stage"]) == (0, "warm"))
        end = next(v for v in samples if (v["round"], v["stage"]) == (rounds, "settled"))
        if end["fixture_fd"] or end["fd"] > warm["fd"] + 8 or end["threads"] > warm["threads"] + 8:
            raise ValueError("process resources did not return")
    except (ValueError, TypeError, AttributeError, KeyError, StopIteration) as e:
        raise SystemExit(f"Invalid stress statistics: {e}") from e


def validate_joint(result, rows, rounds):
    receipts = [line for line in result.splitlines() if line.startswith("JOINT_UI ")]
    match = len(receipts) == 1 and re.fullmatch(
        rf"JOINT_UI rows={rows} queries=(\d+) active=(\d+) covers=(\d+) returns=(\d+) active_returns=(\d+)",
        receipts[0])
    if not match:
        raise SystemExit("Missing simultaneous UI + audio evidence")
    total, active, covers, trips, active_trips = map(int, match.groups())
    if not (0 < active <= total and 5 <= covers <= total and trips == total // 5
            and trips >= 1 and active_trips <= trips and (rounds < 20 or (active_trips > 0 and trips >= 10))):
        raise SystemExit("Insufficient simultaneous UI + audio coverage")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--wavpack", help="WavPack CLI for additional hybrid correction checks")
    parser.add_argument("--search-load", action="store_true", help="additional stress pass on seeded CyReliabilityQA")
    parser.add_argument("--rows", type=int, choices=(10000, 30000, 50000), default=10000)
    parser.add_argument("--joint-ui", action="store_true",
                        help="also exercise on-screen search, covers and background/return during --search-load")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--stress", type=int, metavar="ROUNDS",
                       help="run 1024 tracks and at least 3072 controls per round (1-20)")
    modes.add_argument("--trace", type=Path, metavar="PATH",
                       help="save ordinary probe's raw trace to a new file (never overwrite)")
    args = parser.parse_args()
    if args.stress is not None and not 1 <= args.stress <= 20:
        parser.error("--stress must be between 1 and 20 rounds")
    if args.search_load and args.stress is None:
        parser.error("--search-load requires --stress")
    if (args.joint_ui or args.rows != 10000) and not args.search_load:
        parser.error("--joint-ui and scaled sizes require --search-load")
    if args.trace is not None and (args.trace.exists() or not args.trace.parent.is_dir()):
        parser.error("--trace must name a new file in an existing directory")
    if not re.fullmatch(r"emulator-[0-9]+", args.serial):
        parser.error("Select a dedicated Android emulator")

    def adb(*parts):
        return subprocess.check_output([args.adb, "-s", args.serial, *parts], timeout=120).decode().strip()

    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        parser.error("Not an emulator")
    if args.search_load and adb("emu", "avd", "name").splitlines()[0] != "CyReliabilityQA":
        parser.error("Use the disposable CyReliabilityQA emulator")
    token = "cy-direct-" + secrets.token_hex(8)
    remote, cache = "/data/local/tmp/" + token, "cache/" + token
    with tempfile.TemporaryDirectory() as tmp:
        fixtures(Path(tmp), args.ffmpeg, args.wavpack, stress=args.stress is not None)
        try:
            adb("push", tmp, remote)
            adb("shell", "run-as", PACKAGE, "cp", "-R", remote, cache)
            extras = ["-e", "direct", token]
            if args.stress is not None:
                extras += ["-e", "stress", str(args.stress)]
            if args.search_load:
                extras += ["-e", "searchLoad", "yes", "-e", "rows", str(args.rows)]
                if args.joint_ui:
                    extras += ["-e", "jointUi", "yes"]
            if args.trace is not None:
                extras += ["-e", "trace", "yes"]
            command = [args.adb, "-s", args.serial, "shell", "am", "instrument", "-w", "-r",
                       *extras, PACKAGE + ".test/dev.localaudio.player.OfflineTraceProbe"]
            try:
                result = subprocess.check_output(command, timeout=1200 * args.stress if args.stress else 120).decode().strip()
            except BaseException:
                # Killing the host adb process alone does not prove instrumentation stopped.
                # Only stop this dedicated QA package on the selected emulator.
                try:
                    adb("shell", "am", "force-stop", PACKAGE)
                except (OSError, subprocess.SubprocessError) as e:
                    print(f"Could not stop QA instrumentation: {e}", file=sys.stderr)
                raise
            print(result)
            if args.stress is not None:
                validate_stress(result, args.stress)
                if args.search_load:
                    overlap = re.findall(rf"^SEARCH_LOAD rows={args.rows} queries=(\d+) active=(\d+)$", result, re.MULTILINE)
                    if len(overlap) != 1 or not 0 < int(overlap[0][1]) <= int(overlap[0][0]):
                        raise SystemExit("Missing simultaneous search + audio evidence")
                    if args.joint_ui:
                        validate_joint(result, args.rows, args.stress)
            else:
                # Preserve evidence of a failing handoff too; a valid trace is NOT a test receipt.
                if args.trace is not None:
                    trace = subprocess.check_output([args.adb, "-s", args.serial, "exec-out", "run-as",
                                                     PACKAGE, "cat", cache + "/trace.csv"], timeout=120)
                    if not trace.startswith(b"seq,epoch_ms,elapsed_us,") or trace.count(b"\n") < 2:
                        raise SystemExit("Missing or invalid trace CSV")
                    with args.trace.open("xb") as out:
                        out.write(trace)
                passed = [line for line in result.splitlines() if line.startswith("PASS ")]
                if (not result.endswith("INSTRUMENTATION_CODE: -1") or result.splitlines().count("DIRECT PASS") != 1
                        or "FAIL " in result or len(passed) != 32 + int(bool(args.wavpack))
                        or len(set(passed)) != len(passed) or "PASS Native clocked DSD64-128-64" not in passed
                        or (args.wavpack and "PASS WV+WVC" not in result)):
                    raise SystemExit("USB worker checks failed")
        finally:
            errors = []
            for command in (("shell", "run-as", PACKAGE, "rm", "-rf", cache),
                            ("shell", "rm", "-rf", remote)):
                try:
                    adb(*command)
                except (OSError, subprocess.SubprocessError) as e:
                    errors.append(str(e))
            if errors:
                print("QA fixture cleanup failed: " + "; ".join(errors), file=sys.stderr)
                if sys.exc_info()[0] is None:
                    raise SystemExit("QA fixture cleanup failed")


if __name__ == "__main__":
    main()
