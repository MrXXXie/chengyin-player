package dev.localaudio.player.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Local folder cover fallback. Only reads images already present on the device via MediaStore
 * (requires READ_MEDIA_IMAGES); nothing is uploaded. Matching is deliberately narrow:
 * only cover-like filenames (cover/folder/front/albumArt...) in the track's own folder, or the
 * parent folder when the track folder is a Disc/CD folder.
 */
internal object LocalArtwork {
    fun priority(name: String): Int = LocalArtworkPlan.priority(name)
    fun isCoverName(name: String): Boolean = LocalArtworkPlan.isCoverName(name)

    fun needsCover(t: TrackEntity, old: TrackEnrichment?): Boolean = LocalArtworkPlan.needsCover(
        hasEmbeddedArt = t.hasEmbeddedArt,
        hasExistingCoverChoice = old != null && (old.coverFile.isNotBlank() || old.coverUrl.isNotBlank())
    )

    /**
     * Scan local images and apply folder covers to eligible tracks.
     * Returns null when the image permission is unavailable / query is rejected (UI should ask the user).
     */
    suspend fun importFromLocal(
        context: Context,
        tracks: List<TrackEntity>,
        corrections: Map<Long, TrackEnrichment>
    ): LocalCoverResult? = withContext(Dispatchers.IO) {
        EnrichmentStore.awaitReady()
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val images = ArrayList<LocalImage>()
        try {
            resolver.query(
                collection,
                arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.RELATIVE_PATH),
                null, null, null
            )?.use { c ->
                val idAt = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameAt = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val relAt = c.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
                while (c.moveToNext()) {
                    val name = c.getString(nameAt) ?: continue
                    if (!isCoverName(name)) continue
                    val folder = (c.getString(relAt) ?: "").trim('/')
                    if (folder.isEmpty()) continue
                    images += LocalImage(folder, name, ContentUris.withAppendedId(collection, c.getLong(idAt)).toString())
                }
            }
        } catch (_: SecurityException) {
            return@withContext null
        } catch (_: Exception) {
            return@withContext null
        }
        val eligible = tracks.filter { needsCover(it, corrections[it.id]) }
        if (eligible.isEmpty()) return@withContext LocalCoverResult(0, 0, images.size)
        val plan = LocalArtworkPlan.plan(eligible.map { LocalPlanEntry(it.id, it.folder) }, images)
        val byId = tracks.associateBy { it.id }
        val coversDir = File(context.filesDir, "covers")
        var applied = 0
        var used = 0
        for ((uriText, ids) in plan) {
            val bytes = try {
                resolver.openInputStream(Uri.parse(uriText))?.use { it.readNBytes(8388609) }
            } catch (_: Exception) {
                null
            } ?: continue
            if (bytes.size !in 257..8388608) continue
            val path = try {
                cacheCover(coversDir, ids.first(), bytes)
            } catch (_: Exception) {
                null
            } ?: continue
            if (!validCoverFile(path)) continue
            val members = ids.mapNotNull { byId[it] }
            val n = EnrichmentStore.localAlbumArt(members, path)
            if (n > 0) {
                applied += n
                used++
            }
        }
        LocalCoverResult(applied, used, images.size)
    }
}
