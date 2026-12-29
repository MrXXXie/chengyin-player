package dev.localaudio.player.ui

import android.icu.text.Transliterator
import dev.localaudio.player.data.SortField
import dev.localaudio.player.data.TrackEntity
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Per-library display keys. Never write a reading back to a tag or album identity. */
internal class LibraryLookup {
    internal class Reading(val spelling: String, val initials: String)
    private val cache = ConcurrentHashMap<String, Reading>()
    // A space separates an ASCII edition/track suffix from the full Han phrase.
    // Preserve the whole phrase (including contextual readings), never split by character.
    private val prefixes = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 128
    }

    private fun transliterate(text: String): String {
        val converter = latin ?: return text
        val split = text.indexOf(' ', text.indexOfLast { it.code >= 128 })
        if (split > 0 && split < text.lastIndex && text[split - 1].isLetter()) {
            val prefix = text.substring(0, split + 1)
            val converted = synchronized(converter) {
                prefixes.getOrPut(prefix) { converter.transliterate(prefix) }
            }
            return converted + text.substring(split + 1)
        }
        return synchronized(converter) { converter.transliterate(text) }
    }

    // Called from the background catalogue builder, never from a pointer or player callback.
    internal fun reading(name: String): Reading = cache.computeIfAbsent(name) {
        val input = it.take(512)
        val folded = if (input.all { c -> c.code < 128 }) input
            else transliterate(Normalizer.normalize(input, Normalizer.Form.NFKC))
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

    companion object {
        fun prepareReadings() { latin }

        // ICU setup is expensive. Only share the converter; its calls are serialized.
        private val latin by lazy {
            try {
                Transliterator.getInstance("Han-Latin; Latin-ASCII")
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        private val unknown = setOf("", "<unknown>", "未知歌手", "未知艺术家", "未知专辑", "未分类", "未知曲目", "—")
    }
}

internal data class LetterStop(val letter: String, val index: Int)
