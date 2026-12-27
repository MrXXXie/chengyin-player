package dev.localaudio.player.data

import java.io.File

/** Pure cover-cache retention policy (no Android dependencies; unit-testable on the JVM). */

/** All cover paths currently referenced by corrections (absolute normalized paths). */
internal fun coverReferencePaths(paths: Iterable<String>): Set<String> =
    paths.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        .mapTo(hashSetOf()) { File(it).absoluteFile.normalize().path }

/**
 * Unreferenced cache files safe to reclaim:
 * - `*.img` files inside the app-private covers directory that no correction references;
 * - stale `cover_*.tmp` files left behind by interrupted writes (older than [minAgeMs]).
 * Fresh files are skipped to avoid racing an in-flight preview/download (e.g. AlbumReviewDialog
 * downloads a preview before the user confirms it — it becomes referenced only after confirmation).
 */
internal fun unusedCoverFiles(
    dir: File,
    referenced: Set<String>,
    now: Long = System.currentTimeMillis(),
    minAgeMs: Long = 60_000L
): List<File> {
    val refs = referenced.mapTo(hashSetOf()) { File(it).absoluteFile.normalize().path }
    return dir.listFiles().orEmpty().filter { f ->
        f.isFile && (f.extension == "img" || (f.name.startsWith("cover_") && f.extension == "tmp"))
    }.filter { f -> f.absoluteFile.normalize().path !in refs }
        .filter { f -> now - f.lastModified() >= minAgeMs }
}

/** Delete unreferenced cover cache files; returns (file count, freed bytes). */
internal fun cleanupUnusedCovers(
    dir: File,
    referenced: Set<String>,
    now: Long = System.currentTimeMillis(),
    minAgeMs: Long = 60_000L
): Pair<Int, Long> {
    var count = 0
    var bytes = 0L
    for (f in unusedCoverFiles(dir, referenced, now, minAgeMs)) {
        val size = f.length()
        if (f.delete()) {
            count++
            bytes += size
        }
    }
    return count to bytes
}
