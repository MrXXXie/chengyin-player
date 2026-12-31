package dev.localaudio.player

import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.ui.LibraryLookup
import dev.localaudio.player.ui.TrackSearch
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Isolated foreground-search logic, not a UI/ART latency score. No Android data or device. */
fun main(args: Array<String>) = runBlocking {
    val old = args.contains("--baseline")
    if (!old) { checkIndexDemand(); println("PASS old-generation/cancellation/foreground recovery") }
    val base = TrackEntity(0, "", "", "", 12000, "audio/flac", 4096, "")
    for (size in listOf(255, 256, 65535, 65536, 65537, 100000, 131072, 131073)) {
        val last = base.copy(id = size.toLong(), title = "Select", artist = "A Red", folder = "Head/Tail")
        val album = base.copy(id = 40, album = "Select", albumArtist = "A Red")
        val file = base.copy(id = 41, displayName = "select.file")
        val rows = List(size) { when (it) {
            4, 5 -> album; 6 -> file; size-1 -> last; else -> base
        } }
        val x = TrackSearch(rows, LibraryLookup())
        x.prepare()
        for (browser in listOf(false, true)) {
            check(x.filter(emptyList(), browser) === rows)
            check(x.filter(listOf("Select"), browser) == listOf(album, album, file, last))
            check(x.filter(listOf("Select", "AR"), browser) == listOf(album, album, last))
            check(x.filter(listOf("Head"), browser) == if (browser) emptyList() else listOf(last))
            check(x.filter(listOf("audio/flac", "select.file"), browser) == if (browser) emptyList() else listOf(file))
            check(x.filter(listOf("ar", "select.file"), browser).isEmpty())
        }
        println("PASS boundaries size=$size rows, duplicates, latest, initials, mixed criteria, both surfaces")
    }
    for (size in listOf(10000, 100000)) {
        val rows = List(size) { i ->
            val key = "QA" + i.toString().padStart(5, '0')
            base.copy(id = i.toLong(), title = "Delta $key", artist = "Artist " + i / 40,
                album = "Album " + i / 16, displayName = "$key.flac", folder = "Set/" + i / 16)
        }
        val lookup = LibraryLookup()
        val x = TrackSearch(rows, lookup)
        val now = System.nanoTime()
        x.prepare()
        println("BUILD $size ms=" + (System.nanoTime() - now)/1e6)
        suspend fun trial(seed: Int): List<Double> = (0 until 16).map { j ->
            val i = (seed*43 + j*773) % size
            val key = "QA" + i.toString().padStart(5, '0')
            val query = if (j % 3 == 0) listOf("Delta", key) else listOf(key)
            val t = System.nanoTime()
            val found = x.filter(query, browser = j % 2 == 0)
            val ms = (System.nanoTime() - t) / 1e6
            check(found.size == 1 && found.first().id == i.toLong())
            ms
        }
        fun fmt(xs: List<Double>) = xs.joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
        trial(3)
        for (round in 1..(if (size==10000) 12 else 4)) {
            val sham = round % 4 in 2..3
            if (sham) x.prepare() else { x.trim(); lookup.trim() }
            val t = System.nanoTime()
            // In the previous UI an editor remained open: another edit did not prepare.
            val preparation = if (!sham && !old) launch(start = CoroutineStart.UNDISPATCHED) {
                coroutineScope { x.onOpen(this) }
            } else null
            val firstId = (round * 149) % size
            val edit = "QA" + firstId.toString().padStart(5, '0')
            val first = System.nanoTime()
            check(x.filter(listOf(edit)).single().id == firstId.toLong())
            val firstMs = (System.nanoTime()-first)/1e6
            preparation?.join()
            val ready = (System.nanoTime()-t)/1e6
            val ms = trial(round)
            println("QUERY n=$size round=$round sham=$sham firstFilterMs=$firstMs firstAndPrepareMs=$ready" +
                " medianMs=" + ms.sorted().let { (it[(it.size-1)/2]+it[it.size/2])/2 } +
                " nearestRankP95Ms=" + ms.sorted()[ceil(ms.size*.95).toInt()-1] +
                " durationsMs=" + fmt(ms))
        }
    }
}
