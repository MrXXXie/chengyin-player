"""Offline device check: stereo PCM zeros and DSD idle patterns, NOT a listening test."""
import argparse
import hashlib
from pathlib import Path
from struct import pack
import wave


def wav(path, rate, bits, seconds):
    with wave.open(str(path), "wb") as f:
        f.setparams((2, bits // 8, rate, 0, "NONE", "none"))
        f.writeframes(bytes(rate * seconds * 2 * (bits // 8)))


def dsf(path, multiple, seconds, extra=0):
    rate = 44100 * multiple
    frames = rate * seconds // 8 + extra
    block = 4096
    size = ((frames + block - 1) // block) * block * 2
    with path.open("xb") as f:
        f.write(pack("<4sQQQ", b"DSD ", 28, 92 + size, 0))
        f.write(pack("<4sQ6IQ2I", b"fmt ", 52, 1, 0, 2, 2, rate, 1, frames * 8, block, 0))
        f.write(pack("<4sQ", b"data", 12 + size))
        for start in range(0, frames, block):
            # DSF bits=1 stores LSB first. Reverse 0x69 (chronological idle) to 0x96.
            plane = (b"\x96" * min(frames - start, block)).ljust(block, b"\0")
            f.write(plane * 2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("new_directory", type=Path)
    root = parser.parse_args().new_directory
    root.mkdir(parents=True, exist_ok=False)
    for name in ("01-disconnect", "02-pcm-switch", "03-dsd-continuous", "04-dsd-switch", "05-high-rate"):
        (root / name).mkdir()
    wav(root / "01-disconnect/PCM_10s.wav", 44100, 16, 10)
    dsf(root / "01-disconnect/DSD64_10s.dsf", 64, 10)
    for i, (rate, bits) in enumerate(((44100, 16), (96000, 24), (48000, 32), (192000, 24), (44100, 16)), 1):
        wav(root / f"02-pcm-switch/{i}_PCM_{rate}_{bits}.wav", rate, bits, 4)
    for i, extra in enumerate((1, 3, 5), 1):
        dsf(root / f"03-dsd-continuous/{i}_DSD64.dsf", 64, 4, extra)
    for i, rate in enumerate((64, 128, 64), 1):
        dsf(root / f"04-dsd-switch/{i}_DSD{rate}.dsf", rate, 4)
    for rate in (256, 512):
        dsf(root / f"05-high-rate/DSD{rate}.dsf", rate, 2)
    with (root / "SHA256SUMS").open("x", encoding="ascii") as sums:
        for path in sorted(root.glob("*/*")):
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            sums.write(f"{digest}  {path.relative_to(root).as_posix()}\n")


if __name__ == "__main__":
    main()
