package dev.localaudio.player.ui

import android.icu.text.Transliterator
import dev.localaudio.player.data.SortField
import dev.localaudio.player.data.TrackEntity
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicReferenceArray

/** Per-library display keys. Never write a reading back to a tag or album identity. */
internal class LibraryLookup {
    internal class Reading(val input: String, val spelling: String, val initials: String)
    // Indexing visits even one-off titles. Do not pin two extra strings and a
    // map entry for every track until the user leaves the library. Concurrent
    // readers can evict one another but only an exact input match is reusable.
    @Volatile private var cache = AtomicReferenceArray<Reading?>(1024)
    @Volatile private var prefixes = PrefixCache()

    fun trim() {
        // Swap tables instead of waiting on ICU on the main thread.
        cache = AtomicReferenceArray(1024)
        prefixes = PrefixCache()
    }

    // A space separates an ASCII edition/track suffix from the full Han phrase.
    // Preserve the whole phrase (including contextual readings), never split by character.
    private class PrefixCache : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 128
    }

    private fun transliterate(text: String): String {
        val split = text.indexOf(' ', text.indexOfLast { it.code >= 128 })
        if (split > 0 && split < text.lastIndex && text[split - 1].isLetter()) {
            val prefix = text.substring(0, split + 1)
            val table = prefixes
            val converted = synchronized(table) {
                table.getOrPut(prefix) { LibraryIcu.convert(prefix) }
            }
            return converted + text.substring(split + 1)
        }
        return LibraryIcu.convert(text)
    }

    // Called from the background catalogue builder, never from a pointer or player callback.
    internal fun reading(name: String): Reading {
        val input = name.take(512)
        val table = cache
        val slot = input.hashCode() and (table.length() - 1)
        table.get(slot)?.let { if (it.input == input) return it }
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
        val result = Reading(input, full.toString(), short.toString())
        // Preserve Preview 9's 640k UTF-16 budget even for large ICU expansions.
        if (input.length + full.length + short.length <= 640_000 / table.length())
            table.set(slot, result)
        return result
    }

    fun section(name: String): String {
        if (name in unknown) return "#"
        // Do not build and retain two full search strings just for a letter rail.
        val lead = name.first()
        if (lead.code < 128 && lead.isLetterOrDigit() && name.all { it.code < 128 })
            return if (lead.isDigit()) "#" else letters[lead.uppercaseChar() - 'A']
        val space = name.indexOf(' ')
        if (space in 1..minOf(510, name.lastIndex - 1) && name[space - 1].isLetter() &&
            name.indexOfLast { it.code >= 128 } < space) {
            // Same whole-phrase boundary as transliterate(). NFKC cannot combine
            // across an ASCII space. Fall back if the prefix yields no initial.
            val prefix = name.substring(0, space + 1)
            val first = reading(prefix).spelling.firstOrNull()
            if (first != null) return if (first in 'A'..'Z') letters[first - 'A'] else "#"
        }
        val first = reading(name).spelling.firstOrNull()
        return if (first != null && first in 'A'..'Z') letters[first - 'A'] else "#"
    }

    fun matches(name: String, term: String): Boolean {
        if (name.contains(term, ignoreCase = true)) return true
        if (!term.all { it in 'A'..'Z' || it in 'a'..'z' || it.isDigit() }) return false
        if (name.isEmpty() || term.all { it.isDigit() }) return false
        // For pure ASCII, spelling and initials can only remove characters.
        // Reject a missing leading letter before allocating either key. A
        // single word cannot produce a new match after the raw check either.
        if (name.all { it.code < 128 } &&
            (!name.contains(term.first(), true) || name.all { it.isLetterOrDigit() })) return false
        if (name.isBlank()) return false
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
        return compareLetters(section(left), section(right), descending)
    }

    fun compareLetters(a: String, b: String, descending: Boolean): Int {
        if (a == b) return 0
        if (a == "#" || b == "#") return if (a == "#") 1 else -1
        return if (descending) b.compareTo(a) else a.compareTo(b)
    }

    companion object {
        fun prepareReadings() { LibraryIcu.prepare() }
        private val letters = Array(26) { ('A' + it).toString() }
        private val unknown = setOf("", "<unknown>", "未知歌手", "未知艺术家", "未知专辑", "未分类", "未知曲目", "—")
    }
}

/** Both paths use the platform ICU data. Keep the Java path for unavailable
 * libraries, oversized expansions and devices without the requested rules. */
internal object LibraryIcu {
    val nativeAvailable = try {
        System.loadLibrary("cyreadings")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }
    private external fun convertNative(text: String): String?
    private val latin by lazy {
        try {
            Transliterator.getInstance("Han-Latin; Latin-ASCII")
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun prepare() { if (!nativeAvailable) latin }

    @Synchronized
    fun convert(text: String): String {
        if (nativeAvailable) convertNative(text)?.let { return it }
        return latin?.transliterate(text) ?: text
    }
}

internal data class LetterStop(val letter: String, val index: Int)
