package dev.localaudio.player

import android.app.Instrumentation
import android.os.Debug
import android.os.SystemClock
import dev.localaudio.player.data.AlbumGrouping
import dev.localaudio.player.data.ArtistIndex
import dev.localaudio.player.data.BrowseOrder
import dev.localaudio.player.data.LibraryOrdering
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.SortField
import dev.localaudio.player.ui.LibraryLookup
import dev.localaudio.player.ui.SystemQueueLookup
import dev.localaudio.player.ui.TrackSearch
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/** Time components separately, never inside the UI latency runs. No reflection or forced GC. */
internal class LibraryCostProbe(private val runner: Instrumentation) {
    fun run(size: Int, report: StringBuilder) = runBlocking {
        val ctx = runner.targetContext
        requireBenchmarkSize(size)
        check(File(ctx.filesDir, "cy-synthetic-${size / 1000}k-v1").isFile)
        val times = JSONObject()
        val bytes = JSONObject()
        fun allocated() = checkNotNull(Debug.getRuntimeStat("art.gc.bytes-allocated")).toLong()
        suspend fun <T> timed(label: String, f: suspend () -> T): T {
            val before = allocated()
            val start = SystemClock.elapsedRealtimeNanos()
            val value = f()
            times.put(label, (SystemClock.elapsedRealtimeNanos() - start) / 1000)
            bytes.put(label, allocated() - before)
            return value
        }
        val repository = LibraryRepository(ctx)
        val rows = timed("room") { repository.tracks.first() }
        check(rows.size == size && rows.indices.all { rows[it].id == 1000000L + it })
        val snapshot = timed("snapshot") { LibrarySnapshot(rows) }
        val resumed = timed("reload") { snapshot.updated(repository.tracks.first()) }
        check(resumed === snapshot)
        val albums = timed("albums") { AlbumGrouping.index(rows) }
        check(albums.size == size / 20)
        val artists = timed("artists") { ArtistIndex.counts(rows, uniqueIds = true) }
        check(artists.sumOf { it.count } == size)
        val lookup = LibraryLookup()
        timed("section") { rows.forEach { check(lookup.section(it.title) in letters) } }
        val order = LibraryOrdering(BrowseOrder(SortField.TITLE))
        val sorted = timed("sort") { rows.sortedWith(order.songs) }
        check(sorted.size == size)
        val queue = SystemQueueLookup(snapshot.byId, emptyMap())
        timed("queue") { rows.forEach { check(queue[it.id]?.id == it.id) } }
        val search = TrackSearch(rows, lookup) { false }
        val target = "QA" + (size - 2).toString().padStart(5, '0')
        val terms = listOf(listOf(target), listOf("xh", target), listOf("xinghe", target),
            listOf("Artist", "Series"), listOf("QA0"), listOf("not-in-this-library"), listOf("星河"))
        val expected = terms.mapIndexed { i, query ->
            timed("scan$i") { search.filter(query) }
        }
        check(expected.take(3).all { it.single().id == rows[size - 2].id })
        check(expected[3] == rows && expected[5].isEmpty() && expected[6].size == size / 2)
        suspend fun verify(mode: String) {
            for ((i, query) in terms.withIndex()) {
                val actual = timed("$mode$i") { search.filter(query) }
                check(actual == expected[i]) { "$mode: different results or order at $i" }
            }
        }
        timed("prepare") { search.prepare() }
        verify("full")
        verify("repeat")
        search.trim()
        lookup.trim()
        checkNotNull(search.onOpen(this)).join()
        check(search.onOpen(this) == null)
        check(search.filter(terms[0]) == expected[0])
        delay(1050)
        timed("retry") { checkNotNull(search.onOpen(this)).join() }
        val ready = search.onOpen(this) == null
        // Confirm the retry is not just inside the one-second denial interval.
        delay(1050)
        val retry = search.onOpen(this)
        val compact = ready && retry == null
        retry?.join()
        verify(if (compact) "compact" else "pressure")
        report.appendLine("COST " + JSONObject().put("rows", size).put("us", times)
            .put("allocated", bytes).put("compact", compact))
        Unit
    }

    private val letters = setOf("D", "X")
}
