"""Check an isolated UsbDirectPlayer K17 RAW idle-1/2/3 log, never physical audio."""
import argparse
from pathlib import Path
import re
import zlib


def require(ok, why):
    if not ok:
        raise ValueError(why)


def field(line, key):
    vals = re.findall(r"(?<!\w)" + re.escape(key) + r"\s*=\s*([^\s,]+)", line)
    require(len(vals) == 1, f"missing or duplicate {key}")
    return vals[0]


def check(text, multiplier=64):
    require(multiplier in (64, 128, 256, 512), "DSD rate")
    rate = 44100 * multiplier
    frames = [rate // 8 + extra for extra in (1, 3, 4)]
    crc = [f"{zlib.crc32(bytes([0x69]) * (2*n)):08X}" for n in frames]
    events = ["DSD negotiated:", "USB stream opened", "USB first write"]
    events += ["DSD boundary mode=", "USB boundary ready=", "DSD gapless", "USB boundary first write"] * 2
    events += ["DSD EOF", "USB drained", "DSD done"]
    rows = []
    for line in text.splitlines():
        if not line.strip():
            continue
        for match in re.finditer(r"\b(?:errors|timeouts|underruns|lost|dropouts|retries|restarts)\s*=\s*([^\s,]+)", line):
            require(match[1] == "0", "transport counter")
        require(not re.search(r"ready\s*=\s*false|prefetch unavailable|control busy|normal drain|\b(?:failed|exception)\b", line, re.I), "boundary or stream failure")
        if any(token in line for token in events):
            require(len(rows) < len(events) and events[len(rows)] in line, "unexpected event order")
            require(sum(line.count(tag) for tag in set(events)) == 1, "merged events")
            rows.append(line)
    require(len(rows) == len(events), "incomplete run")
    ids = {field(line, "segment") for line in text.splitlines() if re.search(r"\bsegment\s*=", line)}
    require(len(ids) == 1 and next(iter(ids)).isdigit(), "mixed sessions")
    for i in (1, 2, 6, 10, 12):
        field(rows[i], "segment")
    for i in (0, 1, 5, 9):
        require(field(rows[i], "enc") == "DSD_NATIVE", "transport")
    for i in (0, 1):
        require(field(rows[i], "if") == "1/alt=3", "endpoint")
    require(field(rows[0], "mode") == "k17_raw" and f"src=DSD {rate}Hz/2ch" in rows[0]
            and field(rows[0], "startFrame") == "0", "negotiation")
    require(int(field(rows[2], "bytes")) > 0, "first write")
    for k in range(2):
        before, clock, edge, write = rows[3+k*4:7+k*4]
        end = sum(frames[:k+1])
        require(field(before, "mode") == "k17_raw" and
                all(field(before, key) == str(rate) for key in ("rate", "nextRate")) and
                all(field(before, key) == "2" for key in ("ch", "nextCh")), "format change")
        require(field(clock, "ready") == "true" and field(clock, "rate") == str(rate//8)
                and int(field(clock, "initial")) <= int(field(clock, "played")) <= end, "clock")
        require(all(field(line, key) == str(end) for line, key in
                    ((before, "end"), (clock, "end"), (edge, "byteFrame"))), "boundary")
        require(field(edge, "crc") == crc[k] and int(field(write, "bytes")) > 0, "boundary CRC or write")
    eof, drain, done = rows[-3:]
    require(field(eof, "written") == str(2*sum(frames)) and field(eof, "crc") == crc[-1]
            and field(drain, "played") == str(sum(frames)), "tail")
    health = dict(drained="true", locked="true", active="true", stale="false",
                  timeouts="0", errors="0", underruns="0", lost="0", bp="Verified")
    for key, expected in health.items():
        require(field(done, key) == expected, key)
    return sum(frames), crc


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--dsd", type=int, default=64)
    args = parser.parse_args()
    try:
        print("PASS application counters only", check(args.log.read_text(encoding="utf-8-sig"), args.dsd))
    except ValueError as exc:
        raise SystemExit(f"FAIL {exc}") from exc
