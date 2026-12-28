package dev.localaudio.player.data

/** Pure planning for local folder artwork (no Android/IO dependencies; unit-testable on the JVM). */

internal data class LocalImage(val folder: String, val name: String, val uri: String)
internal data class LocalCoverResult(val appliedTracks: Int, val usedImages: Int, val scannedImages: Int)
internal data class LocalPlanEntry(val id: Long, val folder: String)

internal object LocalArtworkPlan {
    private val extensions = setOf("jpg", "jpeg", "png", "webp", "bmp")
    private val names = listOf("cover", "folder", "front", "albumart", "albumartsmall", "albumartlarge", "thumb", "封面", "专辑封面", "ジャケット")

    /** Lower is preferred; -1 means not a cover-like image name. Only cover/folder/front/albumArt etc. are considered. */
    fun priority(name: String): Int {
        val base = name.substringBeforeLast('.', name).trim().lowercase()
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in extensions) return -1
        return names.indexOf(base)
    }

    fun isImage(name: String) = name.substringAfterLast('.', "").lowercase() in extensions

    /** Images in a track folder or in a direct subfolder of it (e.g. Artwork/folder.jpg). */
    fun candidateFolder(folder: String, trackFolders: Set<String>): Boolean {
        val f = folder.trim('/').lowercase()
        return f in trackFolders || f.substringBeforeLast('/', "") in trackFolders
    }

    fun paths(t: TrackEntity): List<String> {
        val dir = t.folder.trim('/').lowercase()
        if (dir.isBlank() || dir == "单独导入") return emptyList()
        return if (LocalFallbacks.looksLikeDisc(dir) && dir.count { it == '/' } >= 2)
            listOf(dir, dir.substringBeforeLast('/')) else listOf(dir)
    }

    /** Keep volume identities. Only exact names can disambiguate a shared album directory. */
    fun scopedPlan(tracks: List<TrackEntity>, eligible: Set<Long>, images: List<LocalImage>): Map<String,List<Long>> {
        val named = mutableMapOf<String,MutableMap<String,LocalImage>>()
        val generic = mutableMapOf<String,LocalImage>()
        val childCover = mutableMapOf<String,LocalImage>()
        val trackFolders = tracks.flatMapTo(hashSetOf()) { paths(it) }
        val tie = compareBy<LocalImage>({ priority(it.name) }, { it.name.lowercase() }, { it.uri })
        for (image in images) {
            if (!isImage(image.name)) continue
            val dir = image.folder.trim('/').lowercase()
            val stem = image.name.substringBeforeLast('.').trim().lowercase()
            if (stem.isBlank()) continue
            val choices = named.getOrPut(dir) { mutableMapOf() }
            if (choices[stem]?.let { tie.compare(it, image) <= 0 } != true) choices[stem] = image
            if (isCoverName(image.name)) {
                if (generic[dir]?.let { tie.compare(it, image) <= 0 } != true) generic[dir] = image
                val parent = dir.substringBeforeLast('/', "")
                if (parent.isNotEmpty() && parent != dir && dir !in trackFolders &&
                    childCover[parent]?.let { tie.compare(it, image) <= 0 } != true) childCover[parent] = image
            }
        }
        val identities = mutableMapOf<String,MutableSet<Pair<String,String>>>()
        for (track in tracks) for (dir in paths(track)) {
            if (dir in named || dir in childCover) identities.getOrPut(dir) { mutableSetOf() }
                .add(track.album.trim().lowercase() to track.albumArtist.trim().lowercase())
        }
        val out = linkedMapOf<String,MutableList<Long>>()
        for (track in tracks) {
            if (track.id !in eligible) continue
            for (dir in paths(track)) {
                val choices = named[dir]
                val album = track.album.trim().lowercase()
                val disc = if (track.mimeType == "audio/x-dsd-iso")
                    track.displayName.substringBeforeLast('.').trim().lowercase() else ""
                val single = identities[dir]?.size == 1
                // Own-folder cover names win; one-level Artwork-like subfolder is only a fallback
                // for a single-album folder so mixed albums are never cross-assigned.
                val best = choices?.get(disc)
                    ?: (if (single) choices?.get(album) ?: generic[dir] ?: childCover[dir] else null)
                    ?: continue
                out.getOrPut(best.uri) { mutableListOf() }.add(track.id)
                break
            }
        }
        return out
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
