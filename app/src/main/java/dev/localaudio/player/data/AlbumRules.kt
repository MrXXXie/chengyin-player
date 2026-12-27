package dev.localaudio.player.data

import java.text.Normalizer
import kotlin.math.abs

internal data class AlbumEdition(val id: Long, val album: String, val artist: String, val year: Int, val count: Int)
internal data class AlbumSong(val title: String, val artist: String, val ms: Long, val disc: Int, val number: Int)
internal data class AlbumOrder(val edition: Long, val ids: List<Long>)

internal object AlbumRules {
    private fun key(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFKC)
        .lowercase().replace(Regex("""\s+"""), " ")

    fun artist(t: TrackEntity) = t.albumArtist.ifBlank { t.artist }

    fun eligible(tracks: List<TrackEntity>): Boolean = tracks.isNotEmpty() && tracks.all { t ->
        listOf(t.album, artist(t), t.artist, t.title).all {
            it.isNotBlank() && !it.trim().startsWith("未知") && !it.equals("<unknown>",true)
        } && MatchRules.safe(t.album) && MatchRules.safe(artist(t)) && t.durationMs > 0
    }

    fun matches(local: List<TrackEntity>, edition: AlbumEdition) =
        edition.id > 0 && local.size == edition.count && eligible(local) && local.all {
            key(it.album) == key(edition.album) && key(artist(it)) == key(edition.artist) &&
                (it.year <= 0 || it.year == edition.year)
        }

    fun verify(local: List<TrackEntity>, edition: AlbumEdition, online: List<AlbumSong>): AlbumOrder? {
        if (!matches(local, edition) || online.size != local.size) return null
        val discs = online.groupBy { it.disc }.toSortedMap()
        if (discs.keys.toList() != (1..discs.size).toList()) return null
        val ids = mutableSetOf<Long>()
        for (songs in discs.values) {
            for ((index, song) in songs.sortedBy { it.number }.withIndex()) {
                if (song.number != index + 1 || song.ms <= 0) return null
                val match = local.singleOrNull {
                    abs(it.durationMs - song.ms) <= 2000 && key(it.title) == key(song.title) &&
                        key(it.artist) == key(song.artist)
                } ?: return null
                if (!ids.add(match.id)) return null
            }
        }
        return AlbumOrder(edition.id, ids.toList())
    }

    // Cache only the verified ID sequence. Any relevant tag or membership change invalidates it.
    fun fingerprint(local: List<TrackEntity>): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        java.io.DataOutputStream(java.security.DigestOutputStream(java.io.ByteArrayOutputStream(), md)).use { out ->
            for (t in local.sortedBy { it.id }) {
                out.writeLong(t.id)
                out.writeLong(t.durationMs)
                out.writeInt(t.year)
                for (s in listOf(t.album, t.albumArtist, t.artist, t.title, t.displayName)) {
                    val bytes = s.toByteArray()
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
