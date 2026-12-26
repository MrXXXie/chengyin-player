package dev.localaudio.player.data

import java.text.Normalizer
import kotlin.math.abs

object MatchRules {
    private val variant = Regex("""\b(live|studio|remaster(?:ed)?|mix|remix|instrumental|acoustic|edit|demo)\b|现场|伴奏|重制|翻唱""")
    private fun clean(s:String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
    private fun words(s:String) = clean(s).replace(Regex("""[^\p{L}\p{N}]"""),"")
    private fun variants(s:String) = variant.findAll(clean(s)).map { it.value }.toSet()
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
