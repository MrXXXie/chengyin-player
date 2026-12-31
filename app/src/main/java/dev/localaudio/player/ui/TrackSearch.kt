package dev.localaudio.player.ui

import dev.localaudio.player.data.TrackEntity
import java.util.BitSet
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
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
    @Volatile private var index: Array<BitSet?>? = null
    private val builder = Mutex()
    @Volatile private var generation = 0L

    private var pending: Job? = null
    private var lastTrimNanos = 0L
    private val indexable = data.size in 256..131072

    @Synchronized fun trim() {
        generation++
        index = null
        lastTrimNanos = System.nanoTime()
        pending?.cancel()
        pending = null
    }

    // Spend at most 16,384 bits per bucket. A bit only narrows the range;
    // records sharing it always undergo separate, exact matches below.
    private val stride = when {
        data.size <= 8192 -> 1
        data.size <= 32768 -> 2
        data.size <= 65536 -> 4
        else -> 8
    }
    private val slots = if (data.isEmpty()) 0 else 1 + (data.size - 1) / stride

    // Case folding like Char.equals(ignoreCase=true); don't expand a character
    // to multiple code points. Non-BMP query terms bypass the candidate filter.
    private fun fold(c: Char): Int = when {
        c in 'A'..'Z' -> c.code + 32
        c.code < 128 -> c.code
        else -> c.uppercaseChar().lowercaseChar().code
    }

    private fun pair(a: Int, b: Int) = ((a * 131 + b) and 1023) + 256

    // A tap can start the work before the editor's first composition (including
    // IME animation). Restored editors use this same path.
    // A text edit on an already open editor is fresh foreground demand too.
    // A trim alone never schedules work. Coalesce both surfaces and all keys
    // onto one job per generation; wait out an immediate burst of trim events.
    // Continue answering from the exact scan while the new table is built.
    @Synchronized fun onOpen(scope: CoroutineScope): Job? {
        if (index != null || !indexable) return null
        pending?.takeIf { it.isActive }?.let { return it }
        val epoch = generation
        val quietMs = if (epoch == 0L) 0L else
            (300L - (System.nanoTime() - lastTrimNanos) / 1_000_000L).coerceIn(0L, 300L)
        val job = scope.launch(Dispatchers.Default) {
            if (quietMs > 0) delay(quietMs)
            prepare(epoch)
        }
        pending = job
        job.invokeOnCompletion {
            synchronized(this) { if (pending === job) pending = null }
        }
        return job
    }

    /** Only the preparation coroutine writes the bitsets. Publish them together. */
    suspend fun prepare() = prepare(generation)

    private suspend fun prepare(epoch: Long) = builder.withLock {
        if (epoch == generation) buildIndex(epoch)
    }

    private suspend fun buildIndex(epoch: Long) {
        // At most 2.5 MiB of bit storage. No copy of the library or query history.
        if (index != null || !indexable) return
        val ctx = coroutineContext
        // Never allocate a library-sized bitset for an unused symbol. Null
        // means "not present" only after the entire table has been published.
        val result = arrayOfNulls<BitSet>(1280)
        fun mark(bucket: Int, row: Int) {
            val bits = result[bucket] ?: BitSet(slots).also { result[bucket] = it }
            bits.set(row)
        }
        fun add(row: Int, value: String) {
            var previous = -1
            for (c in value) {
                val code = fold(c)
                mark(code and 255, row)
                if (previous >= 0) mark(pair(previous, code), row)
                previous = code
            }
        }
        fun addName(row: Int, name: String) {
            add(row, name)
            if (name.isEmpty()) return
            // The raw text already covers every ASCII letter and in-word
            // pair. Supply only joins across separators and between initials.
            // Keep full ICU handling for every other script and long input.
            var previous = -1
            var initial = -1
            var first = 0
            val lastNonAscii = name.indexOfLast { it.code >= 128 }
            if (name.length > 512 || lastNonAscii >= 0) {
                if (name.isBlank()) return
                // Mirror LibraryLookup's whole-phrase boundary. Reuse the Han
                // phrase before an ASCII suffix rather than materializing both
                // complete keys for every numbered track. No per-Han splitting.
                val suffix = lastNonAscii + 2
                val shared = name.length <= 512 && suffix < name.length &&
                    name[suffix - 1] == ' ' && (0..lastNonAscii).all {
                        name[it] in '一'..'鿿' && name[it].isLetter()
                    }
                val reading = if (shared) lookup.prefixReading(name, suffix) else lookup.reading(name)
                add(row, reading.spelling)
                add(row, reading.initials)
                if (!shared) return
                first = suffix
                previous = reading.spelling.lastOrNull()?.let(::fold) ?: -1
                initial = reading.initials.lastOrNull()?.let(::fold) ?: -1
            }
            var start = true
            for (offset in first until name.length) {
                val code = fold(name[offset])
                if (code !in 'a'.code..'z'.code && code !in '0'.code..'9'.code) {
                    start = true
                    continue
                }
                if (start) {
                    if (previous >= 0) mark(pair(previous, code), row)
                    if (initial >= 0) mark(pair(initial, code), row)
                    initial = code
                    start = false
                }
                previous = code
            }
        }
        data.forEachIndexed { position, t ->
            if (position % 32 == 0) {
                ctx.ensureActive()
                if (generation != epoch) return
            }
            val i = position / stride
            // Adjacent album tracks often contribute the very same fields.
            // Only elide work when that value is already in this *same* slot.
            val previous = if (position % stride == 0) null else data[position - 1]
            addName(i, t.title)
            if (previous?.artist != t.artist) addName(i, t.artist)
            if (previous?.album != t.album) addName(i, t.album)
            if (t.albumArtist != t.artist && previous?.albumArtist != t.albumArtist) addName(i, t.albumArtist)
            if (previous?.folder != t.folder) {
                add(i, t.folder)
                val leaf = t.folder.substringAfterLast('/')
                if (leaf != t.album) addName(i, leaf)
            }
            addName(i, t.displayName)
            if (previous?.mimeType != t.mimeType) add(i, t.mimeType)
        }
        ctx.ensureActive()
        synchronized(this) { if (epoch == generation) index = result }
    }

    private fun matches(t: TrackEntity, term: String, browser: Boolean): Boolean =
        lookup.matches(t.title, term) || lookup.matches(t.artist, term) ||
            lookup.matches(t.album, term) || (t.albumArtist != t.artist && lookup.matches(t.albumArtist, term)) ||
            if (browser) lookup.matches(t.displayName, term)
            else lookup.matches(t.folder.substringAfterLast('/'), term) ||
            t.folder.contains(term, true) || t.displayName.contains(term, true) || t.mimeType.contains(term, true)

    suspend fun filter(terms: List<String>, browser: Boolean = false): List<TrackEntity> {
        if (terms.isEmpty()) return data
        val ctx = coroutineContext
        fun candidates(bits: Array<BitSet?>) = BitSet(slots).apply {
            set(0, slots)
            for (term in terms) {
                ctx.ensureActive()
                if (term.any { it.isSurrogate() }) continue
                var previous = -1
                for (c in term) {
                    val code = fold(c)
                    val bucket = bits[if (previous < 0) code and 255 else pair(previous, code)]
                    if (bucket == null) {
                        clear()
                        return@apply
                    }
                    and(bucket)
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
            // the scan or revisiting members of a completed slot.
            if (selected == null && slot % 64 == 0) selected = index?.let(::candidates)
            slot = selected?.nextSetBit(slot) ?: slot
            if (slot < 0) break
            val start = slot * stride
            for (i in start until start + minOf(stride, data.size - start)) {
                val t = data[i]
                // A cold, unindexed scan may visit every song. Do not create
                // an iterator per track for a single query.
                var matched = true
                for (j in terms.indices) {
                    if (!matches(t, terms[j], browser)) {
                        matched = false
                        break
                    }
                }
                if (matched) found.add(t)
            }
            slot++
        }
        return found
    }
}
