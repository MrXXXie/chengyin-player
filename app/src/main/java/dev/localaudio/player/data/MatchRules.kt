package dev.localaudio.player.data

import java.text.Normalizer
import kotlin.math.abs

object MatchRules {
    private val variant = Regex("""\b(live|studio|remaster(?:ed)?|mix|remix|instrumental|acoustic|edit|demo)\b|现场|伴奏|重制|翻唱""")
    private fun clean(s:String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
    private fun words(s:String) = clean(s).replace(Regex("""[^\p{L}\p{N}]"""),"")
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
    fun confident(title:String, artist:String, album:String, ms:Long, newTitle:String,
                  newArtist:String, newAlbum:String, newMs:Long):Boolean =
        words(title).isNotEmpty() && words(title)==words(newTitle) &&
        words(artist).isNotEmpty() && words(artist)==words(newArtist) &&
        (album.isBlank() || words(album)==words(newAlbum)) &&
        variants("$title $album")==variants("$newTitle $newAlbum") &&
        ms>0 && newMs>0 && abs(ms-newMs)<=1800
    fun artwork(album:String, release:String) = words(album).isNotEmpty() && words(album)==words(release)
}
