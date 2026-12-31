package dev.localaudio.player.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    val updatedAt: Long = 0L,
    val albumArtist: String = ""
) {
    val hasLyrics: Boolean get() = lyricsPlain.isNotBlank() || lyricsSynced.isNotBlank()
    // Legacy entries store one source. Mixed edits retain per-field provenance in the same column.
    fun origin(field: String): String {
        if (!source.startsWith("字段|")) return source
        return source.split('|').firstOrNull { it.startsWith("$field=") }?.substringAfter('=').orEmpty()
    }
    fun origins(title: String=origin("标题"), artist:String=origin("歌手"),
                album:String=origin("专辑"), art:String=origin("封面"),
                albumArtist:String=origin("专辑艺人")) =
        "字段|标题=$title|歌手=$artist|专辑=$album|封面=$art|专辑艺人=$albumArtist"

    val hasCover: Boolean get() = coverFile.isNotBlank() && validCoverFile(coverFile)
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
                // Same fail-closed field checks as the legacy JSON path: a bad row is dropped, never loaded.
                val stored = dao.corrections().mapNotNull { item ->
                    val title = if (item.title.isEmpty()) "" else MatchRules.cleanMetadataField(item.title)
                    val artist = if (item.artist.isEmpty()) "" else MatchRules.cleanMetadataField(item.artist)
                    val album = if (item.album.isEmpty()) "" else MatchRules.cleanMetadataField(item.album)
                    val albumArtist = if (item.albumArtist.isEmpty()) "" else MatchRules.cleanMetadataField(item.albumArtist)
                    if (title == null || artist == null || album == null || albumArtist == null) return@mapNotNull null
                    item.copy(
                        title = title,
                        artist = artist,
                        album = album,
                        albumArtist = albumArtist,
                        lyricsPlain = MatchRules.cleanLyrics(item.lyricsPlain),
                        lyricsSynced = MatchRules.cleanLyrics(item.lyricsSynced)
                    )
                }.associateBy { it.trackId }
                _items.value = readLegacy() + stored
                ready.complete(Unit)
            } catch (e: Exception) {
                ready.completeExceptionally(e)
            }
        }
    }

    fun isInitialized(): Boolean = loaded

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
                        fun s(k: String): String {
                            if (!o.has(k) || o.isNull(k)) return ""
                            val v = o.opt(k)
                            if (v !is String) throw IllegalArgumentException("unexpected legacy field type")
                            return v
                        }
                        if (id != 0L) {
                            val rawTitle = s("title")
                            val rawArtist = s("artist")
                            val rawAlbum = s("album")
                            val rawAlbumArtist = s("albumArtist")
                            // Empty means "not set" (older files have no albumArtist); anything else must pass.
                            val title: String? = if (rawTitle.isEmpty()) "" else MatchRules.cleanMetadataField(rawTitle)
                            val artist: String? = if (rawArtist.isEmpty()) "" else MatchRules.cleanMetadataField(rawArtist)
                            val album: String? = if (rawAlbum.isEmpty()) "" else MatchRules.cleanMetadataField(rawAlbum)
                            val albumArtist: String? =
                                if (rawAlbumArtist.isEmpty()) "" else MatchRules.cleanMetadataField(rawAlbumArtist)
                            if (title != null && artist != null && album != null && albumArtist != null) {
                                map[id] = TrackEnrichment(
                                    trackId = id,
                                    title = title,
                                    artist = artist,
                                    album = album,
                                    coverUrl = s("coverUrl"),
                                    coverFile = s("coverFile"),
                                    lyricsPlain = MatchRules.cleanLyrics(s("lyricsPlain")),
                                    lyricsSynced = MatchRules.cleanLyrics(s("lyricsSynced")),
                                    lyricsSource = s("lyricsSource"),
                                    source = s("source"),
                                    confidence = o.optInt("confidence"),
                                    updatedAt = o.optLong("updatedAt"),
                                    albumArtist = albumArtist
                                )
                            }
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
    // Share one immutable file across the album. Keep empty overrides empty so rescans still work.
    internal suspend fun albumArt(members: List<TrackEntity>, path: String, url: String, edition: Long): Int {
        require(edition > 0)
        return applyArt(members, path, url, "人工确认 iTunes $edition")
    }

    /** Cover found in a local folder (no network). Origin is recorded separately so it can be undone alone. */
    internal suspend fun localAlbumArt(members: List<TrackEntity>, path: String): Int =
        applyArt(members, path, "", LOCAL_COVER_ORIGIN)

    /**
     * Only tracks without embedded artwork and without any existing cover choice receive the shared file.
     * Other corrected fields (title/artist/album/albumArtist) are preserved; empty overrides stay empty.
     */
    private suspend fun applyArt(members: List<TrackEntity>, path: String, url: String, originLabel: String): Int {
        awaitReady()
        require(originLabel.isNotBlank() && kotlinx.coroutines.withContext(Dispatchers.IO) { validCoverFile(path) })
        return mutex.withLock {
            val changed = members.mapNotNull { t ->
                val old = get(t.id) ?: TrackEnrichment(t.id)
                if (t.hasEmbeddedArt || old.coverFile.isNotBlank() || old.coverUrl.isNotBlank()) return@mapNotNull null
                old.copy(coverFile = path, coverUrl = url, source = old.origins(art = originLabel),
                    updatedAt = System.currentTimeMillis())
            }
            currentCoroutineContext().ensureActive()
            if (changed.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.saveAlbumArt(changed)
                _items.value = _items.value + changed.associateBy { it.trackId }
            }
            changed.size
        }
    }

    internal suspend fun removeAlbumArt(members: List<TrackEntity>, edition: Long): Int =
        removeAlbumArtByOrigin(members, "人工确认 iTunes $edition")

    internal suspend fun removeLocalAlbumArt(members: List<TrackEntity>): Int =
        removeAlbumArtByOrigin(members, LOCAL_COVER_ORIGIN)

    /** Undo only the cover association written by [originLabel]; other corrections and newer choices are kept. */
    internal suspend fun removeAlbumArtByOrigin(members: List<TrackEntity>, originLabel: String): Int {
        awaitReady()
        if (originLabel.isBlank()) return 0
        return mutex.withLock {
            val changed = members.mapNotNull { t ->
                val old = get(t.id) ?: return@mapNotNull null
                if (old.origin("封面") != originLabel) return@mapNotNull null
                old.copy(coverFile = "", coverUrl = "", source = old.origins(art = ""),
                    updatedAt = System.currentTimeMillis())
            }
            if (changed.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.saveAlbumArt(changed)
                _items.value = _items.value + changed.associateBy { it.trackId }
            }
            changed.size
        }
    }

    /** Bulk manual fill: blank song artist <- album artist (including corrected albumArtist), only for missing values. */
    internal suspend fun fillArtistsFromAlbumArtist(tracks: List<TrackEntity>): Int {
        awaitReady()
        return mutex.withLock {
            val now = System.currentTimeMillis()
            val changed = tracks.mapNotNull { t ->
                val old = get(t.id) ?: TrackEnrichment(t.id)
                val info = t.resolved(old)
                if (info.artist.isNotBlank()) return@mapNotNull null
                val candidate = info.albumArtist.trim()
                if (candidate.isEmpty() || candidate.startsWith("未知") || candidate.equals("<unknown>", true)) return@mapNotNull null
                val clean = MatchRules.cleanMetadataField(candidate) ?: return@mapNotNull null
                old.copy(artist = clean, source = old.origins(artist = "人工确认"), updatedAt = now)
            }
            if (changed.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.saveAlbumArt(changed)
                _items.value = _items.value + changed.associateBy { it.trackId }
            }
            changed.size
        }
    }

    /** Bulk manual fill: blank album <- folder leaf (Disc/CD folders and generic folder names are skipped). */
    internal suspend fun fillAlbumsFromFolder(tracks: List<TrackEntity>): Int {
        awaitReady()
        return mutex.withLock {
            val now = System.currentTimeMillis()
            val changed = tracks.mapNotNull { t ->
                val old = get(t.id) ?: TrackEnrichment(t.id)
                if (t.resolved(old).album.isNotBlank()) return@mapNotNull null
                val album = LocalFallbacks.albumFromFolder(t) ?: return@mapNotNull null
                old.copy(album = album, source = old.origins(album = "人工确认"), updatedAt = now)
            }
            if (changed.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.saveAlbumArt(changed)
                _items.value = _items.value + changed.associateBy { it.trackId }
            }
            changed.size
        }
    }

    /** Clear only invalid cached cover references so the track becomes "missing cover" and can be repaired. */
    internal suspend fun clearInvalidCoverRefs(tracks: List<TrackEntity>): Int {
        awaitReady()
        return mutex.withLock {
            val now = System.currentTimeMillis()
            val changed = tracks.mapNotNull { t ->
                val old = get(t.id) ?: return@mapNotNull null
                val path = old.coverFile
                if (path.isBlank() || validCoverFile(path)) return@mapNotNull null
                old.copy(coverFile = "", coverUrl = "", source = old.origins(art = ""), updatedAt = now)
            }
            if (changed.isNotEmpty()) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.saveAlbumArt(changed)
                _items.value = _items.value + changed.associateBy { it.trackId }
            }
            changed.size
        }
    }

    suspend fun save(expected: TrackEnrichment?, item: TrackEnrichment): Boolean {
        awaitReady()
        val title = if (item.title.isEmpty()) "" else MatchRules.cleanMetadataField(item.title)
            ?: throw IllegalArgumentException("标题、歌手、专辑或专辑艺人包含不支持的字符或超长")
        val artist = MatchRules.cleanOptionalField(item.artist)
            ?: throw IllegalArgumentException("标题、歌手、专辑或专辑艺人包含不支持的字符或超长")
        val album = MatchRules.cleanOptionalField(item.album)
            ?: throw IllegalArgumentException("标题、歌手、专辑或专辑艺人包含不支持的字符或超长")
        val albumArtist = MatchRules.cleanOptionalField(item.albumArtist)
            ?: throw IllegalArgumentException("标题、歌手、专辑或专辑艺人包含不支持的字符或超长")
        val clean = item.copy(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            lyricsPlain = MatchRules.cleanLyrics(item.lyricsPlain),
            lyricsSynced = MatchRules.cleanLyrics(item.lyricsSynced)
        )
        return mutex.withLock {
            if (get(clean.trackId) != expected) return@withLock false
            currentCoroutineContext().ensureActive()
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                dao.saveCorrection(clean)
                _items.value = _items.value + (clean.trackId to clean)
            }
            true
        }
    }

    /**
     * v1.5 备份恢复专用：写入一份已经由 [BackupMerger] 做过字段级人工保护合并的完整校正集合。
     * 空值代表“回落原标签”，因此这里不强制标题非空；非法字段条目跳过，不拖垮其余资料。
     * 封面绝对路径只接受本地已有且有效的路径（备份本身不携带 coverFile），不接受外部绝对路径。
     */
    suspend fun applyBackup(items: Map<Long, TrackEnrichment>, expected: Map<Long, TrackEnrichment>,
                            beforeSave: () -> Unit, rollback: () -> Unit,
                            onApplied: (Map<Long, TrackEnrichment>) -> Unit): Int {
        awaitReady()
        val clean = items.values.mapNotNull { raw ->
            if (raw.trackId <= 0L) return@mapNotNull null
            val title = if (raw.title.isEmpty()) "" else MatchRules.cleanMetadataField(raw.title) ?: return@mapNotNull null
            val artist = MatchRules.cleanOptionalField(raw.artist) ?: return@mapNotNull null
            val album = MatchRules.cleanOptionalField(raw.album) ?: return@mapNotNull null
            val albumArtist = MatchRules.cleanOptionalField(raw.albumArtist) ?: return@mapNotNull null
            // Portable backups do not contain images. Keep the local association on undo.
            val local = expected[raw.trackId]
            val coverFile = local?.coverFile.orEmpty()
            raw.copy(
                title = title,
                artist = artist,
                album = album,
                albumArtist = albumArtist,
                coverFile = coverFile,
                coverUrl = if (coverFile.isNotBlank()) local?.coverUrl.orEmpty() else raw.coverUrl.takeIf { it.startsWith("https://") && it.length <= 2048 && !it.contains(' ') }.orEmpty(),
                lyricsPlain = MatchRules.cleanLyrics(raw.lyricsPlain),
                lyricsSynced = MatchRules.cleanLyrics(raw.lyricsSynced),
                lyricsSource = raw.lyricsSource.take(512),
                source = if (coverFile.isNotBlank()) raw.origins(art = local?.origin("封面").orEmpty()) else raw.source.take(512),
                confidence = raw.confidence.coerceIn(0, 100),
                updatedAt = raw.updatedAt.coerceAtLeast(0L)
            )
        }
        return mutex.withLock {
            check(_items.value == expected) { "本地资料已更新，请重新预览" }
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                val next = expected + clean.associateBy { it.trackId }
                beforeSave()
                try {
                    dao.saveAlbumArt(clean)
                } catch (failure: Exception) {
                    rollback()
                    throw failure
                }
                _items.value = next
                onApplied(next)
            }
            clean.size
        }
    }

    /**
     * 文件移动/重扫后把人工校正从旧 id 迁到新 id（由 LibraryRepository.scan 的自动重关联触发）。
     * 目标 id 已有校正时：旧条目含“人工”而新条目不含时才覆盖，避免自动资料吃掉人工校正。
     * 旧 id 已不在曲库，迁移成功后删除旧行；不触碰任何音频文件。
     */
    suspend fun remapIds(mapping: Map<Long, Long>): Int {
        if (!loaded) return 0
        awaitReady()
        val safe = mapping.filter { (old, new) -> old > 0L && new > 0L && old != new }
        if (safe.isEmpty()) return 0
        return mutex.withLock {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                val all = _items.value + dao.corrections().associateBy { it.trackId }
                val writes = ArrayList<TrackEnrichment>()
                val deletes = ArrayList<Long>()
                for ((old, new) in safe) {
                    val oldItem = all[old] ?: continue
                    val newItem = all[new]
                    val moved = when {
                        newItem == null -> oldItem.copy(trackId = new)
                        oldItem.source.contains("人工") && !newItem.source.contains("人工") -> oldItem.copy(trackId = new)
                        else -> null
                    }
                    if (moved != null) {
                        writes += moved
                        deletes += old
                    }
                }
                if (deletes.isNotEmpty()) {
                    if (writes.isNotEmpty()) dao.saveAlbumArt(writes)
                    dao.deleteCorrections(deletes)
                    val deleted = deletes.toHashSet()
                    _items.value = _items.value.filterKeys { it !in deleted } + writes.associateBy { it.trackId }
                }
            }
            safe.size
        }
    }
}

internal const val LOCAL_COVER_ORIGIN = "本地目录封面"

fun TrackEntity.resolved(e: TrackEnrichment?) = if (e == null) this else copy(
    title = e.title.ifBlank { title }, artist = e.artist.ifBlank { artist },
    album = e.album.ifBlank { album }, albumArtist = e.albumArtist.ifBlank { albumArtist })

internal fun supplement(track: TrackEntity, old: TrackEnrichment?, candidate: TrackEnrichment): TrackEnrichment {
    require(candidate.trackId == track.id && candidate.confidence >= 95) { "候选资料不可用" }
    val base = old ?: TrackEnrichment(track.id)
    // An empty candidate field is an allowed omission; any non-empty field must be clean or the
    // whole candidate is rejected and the stored correction stays untouched.
    val cleanTitle = if (candidate.title.isEmpty()) "" else MatchRules.cleanMetadataField(candidate.title) ?: return base
    val cleanArtist = if (candidate.artist.isEmpty()) "" else MatchRules.cleanMetadataField(candidate.artist) ?: return base
    val cleanAlbum = if (candidate.album.isEmpty()) "" else MatchRules.cleanMetadataField(candidate.album) ?: return base
    val cand = candidate.copy(
        title = cleanTitle,
        artist = cleanArtist,
        album = cleanAlbum,
        lyricsPlain = MatchRules.cleanLyrics(candidate.lyricsPlain),
        lyricsSynced = MatchRules.cleanLyrics(candidate.lyricsSynced)
    )
    val current = track.resolved(old)
    val manualImage = base.origin("封面").contains("人工") && base.coverFile.isNotBlank()
    val art = !track.hasEmbeddedArt && (!manualImage || base.coverUrl.isNotBlank() && base.coverUrl == cand.coverUrl) &&
        !validCoverFile(base.coverFile) && validCoverFile(cand.coverFile) &&
        (base.coverUrl.isBlank() || base.coverUrl == cand.coverUrl) &&
        (current.album.isBlank() || MatchRules.artwork(current.album, cand.album))
    val lyrics = !base.hasLyrics && track.localLyrics.isBlank() && cand.hasLyrics
    // Supplement never writes albumArtist (iTunes song artistName is not the album artist).
    // Keep a still-present local title when there is no stored correction yet; only adopt
    // the candidate title when both stored and resolved local titles are blank.
    val localTitle = if (base.title.isBlank() && current.title.isNotBlank()) {
        MatchRules.cleanMetadataField(current.title)
    } else null
    val adoptTitle = base.title.isBlank() && localTitle == null && cand.title.isNotBlank()
    return base.copy(
        title = when {
            base.title.isNotBlank() -> base.title
            localTitle != null -> localTitle
            adoptTitle -> cand.title
            else -> base.title
        },
        artist = if (current.artist.isBlank()) cand.artist else base.artist,
        album = if (current.album.isBlank()) cand.album else base.album,
        coverFile = if (art) cand.coverFile else base.coverFile,
        coverUrl = if (art) cand.coverUrl else base.coverUrl,
        lyricsPlain = if (lyrics) cand.lyricsPlain else base.lyricsPlain,
        lyricsSynced = if (lyrics) cand.lyricsSynced else base.lyricsSynced,
        lyricsSource = if (lyrics) cand.lyricsSource else base.lyricsSource,
        source = if (old == null) "自动 · ${cand.source}" else base.origins(
            title = if (adoptTitle) cand.source else base.origin("标题"),
            artist=if(current.artist.isBlank()) cand.source else base.origin("歌手"),
            album=if(current.album.isBlank()) cand.source else base.origin("专辑"),
            art=if(art && !manualImage) cand.source else base.origin("封面")),
        confidence = old?.confidence ?: cand.confidence,
        updatedAt = cand.updatedAt
    )
}
