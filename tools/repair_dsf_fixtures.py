"""Rebuild only the ten mislabeled synthetic DSFs in the RC1 QA fixture set."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
import re
import struct

REVERSE = bytes(int(f"{i:08b}"[::-1], 2) for i in range(256))


def corrected(root, item):
    name = item["filename"]
    if not re.fullmatch(r"dsf_dsd[0-9]+_[A-Za-z0-9_]+[.]dsf", name):
        raise ValueError("unexpected fixture name")
    path = root / "valid" / name
    if path.stat().st_size > 16 * 1024 * 1024:
        raise ValueError("unexpected fixture size")
    data = path.read_bytes()
    if (sha256(data).hexdigest() != item["sha256_file"] or data[:4] != b"DSD "
            or data[28:32] != b"fmt " or data[80:84] != b"data"):
        raise ValueError(f"{name}: source mismatch")
    channels, rate, bits, samples, block = struct.unpack_from("<IIIQI", data, 52)
    frames = item["dsd_byte_frames"]
    if channels not in (1, 2) or (channels, rate, bits, samples, block) != (
            item["channels"], item["sample_rate"], 8, frames * 8, 4096):
        raise ValueError(f"{name}: unexpected header")
    linear = bytearray(channels * frames)
    for start in range(0, frames, block):
        count = min(block, frames - start)
        for ch in range(channels):
            pos = 92 + start * channels + ch * block
            linear[channels * start + ch:channels * (start + count):channels] = data[pos:pos + count]
    canonical = sha256(linear.translate(REVERSE)).hexdigest()
    if canonical != item["canonical_msb_interleaved_dsd_sha256"]:
        raise ValueError(f"{name}: cannot prove original data is LSB-first")
    return name, data[:60] + struct.pack("<I", 1) + data[64:], canonical


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("rc1_format", type=Path)
    parser.add_argument("new_directory", type=Path)
    args = parser.parse_args()
    manifest = json.loads((args.rc1_format / "manifest_source.json").read_text(encoding="utf-8-sig"))
    batch = [corrected(args.rc1_format, f) for f in manifest["files"] if f["kind"] == "dsf"]
    if len({name for name, _, _ in batch}) != 10 or len(batch) != 10:
        raise ValueError("expected exactly ten distinct RC1 fixtures")
    args.new_directory.mkdir(parents=True, exist_ok=False)
    records = []
    for name, data, canonical in batch:
        (args.new_directory / name).write_bytes(data)
        records.append(dict(filename=name, sha256_file=sha256(data).hexdigest(),
                            canonical_msb_interleaved_dsd_sha256=canonical, bits_field=1))
    (args.new_directory / "manifest.json").write_text(json.dumps(records, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
