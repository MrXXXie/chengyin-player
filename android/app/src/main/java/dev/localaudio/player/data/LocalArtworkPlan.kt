package dev.localaudio.player.data

/** Pure planning for local folder artwork (no Android/IO dependencies; unit-testable on the JVM). */

internal data class LocalImage(val folder: String, val name: String, val uri: String)
internal data class LocalCoverResult(val appliedTracks: Int, val usedImages: Int, val scannedImages: Int)
internal data class LocalPlanEntry(val id: Long, val folder: String)

internal object LocalArtworkPlan {
    private val extensions = setOf("jpg", "jpeg", "png", "webp", "bmp")
    private val names = listOf("cover", "folder", "front", "albumart", "albumartsmall", "albumartlarge", "thumb")

    /** Lower is preferred; -1 means not a cover-like image name. Only cover/folder/front/albumArt etc. are considered. */
    fun priority(name: String): Int {
        val base = name.substringBeforeLast('.', name).trim().lowercase()
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in extensions) return -1
        return names.indexOf(base)
    }

    fun isCoverName(name: String): Boolean = priority(name) >= 0

    /** Eligible for a local cover only when there is no embedded artwork and no existing cover choice at all. */
    fun needsCover(hasEmbeddedArt: Boolean, hasExistingCoverChoice: Boolean): Boolean =
        !hasEmbeddedArt && !hasExistingCoverChoice

    /**
     * Map eligible tracks to the best cover-like image of their folder (or Disc/CD parent).
     * Result: image URI -> track ids sharing that image. Never uses album identity or online data to guess.
     */
    fun plan(entries: List<LocalPlanEntry>, images: List<LocalImage>): LinkedHashMap<String, List<Long>> {
        val best = HashMap<String, LocalImage>()
        for (img in images) {
            if (!isCoverName(img.name)) continue
            val key = img.folder.trim('/').lowercase()
            if (key.isEmpty()) continue
            val cur = best[key]
            if (cur == null || priority(img.name) < priority(cur.name) ||
                (priority(img.name) == priority(cur.name) && img.name.lowercase() < cur.name.lowercase())) {
                best[key] = img
            }
        }
        val out = LinkedHashMap<String, MutableList<Long>>()
        for (entry in entries) {
            for (folder in LocalFallbacks.artSearchFolders(entry.folder)) {
                val img = best[folder.lowercase()] ?: continue
                out.getOrPut(img.uri) { mutableListOf() } += entry.id
                break
            }
        }
        return LinkedHashMap(out.mapValues { it.value.toList() })
    }
}
