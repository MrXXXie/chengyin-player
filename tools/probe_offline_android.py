"""Run only on an explicitly selected Android emulator with both QA APKs installed."""
import argparse
import hashlib
import tempfile
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument("serial")
parser.add_argument("fixtures", type=Path)
parser.add_argument("output", type=Path)
parser.add_argument("--adb", default="adb")
args = parser.parse_args()
if not re.fullmatch(r"emulator-[0-9]+", args.serial):
    parser.error("Requires an emulator")
pkg = "dev.localaudio.player.qa.integration"
base = "cache/SIMULATED23/"


def adb(*parts, data=None):
    return subprocess.run([args.adb, "-s", args.serial, *parts], timeout=90, check=True,
                          input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout


if adb("shell", "getprop", "ro.kernel.qemu").strip() != b"1":
    parser.error("Not an emulator")
if args.output.exists():
    parser.error("Use a new output file")
adb("shell", "run-as", pkg, "mkdir", "-p", base)
fixtures = {name:(args.fixtures/name).read_bytes() for name in
            ["A.wav","B.flac","C.m4a","ALAC16.m4a","WV16.wv"]}
flac = bytearray(fixtures["B.flac"])
assert flac[:4] == b"fLaC" and flac[4] & 127 == 0
# STREAMINFO stores the sample count in the low 36 bits. Damage only final frame CRC.
flac[21] &= 0xf0
flac[22:26] = bytes(4)
fixtures["unknown.flac"] = bytes(flac)
for name, original in [("bad.flac","B.flac"),("bad-unknown.flac","unknown.flac")]:
    data = bytearray(fixtures[original])
    data[-1] ^= 1
    fixtures[name] = bytes(data)
for name,data in fixtures.items():
    file = base + name
    with tempfile.TemporaryDirectory() as directory:
        temp = Path(directory)/name
        temp.write_bytes(data)
        remote = "/data/local/tmp/cy23-" + name
        adb("push", str(temp), remote)
        adb("shell", "run-as", pkg, "cp", remote, file)
    assert adb("shell","run-as",pkg,"sha256sum",file).decode().split()[0] == hashlib.sha256(data).hexdigest()
result = adb("shell","am","instrument","-w","-r",pkg+".test/dev.localaudio.player.OfflineTraceProbe").decode()
print(result)
if result.count("ok=true") != len(fixtures) or "INSTRUMENTATION_CODE: -1" not in result:
    raise SystemExit("Android probe failed")
trace = adb("exec-out","run-as",pkg,"cat",base+"SIMULATED-trace.csv")
assert b"source_sha,versionCode,schema_version" in trace and b",STOP," in trace
with args.output.open("xb") as out:
    out.write(trace)
