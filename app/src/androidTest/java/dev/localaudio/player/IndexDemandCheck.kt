package dev.localaudio.player

import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.ui.LibraryLookup
import dev.localaudio.player.ui.TrackSearch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Same-search-session trim, a stale builder and a new real edit; no UI timing assumptions. */
internal suspend fun checkIndexDemand() = withTimeout(15_000L) {
    coroutineScope {
        val reads = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val filler = TrackEntity(1, "Source", "", "", 0, "", 0, "")
        val rows = object : AbstractList<TrackEntity>() {
            override val size = 512
            override fun get(index: Int): TrackEntity {
                if (reads.incrementAndGet() == 1) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                return filler
            }
        }
        val search = TrackSearch(rows, LibraryLookup())
        val old = checkNotNull(search.onOpen(this))
        try {
            check(entered.await(5, TimeUnit.SECONDS))
            repeat(12) { check(search.onOpen(this) === old) }
            search.trim()
        } finally { release.countDown() }
        old.join()
        check(old.isCancelled)
        val afterTrim = reads.get()
        delay(350)
        check(reads.get() == afterTrim) // No immediate or timer-based rebuild without demand.
        check(search.filter(listOf("qqq")).isEmpty())
        check(reads.get() - afterTrim == rows.size) // No old index was published.
        search.trim()
        val restored = checkNotNull(search.onOpen(this))
        repeat(12) { check(search.onOpen(this) === restored) }
        restored.join()
        check(!restored.isCancelled && search.onOpen(this) == null)
        val indexed = reads.get()
        check(search.filter(listOf("qqq")).isEmpty())
        check(reads.get() == indexed) // Full table published once; zero possible rows.
        check(search.filter(listOf("source")).size == rows.size)

        var allow = false
        val probes = AtomicInteger()
        val guarded = TrackSearch(rows, LibraryLookup()) { probes.incrementAndGet(); allow }
        guarded.trim()
        checkNotNull(guarded.onOpen(this)).join()
        val denied = reads.get()
        repeat(12) { check(guarded.onOpen(this) == null) }
        check(probes.get() == 1 && reads.get() == denied)
        check(guarded.filter(listOf("source")).size == rows.size) // Full results despite sustained pressure.
        allow = true
        delay(1050)
        check(probes.get() == 1) // No self-scheduled retry while the editor is idle.
        checkNotNull(guarded.onOpen(this)).join()
        check(probes.get() == 2 && guarded.onOpen(this) == null)
    }
}
