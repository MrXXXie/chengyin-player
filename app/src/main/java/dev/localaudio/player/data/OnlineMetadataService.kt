package dev.localaudio.player.data

import android.content.Context
import android.util.Log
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
        require(baseTitle.isNotEmpty() && baseTitle != "未知曲目")
        val artistHint = MatchRules.artistQuery(track.artist.trim())
        val hint = if (artistHint.isBlank() && track.titleSource in setOf("mediastore", "filename") &&
            baseTitle == track.displayName.substringBeforeLast('.')) MatchRules.filenameHint(baseTitle) else null
        val searchTitle = hint?.second ?: baseTitle
        val searchArtist = hint?.first ?: artistHint
        val query = listOf(searchTitle, searchArtist.ifBlank { track.album.ifBlank { track.albumArtist.takeIf(MatchRules::safe).orEmpty() } }).filter { it.isNotBlank() }.joinToString(" ")

        require(listOf(baseTitle,artistHint,track.album).all(MatchRules::safe))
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
                title = meta.title.ifBlank { title }
                artist = meta.artist.ifBlank { artist }
                album = meta.album.ifBlank { album }
                source = meta.source
                confidence = if (exact) 96 else meta.confidence.coerceAtMost(89)
                if (allowCover && coverUrl.isBlank() && endpoint.isEmpty()) {
                    coverUrl = normalizeCoverUrl(meta.coverUrl)
                }
            }
        }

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
            lyricsPlain = lyrics?.plain.orEmpty(),
            lyricsSynced = lyrics?.synced.orEmpty(),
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
        require(url.protocol=="https" && url.userInfo==null && url.query==null && url.ref==null)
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
            require(bytes.size<=65536)
            val rows=JSONObject(String(bytes,Charsets.UTF_8)).getJSONArray("candidates")
            (0 until minOf(5,rows.length())).map { i ->
                val row=rows.getJSONObject(i)
                Candidate(row.str("title"),row.str("artist"),row.str("album"),row.optLong("durationMs"),
                    source="MusicBrainz",confidence=row.optInt("confidence").coerceIn(0,100))
            }.maxByOrNull { it.confidence }
        }
    }

    internal suspend fun lookupAlbum(local: List<TrackEntity>): AlbumOrder = withContext(Dispatchers.IO) {
        require(AlbumRules.eligible(local)) { "请先补齐专辑、艺人、歌名和时长" }
        val first = local.first()
        val query = first.album.trim() + " " + AlbumRules.artist(first).trim()
        val countries = linkedSetOf<String>()
        if (Regex("[ぁ-ヿ]").containsMatchIn(query)) countries.add("JP")
        if (Regex("[一-鿿]").containsMatchIn(query)) countries.add("TW")
        Locale.getDefault().country.takeIf { it.matches(Regex("[A-Z]{2}")) }?.let(countries::add)
        countries.add("US")
        suspend fun fetch(path: String): List<JSONObject> {
            ensureActive()
            val body = httpGet("https://itunes.apple.com/" + path, mapOf("Accept" to "application/json"), 6000)
                ?: throw java.io.IOException()
            val json = JSONObject(body)
            val results = json.getJSONArray("results")
            require(results.length() == json.getInt("resultCount"))
            return List(results.length()) { results.getJSONObject(it) }
        }
        fun edition(o: JSONObject) = AlbumEdition(o.optLong("collectionId"),o.str("collectionName"),
            o.str("artistName"),o.str("releaseDate").take(4).toIntOrNull() ?: 0,o.optInt("trackCount"))
        for (country in countries) {
            val hits = fetch("search?term=" + enc(query) + "&entity=album&limit=50&country=" + country)
            val candidates = hits.filter { it.optString("collectionType") == "Album" }
                .map(::edition).filter { AlbumRules.matches(local,it) }.distinctBy { it.id }
            if (candidates.isEmpty()) continue
            check(candidates.size <= 4) { "同名版本过多" }
            val verified = candidates.mapNotNull { candidate ->
                val rows = fetch("lookup?id=" + candidate.id + "&entity=song&limit=200&country=" + country)
                val header = rows.singleOrNull { it.optString("wrapperType") == "collection" }
                if (header == null || edition(header) != candidate) return@mapNotNull null
                val songs = rows.filter { it.optString("wrapperType") == "track" }
                if (songs.any { it.optLong("collectionId") != candidate.id ||
                        it.str("collectionName") != candidate.album || it.str("kind") != "song" }) return@mapNotNull null
                AlbumRules.verify(local,candidate,songs.map { o ->
                    AlbumSong(o.str("trackName"),o.str("artistName"),o.optLong("trackTimeMillis"),
                        o.optInt("discNumber"),o.optInt("trackNumber"))
                })
            }
            check(verified.size <= 1) { "匹配到多个版本" }
            return@withContext verified.singleOrNull() ?: error("整张曲目表未能一一对应")
        }
        error("未找到专辑信息一致的版本")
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
        for (country in storefronts.take(3)) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val url = "https://itunes.apple.com/search?term=${enc(query)}&entity=song&limit=8&country=$country"
            val body = try {
                httpGet(url, mapOf("Accept" to "application/json"), 6000)
            } catch (_: Throwable) {
                null
            } ?: continue
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val results = JSONObject(body).optJSONArray("results") ?: continue
            responded = true
            val editions = mutableSetOf<String>()
            for (i in 0 until results.length()) {
                val o = results.optJSONObject(i) ?: continue
                val name = o.str("trackName")
                val artist = o.str("artistName")
                val album = o.str("collectionName")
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

    private suspend fun fetchLrclib(title: String, artist: String, album: String, durationMs: Long): LyricsResult? {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val durSec = if (durationMs > 0) (durationMs / 1000).toInt() else 0
        val headers = mapOf(
                "User-Agent" to "Chengyin/1.2.4 (Android; dev.localaudio.player)",
            "Accept" to "application/json"
        )
        // 1) Exact signature lookup when we have enough information.
        if (artist.isNotBlank() && title.isNotBlank()) {
            val url = "https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(title)}" +
                (if (album.isNotBlank()) "&album_name=${enc(album)}" else "") +
                (if (durSec > 0) "&duration=$durSec" else "")
            val body = try {
                httpGet(url, headers, 6500)
            } catch (_: Throwable) {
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
            httpGet(searchUrl, headers, 6500)
        } catch (_: Throwable) {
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
        val plain = o.str("plainLyrics").trim()
        val synced = o.str("syncedLyrics").trim()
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

    private suspend fun downloadCover(trackId: Long, url: String, previousPath: String): String {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 12000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", MOBILE_UA)
                setRequestProperty("Accept", "image/*,*/*;q=0.8")
            }
            val job = kotlinx.coroutines.currentCoroutineContext()
            request(conn) {
                if (conn.responseCode !in 200..299) return@request ""
                val max = 8 * 1024 * 1024
                val cl = conn.contentLengthLong
                if (cl > max) return@request ""
                val out = java.io.ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        job.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > max) return@request ""
                        out.write(buf, 0, n)
                    }
                }
                job.ensureActive()
                cacheCover(File(app.filesDir, "covers"), trackId, out.toByteArray(), previousPath)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) {
            ""
        }
    }

    private fun isValidImageUrl(url: String): Boolean = url.startsWith("https://")

    private fun normalizeCoverUrl(url: String): String {
        val t = url.trim()
        return when {
            t.startsWith("https://") -> t
            t.startsWith("http://") -> "https://" + t.removePrefix("http://")
            else -> ""
        }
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

    private suspend fun httpGet(url: String, headers: Map<String, String>, timeoutMs: Int): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs + 3000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Chengyin/1.2.4 (Android; dev.localaudio.player)")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val job = kotlinx.coroutines.currentCoroutineContext()
        return request(conn) {
            val code = conn.responseCode
            if (code !in 200..299) return@request null
            val max = 4 * 1024 * 1024
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    job.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > max) return@request null
                    out.write(buf, 0, n)
                }
            }
            out.toString("UTF-8")
        }
    }

    companion object {
        private const val TAG = "OnlineMetadata"
        private const val MOBILE_UA =
            "Chengyin/1.2.4 (Android; dev.localaudio.player) Mozilla/5.0 (Linux; Android 14; Mobile) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    }
}
