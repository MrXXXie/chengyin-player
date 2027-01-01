package dev.localaudio.player

import dev.localaudio.player.data.AppDatabase
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.observeLibrary
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** On the probe's private in-memory Room instance, never the seeded library. */
internal suspend fun checkObservation(db: AppDatabase, row: TrackEntity) = coroutineScope {
    val active = MutableStateFlow(true)
    val reads = AtomicInteger()
    val published = Channel<List<TrackEntity>>(Channel.UNLIMITED)
    val blocked = CompletableDeferred<Unit>()
    val cancelled = CompletableDeferred<Unit>()
    db.trackDao().upsertAll(listOf(row))
    val job = launch {
        db.observeLibrary(active, { _, _ -> reads.incrementAndGet() }) { rows ->
            if (blocked.complete(Unit)) {
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
            published.send(rows)
        }
    }
    try {
        blocked.await()
        active.value = false
        cancelled.await()
        active.value = true
        check(published.receive() == listOf(row))
        val initial = reads.get()
        check(initial >= 2) // An interrupted publication must not acknowledge a revision.
        repeat(3) {
            active.value = false
            delay(80)
            active.value = true
            delay(80)
            check(reads.get() == initial && published.tryReceive().isFailure)
        }
        active.value = false
        delay(80)
        val changed = row.copy(title = "renamed")
        db.trackDao().upsertAll(listOf(changed))
        delay(100)
        check(reads.get() == initial && published.tryReceive().isFailure)
        active.value = true
        check(published.receive() == listOf(changed))
        db.trackDao().forget(listOf(row.id))
        check(published.receive().isEmpty())
    } finally {
        job.cancelAndJoin()
    }
}
