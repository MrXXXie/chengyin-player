package dev.localaudio.player.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Online enrichment result for one track. Never modifies the audio file itself. */
@androidx.room.Entity(tableName = "corrections")
data class TrackEnrichment(
    @androidx.room.PrimaryKey val trackId: Long,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val coverFile: String = "",
    val lyricsPlain: String = "",
    val lyricsSynced: String = "",
    val lyricsSource: String = "",
    val source: String = "",
    val confidence: Int = 0,
    val updatedAt: Long = 0L
) {
    val hasLyrics: Boolean get() = lyricsPlain.isNotBlank() || lyricsSynced.isNotBlank()
    // Legacy entries store one source. Mixed edits retain per-field provenance in the same column.
    fun origin(field: String): String {
        if (!source.startsWith("字段|")) return source
        return source.split('|').firstOrNull { it.startsWith("$field=") }?.substringAfter('=').orEmpty()
    }
    fun origins(title: String=origin("标题"), artist:String=origin("歌手"),
                album:String=origin("专辑"), art:String=origin("封面")) =
        "字段|标题=$title|歌手=$artist|专辑=$album|封面=$art"

    val hasCover: Boolean get() = coverFile.isNotBlank() && File(coverFile).exists()
}

object EnrichmentStore {
    private val _items = MutableStateFlow<Map<Long, TrackEnrichment>>(emptyMap())
    val items: StateFlow<Map<Long, TrackEnrichment>> = _items.asStateFlow()

    private val mutex = Mutex()
    private var loaded = false
    private lateinit var dao: TrackDao
    private val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    private lateinit var file: File

    private val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
    suspend fun awaitReady() = ready.await()

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        loaded = true
        dao = AppDatabase.get(context.applicationContext).trackDao()
        file = File(context.applicationContext.filesDir, "enrichments.json")
        scope.launch {
            try {
                _items.value = readLegacy() + dao.corrections().associateBy { it.trackId }
                ready.complete(Unit)
            } catch (e: Exception) {
                ready.completeExceptionally(e)
            }
        }
    }

    // Keep v1.1.0 data intact. A confirmed Room correction always wins over the legacy JSON.
    private fun readLegacy(): Map<Long, TrackEnrichment> {
        val map = HashMap<Long, TrackEnrichment>()
        try {
            if (file.exists()) {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    try {
                        val o = arr.getJSONObject(i)
                        val id = o.optLong("trackId")
                        fun s(k: String): String = if (o.has(k) && !o.isNull(k)) o.optString(k) else ""
                        if (id != 0L) {
                            map[id] = TrackEnrichment(
                                trackId = id,
                                title = s("title"),
                                artist = s("artist"),
                                album = s("album"),
                                coverUrl = s("coverUrl"),
                                coverFile = s("coverFile"),
                                lyricsPlain = s("lyricsPlain"),
                                lyricsSynced = s("lyricsSynced"),
                                lyricsSource = s("lyricsSource"),
                                source = s("source"),
                                confidence = o.optInt("confidence"),
                                updatedAt = o.optLong("updatedAt")
                            )
                        }
                    } catch (_: Throwable) {
                        // Skip a single corrupt entry, keep the rest.
                    }
                }
            }
        } catch (_: Throwable) {
            // A corrupt cache must never break the library; keep a backup instead of silently losing it.
            try {
                if (file.exists()) {
                    file.copyTo(File(file.parentFile, "enrichments.corrupt.json"), overwrite = true)
                }
            } catch (_: Throwable) {
            }
            map.clear()
        }
        return map
    }

    fun get(trackId: Long): TrackEnrichment? = _items.value[trackId]

    // A stale dialog or network response must not overwrite a more recent correction.
    suspend fun save(expected: TrackEnrichment?, item: TrackEnrichment): Boolean {
        awaitReady()
        return mutex.withLock {
            if (get(item.trackId) != expected) return@withLock false
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.saveCorrection(item)
                _items.value = _items.value + (item.trackId to item)
            }
            true
        }
    }
}

fun TrackEntity.resolved(e: TrackEnrichment?) = if (e == null) this else copy(
    title = e.title.ifBlank { title }, artist = e.artist.ifBlank { artist }, album = e.album.ifBlank { album })

internal fun supplement(track: TrackEntity, old: TrackEnrichment?, candidate: TrackEnrichment): TrackEnrichment {
    require(candidate.trackId == track.id && candidate.confidence >= 95)
    val base = old ?: TrackEnrichment(track.id)
    val current = track.resolved(old)
    val manualImage = base.origin("封面").contains("人工") && base.coverFile.isNotBlank()
    val art = !track.hasEmbeddedArt && (!manualImage || base.coverUrl.isNotBlank() && base.coverUrl == candidate.coverUrl) &&
        !validCoverFile(base.coverFile) && validCoverFile(candidate.coverFile) &&
        (base.coverUrl.isBlank() || base.coverUrl == candidate.coverUrl) &&
        (current.album.isBlank() || MatchRules.artwork(current.album, candidate.album))
    val lyrics = !base.hasLyrics && track.localLyrics.isBlank() && candidate.hasLyrics
    return base.copy(
        artist = if (current.artist.isBlank()) candidate.artist else base.artist,
        album = if (current.album.isBlank()) candidate.album else base.album,
        coverFile = if (art) candidate.coverFile else base.coverFile,
        coverUrl = if (art) candidate.coverUrl else base.coverUrl,
        lyricsPlain = if (lyrics) candidate.lyricsPlain else base.lyricsPlain,
        lyricsSynced = if (lyrics) candidate.lyricsSynced else base.lyricsSynced,
        lyricsSource = if (lyrics) candidate.lyricsSource else base.lyricsSource,
        source = if (old == null) "自动 · ${candidate.source}" else base.origins(
            artist=if(current.artist.isBlank()) candidate.source else base.origin("歌手"),
            album=if(current.album.isBlank()) candidate.source else base.origin("专辑"),
            art=if(art && !manualImage) candidate.source else base.origin("封面")),
        confidence = old?.confidence ?: candidate.confidence,
        updatedAt = candidate.updatedAt
    )
}
