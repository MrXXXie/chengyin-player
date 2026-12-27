package dev.localaudio.player.data

import java.text.Normalizer
import kotlin.math.abs

object MatchRules {
    private val variant = Regex("""\b(live|studio|remaster(?:ed)?|mix|remix|instrumental|acoustic|edit|demo)\b|现场|伴奏|重制|翻唱""")
    private val BIDI_CONTROLS = setOf(
        '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
        '\u2066', '\u2067', '\u2068', '\u2069'
    )
    private fun clean(s:String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
    private fun words(s:String) = clean(s).replace(Regex("""[^\p{L}\p{N}]"""),"")
    /**
     * 标点/空格不敏感的比较键（只保留 Unicode 字母与数字）。
     * 仅作为严格键的补充并列比较；不用于替换 title/album 的展示值，也不抹掉 Live/Remaster 等词。
     */
    fun compact(s: String): String = words(s)
    private fun variants(s:String) = variant.findAll(clean(s)).map { it.value }.toSet()
    // Treat filename-derived names as search hints only, never as authoritative tags.
    fun filenameHint(title: String): Pair<String, String>? {
        val parts = title.split(Regex("""\s+[-–—]\s+"""))
        if (parts.size != 2 || parts.any { it.isBlank() || !safe(it) }) return null
        val name = parts[1].replace(Regex("""(?i)\s*\[mqms\d+]\.mgg\d*$"""), "").trim()
        return if (name.isBlank() || parts[0].trim().all(Char::isDigit)) null else parts[0].trim() to name
    }

    fun performer(embedded: String, albumArtist: String, fallback: String) =
        embedded.ifBlank { fallback.takeUnless { it == albumArtist }.orEmpty() }

    fun artistLabel(artist: String, albumArtist: String): String =
        artist.ifBlank { if (albumArtist.isBlank()) "" else "专辑艺人 · $albumArtist" }

    // A spaced slash is emitted by our ID3/Vorbis readers for repeated artists.
    // Never split an unspaced slash inside an artist name.
    fun artists(text: String) = text.split(" / ", ";", "；", "、", "&")
        .map(String::trim).filter(String::isNotEmpty).distinct()

    fun artistQuery(text: String) = text.replace(" / ", " & ")

    fun safe(s:String) = s.length<=180 && s.none { it=='/' || it=='\\' || it.isISOControl() }

    /**
     * 远端 / 人工元数据字段的统一清洗：去首尾空白，拒绝控制字符、双向控制符、
     * 路径/URL 连接符（'/' '\\' '://'）与超长文本。返回 null 表示字段不可接受（fail-closed）。
     */
    fun cleanMetadataField(raw: String, max: Int = 180): String? {
        val s = raw.trim()
        if (s.isEmpty() || s.length > max) return null
        if (s.any { it.isISOControl() || it in BIDI_CONTROLS }) return null
        if (s.contains('/') || s.contains('\\') || s.contains("://")) return null
        return s
    }

    /** 歌词统一清洗：保留换行/制表，去除控制符与双向控制符，并截断到上限（不拆代理对）。 */
    fun cleanLyrics(raw: String, max: Int = 65536): String {
        if (raw.isEmpty()) return ""
        val filtered = buildString {
            for (c in raw) {
                if (c == '\n' || c == '\r' || c == '\t' || (!c.isISOControl() && c !in BIDI_CONTROLS)) append(c)
            }
        }
        if (filtered.length <= max) return filtered
        var end = max
        if (end > 0 && Character.isHighSurrogate(filtered[end - 1])) end--
        return filtered.substring(0, end)
    }

    /** 可空元数据字段：空白视为缺失（返回空串）；非空则必须通过 cleanMetadataField。 */
    fun cleanOptionalField(raw: String, max: Int = 180): String? =
        if (raw.isBlank()) "" else cleanMetadataField(raw, max)

    fun confident(title:String, artist:String, album:String, ms:Long, newTitle:String,
                  newArtist:String, newAlbum:String, newMs:Long):Boolean =
        words(title).isNotEmpty() && words(title)==words(newTitle) &&
        words(artist).isNotEmpty() && words(artist)==words(newArtist) &&
        (album.isBlank() || words(album)==words(newAlbum)) &&
        variants("$title $album")==variants("$newTitle $newAlbum") &&
        ms>0 && newMs>0 && abs(ms-newMs)<=1800
    fun artwork(album:String, release:String) = words(album).isNotEmpty() && words(album)==words(release)
}
