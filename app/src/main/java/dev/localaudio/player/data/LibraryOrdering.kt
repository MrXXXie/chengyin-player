package dev.localaudio.player.data

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

internal val catalogueOrder = Comparator<TrackEntity> { a, b ->
    val order = a.addedOrder.compareTo(b.addedOrder)
    if (order != 0) order else a.id.compareTo(b.id)
}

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
    private val collator by lazy(LazyThreadSafetyMode.NONE) {
        Collator.getInstance(if (locale.language == "zh") Locale.SIMPLIFIED_CHINESE else locale)
            .apply { strength = Collator.SECONDARY }
    }
    private val cache = HashMap<String, List<String>>()
    private fun parts(text: String) = cache.getOrPut(text) {
        val trimmed = text.trim()
        val value = if (trimmed.all { it.code < 128 }) trimmed else Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
        // The same ASCII digit runs as [0-9]+|[^0-9]+ without allocating regex matches.
        val result = ArrayList<String>(3)
        var start = 0
        while (start < value.length) {
            val digit = value[start] in '0'..'9'
            var end = start + 1
            while (end < value.length && (value[end] in '0'..'9') == digit) end++
            result.add(value.substring(start, end))
            start = end
        }
        result
    }

    /** Ascending natural order: digit runs compare numerically, other runs by collator. */
    fun compare(a: String, b: String): Int {
        // Numbered tracks often differ only in a trailing ASCII number. An
        // identical prefix ending in ASCII non-digit is a stable NFKC boundary.
        // Compare the last run without normalizing/tokenizing every full title.
        if (a.isNotEmpty() && b.isNotEmpty() && a.last() in '0'..'9' && b.last() in '0'..'9') {
            var start = a.lastIndex
            while (start > 0 && a[start - 1] in '0'..'9') start--
            var other = b.lastIndex
            while (other > 0 && b[other - 1] in '0'..'9') other--
            if (other == start && (start == 0 || a[start - 1].code < 128) && a.regionMatches(0, b, 0, start)) {
                // Equal-width decimal runs have the same order as their code
                // units. Compare directly without allocating ranges or tokens.
                if (a.length == b.length) return a.compareTo(b)
                var i = start
                var j = start
                while (i < a.length && a[i] == '0') i++
                while (j < b.length && b[j] == '0') j++
                val length = (a.length - i).compareTo(b.length - j)
                if (length != 0) return length
                while (i < a.length) {
                    val digit = a[i++].compareTo(b[j++])
                    if (digit != 0) return digit
                }
                return 0
            }
        }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until minOf(x.size, y.size)) {
            val l = x[i]
            val r = y[i]
            if (l == r) continue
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
    private fun unknown(text: String): Boolean {
        // All placeholders end in a non-digit; no blank check or hashing
        // required on the hot path for numbered tracks.
        if (text.isNotEmpty() && text[text.lastIndex] in '0'..'9') return false
        return text.isBlank() || text in placeholders
    }

    fun text(a: String, b: String): Int {
        if (a == b) return 0
        val missingA = unknown(a)
        val missingB = unknown(b)
        if (missingA || missingB) return missingA.compareTo(missingB)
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
