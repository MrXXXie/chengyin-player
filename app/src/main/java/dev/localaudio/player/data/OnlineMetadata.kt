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

    fun init(context: Context) {
        if (loaded) return
        loaded = true
        dao = AppDatabase.get(context.applicationContext).trackDao()
        file = File(context.applicationContext.filesDir, "enrichments.json")
        scope.launch {
            mutex.withLock {
                val legacy = readLegacy()
                val stored = runCatching { dao.corrections() }.getOrDefault(emptyList())
                _items.value = legacy + stored.associateBy { it.trackId }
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

    suspend fun saveIfNew(item: TrackEnrichment): Boolean = mutex.withLock {
        if (item.trackId in _items.value) return@withLock false
        dao.saveCorrection(item)
        _items.value = _items.value + (item.trackId to item)
        true
    }

    suspend fun put(item: TrackEnrichment) {
        mutex.withLock {
            dao.saveCorrection(item)
            _items.value = _items.value + (item.trackId to item)
        }
    }
}
