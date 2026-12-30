package dev.localaudio.player.ui

import dev.localaudio.player.data.TrackEntity
import java.util.BitSet
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A lossy *candidate* filter for one immutable post-correction library. A hit is
 * never a result until the original field/initials rules agree. A missing index,
 * unsupported term or oversized library uses ordinary matching.
 */
internal class TrackSearch(
    private val data: List<TrackEntity>,
    private val lookup: LibraryLookup,
) {
    @Volatile private var index: Array<BitSet>? = null
    private val builder = Mutex()
    @Volatile private var generation = 0L

    @Synchronized fun trim() {
        generation++
        index = null
    }

    // Bound the table to 32,768 bits per bucket. Above that a bit covers two
    // adjacent records. This may admit more candidates, but cannot drop a match.
    private val stride = if (data.size <= 32768) 1 else 2
    private val slots = (data.size + stride - 1) / stride

    // Case folding like Char.equals(ignoreCase=true); don't expand a character
    // to multiple code points. Non-BMP query terms bypass the candidate filter.
    private fun fold(c: Char): Int = when {
        c in 'A'..'Z' -> c.code + 32
        c.code < 128 -> c.code
        else -> c.uppercaseChar().lowercaseChar().code
    }

    private fun pair(a: Int, b: Int) = ((a * 131 + b) and 1023) + 256

    /** Only the preparation coroutine writes the bitsets. Publish them together. */
    suspend fun prepare() = builder.withLock { buildIndex() }

    private suspend fun buildIndex() {
        val epoch = generation
        // At most 5 MiB of bit storage. No copy of the library or query history.
        if (index != null || data.size !in 256..65536) return
        val ctx = coroutineContext
        val result = Array(1280) { BitSet(slots) }
        fun add(row: Int, value: String) {
            var previous = -1
            for (c in value) {
                val code = fold(c)
                result[code and 255].set(row)
                if (previous >= 0) result[pair(previous, code)].set(row)
                previous = code
            }
        }
        fun addName(row: Int, name: String) {
            add(row, name)
            if (name.isBlank()) return
            val reading = lookup.reading(name)
            add(row, reading.spelling)
            add(row, reading.initials)
        }
        data.forEachIndexed { position, t ->
            if (position % 32 == 0) {
                ctx.ensureActive()
                if (generation != epoch) return
            }
            val i = position / stride
            addName(i, t.title)
            addName(i, t.artist)
            addName(i, t.album)
            if (t.albumArtist != t.artist) addName(i, t.albumArtist)
            add(i, t.folder)
            val leaf = t.folder.substringAfterLast('/')
            if (leaf != t.album) addName(i, leaf)
            addName(i, t.displayName)
            add(i, t.mimeType)
        }
        ctx.ensureActive()
        synchronized(this) { if (epoch == generation) index = result }
    }

    private fun matches(t: TrackEntity, term: String, browser: Boolean): Boolean =
        lookup.matches(t.title, term) || lookup.matches(t.artist, term) ||
            lookup.matches(t.album, term) || lookup.matches(t.albumArtist, term) ||
            if (browser) lookup.matches(t.displayName, term)
            else lookup.matches(t.folder.substringAfterLast('/'), term) ||
            t.folder.contains(term, true) || t.displayName.contains(term, true) || t.mimeType.contains(term, true)

    suspend fun filter(terms: List<String>, browser: Boolean = false): List<TrackEntity> {
        if (terms.isEmpty()) return data
        val ctx = coroutineContext
        fun candidates(bits: Array<BitSet>) = BitSet(slots).apply {
            set(0, slots)
            for (term in terms) {
                ctx.ensureActive()
                if (term.any { it.isSurrogate() }) continue
                var previous = -1
                for (c in term) {
                    val code = fold(c)
                    and(bits[if (previous < 0) code and 255 else pair(previous, code)])
                    if (isEmpty) return@apply
                    previous = code
                }
            }
        }
        val found = ArrayList<TrackEntity>()
        var selected: BitSet? = null
        var slot = 0
        while (slot < slots) {
            ctx.ensureActive()
            // A first edit can race index construction. Pick up a newly
            // published table at a slot boundary, without waiting, restarting
            // the scan or revisiting either member of a completed pair.
            if (selected == null && slot % 64 == 0) selected = index?.let(::candidates)
            slot = selected?.nextSetBit(slot) ?: slot
            if (slot < 0) break
            val start = slot * stride
            for (i in start until minOf(start + stride, data.size)) {
                val t = data[i]
                if (terms.all { matches(t, it, browser) }) found.add(t)
            }
            slot++
        }
        return found
    }
}
