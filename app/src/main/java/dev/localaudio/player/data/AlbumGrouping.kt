package dev.localaudio.player.data

import java.text.Normalizer
import java.util.Locale

/**
 * Normalized grouping key for one album card.
 * Both fields are folded (NFKC + trim + lowercase + collapsed whitespace).
 * The unknown-album bucket is always [AlbumKey.UNKNOWN] = ("未知专辑", "").
 * Track artist (song artist) never participates in this key.
 */
internal class AlbumKey(album: String, albumArtist: String) {
    /** Normalized album name, or "未知专辑" for the shared unknown bucket. */
    val album: String
    /** Normalized albumArtist, or "" when the group has no albumArtist. */
    val albumArtist: String

    init {
        val foldedAlbum = AlbumGrouping.fold(album)
        if (AlbumGrouping.isPlaceholderFolded(foldedAlbum)) {
            this.album = AlbumGrouping.UNKNOWN_ALBUM
            this.albumArtist = ""
        } else {
            this.album = foldedAlbum
            this.albumArtist = AlbumGrouping.normalizeArtist(albumArtist)
        }
    }

    /** Stable length-prefixed encoding; safe to store in rememberSaveable `group` strings. */
    fun encode(): String = "${album.length}:$album$albumArtist"

    fun copy(album: String = this.album, albumArtist: String = this.albumArtist): AlbumKey =
        AlbumKey(album, albumArtist)

    operator fun component1(): String = album
    operator fun component2(): String = albumArtist

    override fun equals(other: Any?): Boolean =
        other is AlbumKey && album == other.album && albumArtist == other.albumArtist

    override fun hashCode(): Int = 31 * album.hashCode() + albumArtist.hashCode()

    override fun toString(): String = "AlbumKey(album=$album, albumArtist=$albumArtist)"

    companion object {
        val UNKNOWN = AlbumKey(AlbumGrouping.UNKNOWN_ALBUM, "")

        /** Build a key from raw tags: folds values and merges every unknown album into [UNKNOWN]. */
        fun of(album: String, albumArtist: String = ""): AlbumKey = AlbumKey(album, albumArtist)

        fun decode(raw: String): AlbumKey? {
            val colon = raw.indexOf(':')
            if (colon <= 0) return null
            val lengthText = raw.substring(0, colon)
            if (lengthText.any { it !in '0'..'9' }) return null
            val length = lengthText.toIntOrNull() ?: return null
            val start = colon + 1
            if (length < 0 || start + length > raw.length) return null
            val album = raw.substring(start, start + length)
            val artist = raw.substring(start + length)
            return AlbumKey(album, artist)
        }
    }
}

/** Immutable grouping index over the full post-enrichment library. */
internal class AlbumIndex internal constructor(
    private val keyById: Map<Long, AlbumKey>,
    private val byKey: Map<AlbumKey, List<TrackEntity>>
) {
    /** Album keys in first-appearance order. */
    val keys: List<AlbumKey> = byKey.keys.toList()
    val size: Int get() = byKey.size

    fun keyOf(id: Long): AlbumKey? = keyById[id]

    fun members(key: AlbumKey): List<TrackEntity> = byKey[key].orEmpty()

    fun members(raw: String): List<TrackEntity> = AlbumKey.decode(raw)?.let { byKey[it] }.orEmpty()

    fun contains(key: AlbumKey): Boolean = key in byKey

    fun contains(raw: String): Boolean = AlbumKey.decode(raw)?.let { it in byKey } == true

    fun albumTitle(key: AlbumKey, members: List<TrackEntity> = this.members(key)): String =
        AlbumGrouping.albumTitle(key, members)

    fun artistLabel(key: AlbumKey, members: List<TrackEntity> = this.members(key)): String =
        AlbumGrouping.artistLabel(members, key)
}

/**
 * Album grouping fixes for the album grid/detail/header.
 *
 * Rules:
 * - `album` empty or placeholder -> one shared unknown album bucket ("未知专辑", "").
 * - non-empty `albumArtist` -> (album, albumArtist) group.
 * - empty `albumArtist` -> if the full data has exactly one distinct non-empty albumArtist for
 *   the same album name, absorb into that group; otherwise (0 or conflicting >= 2) use
 *   (album, "") without guessing. Conflicting albumArtist A/B stay separate groups.
 * - song artist (`artist`) never participates in the grouping key.
 */
internal object AlbumGrouping {
    const val UNKNOWN_ALBUM = "未知专辑"
    const val MULTIPLE_ARTISTS = "多位歌手"
    const val UNKNOWN_ARTIST = "未知艺术家"
    private val spaces = Regex("\\s+")

    /** NFKC + trim + lowercase + whitespace collapse. */
    fun fold(raw: String): String {
        // Plain ASCII with single spaces is already NFKC and needs no regex matcher.
        if (raw.all { it in ' '..'~' } && !raw.contains("  ")) return raw.trim().lowercase(Locale.ROOT)
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT).replace(spaces, " ")
    }

    internal fun isPlaceholderFolded(folded: String): Boolean =
        folded.isEmpty() || folded.startsWith("未知") || folded == "<unknown>" ||
            folded == "未分类" || folded == "—"

    fun isPlaceholder(raw: String): Boolean = isPlaceholderFolded(fold(raw))

    internal fun normalizeArtist(raw: String): String {
        val folded = fold(raw)
        return if (isPlaceholderFolded(folded)) "" else folded
    }

    /** Builds the index from the full (post-enrichment) data; search filters must not change keys. */
    fun index(data: List<TrackEntity>): AlbumIndex {
        // One immutable snapshot: repeated album/artist tags need only one ICU normalization.
        val folded = HashMap<String, String>()
        fun normalized(raw: String) = folded.getOrPut(raw) { fold(raw) }
        fun artistOf(track: TrackEntity) = normalized(track.albumArtist).takeUnless(::isPlaceholderFolded).orEmpty()
        // Pre-pass: album name -> distinct normalized non-empty albumArtist values in all data.
        // Missing = none; nonempty = sole owner; empty = permanently ambiguous.
        val owners = HashMap<String, String>()
        for (t in data) {
            val album = normalized(t.album)
            if (isPlaceholderFolded(album)) continue
            val artist = artistOf(t)
            if (artist.isNotEmpty()) {
                val prior = owners[album]
                if (prior == null) owners[album] = artist
                else if (prior.isNotEmpty() && prior != artist) owners[album] = ""
            }
        }
        // Only byKey is ordered. The ID lookup is never iterated.
        val keyById = HashMap<Long, AlbumKey>(data.size + data.size / 3 + 1)
        val grouped = LinkedHashMap<AlbumKey, MutableList<TrackEntity>>()
        val keys = HashMap<Pair<String, String>, AlbumKey>()
        var lastKey: AlbumKey? = null
        for (t in data) {
            val album = normalized(t.album)
            val key = when {
                isPlaceholderFolded(album) -> AlbumKey.UNKNOWN
                else -> {
                    val artist = artistOf(t).ifEmpty { owners[album].orEmpty() }
                    lastKey?.takeIf { it.album == album && it.albumArtist == artist }
                        ?: keys.getOrPut(album to artist) { AlbumKey(album, artist) }
                }
            }
            lastKey = key
            keyById[t.id] = key
            grouped.getOrPut(key) { mutableListOf() }.add(t)
        }
        // Nothing else retains the builder. The read-only index owns these lists.
        return AlbumIndex(keyById, grouped)
    }

    /** Display title derived from members: first non-empty original album, else "未知专辑". */
    fun albumTitle(members: List<TrackEntity>): String =
        members.firstNotNullOfOrNull { t ->
            val raw = t.album.trim()
            raw.takeIf { it.isNotEmpty() && !isPlaceholder(raw) }
        } ?: UNKNOWN_ALBUM

    /** Display title for a key: the shared unknown bucket always reads "未知专辑". */
    fun albumTitle(key: AlbumKey, members: List<TrackEntity>): String {
        if (key.album.isEmpty() || key.album == UNKNOWN_ALBUM) return UNKNOWN_ALBUM
        return members.firstNotNullOfOrNull { t ->
            val raw = t.album.trim()
            raw.takeIf { it.isNotEmpty() && !isPlaceholder(raw) }
        } ?: key.album
    }

    /** Original (unfolded) albumArtist for a group, or "" when the group key has no albumArtist. */
    fun albumArtistOriginal(key: AlbumKey, members: List<TrackEntity>): String {
        if (key.albumArtist.isEmpty()) return ""
        return members.firstNotNullOfOrNull { t ->
            val raw = t.albumArtist.trim()
            raw.takeIf { it.isNotEmpty() && !isPlaceholder(raw) && fold(it) == key.albumArtist }
        } ?: key.albumArtist
    }

    /**
     * Subtitle: group albumArtist original value when present; otherwise member song artists
     * deduplicated (1 -> that artist, >=2 -> "多位歌手", 0 -> "未知艺术家").
     */
    fun artistLabel(members: List<TrackEntity>, albumArtist: String): String {
        val owner = albumArtist.trim()
        if (owner.isNotEmpty() && !isPlaceholder(owner)) return owner
        val artists = LinkedHashMap<String, String>()
        for (t in members) {
            val raw = t.artist.trim()
            if (raw.isEmpty()) continue
            for (name in MatchRules.artists(raw)) {
                if (name.isEmpty()) continue
                val folded = fold(name)
                if (!isPlaceholderFolded(folded)) artists.putIfAbsent(folded, name)
            }
        }
        return when {
            artists.size == 1 -> artists.values.first()
            artists.size > 1 -> MULTIPLE_ARTISTS
            else -> UNKNOWN_ARTIST
        }
    }

    fun artistLabel(albumArtist: String, members: List<TrackEntity>): String =
        artistLabel(members, albumArtist)

    fun artistLabel(members: List<TrackEntity>, key: AlbumKey): String =
        artistLabel(members, albumArtistOriginal(key, members))

    /** Derives the group key from the members themselves (used by RecordHeader). */
    fun artistLabel(members: List<TrackEntity>): String {
        val first = members.firstOrNull() ?: return UNKNOWN_ARTIST
        val key = index(members).keyOf(first.id) ?: return UNKNOWN_ARTIST
        return artistLabel(members, key)
    }
}
