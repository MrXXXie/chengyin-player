"""Mutation checks against a sanitized real K17 idle triplet log."""
from pathlib import Path
import sys
from check_k17_idle import check

text = Path(sys.argv[1]).read_text(encoding="utf-8-sig")
frames, crcs = check(text)
assert frames == 1058408
mutations = [
    ("USB stream opened", "USB stream opened\nUSB stream opened"),
    ("USB drained segment=", "USB drained segment=9"),
    ("USB boundary ready=true", "USB boundary ready=false"),
    ("USB boundary ready=true", "USB boundary ready=false\nUSB boundary ready=true"),
    ("USB boundary first write", "unreported"),
    ("DSD gapless", "DSD gapless\nDSD gapless"),
    ("if=1/alt=3", "if=1/alt=1"),
    ("DSD done", "errors = 1\nDSD done"),
    ("DSD EOF", "USB drained\nDSD EOF"),
    ("DSD done", "DSD done stale=true"),
    ("DSD done", "normal drain\nDSD done"),
    ("written=2116816", "written=2116817"),
    ("played=1058408", "played=1058407"),
] + [(crc, "00000000") for crc in crcs]
for old, new in mutations:
    assert old in text
    try:
        check(text.replace(old, new, 1))
    except ValueError:
        continue
    raise AssertionError(old)
print(f"PASS 1 original and {len(mutations)} rejected mutations")
