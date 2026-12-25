package dev.localaudio.player.data

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import kotlinx.coroutines.Dispatchers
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
 *  - NetEase Cloud Music public web API (search / detail / lyric) — strong CJK coverage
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
        val songId: Long = 0L,
        val confidence: Int = 0
    )

    private data class LyricsResult(
        val plain: String,
        val synced: String,
        val source: String,
        val instrumental: Boolean = false
    )

    suspend fun enrich(track: TrackEntity): TrackEnrichment = withContext(Dispatchers.IO) {
        val existing = EnrichmentStore.get(track.id)
        val baseTitle = track.title.trim().takeIf { it.isNotBlank() && it != "未知曲目" }
            ?: LocalTagReader.cleanFilename(track.displayName)
        val artistHint = track.artist.trim()
        val query = listOf(baseTitle, artistHint).filter { it.isNotBlank() }.joinToString(" ")

        var meta: Candidate? = null
        try {
            meta = searchNetease(query, baseTitle, artistHint, track.durationMs)
        } catch (t: Throwable) {
            Log.w(TAG, "netease enrich failed: ${t.message}")
        }
        if (meta == null) {
            try {
                meta = searchItunes(query, baseTitle, artistHint, track.durationMs)
            } catch (t: Throwable) {
                Log.w(TAG, "itunes enrich failed: ${t.message}")
            }
        }

        var title = existing?.title.orEmpty()
        var artist = existing?.artist.orEmpty()
        var album = existing?.album.orEmpty()
        var source = existing?.source.orEmpty()
        var confidence = existing?.confidence ?: 0
        var coverUrl = existing?.coverUrl.orEmpty()
        val existingLyrics = existing?.let { ex ->
            if (ex.lyricsPlain.isNotBlank() || ex.lyricsSynced.isNotBlank()) {
                LyricsResult(ex.lyricsPlain, ex.lyricsSynced, ex.lyricsSource)
            } else {
                null
            }
        }
        var lyricsFromMeta: LyricsResult? = null
        var metaAccepted = false

        if (meta != null) {
            // Embedded tags are trusted more: accept online correction only when strongly matched.
            val strongEnough = if (track.titleSource == "embedded" && track.artist.isNotBlank()) {
                meta.confidence >= 72
            } else {
                meta.confidence >= 58
            }
            if (strongEnough) {
                metaAccepted = true
                title = meta.title.ifBlank { title }
                artist = meta.artist.ifBlank { artist }
                album = meta.album.ifBlank { album }
                source = meta.source
                confidence = meta.confidence
                normalizeCoverUrl(meta.coverUrl).takeIf { it.isNotBlank() }?.let { coverUrl = it }
                if (meta.source == "网易云音乐" && meta.songId != 0L) {
                    try {
                        val lrc = fetchNeteaseLyrics(meta.songId)
                        if (lrc.isNotBlank()) {
                            lyricsFromMeta = LyricsResult(
                                plain = lrcToPlain(lrc),
                                synced = lrc,
                                source = "网易云音乐"
                            )
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "netease lyric failed: ${t.message}")
                    }
                }
            }
        }

        if (title.isBlank()) title = track.title
        if (artist.isBlank()) artist = track.artist
        if (album.isBlank()) album = track.album

        // If NetEase matched but gave no cover, try iTunes for artwork only.
        coverUrl = normalizeCoverUrl(coverUrl)
        if (coverUrl.isBlank() || !isValidImageUrl(coverUrl)) {
            try {
                val coverCandidate = searchItunes(
                    listOf(title, artist).filter { it.isNotBlank() }.joinToString(" "),
                    title.ifBlank { baseTitle },
                    artist.ifBlank { artistHint },
                    track.durationMs
                )
                if (coverCandidate != null && coverCandidate.coverUrl.isNotBlank()) {
                    coverUrl = normalizeCoverUrl(coverCandidate.coverUrl)
                    if (source.isBlank()) {
                        source = coverCandidate.source
                        confidence = maxOf(confidence, coverCandidate.confidence)
                    }
                }
            } catch (_: Throwable) {
            }
        }

        var coverFile = existing?.coverFile?.takeIf { it.isNotBlank() && File(it).exists() }.orEmpty()
        val reuseExistingCover = existing == null || meta == null || !metaAccepted || coverUrl.isBlank() ||
            existing.coverUrl == coverUrl
        if (!reuseExistingCover) coverFile = ""
        if (coverFile.isBlank() && coverUrl.isNotBlank()) {
            coverFile = downloadCover(track.id, coverUrl)
            if (coverFile.isBlank()) {
                coverFile = existing?.coverFile?.takeIf { it.isNotBlank() && File(it).exists() }.orEmpty()
            }
        }

        val metadataChanged = metaAccepted &&
            (title != existing?.title || artist != existing?.artist || album != existing?.album)
        var lyrics = lyricsFromMeta ?: if (!metadataChanged) existingLyrics else null
        val canTryLrclib = metaAccepted || (track.titleSource == "embedded" && track.artist.isNotBlank())
        if ((lyrics == null || !lyrics.hasContent()) && canTryLrclib) {
            lyrics = try {
                fetchLrclib(
                    title.ifBlank { baseTitle },
                    artist.ifBlank { artistHint },
                    album.ifBlank { track.album },
                    track.durationMs
                )
            } catch (t: Throwable) {
                Log.w(TAG, "lrclib failed: ${t.message}")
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
        EnrichmentStore.put(result)
        Log.i(
            TAG,
            "enrich track=${track.id} score=$confidence source=$source cover=${coverFile.isNotBlank()} " +
                "lyricsPlain=${result.lyricsPlain.length} lyricsSynced=${result.lyricsSynced.length} lyricsSource=${result.lyricsSource}"
        )
        result
    }

    private fun LyricsResult.hasContent(): Boolean = plain.isNotBlank() || synced.isNotBlank()

    // ---------------------------------------------------------------------------------------
    // NetEase Cloud Music
    // ---------------------------------------------------------------------------------------

    private fun searchNetease(query: String, baseTitle: String, artistHint: String, durationMs: Long): Candidate? {
        val url = "https://music.163.com/api/search/get/web?s=${enc(query)}&type=1&offset=0&limit=6"
        val body = httpGet(
            url,
            mapOf(
                "User-Agent" to MOBILE_UA,
                "Referer" to "https://music.163.com/",
                "Accept" to "application/json"
            ),
            7000
        ) ?: return null
        val json = JSONObject(body)
        val songs = json.optJSONObject("result")?.optJSONArray("songs") ?: return null
        var best: Candidate? = null
        for (i in 0 until songs.length()) {
            val s = songs.optJSONObject(i) ?: continue
            val name = s.str("name")
            val artists = s.optJSONArray("artists")
            val artistNames = ArrayList<String>()
            if (artists != null) {
                for (j in 0 until artists.length()) {
                    artists.optJSONObject(j)?.str("name")?.takeIf { it.isNotBlank() }?.let { artistNames.add(it) }
                }
            }
            val albumObj = s.optJSONObject("album")
            val albumName = albumObj?.str("name").orEmpty()
            val dur = s.optLong("duration")
            val score = score(baseTitle, artistHint, durationMs, name, artistNames.joinToString("/"), dur)
            if (score < 58) continue
            val id = s.optLong("id")
            if (id == 0L) continue
            val cand = Candidate(
                title = name,
                artist = artistNames.joinToString("/"),
                album = albumName,
                durationMs = dur,
                source = "网易云音乐",
                songId = id,
                confidence = score
            )
            if (best == null || cand.confidence > best!!.confidence) best = cand
        }
        val chosen = best ?: return null
        // Song detail supplies the album artwork URL (search response only has picId).
        try {
            val detailUrl = "https://music.163.com/api/song/detail/?id=${chosen.songId}&ids=%5B${chosen.songId}%5D"
            val detail = httpGet(
                detailUrl,
                mapOf("User-Agent" to MOBILE_UA, "Referer" to "https://music.163.com/", "Accept" to "application/json"),
                7000
            )
            if (detail != null) {
                val song = JSONObject(detail).optJSONArray("songs")?.optJSONObject(0)
                val album = song?.optJSONObject("album")
                val picUrl = album?.str("picUrl").orEmpty()
                val albumName = album?.str("name").orEmpty()
                if (picUrl.startsWith("http")) {
                    return chosen.copy(coverUrl = picUrl, album = albumName.ifBlank { chosen.album })
                }
                if (albumName.isNotBlank()) return chosen.copy(album = albumName)
            }
        } catch (_: Throwable) {
        }
        return chosen
    }

    private fun fetchNeteaseLyrics(songId: Long): String {
        val url = "https://music.163.com/api/song/lyric?id=$songId&lv=1&kv=1&tv=-1"
        val body = httpGet(
            url,
            mapOf("User-Agent" to MOBILE_UA, "Referer" to "https://music.163.com/", "Accept" to "application/json"),
            7000
        ) ?: return ""
        return try {
            JSONObject(body).optJSONObject("lrc")?.str("lyric").orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    // ---------------------------------------------------------------------------------------
    // iTunes Search API
    // ---------------------------------------------------------------------------------------

    private fun searchItunes(query: String, baseTitle: String, artistHint: String, durationMs: Long): Candidate? {
        val deviceCountry = Locale.getDefault().country.uppercase(Locale.US)
        val storefronts = LinkedHashSet<String>()
        if (deviceCountry.isNotBlank() && deviceCountry != "CN") storefronts.add(deviceCountry)
        storefronts.add("US")
        storefronts.add("JP")
        if (deviceCountry == "TW" || deviceCountry == "HK") storefronts.add(deviceCountry)
        var best: Candidate? = null
        for (country in storefronts.take(3)) {
            val url = "https://itunes.apple.com/search?term=${enc(query)}&entity=song&limit=8&country=$country"
            val body = try {
                httpGet(url, mapOf("Accept" to "application/json"), 6000)
            } catch (_: Throwable) {
                null
            } ?: continue
            val results = JSONObject(body).optJSONArray("results") ?: continue
            for (i in 0 until results.length()) {
                val o = results.optJSONObject(i) ?: continue
                val name = o.str("trackName")
                val artist = o.str("artistName")
                val album = o.str("collectionName")
                val dur = o.optLong("trackTimeMillis")
                val score = score(baseTitle, artistHint, durationMs, name, artist, dur)
                if (score < 58) continue
                val art100 = o.str("artworkUrl100")
                val cover = if (art100.isNotBlank()) art100.replace("100x100bb", "600x600bb") else ""
                val cand = Candidate(name, artist, album, dur, cover, "iTunes", 0, score)
                if (best == null || cand.confidence > best!!.confidence) best = cand
            }
            if (best != null && best!!.confidence >= 78) break
        }
        return best
    }

    // ---------------------------------------------------------------------------------------
    // LRCLIB (open lyrics API; requires an identifying User-Agent)
    // ---------------------------------------------------------------------------------------

    private fun fetchLrclib(title: String, artist: String, album: String, durationMs: Long): LyricsResult? {
        val durSec = if (durationMs > 0) (durationMs / 1000).toInt() else 0
        val headers = mapOf(
                "User-Agent" to "Chengyin/1.0.0 (Android; dev.localaudio.player)",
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
                    parseLrclibRecord(JSONObject(body))?.let { if (it.hasContent()) return it }
                } catch (_: Throwable) {
                }
            }
        }
        // 2) Search fallback.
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
            if (sc < 50 || sc <= bestScore) continue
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

    private fun downloadCover(trackId: Long, url: String): String {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 12000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", MOBILE_UA)
                setRequestProperty("Accept", "image/*,*/*;q=0.8")
            }
            try {
                if (conn.responseCode !in 200..299) return ""
                val max = 8 * 1024 * 1024
                val cl = conn.contentLengthLong
                if (cl > max) return ""
                val out = java.io.ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > max) return ""
                        out.write(buf, 0, n)
                    }
                }
                val bytes = out.toByteArray()
                if (bytes.size < 256) return ""
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth < 64 || opts.outHeight < 64) return ""
                val dir = File(app.filesDir, "covers").apply { mkdirs() }
                val dest = File(dir, "cover_$trackId.jpg")
                val tmp = File(dir, "cover_$trackId.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(dest)) {
                    dest.writeBytes(bytes)
                    tmp.delete()
                }
                dest.absolutePath
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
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

    private fun httpGet(url: String, headers: Map<String, String>, timeoutMs: Int): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs + 3000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Chengyin/1.0.0 (Android; dev.localaudio.player)")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val max = 4 * 1024 * 1024
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > max) break
                    out.write(buf, 0, n)
                }
            }
            return out.toString("UTF-8")
        } catch (_: Throwable) {
            return null
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "OnlineMetadata"
        private const val MOBILE_UA =
            "Chengyin/1.0.0 (Android; dev.localaudio.player) Mozilla/5.0 (Linux; Android 14; Mobile) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    }
}
