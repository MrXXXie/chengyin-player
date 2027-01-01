package dev.localaudio.player

import dev.localaudio.player.audio.DirectControl
import dev.localaudio.player.data.playbackstate.ShuffleMemory
import dev.localaudio.player.data.playbackstate.PlaybackMemo
import dev.localaudio.player.data.playbackstate.PlaybackQueueItem
import dev.localaudio.player.data.playbackstate.PlaybackRestorePlanner
import dev.localaudio.player.data.playbackstate.PlaybackSource
import dev.localaudio.player.playback.PlayMode
import dev.localaudio.player.playback.TrackQueue
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class P16QueueStateTest {
    @Test fun orderedQueueAgainstSequenceModel() {
        for (seed in listOf(12, 871, 160048)) {
            val random = Random(seed)
            var queue = TrackQueue<Int>()
            var items = emptyList<Int>()
            var selected: Int? = null
            repeat(400) { step ->
                val id = random.nextInt(0, 9)
                val from = random.nextInt(-1, items.size + 1)
                val to = random.nextInt(-1, items.size + 1)
                when (random.nextInt(5)) {
                    0 -> {
                        val extra = listOf(id, id, random.nextInt(0, 9))
                        queue = queue.append(extra)
                        items = (items + extra).distinct()
                        if (selected == null) selected = items.firstOrNull()
                    }
                    1 -> {
                        queue = queue.select(id)
                        if (id in items) selected = id
                    }
                    2 -> {
                        queue = queue.move(from, to)
                        if (from in items.indices && to in items.indices) {
                            val moved = items[from]
                            val remaining = items.filterIndexed { i, _ -> i != from }
                            items = remaining.take(to) + moved + remaining.drop(to)
                        }
                    }
                    3 -> {
                        queue = queue.remove(id)
                        if (id in items) {
                            val index = items.indexOf(id)
                            if (selected == id) selected = items.getOrNull(index + 1) ?: items.getOrNull(index - 1)
                            items = items.filter { it != id }
                        }
                    }
                    4 -> {
                        val forward = random.nextBoolean()
                        val next = selected?.let { items.getOrNull(items.indexOf(it) + if (forward) 1 else -1) }
                        val result = queue.step(forward)
                        assertEquals("seed=$seed step=$step", next, result?.selected)
                        if (result != null) { queue = result; selected = next }
                    }
                }
                assertEquals("seed=$seed step=$step id=$id", items, queue.items)
                assertEquals("seed=$seed step=$step id=$id", selected, queue.selected)
            }
        }
    }

    @Test fun shuffleBackForwardAndMemoryPreserveIdentity() {
        // Supply a fixed shuffle order; avoid relying on the platform global RNG.
        var queue = TrackQueue(items = listOf(1, 2, 3, 4), selected = 1,
            mode = PlayMode.SHUFFLE, history = emptyList(), upcoming = listOf(3, 2, 4))
        queue = queue.step(true)!!
        assertEquals(3, queue.selected)
        queue = queue.step(true)!!
        assertEquals(2, queue.selected)
        assertEquals(listOf(1, 3), queue.previousItems())
        queue = queue.step(false)!!
        assertEquals(3, queue.selected)
        assertEquals(listOf(2, 4), queue.remainingItems())
        queue = queue.step(true)!!
        assertEquals(2, queue.selected)
        queue = queue.remove(3)
        assertFalse(3 in queue.previousItems())
        assertFalse(3 in queue.remainingItems())
        assertEquals(listOf(1, 2, 4), queue.items)

        for (seed in listOf(12, 871, 160048)) {
            val r = Random(seed)
            var history = emptyList<Long>()
            repeat(200) { step ->
                val id = r.nextLong(0, 8)
                val limit = r.nextInt(0, 6)
                val expected = (history.filterNot { it == id } + id).takeLast(limit)
                history = ShuffleMemory.record(history, id, limit)
                assertEquals("seed=$seed step=$step", expected, history)
                val candidates = List(8) { r.nextLong(0, 10) }
                assertEquals(candidates.distinct().filterNot { it in history }.take(limit),
                    ShuffleMemory.upcoming(history, candidates, limit))
            }
        }
    }

    @Test fun rapidRequestsAndDeviceOwnership() {
        val control = DirectControl()
        val stale = control.request()
        val current = control.request()
        assertFalse(control.consume(stale))
        assertTrue(control.consume(current))
        assertFalse(control.consume(current))
        val cancelled = control.request()
        control.cancel()
        assertFalse(control.consume(cancelled))
        for (path in listOf("", "usb:1", "usb:2")) {
            for (removed in listOf("", "usb:1", "usb:2")) {
                for (identity in listOf("", "123:4", "123:5")) {
                    for (other in listOf("", "123:4", "123:5")) {
                        val expected = path.isNotBlank() && path == removed &&
                            (identity.isBlank() || identity == other)
                        assertEquals("path=$path removed=$removed identity=$identity other=$other",
                            expected, DirectControl.detached(path, removed, identity, other))
                    }
                }
            }
        }
    }

    @Test fun restoringDuplicateIdsAndMissingCurrentDoesNotTransferClock() {
        val a = PlaybackQueueItem(9_007_199_254_740_992L, title = "same", durationMs = 30_000)
        val b = PlaybackQueueItem(9_007_199_254_740_993L, title = "same", durationMs = 30_000)
        val c = PlaybackQueueItem(3, title = "same", durationMs = 30_000)
        val memo = PlaybackMemo(source = PlaybackSource.USB, queue = listOf(a, b, a, c),
            index = 2, positionMs = 12_000, durationMs = 30_000)
        val live = a.copy(title = "updated", durationMs = 40_000)
        val kept = PlaybackRestorePlanner.plan(memo, mapOf(a.id to live, b.id to b, c.id to c))!!
        assertEquals(listOf(a.id, b.id, c.id), kept.items.map { it.id })
        assertEquals(live, kept.items[kept.index])
        assertEquals(12_000L, kept.positionMs)
        // After deduplication the remembered A is at index 0; B is its closest survivor.
        val fallback = PlaybackRestorePlanner.plan(memo, mapOf(b.id to b, c.id to c))!!
        assertEquals(b.id, fallback.items[fallback.index].id)
        assertEquals(listOf(a.id), fallback.missingIds)
        assertEquals(0L, fallback.positionMs)
        assertNull(PlaybackRestorePlanner.plan(memo, emptyMap()))
    }
}
