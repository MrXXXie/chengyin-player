package dev.localaudio.player.ui

import android.icu.text.Transliterator
import dev.localaudio.player.data.SortField
import dev.localaudio.player.data.TrackEntity
import java.text.Normalizer
import java.util.Locale
import java.util.LinkedHashMap

/** Per-library display keys. Never write a reading back to a tag or album identity. */
internal class LibraryLookup {
    internal class Reading(val spelling: String, val initials: String)
    // Bound both entry overhead and retained UTF-16 payload. Do ICU work outside the map lock.
    private val cache = LinkedHashMap<String, Reading>(256, .75f, true)
    private var characters = 0
    private fun weight(key:String, value:Reading) = key.length + value.spelling.length + value.initials.length

    fun trim() = synchronized(cache) {
        cache.clear()
        characters = 0
    }
    // A space separates an ASCII edition/track suffix from the full Han phrase.
    // Preserve the whole phrase (including contextual readings), never split by character.
    private val prefixes = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 128
    }

    private fun transliterate(text: String): String {
        val split = text.indexOf(' ', text.indexOfLast { it.code >= 128 })
        if (split > 0 && split < text.lastIndex && text[split - 1].isLetter()) {
            val prefix = text.substring(0, split + 1)
            val converted = synchronized(prefixes) {
                prefixes.getOrPut(prefix) { LibraryIcu.convert(prefix) }
            }
            return converted + text.substring(split + 1)
        }
        return LibraryIcu.convert(text)
    }

    // Called from the background catalogue builder, never from a pointer or player callback.
    internal fun reading(name: String): Reading {
        val key=name.take(512)
        synchronized(cache) { cache[key]?.let { return it } }
        val input = key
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
        val result=Reading(full.toString(), short.toString())
        synchronized(cache) {
            cache[key]?.let { return it }
            cache[key]=result
            characters+=weight(key,result)
            if(cache.size>16_384 || characters>640_000) {
                val entries=cache.entries.iterator()
                while((cache.size>16_384 || characters>640_000) && entries.hasNext()) {
                    val entry=entries.next()
                    characters-=weight(entry.key,entry.value)
                    entries.remove()
                }
            }
        }
        return result
    }

    fun section(name: String): String {
        if (name in unknown) return "#"
        // Do not build and retain two full search strings just for a letter rail.
        val lead = name.first()
        if (lead.code < 128 && lead.isLetterOrDigit() && name.all { it.code < 128 })
            return if (lead.isDigit()) "#" else lead.uppercaseChar().toString()
        val space = name.indexOf(' ')
        if (space in 1..minOf(510, name.lastIndex - 1) && name[space - 1].isLetter() &&
            name.indexOfLast { it.code >= 128 } < space) {
            // Same whole-phrase boundary as transliterate(). NFKC cannot combine
            // across an ASCII space. Fall back if the prefix yields no initial.
            val prefix = name.substring(0, space + 1)
            val first = reading(prefix).spelling.firstOrNull()
            if (first != null) return if (first in 'A'..'Z') first.toString() else "#"
        }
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
        return compareLetters(section(left), section(right), descending)
    }

    fun compareLetters(a: String, b: String, descending: Boolean): Int {
        if (a == b) return 0
        if (a == "#" || b == "#") return if (a == "#") 1 else -1
        return if (descending) b.compareTo(a) else a.compareTo(b)
    }

    companion object {
        fun prepareReadings() { LibraryIcu.prepare() }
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
