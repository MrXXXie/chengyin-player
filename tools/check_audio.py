"""Offline JVM checks using the project USB AAR and a local Gradle distribution."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
AUDIO = ROOT / "app/src/main/java/dev/localaudio/player/audio"
CHECKS = ("DirectControl", "TrackQueue", "DirectPcm", "DirectHealth", "Dsd", "Spectrum", "Meter", "AiffLayout", "DstBoundary", "DecodeAhead", "PlaybackState")
SOURCES = ("DecodeAhead", "DirectControl", "UsbDirectModels", "SystemOutputGate", "../playback/TrackQueue", "../data/ImportPolicy", "DirectSeek", "WavLayout", "AiffLayout", "LeftAlignedPcm", "DirectHealth", "DsdFiles", "SacdImage", "NativeDsdOutput", "SpectrumAnalyzer")


def unique(directory, pattern):
    paths = list(directory.glob(pattern))
    if len(paths) != 1:
        raise SystemExit(f"Expected one {pattern} in {directory}, found {len(paths)}")
    return paths[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("gradle_home", type=Path, help="unpacked Gradle 9.6.0 directory")
    args = parser.parse_args()
    lib = args.gradle_home.resolve() / "lib"
    aar = unique(ROOT / "local-maven", "**/usbdac-*.aar")
    sources = [AUDIO / f"{name}.kt" for name in SOURCES]
    data = AUDIO.parent / "data"
    sources += [data / "store" / name for name in ("Json.kt", "AtomicFiles.kt")]
    sources += sorted((data / "playbackstate").glob("*.kt"))
    sources += [ROOT / "tools" / f"{name}Check.kt" for name in CHECKS]
    with tempfile.TemporaryDirectory(prefix="chengyin-audio-") as tmp:
        driver = Path(tmp) / "usbdac.jar"
        tests = Path(tmp) / "checks.jar"
        with ZipFile(aar) as package:
            driver.write_bytes(package.read("classes.jar"))
        cp = os.pathsep.join(map(str, (
            unique(lib, "kotlin-stdlib-[0-9]*.jar"),
            unique(lib, "kotlinx-coroutines-core-jvm-*.jar"),
            driver,
        )))
        subprocess.run([
            "java", "-Xmx512m", "-XX:ActiveProcessorCount=2", "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp,
            "-d", tests, *sources,
        ], check=True)
        for name in CHECKS:
            subprocess.run(["java", "-Xmx256m", "-XX:ActiveProcessorCount=2", "-cp", str(tests) + os.pathsep + cp, f"{name}CheckKt"],
                           cwd=ROOT, check=True, timeout=90)


if __name__ == "__main__":
    main()
