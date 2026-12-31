package dev.localaudio.player.data

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import dev.localaudio.player.data.maintenance.MaintenanceApplier
import dev.localaudio.player.data.maintenance.RelinkPlanner
import dev.localaudio.player.data.playbackstate.PlaybackStateCodec
import dev.localaudio.player.data.playbackstate.PlaybackStateStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.security.MessageDigest
import java.nio.ByteBuffer

class LibraryRepository(private val context: Context) {
    private val database = AppDatabase.get(context)
    private val dao = database.trackDao()
    private val resolver = context.contentResolver
    /**
     * 数据库查询不提供业务排序：此流显式按持久化的首次入库顺序 addedOrder（再按 id）排列，
     * 未核验专辑据此保留原有顺序；其它视图另由 LibraryOrdering 显式排序。
     */
    private fun rememberLocation(id: Long, uri: String) { locations[id] = Uri.parse(uri) }
    val tracks: Flow<List<TrackEntity>> = database.libraryRows(::rememberLocation)

    internal suspend fun observeLibrary(active: StateFlow<Boolean>, publish: suspend (List<TrackEntity>) -> Unit) =
        database.observeLibrary(active, ::rememberLocation, publish)
    private data class Entry(val uri: Uri, val name: String, val mime: String, val size: Long,
        val folder: String, val id: Long, val duration: Long = 0, val title: String = "",
        val artist: String = "", val album: String = "", val lrc: Uri? = null)

    private fun readDisc(uri: Uri) = checkNotNull(resolver.openAssetFileDescriptor(uri, "r")).use { afd ->
        java.io.FileInputStream(afd.fileDescriptor).use disc@{ f ->
            val length = afd.declaredLength.takeIf { it >= 0 } ?: (f.channel.size() - afd.startOffset)
            if (!dev.localaudio.player.audio.SacdImage.hasMasterToc(f.channel, afd.startOffset, length))
                return@disc null
            val image = dev.localaudio.player.audio.SacdImage(f.channel, afd.startOffset, length)
            val tracks = image.stereo()
            tracks to image.metadata(tracks.size)
        }
    }

    /** Upgrade only old ISO placeholders. Never recreate a removed row or alter a manual correction. */
    internal suspend fun refreshLegacySacd() = withContext(Dispatchers.IO) {
        for ((location, rows) in dao.legacySacd().groupBy { it.location }) {
            ensureActive()
            try {
                val uri = Uri.parse(location)
                if (uri.scheme != "content" || (uri.authority !in localProviders && uri.authority != "media")) continue
                val (toc, tags) = readDisc(uri) ?: continue
                if (rows.size != toc.size || rows.map { it.trackNumber }.toSet() != (1..toc.size).toSet()) continue
                val refreshed = rows.map { row ->
                    val i = row.trackNumber - 1
                    row.copy(
                        title = tags.titles[i] ?: row.title,
                        artist = tags.performers[i] ?: row.artist,
                        album = tags.album.ifBlank { row.album },
                        albumArtist = tags.artist.ifBlank { row.albumArtist },
                        discNumber = tags.disc.takeIf { it > 0 } ?: row.discNumber,
                        year = tags.year.takeIf { it > 0 } ?: row.year,
                        durationMs = toc[i].durationMs, bitDepth = 1, tagSource = "embedded",
                        titleSource = if (i in tags.titles) "embedded" else "placeholder"
                    )
                }
                ensureActive()
                dao.refreshSacdIfUnchanged(rows, refreshed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline volume, revoked permission or changed ISO. Keep the old rows for a later scan.
            }
        }
    }

    suspend fun scan(media: Boolean, sources: Set<String>, excluded: Set<String>, recursive: Boolean,
        policy: ImportPolicy, progress: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val found = linkedMapOf<Long, TrackEntity>()
        val gains = mutableMapOf<String,Float>()
        val folderImages = mutableListOf<LocalImage>()
        // Orders already persisted; used when a SAF document is reconciled to its MediaStore id mid-scan.
        val knownDiscs = hashSetOf<String>()
        val previousOrders = dao.snapshot().associate {
            if (it.mimeType == "audio/x-dsd-iso") knownDiscs.add(it.location)
            it.id to it.addedOrder
        }
        val mediaIds = hashSetOf<Long>()
        val timedIds = hashSetOf<Long>()
        var unknownSize = 0
        var skipped = 0
        var failed = 0
        var duplicates = 0
        fun status() = "识别 ${found.size} · 合并重叠 $duplicates · 跳过 $skipped（格式/大小/排除）· 失败 $failed（授权/读取）"
        fun attempt(block: () -> Unit) {
            try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { failed++ }
        }
        fun take(e: Entry) {
            coroutineContext.ensureActive()
            if (!media && found.size % 12 == 0) progress("读取授权文件 · ${status()}")
            if (e.id in found) { duplicates++; return }
            val mime = ImportPolicy.mime(e.name, e.mime) ?: run { skipped++; return }
            val bytes = if (e.size >= 0 && policy == ImportPolicy()) e.size else {
                resolver.openFileDescriptor(e.uri, "r")?.use { it.statSize }?.takeIf { it >= 0 } ?: e.size
            }
            if (!policy.accepts(bytes)) { if(bytes < 0) unknownSize++; skipped++; return }
            if (mime=="audio/x-dsd-iso") {
                val (toc, tags) = readDisc(e.uri) ?: run {
                    // A known disc losing its signature may indicate interrupted storage.
                    // Preserve its rows instead of interpreting the failed probe as deletion.
                    if (e.uri.toString() in knownDiscs || stableId("sacd:${e.id}:0") in previousOrders)
                        failed++ else skipped++
                    return
                }
                val album = tags.album.ifBlank { e.name.substringBeforeLast('.') }
                toc.indices.forEach { index ->
                    val id=stableId("sacd:${e.id}:$index")
                    val tr = toc[index]
                    if(id in found) duplicates++ else found[id]=TrackEntity(id,
                        tags.titles[index] ?: "轨道 ${index+1}", tags.performers[index].orEmpty(),
                        album,tr.durationMs,mime,bytes,e.name,albumArtist=tags.artist,
                        discNumber=tags.disc, year=tags.year, tagSource="embedded",
                        titleSource=if (index in tags.titles) "embedded" else "placeholder",
                        trackNumber=index+1,codec=if (tr.dst) "DSD64 SACD DST" else "DSD64 SACD",sampleRate=2822400,channels=2, bitDepth=1,
                        location=e.uri.toString(),folder=e.folder)
                }
                return
            }
            var t = LocalTagReader.read(context, e.uri, e.name, mime)
            t.replayGainDb?.let { gains[e.uri.toString()] = it }
            // Android may copy ALBUMARTIST into ARTIST for a FLAC with no performer tag.
            val embeddedArtist = t.artist.orEmpty().tagText()
            val localAlbum = e.album.takeUnless { it == "<unknown>" || it == e.folder.substringAfterLast('/') }.orEmpty()
            var duration = e.duration
            if (duration <= 0) duration = t.durationMs
            if (duration <= 0 || t.artist.isNullOrBlank() || t.album.isNullOrBlank() || t.title.isNullOrBlank()) {
                runCatching {
                    MediaMetadataRetriever().use {
                        it.setDataSource(context, e.uri)
                        if (duration <= 0) duration = it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        fun tag(old: String?, key: Int) = old?.takeIf(String::isNotBlank) ?: it.extractMetadata(key)
                        t = t.copy(title = tag(t.title, MediaMetadataRetriever.METADATA_KEY_TITLE),
                            artist = tag(t.artist, MediaMetadataRetriever.METADATA_KEY_ARTIST),
                            album = tag(t.album, MediaMetadataRetriever.METADATA_KEY_ALBUM))
                    }
                }
            }
            val lyric = t.lyrics.ifBlank {
                e.lrc?.let { uri -> runCatching {
                    resolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        val chars = CharArray(65536)
                        var used=0
                        while(used<chars.size) {
                            val n=reader.read(chars,used,chars.size-used)
                            if(n<=0) break
                            used+=n
                        }
                        String(chars, 0, used).trimStart('\uFEFF')
                    }
                }.getOrNull() }.orEmpty()
            }
            fun clean(s: String?) = s.orEmpty().tagText()
            val performer = MatchRules.performer(embeddedArtist, clean(t.albumArtist),
                clean(t.artist).ifBlank { clean(e.artist) })
            val title = clean(t.title).ifBlank { clean(e.title) }
            val origin = if (!t.title.isNullOrBlank()) "embedded" else if (title.isNotBlank()) "mediastore" else "filename"
            found[e.id] = TrackEntity(e.id, title.ifBlank { LocalTagReader.cleanFilename(e.name) },
                performer, clean(t.album).ifBlank { clean(localAlbum) },
                duration, mime, bytes, e.name, clean(t.albumArtist), t.trackNumber, t.discNumber,
                t.year, t.genre.orEmpty(), t.sampleRate, t.bitDepth, t.channels, t.bitrateKbps,
                t.codec.ifBlank { mime.substringAfter('/').uppercase() }, origin, origin,
                e.uri.toString(), e.folder, lyric.take(65536), t.hasEmbeddedArt)
        }
        // Some document providers return null from getMediaUri even for indexed audio.
        // Match only an unambiguous physical volume + relative path + exact display name.
        val pendingDocuments = mutableMapOf<String,Long>()
        val volumes = if (media) MediaStore.getExternalVolumeNames(context) else emptySet()
        fun disk(volume:String) = if(volume=="external_primary") "primary" else volume.lowercase()
        val excludedIds = excluded.map { Docs.getTreeDocumentId(Uri.parse(it)).trimEnd('/') }
        fun blocked(id: String) = excludedIds.any { id.equals(it,true) || id.startsWith("$it/",true) }
        val visited = hashSetOf<String>()
        sources.forEach { value -> attempt {
            val root = Uri.parse(value)
            require(root.authority in localProviders)
            val tree = Docs.isTreeUri(root)
            val pending = ArrayDeque<String>()
            pending.add(if (tree) Docs.getTreeDocumentId(root) else Docs.getDocumentId(root))
            while (pending.isNotEmpty()) {
                coroutineContext.ensureActive()
                val parent = pending.removeFirst()
                if (blocked(parent) || !visited.add("${root.authority}:$parent:$tree")) continue
                val query = if (tree) Docs.buildChildDocumentsUriUsingTree(root, parent) else root
                val entries = mutableListOf<Entry>()
                val lyrics = mutableMapOf<String, Uri>()
                val sheets = mutableListOf<Uri>()
                val fields = arrayOf("document_id","_display_name","mime_type","_size")
                checkNotNull(resolver.query(query, fields, null, null, null)).use { cursor ->
                    while (cursor.moveToNext()) {
                        coroutineContext.ensureActive()
                        val doc = cursor.getString(0)
                        if (blocked(doc)) { skipped++; continue }
                        val name = cursor.getString(1) ?: continue
                        val mime = cursor.getString(2).orEmpty()
                        if (mime == Docs.Document.MIME_TYPE_DIR) {
                            if (recursive) pending.add(doc)
                            continue
                        }
                        val uri = if (tree) Docs.buildDocumentUriUsingTree(root, doc) else root
                        if (tree && LocalArtworkPlan.isImage(name)) {
                            val folder = doc.substringBeforeLast('/', "").replace(':','/')
                            if (folder.isNotBlank()) folderImages += LocalImage(folder, name, uri.toString())
                            continue
                        }
                        if (name.endsWith(".cue", true)) { sheets.add(uri); continue }
                        if (name.endsWith(".lrc", true)) { lyrics[name.dropLast(4).lowercase()] = uri; continue }
                        if (ImportPolicy.mime(name,mime) == null) { skipped++; continue }
                        val canonical = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
                        val key = "${root.authority}:$doc"
                        val indexKey = doc.substringBefore(':').lowercase()+":"+doc.substringAfter(':')
                        val id = canonical?.lastPathSegment?.toLongOrNull() ?: stableId(key)
                        if (root.authority=="com.android.externalstorage.documents") {
                            pendingDocuments[indexKey] = id
                        }
                        entries.add(Entry(uri,name,mime,if (cursor.isNull(3)) -1 else cursor.getLong(3),
                            doc.substringBeforeLast('/', "单独导入").replace(':','/'), id))
                    }
                }
                entries.forEach { item -> attempt { take(item.copy(lrc = lyrics[item.name.substringBeforeLast('.').lowercase()])) } }
                for (sheet in sheets) attempt {
                    val bytes = checkNotNull(resolver.openInputStream(sheet)).use { it.readNBytes(524289) }
                    require(bytes.size <= 524288)
                    val cue = CueSheetParser.parse(CueSheetParser.decode(bytes))
                    cue.publishInto(found, { it.id }) { file, tracks ->
                        val entry = entries.singleOrNull { it.name.equals(file, true) && '/' !in file && '\\' !in file } ?: return@publishInto emptyList()
                        val base = found[entry.id] ?: return@publishInto emptyList()
                        if (base.mimeType.contains("dsd") || base.displayName.substringAfterLast('.').lowercase() in
                            setOf("iso", "dsf", "dff")) return@publishInto emptyList()
                        tracks.mapIndexed { i, t ->
                            val end = tracks.getOrNull(i + 1)?.index01Ms ?: base.durationMs
                            require(t.number in 1..999 && t.index01Ms in 0 until end && end <= base.durationMs)
                            val uri = entry.uri.buildUpon().fragment(CueRange.fragment(t.index01Ms, end, i == tracks.lastIndex)).build()
                            // Keep the exact clip URI: Android may percent-encode its fragment.
                            gains[base.location]?.let { gains[uri.toString()] = it }
                            base.copy(id = stableId("cue:$sheet:${t.file}:${t.number}"),
                                title = t.title.ifBlank { "轨道 ${t.number}" },
                                artist = t.performer.ifBlank { cue.performer.ifBlank { base.artist } },
                                album = cue.title.ifBlank { base.album }, trackNumber = t.number,
                                albumArtist = cue.performer.ifBlank { base.albumArtist },
                                durationMs = end - t.index01Ms, location = uri.toString(),
                                titleSource = "cue", tagSource = "cue", localLyrics = "")
                        }
                    }
                }
            }
        } }
        if (media && volumes.isEmpty()) failed++
        for (volume in volumes) attempt {
            val collection = MediaStore.Audio.Media.getContentUri(volume)
            val fields = arrayOf("_id","_display_name","mime_type","_size","relative_path","duration","title","artist","album")
            checkNotNull(resolver.query(collection, fields, "is_pending=0 AND is_trashed=0", null, null)).use { c ->
                val total = c.count
                while (c.moveToNext()) attempt {
                    if (c.position % 12 == 0) progress("读取本地标签 ${c.position}/$total · ${status()}")

                    val id = c.getLong(0)
                    mediaIds.add(id)
                    if (c.getLong(5) > 0L) timedIds.add(id)
                    val path = c.getString(4).orEmpty().trimEnd('/')
                    val disk = disk(volume)
                    // Resolving a SAF URI may cause MediaStore to index it during this very scan.
                    // Reconcile against the live cursor so the richer SAF row keeps its local lyrics.
                    val physical = disk + ":" + c.getString(4).orEmpty() + c.getString(1).orEmpty()
                    val previousId = pendingDocuments.remove(physical)
                    if (previousId != null && previousId != id && previousId in found && id !in found) {
                        val document = found.remove(previousId)!!
                        val inherited = previousOrders[previousId] ?: previousOrders[id] ?: 0L
                        found[id] = document.copy(
                            id = id,
                            durationMs = document.durationMs.takeIf { it > 0 } ?: c.getLong(5),
                            addedOrder = document.addedOrder.takeIf { it > 0 } ?: inherited
                        )
                    }
                    if (blocked("$disk:$path")) skipped++ else take(Entry(
                        ContentUris.withAppendedId(collection,id),c.getString(1).orEmpty(),c.getString(2).orEmpty(),
                        if (c.isNull(3)) -1 else c.getLong(3), "$disk/$path",id,c.getLong(5),
                        c.getString(6).orEmpty(), c.getString(7).orEmpty(), c.getString(8).orEmpty()))
                }
            }
        }
        coroutineContext.ensureActive()
        progress("保存曲库 · ${found.size}/${found.size}")
        val previous = dao.indexedIds().toHashSet()
        val existing = dao.snapshot().associateBy { it.id }
        var nextOrder = (existing.values.maxOfOrNull { it.addedOrder } ?: 0L) + 1L
        val ordered = found.values.map { t ->
            val old = existing[t.id]
            val keep = when {
                old != null && old.addedOrder > 0 -> old.addedOrder
                t.addedOrder > 0 -> t.addedOrder
                else -> 0L
            }
            if (keep > 0L) t.copy(addedOrder = keep) else t.copy(addedOrder = nextOrder++)
        }
        val preserve = failed > 0 || found.isEmpty() && policy == ImportPolicy()
        val gainPrefs = context.getSharedPreferences("track_gain",0).edit()
        if (!preserve) gainPrefs.clear()
        for (track in ordered) {
            val key = track.id.toString()
            val gain = gains[track.location]
            if (gain != null) gainPrefs.putFloat(key, gain) else if (preserve) gainPrefs.remove(key)
        }
        if (preserve) {
            ordered.chunked(128).forEach { dao.upsertAll(it) }
        } else {
            dao.replaceAll(ordered)
            // v1.5：文件移动/改名后 MediaStore 会分配新 id。仅在完整成功扫描后用
            // (文件名, 大小, 时长) 等元数据做唯一 auto 匹配，把歌单/最近/校正/播放记忆迁到新 id；
            // 歧义或低分只保留映射供后续人工处理，绝不猜，也不触碰原始音频文件。
            val relink = RelinkPlanner.plan(existing.values.toList(), ordered).mapping()
            if (relink.isNotEmpty()) {
                MaintenanceApplier.applyRelink(context, relink)
                MaintenanceApplier.mergeRelinkMap(context, relink)
                remapRecentIds(context, relink)
                if (EnrichmentStore.isInitialized()) EnrichmentStore.remapIds(relink)
                remapPlaybackMemo(context, relink)
            }
        }
        gainPrefs.apply()
        // Compare the committed Room keys, not the number of candidates before deduplication.
        val indexed = dao.indexedIds().toHashSet()
        val added = found.keys.filter { it !in previous && it in indexed }
        if (added.isNotEmpty()) {
            val recent=context.getSharedPreferences("recent",0)
            val older=recent.getString("added","").orEmpty().split(',').mapNotNull(String::toLongOrNull)
            recent.edit().putString("added",(added.asReversed()+older).distinct().take(50).joinToString(",")).apply()
        }
        progress("检查同目录专辑封面")
        val mediaImages = media && context.checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val covers = try {
            EnrichmentStore.awaitReady()
            LocalArtwork.importFromLocal(context, ordered, EnrichmentStore.items.value, folderImages, mediaImages)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
        if (AutoMatch.enabled(context)) withContext(Dispatchers.Main) {
            AutoMatch.start(context,found.values.toList())
        }
        fun matched(ids: Set<Long>) = ids.count { it in indexed && it in found }
        buildString {
            append(status())
            append(covers?.let { " · 目录封面补齐 ${it.appliedTracks} 首" } ?: " · 目录封面检查未完成")
            if (media && !mediaImages) append("\n如需自动读取同目录封面，请添加专辑目录或授予图片权限。")
            if (unknownSize>0) append(" · 大小未知已跳过 $unknownSize")
            if (preserve) append(" · 已保留旧记录")
            if (media) {
                append("\n系统音频 ${matched(mediaIds)}/${mediaIds.size}")
                append(" · 有时长 ${matched(timedIds)}/${timedIds.size}")
                append(" · 未知时长 ${matched(mediaIds) - matched(timedIds)}")
            }
            append("\n曲库共 ${indexed.size} 首 · 本次未入库 ${found.keys.count { it !in indexed }}")
        }
    }

    private fun remapRecentIds(context: Context, mapping: Map<Long, Long>) {
        val recent = context.getSharedPreferences("recent", Context.MODE_PRIVATE)
        var changed = false
        val editor = recent.edit()
        for (key in listOf("ids", "added")) {
            val old = recent.getString(key, null) ?: continue
            val ids = old.split(',').mapNotNull { it.trim().toLongOrNull() }
            val mapped = ids.map { mapping[it] ?: it }.distinct()
            if (mapped != ids) {
                editor.putString(key, mapped.joinToString(","))
                changed = true
            }
        }
        if (changed) editor.apply()
    }

    private fun remapPlaybackMemo(context: Context, mapping: Map<Long, Long>) {
        runCatching {
            val store = PlaybackStateStore(File(context.filesDir, "state/playback_state.json"))
            val memo = store.load() ?: return
            val queue = memo.queue.map { it.copy(id = mapping[it.id] ?: it.id) }
            val history = memo.shuffleHistory.map { mapping[it] ?: it }.distinct()
            val upcoming = memo.shuffleUpcoming.map { mapping[it] ?: it }.distinct()
            val mapped = PlaybackStateCodec.sanitize(
                memo.copy(queue = queue, shuffleHistory = history, shuffleUpcoming = upcoming)
            )
            if (mapped != memo) store.save(mapped)
        }
    }

    companion object {
        val localProviders = setOf("com.android.externalstorage.documents",
            "com.android.providers.media.documents", "com.android.providers.downloads.documents")
        private val locations = java.util.concurrent.ConcurrentHashMap<Long, Uri>()
        private fun stableId(key: String) = (ByteBuffer.wrap(MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray())).long and Long.MAX_VALUE) or (1L shl 62)
        fun trackUri(id: Long): Uri = locations[id] ?: ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,id)

        // Text-only queue snapshots do not need a Uri.Builder for each row.
        // Keep document URIs verbatim. Derive the media prefix on this device
        // and fall back for a nonstandard URI with e.g. a query or fragment.
        private val mediaPrefix by lazy {
            ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 0L)
                .toString().takeIf { it.endsWith("/0") }?.dropLast(1)
        }
        internal fun queueUri(id: Long): String = locations[id]?.toString()
            ?: mediaPrefix?.let { it + id } ?: trackUri(id).toString()
    }
}


private fun Char.tagPadding() = this !in '!'..'~' && (this == '\u0000' || isWhitespace())

private fun String.tagText(): String {
    if (isEmpty()) return this
    val text = if (this[0].tagPadding() || this[lastIndex].tagPadding()) trim { it.tagPadding() } else this
    return if (text == "—" || (text.isNotEmpty() && text[0] == '<' && text.equals("<unknown>", true))) "" else text
}

// Room still owns the query, schema and invalidation. Clean while decoding so
// the first full snapshot needs only one list, not a second pass over 50k rows.
// Never publish a cursor or a partially decoded list across a flow boundary.
internal fun AppDatabase.libraryRows(location: (Long, String) -> Unit): Flow<List<TrackEntity>> =
    invalidationTracker.createFlow("tracks").map { readRows(location) }.flowOn(Dispatchers.IO)

// Activity-scoped: keep only an invalidation token while hidden, not a second
// library. A cancelled read/publication never acknowledges the new revision.
internal suspend fun AppDatabase.observeLibrary(
    active: StateFlow<Boolean>, location: (Long, String) -> Unit, publish: suspend (List<TrackEntity>) -> Unit
) {
    var delivered: Any? = null
    invalidationTracker.createFlow("tracks").map { Any() }
        .combine(active) { revision, visible -> if (visible) revision else null }
        .collectLatest { revision ->
            if (revision != null && revision !== delivered && active.value) {
                val rows = withContext(Dispatchers.IO) { readRows(location) }
                if (active.value) {
                    publish(rows)
                    delivered = revision
                }
            }
        }
}

private suspend fun AppDatabase.readRows(location: (Long, String) -> Unit): List<TrackEntity> {
    val ctx = currentCoroutineContext()
    val cleaned = trackDao().libraryCursor().use { c ->
        // This is a single forward scan. Do not refill a cursor window
        // with rows we've already decoded just to allow scrolling back.
        (c as? android.database.sqlite.SQLiteCursor)?.setFillWindowForwardOnly(true)
        val rows = ArrayList<TrackEntity>(c.count)
        var last: TrackEntity? = null
        while (c.moveToNext()) {
            if (rows.size % 64 == 0) ctx.ensureActive()
            val id = c.getLong(0)
            val filename = c.getString(7)
            val source = c.getString(18).reuse(last?.tagSource)
            val uri = c.getString(20)
            val folder = c.getString(21).reuse(last?.folder)
            if (uri.isNotEmpty() && uri.isNotBlank()) location(id, uri)
            // Older indices may contain ID3v1 NUL or the folder-name fallback.
            val title = c.getString(1).tagText().ifEmpty { LocalTagReader.cleanFilename(filename) }
            val artist = c.getString(2).tagText().reuse(last?.artist)
            val album = c.getString(3).tagText().reuse(last?.album)
            val row = TrackEntity(
                id = id, title = title, artist = artist,
                album = if (source != "embedded" && album == folder.substringAfterLast('/')) "" else album,
                durationMs = c.getLong(4), mimeType = c.getString(5).reuse(last?.mimeType),
                sizeBytes = c.getLong(6), displayName = filename, albumArtist = c.getString(8).reuse(artist),
                trackNumber = c.getInt(9), discNumber = c.getInt(10), year = c.getInt(11),
                genre = c.getString(12).reuse(last?.genre), sampleRate = c.getInt(13),
                bitDepth = c.getInt(14), channels = c.getInt(15), bitrateKbps = c.getInt(16),
                codec = c.getString(17).reuse(last?.codec), tagSource = source,
                titleSource = c.getString(19).reuse(last?.titleSource), location = uri, folder = folder,
                localLyrics = c.getString(22), hasEmbeddedArt = c.getInt(23) != 0, addedOrder = c.getLong(24)
            )
            rows.add(row)
            last = row
        }
        rows
    }
    cleaned.sortWith(catalogueOrder)
    return cleaned
}

// Share equal neighbouring tags, without a process-wide interning table.
private fun String.reuse(previous: String?) = if (previous != null && this == previous) previous else this
