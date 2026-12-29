"""Exercise the actual USB playback worker on a QA emulator. No audio output or USB device."""
import argparse
from pathlib import Path
import re
import secrets
from struct import pack, unpack_from
import subprocess
import tempfile
import wave

PACKAGE = "dev.localaudio.player.qa.integration"


def fixtures(folder, ffmpeg, wavpack):
    # Signed, low-level non-musical data; the reference comes from the input, not a decoder.
    def pcm(name, rate, bits, frames):
        width = bits // 8
        span = 31 << (bits - 16)
        data = b"".join(((i * 9973 + i // 43) % span - span // 2).to_bytes(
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--wavpack", help="WavPack CLI for additional hybrid correction checks")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-[0-9]+", args.serial):
        parser.error("Select a dedicated Android emulator")

    def adb(*parts):
        return subprocess.check_output([args.adb, "-s", args.serial, *parts], timeout=120).decode().strip()

    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        parser.error("Not an emulator")
    token = "cy-direct-" + secrets.token_hex(8)
    remote, cache = "/data/local/tmp/" + token, "cache/" + token
    with tempfile.TemporaryDirectory() as tmp:
        fixtures(Path(tmp), args.ffmpeg, args.wavpack)
        try:
            adb("push", tmp, remote)
            adb("shell", "run-as", PACKAGE, "cp", "-R", remote, cache)
            result = adb("shell", "am", "instrument", "-w", "-r", "-e", "direct", token,
                         PACKAGE + ".test/dev.localaudio.player.OfflineTraceProbe")
            print(result)
            if (not result.endswith("INSTRUMENTATION_CODE: -1") or "DIRECT PASS" not in result or
                    (args.wavpack and "PASS WV+WVC" not in result)):
                raise SystemExit("USB worker checks failed")
        finally:
            adb("shell", "run-as", PACKAGE, "rm", "-rf", cache)
            adb("shell", "rm", "-rf", remote)


if __name__ == "__main__":
    main()
