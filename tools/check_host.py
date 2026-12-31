#!/usr/bin/env python3
"""Run offline synthetic host checks. Usage: python3 tools/check_host.py <gradle_home>

Requires JDK 21 (JAVA_HOME or PATH) and an unpacked Gradle 9.6.0 distribution.
Uses the Kotlin compiler and libraries shipped with that distribution; it never
runs Gradle, downloads dependencies, or accesses devices. JSON is written to
stdout, progress and failures to stderr. All generated files are temporary.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import zipfile

# Import the shared legacy definitions without writing __pycache__ in the
# checkout, including when invoked exactly as documented (without -B).
sys.dont_write_bytecode = True
from check_audio import AUDIO, CHECKS as AUDIO_CHECKS, ROOT, SOURCES as AUDIO_SOURCES

PLAYER = ROOT / "app/src/main/java/dev/localaudio/player"
# Each entry is a standalone main in tools/<name>Check.kt. Keep the legacy
# audio checks and add pure navigation, metadata, playlist, backup and migration.
JVM_CHECKS = AUDIO_CHECKS + (
    "PatchedRegression", "LibraryTabs", "LetterScale", "Sorting",
    "Album", "AlbumGrouping", "Candidate", "LocalMetadata", "M3u",
    "Maintenance", "Backup",
)
EXTRA_SOURCES = (
    "ui/LibraryTabs.kt", "ui/LetterScale.kt", "ui/AlbumWallLayout.kt",
    "data/TrackEntity.kt", "data/LibraryOrdering.kt", "data/AlbumRules.kt",
    "data/AlbumGrouping.kt", "data/MatchRules.kt", "data/LocalFallbacks.kt",
    "data/LocalArtworkPlan.kt", "data/CachePolicy.kt",
    "data/maintenance/LibraryMaintenance.kt",
    "data/playlist/M3uCodec.kt", "data/playlist/M3uMatcher.kt",
)
JVM_FLAGS = ("-Xmx512m", "-XX:ActiveProcessorCount=2")


def unique(paths, label):
    matches = list(paths)
    if len(matches) != 1:
        raise ValueError(f"{label}: expected one local file, found {len(matches)}")
    return matches[0]


def java21():
    home = os.environ.get("JAVA_HOME")
    if home:
        java = Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java")
        javac = Path(home) / "bin" / ("javac.exe" if os.name == "nt" else "javac")
    else:
        import shutil
        java = shutil.which("java")
        javac = shutil.which("javac")
        if not java or not javac:
            raise ValueError("JDK 21 not found; set JAVA_HOME")
    version = subprocess.run([str(javac), "-version"], capture_output=True, text=True,
                             timeout=15, check=True)
    if not re.search(r"\bjavac 21(?:\.|\s|$)", version.stdout + version.stderr):
        raise ValueError("JDK 21 required; javac reported " + (version.stdout + version.stderr).strip())
    runtime = subprocess.run([str(java), "-version"], capture_output=True, text=True,
                             timeout=15, check=True)
    if not re.search(r'version "21(?:\.|")', runtime.stdout + runtime.stderr):
        raise ValueError("Java runtime must also be JDK 21")
    return str(java)


def build_inputs(gradle, tmp):
    lib = gradle / "lib"
    if not (lib / "gradle-base-services-9.6.0.jar").is_file():
        raise ValueError("Expected an unpacked Gradle 9.6.0 directory")
    stdlib = unique(lib.glob("kotlin-stdlib-[0-9]*.jar"), "Kotlin stdlib")
    coroutines = unique(lib.glob("kotlinx-coroutines-core-jvm-*.jar"), "coroutines")
    compiler = unique(lib.glob("kotlin-compiler-embeddable-*.jar"), "Kotlin compiler")
    annotations = unique(lib.glob("annotations-*.jar"), "JVM annotations")
    aar = unique((ROOT / "local-maven").glob("**/usbdac-*.aar"), "USB AAR")
    driver = tmp / "usbdac.jar"
    with zipfile.ZipFile(aar) as archive:
        driver.write_bytes(archive.read("classes.jar"))

    # Compile real Room-annotated data classes without Android/Room runtime.
    # These are annotation-only stubs, not replacement product logic. The
    # image decoder cannot run on a host: fail loudly if a test invokes it.
    room = tmp / "RoomAnnotations.kt"
    room.write_text("package androidx.room\nannotation class Entity(val tableName: String)\n"
                    "annotation class PrimaryKey\n", encoding="utf-8")
    cover = tmp / "HostImageBoundary.kt"
    cover.write_text('package dev.localaudio.player.data\n'
                     'internal fun validCoverFile(path: String): Boolean = '
                     'error("Android image decoding is not available in host checks: $path")\n',
                     encoding="utf-8")
    # TrackEnrichment is declared alongside Android-dependent services. Copy
    # the exact declaration from the live source; no duplicate test model.
    online = PLAYER / "data/OnlineMetadata.kt"
    text = online.read_text(encoding="utf-8")
    start_marker = '@androidx.room.Entity(tableName = "corrections")'
    end_marker = "\nobject EnrichmentStore"
    if text.count(start_marker) != 1 or text.count(end_marker) != 1:
        raise ValueError("TrackEnrichment source declaration markers changed")
    start = text.index(start_marker)
    end = text.index(end_marker, start)
    model = tmp / "TrackEnrichment.kt"
    model.write_text("package dev.localaudio.player.data\n\n" + text[start:end].rstrip() + "\n",
                     encoding="utf-8")

    sources = [AUDIO / (n + ".kt") for n in AUDIO_SOURCES]
    sources += [PLAYER / n for n in EXTRA_SOURCES]
    sources += sorted((PLAYER / "data/store").glob("*.kt"))
    sources += sorted((PLAYER / "data/playbackstate").glob("*.kt"))
    sources += sorted((PLAYER / "data/backup").glob("*.kt"))
    sources += [room, cover, model]
    sources += [ROOT / "tools" / (name + "Check.kt") for name in JVM_CHECKS]
    # ImportPolicy and the store files are shared with audio; avoid passing a
    # Kotlin file twice under distinct ../ spellings.
    sources = list(dict.fromkeys(p.resolve() for p in sources))
    missing = [str(p) for p in sources if not p.is_file()]
    if missing:
        raise ValueError("Missing source files: " + ", ".join(missing))
    cp = os.pathsep.join(map(str, (stdlib, coroutines, annotations, driver)))
    # The compiler's transitive dependencies are supplied by Gradle's lib.
    compiler_cp = os.pathsep.join(map(str, (compiler, stdlib, coroutines, annotations,
        unique(lib.glob("kotlin-reflect-*.jar"), "Kotlin reflection"),
        unique(lib.glob("kotlin-script-runtime-*.jar"), "Kotlin script runtime"))))
    return sources, cp, compiler_cp


def run_case(name, kind, args, env, timeout):
    begin = time.monotonic()
    try:
        p = subprocess.run(list(map(str, args)), cwd=ROOT, env=env, stdout=subprocess.PIPE,
                           stderr=subprocess.STDOUT, text=True, errors="replace", timeout=timeout)
        code, output = p.returncode, p.stdout
    except subprocess.TimeoutExpired:
        code, output = 124, f"Timed out after {timeout}s"
    except OSError as exc:
        code, output = 127, str(exc)
    # unittest discovery exits 0 even when it finds no tests. Treat that as
    # a failure rather than silently accepting an empty test selection.
    unit_count = None
    if "unittest" in args:
        match = re.search(r"Ran (\d+) tests? in ", output)
        unit_count = int(match.group(1)) if match else 0
        if code == 0 and unit_count == 0:
            code = 1
            output += "\nNo unittest cases were executed."
    status = "PASS" if code == 0 else "FAIL"
    print(f"{status} {name}", file=sys.stderr, flush=True)
    if code:
        print(output[-12000:], file=sys.stderr, flush=True)
    # Preserve each suite's own assertion summary when it supplies one.
    lines = [line.strip() for line in output.splitlines() if line.strip()]
    summary = lines[-1] if lines else ""
    if kind == "build" and code == 0:
        summary = "Kotlin compilation succeeded"
    if unit_count is not None:
        summary = f"{unit_count} unittest cases; {summary}"
    result = {"name": name, "kind": kind, "status": status, "exit_code": code,
              "seconds": round(time.monotonic() - begin, 2), "summary": summary}
    if unit_count is not None:
        result["tests_run"] = unit_count
    return result


def snapshot(sources):
    """Hash repository inputs, including source-audit and Python fixtures."""
    import hashlib
    audit = (
        "tools/check_host.py", "tools/check_host_migration.py", "tools/check_audio.py", "tools/check_migration_6_7.py",
        "tools/check_c2_align.py", "tools/c2_align.py", "tools/test_k17_idle.py",
        "tools/check_k17_idle.py", "server/metadata.py", "server/test_metadata.py",
        "tools/test_audio_trace.py", "tools/analyze_audio_trace.py",
        "tools/test_library_scale.py", "tools/probe_direct_android.py", "tools/probe_reliability.py",
        "tools/run_reliability.py",
        "app/src/main/java/dev/localaudio/player/audio/AudioTrace.kt",
        "docs/companion/SIMULATED-phone.csv", "docs/companion/SIMULATED-c2.csv",
        "app/src/main/java/dev/localaudio/player/data/OnlineMetadata.kt",
        "app/src/main/java/dev/localaudio/player/data/AppDatabase.kt",
        "app/src/main/java/dev/localaudio/player/data/playlist/PlaylistStore.kt",
        "app/src/main/java/dev/localaudio/player/data/LibraryRepository.kt",
        "app/src/main/java/dev/localaudio/player/playback/PlaybackService.kt",
    )
    paths = {p for p in sources if ROOT in p.parents}
    paths.update(ROOT / p for p in audit)
    paths.add(unique((ROOT / "local-maven").glob("**/usbdac-*.aar"), "USB AAR"))
    return {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in paths}


def synthetic_k17(path):
    import zlib
    rate = 44100 * 64
    frames = [rate // 8 + n for n in (1, 3, 4)]
    crcs = [f"{zlib.crc32(bytes([0x69]) * (2*n)):08X}" for n in frames]
    lines = [f"DSD negotiated: enc=DSD_NATIVE if=1/alt=3 mode=k17_raw src=DSD {rate}Hz/2ch startFrame=0 segment=1",
             "USB stream opened enc=DSD_NATIVE if=1/alt=3 segment=1",
             "USB first write bytes=8 segment=1"]
    for k in range(2):
        end = sum(frames[:k+1])
        lines += [f"DSD boundary mode=k17_raw rate={rate} nextRate={rate} ch=2 nextCh=2 end={end}",
                  f"USB boundary ready=true rate={rate//8} initial={end-1} played={end} end={end}",
                  f"DSD gapless enc=DSD_NATIVE byteFrame={end} crc={crcs[k]}",
                  "USB boundary first write bytes=8 segment=1"]
    lines += [f"DSD EOF written={2*sum(frames)} crc={crcs[-1]}",
              f"USB drained segment=1 played={sum(frames)}",
              "DSD done drained=true locked=true active=true stale=false timeouts=0 errors=0 underruns=0 lost=0 bp=Verified"]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("gradle_home", type=Path, help="unpacked Gradle 9.6.0 directory")
    args = parser.parse_args()
    results = []
    changed = []
    try:
        java = java21()
        with tempfile.TemporaryDirectory(prefix="chengyin-host-") as folder:
            tmp = Path(folder)
            sources, cp, compiler_cp = build_inputs(args.gradle_home.resolve(), tmp)
            before = snapshot(sources)
            env = os.environ.copy()
            # Ignore inherited JVM/Python flags that could disable assertions,
            # redirect temp files outside this run, or load agents.
            for key in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS",
                        "PYTHONOPTIMIZE", "PYTHONPYCACHEPREFIX"):
                env.pop(key, None)
            env.update({"TMPDIR": folder, "TMP": folder, "TEMP": folder,
                        "PYTHONDONTWRITEBYTECODE": "1"})
            classes = tmp / "checks.jar"
            flags = [*JVM_FLAGS, f"-Djava.io.tmpdir={tmp}", "-XX:-UsePerfData"]
            compile_result = run_case("compile", "build", [
                java, *flags, "-cp", compiler_cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp,
                "-d", classes, *sources], env, 240)
            results.append(compile_result)
            for name in JVM_CHECKS:
                if compile_result["status"] != "PASS":
                    results.append({"name": name, "kind": "jvm", "status": "BLOCKED",
                                    "exit_code": None, "seconds": 0, "summary": "compilation failed"})
                    continue
                main_class = ("check." if name == "PatchedRegression" else "") + name + "CheckKt"
                results.append(run_case(name, "jvm", [
                    java, "-Xmx256m", "-XX:ActiveProcessorCount=2", "-XX:-UsePerfData",
                    f"-Djava.io.tmpdir={tmp}", "-cp", str(classes) + os.pathsep + cp, main_class], env, 90))

            fixture = tmp / "synthetic-k17.log"
            synthetic_k17(fixture)
            py = [sys.executable, "-E", "-B"]
            tests = (
                ("trace-contract", [*py, "-m", "unittest", "discover", "-s", ROOT / "tools",
                                    "-p", "test_audio_trace.py"]),
                ("library-scale-contract", [*py, "-m", "unittest", "discover", "-s", ROOT / "tools",
                                            "-p", "test_library_scale.py"]),
                ("migration-6-7", [*py, ROOT / "tools/check_migration_6_7.py"]),
                ("migration-current-sql", [*py, ROOT / "tools/check_host_migration.py"]),
                ("c2-simulated", [*py, ROOT / "tools/check_c2_align.py"]),
                ("k17-synthetic-mutations", [*py, ROOT / "tools/test_k17_idle.py", fixture]),
                # LocalIntegration.test_lookup binds a socket, so deliberately
                # exclude it from this network-free suite.
                ("metadata-sanitization", [*py, "-m", "unittest", "discover",
                    "-s", ROOT / "server", "-p", "test_metadata.py", "-k", "Sanitization"]),
                ("metadata-editions", [*py, "-m", "unittest", "discover", "-s",
                    ROOT / "server", "-p", "test_metadata.py", "-k", "test_editions"]),
            )
            for name, cmd in tests:
                results.append(run_case(name, "python", cmd, env, 60))
            after = snapshot(sources)
            changed = sorted(p for p in before.keys() | after.keys() if before.get(p) != after.get(p))
            if changed:
                results.append({"name": "source-stability", "kind": "integrity", "status": "FAIL",
                                "exit_code": 1, "seconds": 0, "summary": "Inputs changed during run"})
                print("FAIL source-stability: " + ", ".join(changed), file=sys.stderr)
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, subprocess.SubprocessError) as exc:
        print(f"SETUP FAIL: {exc}", file=sys.stderr, flush=True)
        results.append({"name": "setup", "kind": "setup", "status": "FAIL",
                        "exit_code": 1, "seconds": 0, "summary": str(exc)})
    counts = {key.lower(): sum(r["status"] == key for r in results)
              for key in ("PASS", "FAIL", "BLOCKED")}
    counts["total"] = len(results)
    ok = counts["fail"] == 0 and counts["blocked"] == 0 and counts["total"] > 0
    print(json.dumps({"schema": 1, "status": "PASS" if ok else "FAIL",
                      "counts": counts, "source_changed_during_run": changed,
                      "results": results}, ensure_ascii=False))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
