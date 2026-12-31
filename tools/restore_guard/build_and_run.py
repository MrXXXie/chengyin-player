#!/usr/bin/env python3
"""Preview 16 restore-guard host harness.

Extracts restoreIdentity / applyMergedPlaylists / PlaylistApplyOutcome / toCorrectionBackup /
toEnrichment VERBATIM from the frozen V15ToolsScreen.kt, compiles them together with the real
PlaylistStore, BackupCodec/BackupMerger/BackupModels, MatchRules, Json, AtomicFiles and a host
SharedPreferences stub, then runs the agent06 scenarios (RestoreHarnessBody.kt).

Usage:
  python build_and_run.py --src <src-independent> --gradle <unpacked gradle 9.6.0> --out <dir>
"""
import argparse
import glob
import os
import subprocess
import sys
from pathlib import Path


def unique(paths, label):
    paths = list(paths)
    if len(paths) != 1:
        raise SystemExit(f"{label}: expected 1, found {len(paths)}: {paths}")
    return paths[0]


def extract_v15(v15: Path):
    text = v15.read_text(encoding="utf-8")

    i = text.index("private data class PlaylistApplyOutcome(")
    j = text.index("\n", i)
    outcome = text[i:j]

    i = text.index("private fun restoreIdentity(")
    j = text.index("private fun TrackEnrichment.toCorrectionBackup()", i)
    funcs = text[i:j].rstrip() + "\n"

    i = text.index("private fun TrackEnrichment.toCorrectionBackup()")
    j = text.index("// 4) 播放记忆", i)
    conv = text[i:j]
    k = conv.rfind("\n// ====")
    if k > 0:
        conv = conv[:k]
    conv = conv.rstrip() + "\n"
    return outcome, funcs, conv


def extract_track_enrichment(online: Path):
    text = online.read_text(encoding="utf-8")
    start_marker = '@androidx.room.Entity(tableName = "corrections")'
    end_marker = "\nobject EnrichmentStore"
    if text.count(start_marker) != 1 or text.count(end_marker) != 1:
        raise SystemExit("TrackEnrichment markers changed")
    s = text.index(start_marker)
    e = text.index(end_marker, s)
    return "package dev.localaudio.player.data\n\n" + text[s:e].rstrip() + "\n"


HEADER = """package dev.localaudio.player.ui

import android.content.SharedPreferences
import dev.localaudio.player.data.MatchRules
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.backup.BackupCodec
import dev.localaudio.player.data.backup.BackupDecodeResult
import dev.localaudio.player.data.backup.BackupDocument
import dev.localaudio.player.data.backup.BackupMerger
import dev.localaudio.player.data.backup.CorrectionBackup
import dev.localaudio.player.data.backup.MergeResult
import dev.localaudio.player.data.backup.PlaylistBackup
import dev.localaudio.player.data.backup.RestoreMode
import dev.localaudio.player.data.backup.RestoreOptions
import dev.localaudio.player.data.playlist.PlaylistNames
import dev.localaudio.player.data.playlist.PlaylistStore
import dev.localaudio.player.data.store.AtomicFiles
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// ---- VERBATIM from V15ToolsScreen.kt (current checkout) ----
"""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True, type=Path)
    ap.add_argument("--gradle", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--java", default="java")
    args = ap.parse_args()

    src = args.src.resolve()
    out = args.out.resolve()
    out.mkdir(parents=True, exist_ok=True)
    player = src / "app/src/main/java/dev/localaudio/player"
    scripts = Path(__file__).resolve().parent

    outcome, funcs, conv = extract_v15(player / "ui/V15ToolsScreen.kt")
    body = (scripts / "RestoreHarnessBody.kt").read_text(encoding="utf-8")
    screen = (player / "ui/V15ToolsScreen.kt").read_text(encoding="utf-8")
    commit = screen[screen.index("    suspend fun commitRestore("):screen.index("    fun runRestore(target:")]
    def transaction(start):
        i = screen.index("            val outcome = withContext", screen.index(start))
        j = screen.index("            restoreBusy = false", i)
        return screen[i:j].replace("val outcome = withContext", "return kotlinx.coroutines.withContext").replace(
            "Dispatchers.IO", "kotlinx.coroutines.Dispatchers.IO")
    code = commit + """
    suspend fun runRestore(target: Preview, mode: RestoreMode): RestoreOutcome {
        val merged = if (mode == RestoreMode.REPLACE_PLAYLISTS) target.mergedReplace else target.mergedMerge
    """ + transaction("    fun runRestore(target:") + """
    }
    suspend fun runUndo(): RestoreOutcome {
    """ + transaction("    fun runUndoRestore()") + "    }"
    code = code.replace("restoreWriter", "writer").replace("EnrichmentStore.items.value", "enrich.items")
    code = code.replace("EnrichmentStore.applyBackup", "enrich.applyBackup").replace("AtomicFiles.write(", "writeAtomic(")
    code = code.replace("MaintenanceApplier.loadRelinkMap(context)", "emptyMap()")
    body = body.replace("// INSERT_PRODUCTION", code)
    gen = out / "GenRestoreCheck.kt"
    gen.write_text(
        HEADER
        + outcome + "\n\n" + funcs + "\n" + conv + "\n"
        + "// ---- harness body (production orchestration + scenarios) ----\n"
        + body,
        encoding="utf-8",
    )

    te = out / "TrackEnrichment.kt"
    te.write_text(extract_track_enrichment(player / "data/OnlineMetadata.kt"), encoding="utf-8")

    lib = args.gradle / "lib"
    stdlib = unique(lib.glob("kotlin-stdlib-[0-9]*.jar"), "stdlib")
    coroutines = unique(lib.glob("kotlinx-coroutines-core-jvm-*.jar"), "coroutines")
    compiler = unique(lib.glob("kotlin-compiler-embeddable-*.jar"), "compiler")
    annotations = unique(lib.glob("annotations-*.jar"), "annotations")
    reflect = unique(lib.glob("kotlin-reflect-*.jar"), "reflect")
    scriptrt = unique(lib.glob("kotlin-script-runtime-*.jar"), "script-runtime")

    sources = [
        gen,
        te,
        player / "data/playlist/PlaylistStore.kt",
        player / "data/playlist/M3uMatcher.kt",
        player / "data/playlist/M3uCodec.kt",
        player / "data/MatchRules.kt",
    ]
    sources += sorted((player / "data/backup").glob("*.kt"))
    sources += [player / "data/store/Json.kt", player / "data/store/AtomicFiles.kt"]
    sources += sorted(p for p in (scripts / "stubs").glob("*.kt"))
    sources = [str(p) for p in sources]

    cp = os.pathsep.join(map(str, (stdlib, coroutines, annotations)))
    compiler_cp = os.pathsep.join(map(str, (compiler, stdlib, coroutines, annotations, reflect, scriptrt)))
    jar = out / "restore-harness.jar"
    if jar.exists():
        jar.unlink()

    print(f"[build] {len(sources)} sources")
    r = subprocess.run(
        [args.java, "-Xmx768m", "-XX:ActiveProcessorCount=2", "-cp", compiler_cp,
         "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
         "-no-stdlib", "-no-reflect", "-jvm-target", "17", "-classpath", cp, "-d", str(jar), *sources],
        capture_output=True, text=True, errors="replace",
    )
    sys.stdout.write(r.stdout)
    sys.stderr.write(r.stderr)
    if r.returncode != 0:
        print("COMPILE FAILED")
        return r.returncode

    print("[run] dev.localaudio.player.ui.GenRestoreCheckKt")
    r = subprocess.run(
        [args.java, "-Djava.io.tmpdir=" + str(out), "-Xmx512m", "-XX:ActiveProcessorCount=2", "-cp", str(jar) + os.pathsep + cp,
         "dev.localaudio.player.ui.GenRestoreCheckKt", str(out)],
        capture_output=True, text=True, errors="replace", timeout=180,
    )
    sys.stdout.write(r.stdout)
    sys.stderr.write(r.stderr)
    return r.returncode


if __name__ == "__main__":
    sys.exit(main())
