package dev.localaudio.player.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Key-less online enrichment using services reachable from mainland China networks:
 *  - iTunes Search API (song metadata + 600x600 artwork) — fallback / international
 *  - LRCLIB open lyrics API (synced + plain, custom User-Agent) — fallback lyrics
 * Deezer is intentionally not used: it times out on the target phone.
 * Results are cached in EnrichmentStore; audio files are never modified.
 */
class OnlineMetadataService(private val context: Context) {
    private val app = context.applicationContext

    private data class Candidate(
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val coverUrl: String = "",
        val source: String = "",
        val confidence: Int = 0
    )

    private data class LyricsResult(
        val plain: String,
        val synced: String,
        val source: String,
        val instrumental: Boolean = false
    )

    suspend fun enrich(track: TrackEntity, allowCover: Boolean = true): TrackEnrichment = withContext(Dispatchers.IO) {
        EnrichmentStore.awaitReady()
        val existing = EnrichmentStore.get(track.id)
        val baseTitle = track.title.trim()
        require(baseTitle.isNotEmpty() && baseTitle != "未知曲目") { "曲目信息不足，无法在线匹配" }
        // A tag with only ALBUMARTIST has no song artist; use the album artist as the per-track query artist.
        val artistHint = MatchRules.artistQuery(track.artist.trim().ifBlank { track.albumArtist.trim() })
        val hint = if (artistHint.isBlank() && track.titleSource in setOf("mediastore", "filename") &&
            baseTitle == track.displayName.substringBeforeLast('.')) MatchRules.filenameHint(baseTitle) else null
        val searchTitle = hint?.second ?: baseTitle
        val searchArtist = hint?.first ?: artistHint
        val query = listOf(searchTitle, searchArtist.ifBlank { track.album.ifBlank { track.albumArtist.takeIf(MatchRules::safe).orEmpty() } }).filter { it.isNotBlank() }.joinToString(" ")

        require(listOf(baseTitle,artistHint,track.album).all(MatchRules::safe)) { "本地字段包含不支持的字符，无法在线匹配" }
        val endpoint = app.getSharedPreferences("matching",0).getString("endpoint","").orEmpty()
        var unavailable = false
        val meta = runCatching {
            if (endpoint.isEmpty()) searchItunes(query, searchTitle, searchArtist, track.durationMs, track.album)
            else aggregate(endpoint,track.copy(artist=artistHint))
        }.onFailure { unavailable = true }.getOrNull()
        ensureActive()
        val exact = meta != null && meta.confidence>=90 && MatchRules.confident(baseTitle,artistHint,track.album,track.durationMs,
            meta.title,meta.artist,meta.album,meta.durationMs)

        var title = existing?.title.orEmpty()
        var artist = existing?.artist.orEmpty()
        var album = existing?.album.orEmpty()
        var source = ""
        var confidence = 0
        var coverUrl = existing?.coverUrl.orEmpty()
        val existingLyrics = existing?.let { ex ->
            if (ex.lyricsPlain.isNotBlank() || ex.lyricsSynced.isNotBlank()) {
                LyricsResult(ex.lyricsPlain, ex.lyricsSynced, ex.lyricsSource)
            } else {
                null
            }
        }

        if (meta != null) {
            if (meta.confidence >= 50) {
                title = MatchRules.cleanMetadataField(meta.title) ?: title
                artist = MatchRules.cleanOptionalField(meta.artist) ?: artist
                album = MatchRules.cleanOptionalField(meta.album) ?: album
                source = meta.source
                confidence = if (exact) 96 else meta.confidence.coerceAtMost(89)
                if (allowCover && coverUrl.isBlank() && endpoint.isEmpty()) {
                    coverUrl = normalizeCoverUrl(meta.coverUrl)
                }
            }
        }

        if (title.isBlank() || MatchRules.cleanMetadataField(title) == null) title = track.title
        if (artist.isNotBlank() && MatchRules.cleanMetadataField(artist) == null) artist = track.artist
        if (album.isNotBlank() && MatchRules.cleanMetadataField(album) == null) album = track.album
        if (title.isBlank()) title = track.title
        if (artist.isBlank()) artist = track.artist
        if (album.isBlank()) album = track.album

        coverUrl = normalizeCoverUrl(coverUrl)
        val cached = existing?.coverFile?.takeIf { validCoverFile(it) }.orEmpty()
        var coverFile = cached
        if (allowCover && coverFile.isBlank() && coverUrl.isNotBlank() && endpoint.isEmpty()) {
            coverFile = downloadCover(track.id, coverUrl, existing?.coverFile.orEmpty())
        }
        ensureActive()
        if (unavailable && (coverFile.isBlank() || cached.isNotBlank())) throw java.io.IOException("查询服务不可用")
        var lyrics = existingLyrics
        val canTryLrclib = endpoint.isEmpty() && track.localLyrics.isBlank() && (exact || meta == null && track.artist.isNotBlank())
        if ((lyrics == null || !lyrics.hasContent()) && canTryLrclib) {
            lyrics = try {
                fetchLrclib(
                    title.ifBlank { baseTitle },
                    artist.ifBlank { artistHint },
                    album.ifBlank { track.album },
                    track.durationMs
                )
            } catch (t: Throwable) {
                Log.w(TAG, "LRCLIB unavailable")
                null
            }
        }

        val result = TrackEnrichment(
            trackId = track.id,
            title = title,
            artist = artist,
            album = album,
            coverUrl = coverUrl,
            coverFile = coverFile,
            lyricsPlain = MatchRules.cleanLyrics(lyrics?.plain.orEmpty()),
            lyricsSynced = MatchRules.cleanLyrics(lyrics?.synced.orEmpty()),
            lyricsSource = lyrics?.source.orEmpty(),
            source = source,
            confidence = confidence,
            updatedAt = System.currentTimeMillis()
        )

        Log.i(
            TAG,
            "enrich track=${track.id} score=$confidence source=$source cover=${coverFile.isNotBlank()} " +
                "lyricsPlain=${result.lyricsPlain.length} lyricsSynced=${result.lyricsSynced.length} lyricsSource=${result.lyricsSource}"
        )
        result
    }

    private fun LyricsResult.hasContent(): Boolean = plain.isNotBlank() || synced.isNotBlank()

    // ---------------------------------------------------------------------------------------
    // iTunes Search API
    // ---------------------------------------------------------------------------------------

    // All callers are already on Dispatchers.IO. Never block the cancelling UI thread.
    private suspend fun <T> request(connection: HttpURLConnection, read: () -> T): T =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
                    runCatching { connection.disconnect() }
                })
            }
            try {
                if (continuation.isActive) continuation.resumeWith(runCatching(read))
            } finally {
                connection.disconnect()
            }
        }

    private suspend fun aggregate(endpoint:String,t:TrackEntity): Candidate? {
        val url = URL(endpoint.trimEnd('/') + "/v1/candidates")
        require(url.protocol=="https" && url.userInfo==null && url.query==null && url.ref==null) { "自建服务地址不可用" }
        val http=url.openConnection() as HttpURLConnection
        return request(http) {
            http.requestMethod="POST"
            http.instanceFollowRedirects=false
            http.connectTimeout=4000
            http.readTimeout=6000
            http.doOutput=true
            http.setRequestProperty("Content-Type","application/json")
            val body=JSONObject().put("title",t.title).put("artist",t.artist).put("album",t.album)
                .put("durationMs",t.durationMs)
            http.outputStream.use { it.write(body.toString().toByteArray()) }
            if(http.responseCode!=200) throw java.io.IOException("HTTP ${http.responseCode}")
            val bytes=http.inputStream.use { it.readNBytes(65537) }
            require(bytes.size<=65536) { "自建服务响应过大" }
            val rows=JSONObject(String(bytes,Charsets.UTF_8)).getJSONArray("candidates")
            (0 until minOf(5,rows.length())).mapNotNull { i ->
                val row=rows.getJSONObject(i)
                val title = MatchRules.cleanMetadataField(row.str("title")) ?: return@mapNotNull null
                val artist = MatchRules.cleanMetadataField(row.str("artist")) ?: return@mapNotNull null
                val album = MatchRules.cleanOptionalField(row.str("album")) ?: return@mapNotNull null
                Candidate(title,artist,album,row.optLong("durationMs"),
                    source="MusicBrainz",confidence=row.optInt("confidence").coerceIn(0,100))
            }.maxByOrNull { it.confidence }
        }
    }

    internal data class Choice(val edition: AlbumEdition, val countries: String,
        val songs: List<AlbumSong>, val order: AlbumOrder?, val coverUrl: String)
    internal data class Review(val choices: List<Choice>, val message: String, val complete: Boolean)

    internal suspend fun lookupAlbum(local: List<TrackEntity>): AlbumOrder {
        val result = reviewAlbum(local)
        val verified = result.choices.mapNotNull { it.order }
        // A partial lookup or multiple verified editions must never be applied as
        // the official order; only one complete, unambiguous match is allowed.
        check(result.complete && verified.size == 1) { result.message }
        return verified.single()
    }

    internal suspend fun reviewAlbum(local: List<TrackEntity>): Review = withContext(Dispatchers.IO) {
        require(AlbumRules.eligible(local)) { "请先补齐专辑、艺人、歌名和时长" }
        val first = local.first()
        val albumName = AlbumRules.albumName(local).ifBlank { first.album.trim() }
        val albumArtist = AlbumRules.albumArtist(local)
        val query = (albumName + " " + MatchRules.artistQuery(albumArtist)).trim()
        val countries = linkedSetOf<String>()
        val kana = Regex("[ぁ-ヿ]")
        if (kana.containsMatchIn(query) || local.any { kana.containsMatchIn(it.title) }) countries.add("JP")
        if (Regex("[一-鿿]").containsMatchIn(query)) countries.add("TW")
        Locale.getDefault().country.takeIf { it.matches(Regex("[A-Z]{2}")) }?.let(countries::add)
        countries.add("US")
        val deadlineNanos = System.nanoTime() + TOTAL_BUDGET_MS * 1_000_000L
        suspend fun fetch(path: String): List<JSONObject> {
            ensureActive()
            val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0) throw java.io.IOException("在线曲目表暂不可用")
            val connectMs = minOf(6000L, remainingMs).toInt()
            val readMs = minOf(9000L, remainingMs).toInt()
            val body = httpGet(
                "https://itunes.apple.com/" + path,
                mapOf("Accept" to "application/json"),
                connectMs,
                readMs,
                deadlineNanos = deadlineNanos,
            )
                ?: throw java.io.IOException("在线曲目表暂不可用")
            val json = JSONObject(body)
            val results = json.getJSONArray("results")
            require(results.length() == json.getInt("resultCount")) { "书目数量与结果不一致" }
            return List(results.length()) { results.getJSONObject(it) }
        }
        fun edition(o: JSONObject): AlbumEdition? {
            val album = MatchRules.cleanMetadataField(o.str("collectionName")) ?: return null
            val artist = MatchRules.cleanMetadataField(o.str("artistName")) ?: return null
            return AlbumEdition(o.optLong("collectionId"), album, artist,
                o.str("releaseDate").take(4).toIntOrNull() ?: 0, o.optInt("trackCount"))
        }
        val verified = linkedSetOf<AlbumOrder>()
        val versions = linkedMapOf<Long, AlbumEdition>()
        val regions = mutableMapOf<Long, MutableSet<String>>()
        val images = mutableMapOf<Long, String>()
        val tables = mutableMapOf<Long, List<AlbumSong>>()
        var inconsistent = false
        var tooMany = false
        var hadCandidate = false
        var responses = 0
        var lastError: Exception? = null
        for (country in countries) {
            try {
                val hits = fetch("search?term=" + enc(query) + "&entity=album&limit=50&country=" + country)
                responses++
                val albums = hits.filter { it.optString("collectionType") == "Album" }
                    .mapNotNull(::edition).filter { it.id > 0 && it.count > 0 }
                val candidates = albums.filter { AlbumRules.matches(local, it) }.distinctBy { it.id }
                // Keep close search hits for display only. Never use them to assign order.
                for (item in candidates + albums.take(3)) {
                    val raw = hits.firstOrNull { it.optLong("collectionId") == item.id }
                    val image = normalizeCoverUrl(raw?.str("artworkUrl100").orEmpty().replace("100x100bb", "600x600bb"))
                    if (image.isNotEmpty()) images.putIfAbsent(item.id, image)
                    if (item in candidates) versions[item.id] = item else versions.putIfAbsent(item.id, item)
                    regions.getOrPut(item.id) { linkedSetOf() }.add(country)
                }
                if (candidates.isEmpty()) continue
                hadCandidate = true
                if (candidates.size > 4) {
                    tooMany = true
                    continue
                }
                val matches = candidates.mapNotNull { candidate ->
                    try {
                        val rows = fetch("lookup?id=" + candidate.id + "&entity=song&limit=200&country=" + country)
                        val header = rows.singleOrNull { it.optString("wrapperType") == "collection" }
                        if (header == null || edition(header) != candidate) return@mapNotNull null
                        val songs = rows.filter { it.optString("wrapperType") == "track" }
                        if (songs.any { it.optLong("collectionId") != candidate.id ||
                                MatchRules.cleanMetadataField(it.str("collectionName")) != candidate.album ||
                                it.str("kind") != "song" }) return@mapNotNull null
                        val table = songs.map { o ->
                            AlbumSong(o.str("trackName"), o.str("artistName"), o.optLong("trackTimeMillis"),
                                o.optInt("discNumber"), o.optInt("trackNumber"))
                        }.sortedWith(compareBy({ it.disc }, { it.number }))
                        if (tables.getOrPut(candidate.id) { table } != table) inconsistent = true
                        AlbumRules.verify(local, candidate, table)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = e
                        null
                    }
                }
                verified.addAll(matches)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        ensureActive()
        check(!inconsistent) { "匹配到多个版本" }
        check(!tooMany) { "同名版本过多" }
        // A fallback can identify candidates, but partial coverage (complete=false) must never reorder
        // the library. Even when a region failed after others returned near versions, surface them for
        // comparison instead of losing the candidates to a thrown error.
        if (versions.isNotEmpty()) {
            // Multiple verified editions are ambiguous even when every region
            // responded successfully; keep candidates for comparison but forbid applying either.
            val complete = lastError == null && verified.size <= 1
            val options = versions.values.map { v ->
                val matched = verified.singleOrNull { it.edition == v.id }?.copy(complete = complete)
                Choice(v, regions[v.id].orEmpty().joinToString(" / "), tables[v.id].orEmpty(), matched, images[v.id].orEmpty())
            }.sortedByDescending { it.order != null }
            val message = when {
                lastError != null -> "部分地区查询失败，顺序未变"
                verified.size > 1 -> "匹配到多个版本"
                verified.size == 1 -> "整张专辑核验通过"
                hadCandidate -> "整张曲目表未能一一对应"
                else -> "未找到专辑信息一致的版本"
            }
            return@withContext Review(options, message, complete)
        }
        val last = lastError
        when {
            last is IllegalArgumentException -> throw IllegalArgumentException(last.message?.takeIf { it.isNotBlank() } ?: "书目信息异常")
            last is java.io.IOException -> throw java.io.IOException("在线曲目表暂不可用")
            responses == 0 && last != null -> throw java.io.IOException("在线曲目表暂不可用")
            hadCandidate -> throw IllegalStateException("整张曲目表未能一一对应")
            else -> throw IllegalStateException("未找到专辑信息一致的版本")
        }
    }

    private suspend fun searchItunes(query: String, baseTitle: String, artistHint: String, durationMs: Long, albumHint: String): Candidate? {
        val deviceCountry = Locale.getDefault().country.uppercase(Locale.US)
        var responded = false
        val storefronts = LinkedHashSet<String>()
        if (Regex("[ぁ-ヿ]").containsMatchIn(query)) storefronts.add("JP")
        if (deviceCountry.isNotBlank()) storefronts.add(deviceCountry)
        if (Regex("[一-鿿]").containsMatchIn(query)) storefronts.add("TW")
        storefronts.add("US")
        storefronts.add("JP")

        var best: Candidate? = null
        val deadlineNanos = System.nanoTime() + TOTAL_BUDGET_MS * 1_000_000L
        for (country in storefronts.take(3)) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0L) break
            val url = "https://itunes.apple.com/search?term=${enc(query)}&entity=song&limit=8&country=$country"
            val body = try {
                httpGet(
                    url, mapOf("Accept" to "application/json"),
                    minOf(6000L, remainingMs).toInt(), minOf(9000L, remainingMs).toInt(),
                    deadlineNanos = deadlineNanos,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val results = JSONObject(body).optJSONArray("results") ?: continue
            responded = true
            val editions = mutableSetOf<String>()
            for (i in 0 until results.length()) {
                val o = results.optJSONObject(i) ?: continue
                val name = MatchRules.cleanMetadataField(o.str("trackName")) ?: continue
                val artist = MatchRules.cleanMetadataField(o.str("artistName")) ?: continue
                val album = MatchRules.cleanOptionalField(o.str("collectionName")) ?: continue
                val dur = o.optLong("trackTimeMillis")
                val score = if (MatchRules.confident(baseTitle,artistHint,albumHint,durationMs,name,artist,album,dur))
                    96 else score(baseTitle, artistHint, durationMs, name, artist, dur).coerceAtMost(89)
                if (score < 58) continue
                if (score>=95) editions.add(o.str("collectionId").ifBlank { album })
                val art100 = o.str("artworkUrl100")
                val cover = if (art100.isNotBlank()) art100.replace("100x100bb", "600x600bb") else ""
                val cand = Candidate(name, artist, album, dur, cover, "iTunes", score)
                if (best == null || cand.confidence > best.confidence ||
                    (cand.confidence == best.confidence && albumHint.isNotBlank() &&
                        MatchRules.artwork(albumHint, album) && !MatchRules.artwork(albumHint, best.album))) best = cand
            }
            if (editions.size>1) return best?.copy(confidence=80)
            if ((best?.confidence ?: 0) >= 95) break
        }
        if (!responded) throw java.io.IOException("查询失败")
        return best
    }

    // ---------------------------------------------------------------------------------------
    // LRCLIB (open lyrics API; requires an identifying User-Agent)
    // ---------------------------------------------------------------------------------------

    internal data class LyricChoice(val title:String,val artist:String,val album:String,val ms:Long,
        val synced:String,val plain:String,val matched:Boolean)

    /** User initiated. Query just the editable fields, rank against the original local identity. */
    internal suspend fun lyricChoices(queryTitle:String,queryArtist:String,title:String,artist:String,
        album:String,ms:Long):List<LyricChoice> = withContext(Dispatchers.IO) {
        val name=queryTitle.trim()
        val who=queryArtist.trim()
        require(name.isNotBlank() && MatchRules.safe(name) && MatchRules.safe(who))
        val terms=if(who.isBlank()) "q=${enc(name)}" else "track_name=${enc(name)}&artist_name=${enc(who)}"
        val response=httpGet("https://lrclib.net/api/search?$terms",
            mapOf("User-Agent" to USER_AGENT,"Accept" to "application/json"),6500,9500,
            deadlineNanos=System.nanoTime()+TOTAL_BUDGET_MS*1_000_000L) ?: throw java.io.IOException()
        val rows=JSONArray(response)
        buildList {
            for(i in 0 until minOf(24,rows.length())) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val r=rows.optJSONObject(i) ?: continue
                val t=MatchRules.cleanMetadataField(r.str("trackName")) ?: continue
                val ar=MatchRules.cleanOptionalField(r.str("artistName")) ?: continue
                val al=MatchRules.cleanOptionalField(r.str("albumName")) ?: continue
                val duration=(r.optDouble("duration",0.0)*1000).toLong().takeIf { it in 1..86400000L } ?: 0L
                val result=parseLrclibRecord(r) ?: continue
                if(result.instrumental) continue
                add(LyricChoice(t,ar,al,duration,result.synced,result.plain,
                    MatchRules.confident(title,artist,album,ms,t,ar,al,duration)))
            }
        }.sortedWith(compareByDescending<LyricChoice>{it.matched}.thenByDescending{it.synced.isNotEmpty()}
            .thenBy{ kotlin.math.abs(it.ms-ms) })
    }

    private suspend fun fetchLrclib(title: String, artist: String, album: String, durationMs: Long): LyricsResult? {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val durSec = if (durationMs > 0) (durationMs / 1000).toInt() else 0
        val headers = mapOf(
                "User-Agent" to USER_AGENT,
            "Accept" to "application/json"
        )
        val deadlineNanos = System.nanoTime() + TOTAL_BUDGET_MS * 1_000_000L
        suspend fun lyricsGet(url: String): String? {
            val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0L) return null
            return httpGet(
                url, headers, minOf(6500L, remainingMs).toInt(), minOf(9500L, remainingMs).toInt(),
                deadlineNanos = deadlineNanos,
            )
        }
        // 1) Exact signature lookup when we have enough information.
        if (artist.isNotBlank() && title.isNotBlank()) {
            val url = "https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(title)}" +
                (if (album.isNotBlank()) "&album_name=${enc(album)}" else "") +
                (if (durSec > 0) "&duration=$durSec" else "")
            val body = try {
                lyricsGet(url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (body != null) {
                try {
                    val o = JSONObject(body)
                    if (MatchRules.confident(title,artist,album,durationMs,o.str("trackName"),o.str("artistName"),
                            o.str("albumName"),o.optLong("duration")*1000L)) {
                        parseLrclibRecord(o)?.let { if (it.hasContent()) return it }
                    }
                } catch (_: Throwable) {
                }
            }
        }
        // 2) Search fallback.
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val searchUrl = if (artist.isNotBlank()) {
            "https://lrclib.net/api/search?track_name=${enc(title)}&artist_name=${enc(artist)}"
        } else {
            "https://lrclib.net/api/search?q=${enc(title)}"
        }
        val body = try {
            lyricsGet(searchUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        val arr = try {
            JSONArray(body)
        } catch (_: Throwable) {
            return null
        }
        var best: LyricsResult? = null
        var bestScore = -1
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.str("trackName")
            val candArtist = o.str("artistName")
            val dur = o.optLong("duration") * 1000L
            val sc = score(title, artist, durationMs, name, candArtist, dur)
            if (sc <= bestScore || !MatchRules.confident(title,artist,album,durationMs,name,candArtist,o.str("albumName"),dur)) continue
            val parsed = parseLrclibRecord(o) ?: continue
            if (!parsed.hasContent()) continue
            bestScore = sc
            best = parsed
        }
        return best
    }

    private fun parseLrclibRecord(o: JSONObject): LyricsResult? {
        val instrumental = o.optBoolean("instrumental", false)
        val plain = MatchRules.cleanLyrics(o.str("plainLyrics")).trim()
        val synced = MatchRules.cleanLyrics(o.str("syncedLyrics")).trim()
        if (instrumental) return LyricsResult("（纯音乐 · 无人声歌词）", "", "LRCLIB", true)
        if (plain.isBlank() && synced.isBlank()) return null
        return LyricsResult(
            plain = plain.ifBlank { lrcToPlain(synced) },
            synced = synced,
            source = "LRCLIB"
        )
    }

    // ---------------------------------------------------------------------------------------
    // Cover download
    // ---------------------------------------------------------------------------------------

    internal suspend fun previewCover(choice: Choice): String = withContext(Dispatchers.IO) {
        val url = normalizeCoverUrl(choice.coverUrl)
        if (url.isBlank()) return@withContext ""
        // Reuse an already cached valid preview for this edition instead of re-downloading every time.
        val dir = File(app.filesDir, "covers")
        dir.listFiles().orEmpty()
            .firstOrNull { it.isFile && it.name.startsWith("${choice.edition.id}_") && validCoverFile(it.path) }
            ?.let { return@withContext it.path }
        downloadCover(choice.edition.id, url, "")
    }

    private suspend fun downloadCover(trackId: Long, url: String, previousPath: String): String {
        return try {
            val bytes = fetchBytesWithDeadline(
                url, mapOf("Accept" to "image/*,*/*;q=0.8"),
                connectTimeoutMs = 8000, readTimeoutMs = 12000, cover = true,
                maxBytes = 8 * 1024 * 1024,
                deadlineNanos = System.nanoTime() + TOTAL_BUDGET_MS * 1_000_000L,
            ) ?: return ""
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            cacheCover(File(app.filesDir, "covers"), trackId, bytes, previousPath)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            ""
        }
    }

    private fun normalizeCoverUrl(url: String): String {
        val t = url.trim()
        if (t.isEmpty()) return ""
        val u = runCatching { URL(t) }.getOrNull() ?: return ""
        return if (allowedEndpoint(u, cover = true)) t else ""
    }

    // ---------------------------------------------------------------------------------------
    // Restricted HTTP: no automatic redirects, HTTPS + host allow-list, bounded bytes
    // ---------------------------------------------------------------------------------------

    /** JVM harness seam: only a localhost base set via the test system property is allowed over http. */
    private fun isTestBase(url: URL): Boolean {
        val base = System.getProperty("cy.itunes." + "base")?.let { runCatching { URL(it) }.getOrNull() } ?: return false
        val local = base.host.equals("127.0.0.1", true) || base.host.equals("localhost", true)
        return local && base.protocol == "http" && url.protocol == "http" &&
            url.host.equals(base.host, true) && url.port == base.port && url.path.startsWith(base.path)
    }

    private fun allowedEndpoint(url: URL, cover: Boolean): Boolean {
        if (url.userInfo != null || url.ref != null) return false
        if (isTestBase(url)) return true
        if (url.protocol != "https") return false
        if (url.port != -1 && url.port != 443) return false
        val host = url.host.lowercase(Locale.ROOT)
        if (host.isEmpty() || host.startsWith("[") || host.contains(':') ||
            Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(host)) return false
        val allow = if (cover) COVER_HOSTS else METADATA_HOSTS
        return allow.any { host == it || host.endsWith(".$it") }
    }

    private suspend fun fetchBytes(
        rawUrl: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        cover: Boolean,
        maxBytes: Int
    ): ByteArray? = fetchBytesWithDeadline(
        rawUrl, headers, connectTimeoutMs, readTimeoutMs, cover, maxBytes, deadlineNanos = null
    )

    private suspend fun fetchBytesWithDeadline(
        rawUrl: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        cover: Boolean,
        maxBytes: Int,
        deadlineNanos: Long?
    ): ByteArray? {
        var current = runCatching { URL(rawUrl) }.getOrNull() ?: return null
        for (hop in 0..MAX_REDIRECTS) {
            if (!allowedEndpoint(current, cover)) return null
            var redirected = false
            var attempt = 0
            while (attempt < MAX_RETRY_ATTEMPTS) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (deadlineNanos != null && System.nanoTime() >= deadlineNanos) return null
                val conn = runCatching { current.openConnection() as HttpURLConnection }.getOrNull()
                if (conn == null) {
                    if (!waitBeforeRetry(attempt, null, deadlineNanos)) return null
                    attempt++
                    continue
                }
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                val remainingMs = deadlineNanos?.let { (it - System.nanoTime()) / 1_000_000L }
                if (remainingMs != null && remainingMs <= 0L) return null
                conn.connectTimeout = if (remainingMs != null) {
                    minOf(connectTimeoutMs.toLong(), remainingMs).coerceAtLeast(1L).toInt()
                } else connectTimeoutMs
                conn.readTimeout = if (remainingMs != null) {
                    minOf(readTimeoutMs.toLong(), remainingMs).coerceAtLeast(1L).toInt()
                } else readTimeoutMs
                conn.setRequestProperty("User-Agent", MOBILE_UA)
                conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                val job = kotlinx.coroutines.currentCoroutineContext()
                var retryAfter: String? = null
                var ioFailure = false
                val outcome: Pair<Int, Any?>? = try {
                    // Socket timeouts are per read. Bound the whole exchange as well,
                    // including a peer that keeps trickling bytes below the read timeout.
                    suspend fun exchange(): Pair<Int, Any?> = request(conn) {
                        val code = conn.responseCode
                        if (code in 300..399) {
                            code to conn.getHeaderField("Location")
                        } else if (code !in 200..299) {
                            retryAfter = conn.getHeaderField("Retry-After")
                            code to null
                        } else {
                            if (conn.contentLengthLong > maxBytes) return@request code to null
                            val out = java.io.ByteArrayOutputStream()
                            conn.inputStream.use { input ->
                                val buf = ByteArray(16 * 1024)
                                var total = 0
                                while (true) {
                                    job.ensureActive()
                                    if (deadlineNanos != null && deadlineNanos - System.nanoTime() <= 0L)
                                        return@request code to null
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > maxBytes) return@request code to null
                                    out.write(buf, 0, n)
                                }
                            }
                            code to out.toByteArray()
                        }
                    }
                    if (remainingMs == null) exchange()
                    else kotlinx.coroutines.withTimeoutOrNull(remainingMs) { exchange() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: java.io.IOException) {
                    ioFailure = true
                    null
                } catch (_: Exception) {
                    null
                }
                if (deadlineNanos != null && deadlineNanos - System.nanoTime() <= 0L) return null
                if (outcome == null) {
                    if (!ioFailure || !waitBeforeRetry(attempt, null, deadlineNanos)) return null
                    attempt++
                    continue
                }
                val code = outcome.first
                if (code in 300..399) {
                    val location = outcome.second as? String
                    if (location.isNullOrBlank() || hop >= MAX_REDIRECTS) return null
                    current = runCatching { URL(current, location) }.getOrNull() ?: return null
                    redirected = true
                    break
                }
                if (code !in 200..299) {
                    if (code !in RETRYABLE_HTTP_CODES || attempt + 1 >= MAX_RETRY_ATTEMPTS) return null
                    if (!waitBeforeRetry(attempt, retryAfter, deadlineNanos)) return null
                    attempt++
                    continue
                }
                return outcome.second as? ByteArray
            }
            if (!redirected) return null
        }
        return null
    }

    private suspend fun waitBeforeRetry(attempt: Int, retryAfter: String?, deadlineNanos: Long?): Boolean {
        val exponential = RETRY_BASE_DELAY_MS shl attempt.coerceIn(0, 3)
        val hinted = parseRetryAfterMs(retryAfter) ?: 0L
        if (hinted > MAX_RETRY_DELAY_MS) return false
        val delayMs = maxOf(exponential, hinted)
        if (deadlineNanos != null) {
            val remaining = deadlineNanos - System.nanoTime()
            if (remaining <= 0L || delayMs * 1_000_000L >= remaining) return false
        }
        if (delayMs > 0L) kotlinx.coroutines.delay(delayMs)
        return true
    }

    private fun parseRetryAfterMs(value: String?): Long? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { return it.coerceIn(0L, 60L) * 1000L }
        val date = runCatching {
            java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }
                .parse(text)?.time
        }.getOrNull() ?: return null
        return (date - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    // ---------------------------------------------------------------------------------------
    // Matching / text helpers
    // ---------------------------------------------------------------------------------------

    private fun score(
        titleQuery: String,
        artistQuery: String,
        durationMs: Long,
        candTitle: String,
        candArtist: String,
        candDurationMs: Long
    ): Int {
        val tq = normalize(titleQuery)
        val cq = normalize(candTitle)
        if (tq.isBlank() || cq.isBlank()) return 0
        val titleScore = when {
            tq == cq -> 100
            tq.contains(cq) || cq.contains(tq) -> 86
            else -> (dice(tq, cq) * 72).toInt()
        }
        if (titleScore < 45) return 0
        val artistQ = normalize(artistQuery)
        val artistC = normalize(candArtist)
        val artistScore = when {
            artistQ.isBlank() -> 0
            artistC.isBlank() -> 20
            artistQ == artistC -> 100
            artistQ.contains(artistC) || artistC.contains(artistQ) -> 82
            else -> (dice(artistQ, artistC) * 65).toInt()
        }
        val durScore = if (durationMs <= 0 || candDurationMs <= 0) {
            55
        } else {
            val diff = abs(durationMs - candDurationMs) / 1000L
            when {
                diff <= 2 -> 100
                diff <= 5 -> 85
                diff <= 10 -> 60
                diff <= 20 -> 35
                diff <= 40 -> 15
                else -> 0
            }
        }
        if (durationMs > 0 && candDurationMs > 0 && abs(durationMs - candDurationMs) > 10_000L) {
            return 0
        }
        val total = if (artistQ.isBlank()) {
            titleScore * 0.72 + durScore * 0.28
        } else {
            if (artistScore < 45) return 0
            titleScore * 0.52 + artistScore * 0.30 + durScore * 0.18
        }
        return total.toInt().coerceIn(0, 100)
    }

    private fun normalize(s: String): String {
        if (s.isBlank()) return ""
        val n = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val sb = StringBuilder(n.length)
        for (c in n) {
            if (c.isLetterOrDigit()) sb.append(c)
        }
        return sb.toString()
    }

    private fun dice(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.length < 2 || b.length < 2) return 0.0
        val map = HashMap<String, Int>()
        for (i in 0 until a.length - 1) {
            val g = a.substring(i, i + 2)
            map[g] = (map[g] ?: 0) + 1
        }
        var overlap = 0
        for (i in 0 until b.length - 1) {
            val g = b.substring(i, i + 2)
            val c = map[g] ?: 0
            if (c > 0) {
                overlap++
                map[g] = c - 1
            }
        }
        return 2.0 * overlap / ((a.length - 1) + (b.length - 1))
    }

    private fun lrcToPlain(lrc: String): String {
        if (lrc.isBlank()) return ""
        val timeRe = Regex("""\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?]""")
        val metaRe = Regex("""^\[(?:ar|ti|al|by|offset|re|ve|length|au|tool):.*]$""", RegexOption.IGNORE_CASE)
        val out = ArrayList<String>()
        for (raw in lrc.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || metaRe.matches(line)) continue
            val cleaned = timeRe.replace(line, "").trim()
            if (cleaned.isNotEmpty()) out.add(cleaned)
        }
        return out.joinToString("\n")
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun JSONObject.str(key: String): String =
        if (has(key) && !isNull(key)) optString(key) else ""

    private suspend fun httpGet(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        readTimeoutMs: Int = timeoutMs + 3000,
        deadlineNanos: Long? = null
    ): String? {
        val bytes = fetchBytesWithDeadline(
            url, headers, connectTimeoutMs = timeoutMs, readTimeoutMs = readTimeoutMs,
            cover = false, maxBytes = 4 * 1024 * 1024, deadlineNanos = deadlineNanos
        ) ?: return null
        return bytes.toString(Charsets.UTF_8)
    }

    companion object {
        private const val TAG = "OnlineMetadata"
        private const val USER_AGENT = "Chengyin/1.3.0 (Android; dev.localaudio.player)"
        private const val MOBILE_UA =
            "$USER_AGENT Mozilla/5.0 (Linux; Android 14; Mobile) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        private const val MAX_REDIRECTS = 3
        private const val TOTAL_BUDGET_MS = 12_000L
        private const val MAX_RETRY_ATTEMPTS = 3
        private const val RETRY_BASE_DELAY_MS = 250L
        private const val MAX_RETRY_DELAY_MS = 1_500L
        private val RETRYABLE_HTTP_CODES = setOf(429, 500, 502, 503, 504)
        private val METADATA_HOSTS = setOf("itunes.apple.com", "lrclib.net")
        private val COVER_HOSTS = setOf("mzstatic.com")
    }
}
