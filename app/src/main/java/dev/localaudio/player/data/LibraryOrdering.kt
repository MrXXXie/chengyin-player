package dev.localaudio.player.data

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

internal enum class SortField(val label: String) {
    TITLE("歌曲名"), ARTIST("歌手"), ALBUM("专辑"), FILE("文件名"),
    LENGTH("时长"), YEAR("年份"), NUMBER("碟号和曲序"), GROUP("名称")
}

internal data class BrowseOrder(val field: SortField, val descending: Boolean = false) {
    companion object {
        fun read(saved: String?, default: SortField): BrowseOrder {
            val field = SortField.entries.find { it.name == saved?.substringBefore(':') }
            return BrowseOrder(field ?: default, field != null && saved?.substringAfter(':') == "desc")
        }
    }
    fun encode() = field.name + if (descending) ":desc" else ":asc"
}

// Natural text comparison for display sorting only (never matching normalization).
// One instance owns a mutable Collator and cache, so create a fresh instance per sort/thread.
internal class NaturalText(locale: Locale = Locale.getDefault()) {
    private val collator = Collator.getInstance(if (locale.language == "zh") Locale.SIMPLIFIED_CHINESE else locale)
        .apply { strength = Collator.SECONDARY }
    private val tokens = Regex("[0-9]+|[^0-9]+")
    private val cache = HashMap<String, List<String>>()
    private fun parts(text: String) = cache.getOrPut(text) {
        val value = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
        tokens.findAll(value).map { it.value }.toList()
    }

    /** Ascending natural order: digit runs compare numerically, other runs by collator. */
    fun compare(a: String, b: String): Int {
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until minOf(x.size, y.size)) {
            val l = x[i]
            val r = y[i]
            val ln = l[0] in '0'..'9'
            val rn = r[0] in '0'..'9'
            val c = when {
                ln != rn -> rn.compareTo(ln)
                ln -> {
                    val m = l.trimStart('0')
                    val n = r.trimStart('0')
                    if (m.length != n.length) m.length.compareTo(n.length) else m.compareTo(n)
                }
                else -> collator.compare(l,r)
            }
            if (c != 0) return c
        }
        return x.size.compareTo(y.size)
    }
}

// One instance per sort. Collator is mutable and must not be shared across threads.
internal class LibraryOrdering(private val order: BrowseOrder, locale: Locale = Locale.getDefault()) {
    private val natural = NaturalText(locale)
    private fun direction(c: Int) = if (order.descending) -c else c
    private fun unknown(text: String) = text.isBlank() || text in placeholders

    fun text(a: String, b: String): Int {
        if (a == b) return 0
        if (unknown(a) || unknown(b)) return unknown(a).compareTo(unknown(b))
        return direction(natural.compare(a, b))
    }

    private fun number(a: Long, b: Long) = if (a <= 0 || b <= 0) (a <= 0).compareTo(b <= 0)
        else direction(a.compareTo(b))

    val songs = Comparator<TrackEntity> { a, b ->
        val c = when (order.field) {
            SortField.TITLE, SortField.GROUP -> text(a.title,b.title)
            SortField.ARTIST -> text(a.artist.ifBlank { a.albumArtist },b.artist.ifBlank { b.albumArtist })
            SortField.ALBUM -> text(a.album,b.album)
            SortField.FILE -> text(a.displayName,b.displayName)
            SortField.LENGTH -> number(a.durationMs,b.durationMs)
            SortField.YEAR -> number(a.year.toLong(),b.year.toLong())
            SortField.NUMBER -> {
                val disc = number(a.discNumber.toLong(),b.discNumber.toLong())
                if (disc != 0) disc else number(a.trackNumber.toLong(),b.trackNumber.toLong())
            }
        }
        if (c != 0) c else a.id.compareTo(b.id)
    }

    companion object {
        private val placeholders = setOf("<unknown>", "未知歌手", "未知艺术家", "未知专辑", "未分类", "未知曲目", "—")
    }
}

/**
 * Local fallback order for an album without a verified online order.
 * One instance owns a mutable Collator/cache; create a fresh instance per sort/thread.
 * discNumber (<= 0 means disc 1) -> trackNumber (> 0 first, missing last) -> natural file name -> id.
 */
internal class LocalAlbumOrdering(locale: Locale = Locale.getDefault()) : Comparator<TrackEntity> {
    private val natural = NaturalText(locale)

    override fun compare(a: TrackEntity, b: TrackEntity): Int {
        val discA = if (a.discNumber <= 0) 1 else a.discNumber
        val discB = if (b.discNumber <= 0) 1 else b.discNumber
        val disc = discA.compareTo(discB)
        if (disc != 0) return disc

        val hasTrackA = a.trackNumber > 0
        val hasTrackB = b.trackNumber > 0
        if (hasTrackA != hasTrackB) return if (hasTrackA) -1 else 1
        if (hasTrackA) {
            val track = a.trackNumber.compareTo(b.trackNumber)
            if (track != 0) return track
        }

        val fileA = a.displayName.trim()
        val fileB = b.displayName.trim()
        if (fileA != fileB) {
            if (fileA.isEmpty()) return 1
            if (fileB.isEmpty()) return -1
            val file = natural.compare(fileA, fileB)
            if (file != 0) return file
        }
        return a.id.compareTo(b.id)
    }
}

internal object AlbumOrdering {
    /** Returns a new, thread-confined comparator on every call (Collator/cache are mutable). */
    fun local(locale: Locale = Locale.getDefault()): Comparator<TrackEntity> = LocalAlbumOrdering(locale)

    fun sorted(tracks: List<TrackEntity>, locale: Locale = Locale.getDefault()): List<TrackEntity> =
        tracks.sortedWith(local(locale))
}

// Reorder known references only. An unavailable volume must not cost a playlist its slots.
internal fun orderedIds(ids: List<Long>, tracks: List<TrackEntity>, order: BrowseOrder): List<Long> {
    val byId = tracks.associateBy { it.id }
    val sorted = ids.mapNotNull { byId[it] }.sortedWith(LibraryOrdering(order).songs).iterator()
    return ids.map { if (it in byId) sorted.next().id else it }
}

internal fun playlistText(entries: List<Pair<TrackEntity,String>>): String = buildString {
    appendLine("#EXTM3U")
    for ((song,uri) in entries) {
        require(uri.startsWith("content://") && uri.none(Char::isISOControl))
        val label = listOf(song.artist,song.title).filter(String::isNotBlank).joinToString(" - ")
        append("#EXTINF:").append(if (song.durationMs > 0) song.durationMs / 1000 else -1L)
        append(',').appendLine(label.map { if (it.isISOControl()) ' ' else it }.joinToString(""))
        appendLine(uri)
    }
}
