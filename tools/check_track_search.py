"""Host search equivalence + synthetic timing. Use: python3 tools/check_track_search.py GRADLE_DIR [--baseline]
Only ASCII fields exercise the host lookup. Unavailable Android ICU explicitly throws;
full native/ICU parity and actual input/IME remain in LibrarySearchProbe on Android.
No downloading, Gradle invocation or device access. Temporary output follows TMPDIR.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
PLAYER = ROOT / "app/src/main/java/dev/localaudio/player"
PROBE = ROOT / "app/src/androidTest/java/dev/localaudio/player/IndexDemandCheck.kt"
BASE = "74c91925c594abd0d411352a48e672726589c5a2"


def run():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("gradle", type=Path)
    p.add_argument("--baseline", action="store_true", help="measure frozen Preview 10 code and old editor behavior")
    a = p.parse_args()
    lib = a.gradle / "lib"
    def jar(stem):
        found = list(lib.glob(stem + "-[0-9]*.jar"))
        if len(found) != 1:
            raise ValueError(f"Expected one local {stem} in Gradle lib")
        return str(found[0])
    deps = [jar(x) for x in ("kotlin-stdlib", "kotlinx-coroutines-core-jvm", "annotations")]
    compiler = deps + [jar(x) for x in ("kotlin-compiler-embeddable", "kotlin-reflect", "kotlin-script-runtime")]
    java = ["java", "-Xms64m", "-Xmx512m", "-XX:ActiveProcessorCount=2"]
    with tempfile.TemporaryDirectory(prefix="cy-index-") as d:
        tmp = Path(d)
        def file(name, s):
            f = tmp / name
            f.write_text(s, encoding="utf-8")
            return f
        room = file("Room.kt", "package androidx.room\nannotation class Entity(val tableName: String)\n"
                    "@Target(AnnotationTarget.FIELD) annotation class PrimaryKey\n")
        icu = file("HostIcu.kt", 'package android.icu.text\nclass Transliterator { '
                   'fun transliterate(s: String): String = error("Android ICU unavailable on host: $s"); '
                   'companion object { fun getInstance(s:String) = Transliterator() } }')
        def source(rel):
            if not a.baseline:
                return PLAYER / rel
            data = subprocess.check_output(["git", "-C", str(ROOT), "show", BASE + ":" +
                                            (PLAYER / rel).relative_to(ROOT).as_posix()])
            return file(Path(rel).name, data.decode("utf-8"))
        prod = [source(n) for n in ("data/TrackEntity.kt", "data/LibraryOrdering.kt",
                                    "ui/LibraryLookup.kt", "ui/TrackSearch.kt")]
        probe = PROBE if not a.baseline else file("NoDemandCheck.kt",
                'package dev.localaudio.player\ninternal suspend fun checkIndexDemand(): Unit = error("baseline only")')
        out = str(tmp / "check.jar")
        subprocess.run(java + ["-cp", os.pathsep.join(compiler), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
            "-no-stdlib", "-no-reflect", "-classpath", os.pathsep.join(deps), "-d", out,
            *map(str, [room, icu, *prod, probe, ROOT / "tools/IndexScaleCheck.kt"])], check=True)
        subprocess.run(java + ["-cp", os.pathsep.join(deps + [out]), "dev.localaudio.player.IndexScaleCheckKt"] +
                       (["--baseline"] if a.baseline else []), check=True)


if __name__ == "__main__":
    run()
