package dev.localaudio.player.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Online enrichment result for one track. Never modifies the audio file itself. */
data class TrackEnrichment(
    val trackId: Long,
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
    private lateinit var file: File

    fun init(context: Context) {
        if (loaded) return
        file = File(context.applicationContext.filesDir, "enrichments.json")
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
        _items.value = map
        loaded = true
    }

    fun get(trackId: Long): TrackEnrichment? = _items.value[trackId]

    suspend fun put(item: TrackEnrichment) {
        mutex.withLock {
            val map = LinkedHashMap(_items.value)
            map[item.trackId] = item
            _items.value = map
            withContext(Dispatchers.IO) { persist(map) }
        }
    }

    suspend fun putAll(items: List<TrackEnrichment>) {
        if (items.isEmpty()) return
        mutex.withLock {
            val map = LinkedHashMap(_items.value)
            items.forEach { map[it.trackId] = it }
            _items.value = map
            withContext(Dispatchers.IO) { persist(map) }
        }
    }

    suspend fun clearTrack(trackId: Long) {
        mutex.withLock {
            val map = LinkedHashMap(_items.value)
            map.remove(trackId)
            _items.value = map
            withContext(Dispatchers.IO) { persist(map) }
        }
    }

    private fun persist(map: Map<Long, TrackEnrichment>) {
        try {
            val arr = JSONArray()
            map.values.forEach { e ->
                arr.put(
                    JSONObject()
                        .put("trackId", e.trackId)
                        .put("title", e.title)
                        .put("artist", e.artist)
                        .put("album", e.album)
                        .put("coverUrl", e.coverUrl)
                        .put("coverFile", e.coverFile)
                        .put("lyricsPlain", e.lyricsPlain)
                        .put("lyricsSynced", e.lyricsSynced)
                        .put("lyricsSource", e.lyricsSource)
                        .put("source", e.source)
                        .put("confidence", e.confidence)
                        .put("updatedAt", e.updatedAt)
                )
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }
}
