package dev.localaudio.player.ui

import android.icu.text.Transliterator
import dev.localaudio.player.data.SortField
import dev.localaudio.player.data.TrackEntity
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Per-library display keys. Never write a reading back to a tag or album identity. */
internal class LibraryLookup {
    private data class Reading(val spelling: String, val initials: String)
    private val cache = ConcurrentHashMap<String, Reading>()
    private val latin by lazy {
        try {
            Transliterator.getInstance("Han-Latin; Latin-ASCII")
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // Called from the background catalogue builder, never from a pointer or player callback.
    private fun reading(name: String): Reading = cache.computeIfAbsent(name) {
        val text = Normalizer.normalize(it.take(512), Normalizer.Form.NFKC)
        val folded = if (text.all { c -> c.code < 128 }) text else {
            val converter = latin
            if (converter == null) text else synchronized(converter) { converter.transliterate(text) }
        }
        val full = StringBuilder()
        val short = StringBuilder()
        var start = true
        for (c in folded.uppercase(Locale.ROOT)) {
            if (c.isLetterOrDigit()) {
                full.append(c)
                if (start) short.append(c)
                start = false
            } else start = true
        }
        Reading(full.toString(), short.toString())
    }

    fun section(name: String): String {
        if (name in unknown) return "#"
        val first = reading(name).spelling.firstOrNull()
        return if (first != null && first in 'A'..'Z') first.toString() else "#"
    }

    fun matches(name: String, term: String): Boolean {
        if (name.contains(term, ignoreCase = true)) return true
        if (!term.all { it in 'A'..'Z' || it in 'a'..'z' || it.isDigit() }) return false
        if (name.isBlank() || term.all { it.isDigit() }) return false
        val key = reading(name)
        return key.spelling.contains(term, true) || key.initials.startsWith(term, true)
    }

    fun field(track: TrackEntity, sort: SortField): String? = when (sort) {
        SortField.TITLE, SortField.GROUP -> track.title
        SortField.ARTIST -> track.artist.ifBlank { track.albumArtist }
        SortField.ALBUM -> track.album
        SortField.FILE -> track.displayName
        else -> null
    }

    fun compareSections(left: String, right: String, descending: Boolean): Int {
        val a = section(left)
        val b = section(right)
        if (a == b) return 0
        if (a == "#" || b == "#") return if (a == "#") 1 else -1
        return if (descending) b.compareTo(a) else a.compareTo(b)
    }

    private companion object {
        val unknown = setOf("", "<unknown>", "未知歌手", "未知艺术家", "未知专辑", "未分类", "未知曲目", "—")
    }
}

internal data class LetterStop(val letter: String, val index: Int)
