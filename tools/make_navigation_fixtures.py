"""Create a fresh, silent MediaStore fixture directory for the RC5 library checks."""
import argparse
from pathlib import Path
from struct import pack


def chunk(key: str, data: bytes) -> bytes:
    return key.encode("ascii") + pack("<I", len(data)) + data + b"\0" * (len(data) % 2)


def write_track(folder: Path, index: int, title: str, artist: str, album: str, seconds: int):
    tags = {"INAM": title, "IART": artist, "IPRD": album, "ITRK": str(index)}
    info = b"INFO" + b"".join(chunk(k, (v + "\0").encode()) for k, v in tags.items())
    fmt = pack("<HHIIHH", 1, 1, 16000, 32000, 2, 16)
    data = chunk("fmt ", fmt) + chunk("LIST", info) + chunk("data", bytes(32000 * seconds))
    (folder / f"test{index:03}.wav").write_bytes(chunk("RIFF", b"WAVE" + data))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="New directory; existing paths are rejected")
    folder = parser.parse_args().output
    folder.mkdir(parents=True, exist_ok=False)
    # Deliberately different file and title order, two expanders, sparse final stops.
    letters = "AAAABBBBCCCCDDDD" + "E" * 12 + "GL"
    for i, letter in enumerate(reversed(letters), 1):
        write_track(folder, i, f"{letter} Demo {i:02}", "Anchor Artist",
                    f"Release {(i - 1) % 8 + 1:02}", 300 if letter == "L" else 12)
    for i, letter in enumerate("ABCDEFGHIJKLMNOPQRSTUVWXYZ", 101):
        write_track(folder, i, f"{letter} Other", "Scale Artist", f"{letter} Scale", 5)


if __name__ == "__main__":
    main()
