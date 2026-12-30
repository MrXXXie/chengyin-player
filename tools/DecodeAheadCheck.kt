import dev.localaudio.player.audio.DecodeAhead
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

fun main() {
    var cases = 0
    // PCM/DSD byte frames including short last blocks, irregular returns and transient stalls.
    for (stride in listOf(1, 2, 3, 4, 6, 8)) {
        val total = 32771 * stride
        var pos = 0
        var calls = 0
        val closed = CountDownLatch(1)
        val pipe = DecodeAhead(Closeable { closed.countDown() }, stride, 137, 192000) { block ->
            when {
                pos == total -> -1
                ++calls % 79 == 0 -> 0
                else -> {
                    val n = minOf(total - pos, stride * (calls % 137 + 1))
                    repeat(n) { block.put((pos++ * 29).toByte()) }
                    n
                }
            }
        }
        check(pipe.awaitFirst { false })
        val result = ByteBuffer.allocate(total)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (pipe.read(result) >= 0) check(System.nanoTime() < deadline)
        check(result.position() == total)
        for (i in 0 until total) check(result[i] == (i * 29).toByte())
        pipe.close()
        check(closed.await(2, TimeUnit.SECONDS))
        cases++
    }
    for (bad in listOf(-2, 1, 4)) {
        val pipe = DecodeAhead(Closeable {}, 2, 32, 44100) { it.put(1.toByte()); bad }
        val failure = runCatching { while (pipe.read(ByteBuffer.allocate(64)) >= 0) Unit }.exceptionOrNull()
        check(failure is IllegalStateException)
        pipe.close()
        cases++
    }
    val empty = DecodeAhead(Closeable {}, 2, 64, 44100) { -1 }
    check(runCatching { empty.awaitFirst { false } }.isFailure)
    empty.close()
    cases++
    val entered = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val closed = CountDownLatch(1)
    val count = AtomicInteger()
    val pipe = DecodeAhead(Closeable { count.incrementAndGet(); closed.countDown() }, 2, 32, 48000) {
        entered.countDown()
        check(resume.await(2, TimeUnit.SECONDS))
        it.putShort(42)
        2
    }
    check(entered.await(2, TimeUnit.SECONDS))
    pipe.close()
    pipe.close()
    check(count.get() == 0)
    resume.countDown()
    check(closed.await(2, TimeUnit.SECONDS) && count.get() == 1)
    check(pipe.read(ByteBuffer.allocate(64)) == -1)
    val busy = CountDownLatch(4)
    val unblock = CountDownLatch(1)
    val finished = CountDownLatch(5)
    val group = List(4) {
        DecodeAhead(Closeable { finished.countDown() }, 2, 32, 48000) {
            busy.countDown()
            unblock.await(10, TimeUnit.SECONDS)
            -1
        }
    }
    check(busy.await(2, TimeUnit.SECONDS))
    // Four unrelated providers remain blocked until after the new source finishes.
    val rescuedClose = CountDownLatch(1)
    var supplied = false
    val rescued = DecodeAhead(Closeable { rescuedClose.countDown() }, 2, 32, 48000) {
        if (supplied) -1 else { supplied = true; it.putShort(123); 2 }
    }
    check(rescued.awaitFirst { false })
    val sample = ByteBuffer.allocate(2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    check(rescued.read(sample) == 2 && sample.getShort(0).toInt() == 123)
    check(rescuedClose.await(1, TimeUnit.SECONDS) && unblock.count == 1L)
    check(rescued.read(sample) == -1)
    rescued.close()
    cases++
    // All readers are stuck. Superseded requests must relinquish their slots
    // without waiting for an unrelated read or closing on the caller.
    val caller = Thread.currentThread()
    val wrongThread = AtomicInteger()
    val cancelledReads = AtomicInteger()
    val closeCount = AtomicInteger()
    repeat(40) {
        val retired = CountDownLatch(1)
        val stale = DecodeAhead(Closeable {
            if (Thread.currentThread() === caller) wrongThread.incrementAndGet()
            closeCount.incrementAndGet()
            retired.countDown()
        }, 2, 32, 48000) {
            cancelledReads.incrementAndGet()
            -1
        }
        stale.close()
        stale.close()
        check(retired.await(1, TimeUnit.SECONDS)) { "Queued cancellation retained the decoder" }
    }
    check(closeCount.get() == 40 && wrongThread.get() == 0 && cancelledReads.get() == 0)
    cases++
    // With all 16 slots occupied, rejected construction leaves ownership
    // with the caller. Race several cancellers against the same queue entries.
    val released = AtomicInteger()
    val queued = List(16) {
        DecodeAhead(Closeable { released.incrementAndGet() }, 2, 32, 48000) {
            cancelledReads.incrementAndGet(); -1
        }
    }
    val rejectedClose = AtomicInteger()
    val unclaimed = Closeable { rejectedClose.incrementAndGet() }
    val rejection = runCatching { DecodeAhead(unclaimed, 2, 32, 48000) { -1 } }.exceptionOrNull()
    check(rejection?.cause is java.util.concurrent.RejectedExecutionException)
    check(rejectedClose.get() == 0)
    unclaimed.close()
    val start = CountDownLatch(1)
    val callers = List(4) {
        kotlin.concurrent.thread(isDaemon = true) {
            start.await()
            queued.forEach { it.close() }
        }
    }
    start.countDown()
    callers.forEach { it.join(1_000); check(!it.isAlive) }
    val timeout = System.nanoTime() + 2_000_000_000L
    while (released.get() < 16 && System.nanoTime() < timeout) Thread.sleep(1)
    check(released.get() == 16 && rejectedClose.get() == 1)
    cases++
    // Even the close path can stall. Exceed its 16 permits: the remaining
    // cancelled jobs stay in the producer queue, then skip reads on recovery.
    val permitClose = CountDownLatch(1)
    val bothClosing = CountDownLatch(2)
    val allRetired = CountDownLatch(25)
    val finishes = AtomicInteger()
    val deadline = System.nanoTime() + 2_000_000_000L
    repeat(25) {
        val stale = DecodeAhead(Closeable {
            if (Thread.currentThread() === caller) wrongThread.incrementAndGet()
            bothClosing.countDown()
            permitClose.await(5, TimeUnit.SECONDS)
            finishes.incrementAndGet()
            allRetired.countDown()
        }, 2, 32, 48000) { cancelledReads.incrementAndGet(); -1 }
        stale.close()
    }
    check(bothClosing.await(1, TimeUnit.SECONDS))
    check(finishes.get() == 0 && System.nanoTime() < deadline)
    permitClose.countDown()
    cases++
    var first = true
    val fifth = DecodeAhead(Closeable { finished.countDown() }, 2, 32, 48000) {
        if (first) { first = false; it.putShort(1); 2 } else -1
    }
    group.forEach { it.close() }
    unblock.countDown()
    check(fifth.awaitFirst { false })
    fifth.close()
    check(finished.await(2, TimeUnit.SECONDS))
    check(allRetired.await(2, TimeUnit.SECONDS))
    check(released.get() == 16 && closeCount.get() == 40)
    check(finishes.get() == 25 && cancelledReads.get() == 0 && wrongThread.get() == 0)
    cases++
    // Fill all three slots and cancel while the producer is waiting for space.
    repeat(100) {
        val stopped = CountDownLatch(1)
        val closes = AtomicInteger()
        val full = DecodeAhead(Closeable { closes.incrementAndGet(); stopped.countDown() }, 2, 2048, 44100) {
            it.putShort(123); 2
        }
        val deadline = System.nanoTime() + 2_000_000_000L
        while (full.queuedBlocks < 3 && System.nanoTime() < deadline) Thread.sleep(1)
        check(full.queuedBlocks == 3)
        repeat(4) { full.close() }
        check(stopped.await(2, TimeUnit.SECONDS) && closes.get() == 1)
        cases++
    }
    for (broken in listOf(false, true)) {
        val closing = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        var blocks = 0
        val tail = DecodeAhead(Closeable { closing.countDown(); releaseClose.await(4, TimeUnit.SECONDS) },
            2, 2048, 44100) {
            if (++blocks < 3) { it.putShort(42); 2 }
            else if (broken) error("bad CRC") else -1
        }
        try {
            check(closing.await(2, TimeUnit.SECONDS))
            check(tail.queuedBlocks == 2 && tail.awaitFirst { false })
            val out = ByteBuffer.allocate(4)
            repeat(2) { check(tail.read(out) == 2) }
            check(tail.queuedBlocks == 0)
            repeat(2) {
                val result = runCatching { tail.read(out) }
                if (broken) check(result.exceptionOrNull()?.message == "bad CRC")
                else check(result.getOrThrow() == -1)
            }
        } finally { releaseClose.countDown(); tail.close() }
        cases++
    }
    // B5: occupy four ordinary workers and both reserves, then free only reserves.
    run {
        val normal = CountDownLatch(1)
        val reserve = CountDownLatch(1)
        val entered = CountDownLatch(4)
        val stopped = CountDownLatch(7)
        val pipes = mutableListOf<DecodeAhead>()
        fun pipe(block: (ByteBuffer) -> Int) =
            DecodeAhead(Closeable { stopped.countDown() }, 2, 32, 48000, block).also { pipes.add(it) }
        try {
            repeat(4) { pipe { entered.countDown(); normal.await(10, TimeUnit.SECONDS); -1 } }
            check(entered.await(2, TimeUnit.SECONDS))
            repeat(2) {
                var first = true
                val busy = pipe {
                    if (first) { first = false; it.putShort(42); 2 }
                    else { reserve.await(10, TimeUnit.SECONDS); -1 }
                }
                check(busy.awaitFirst { false })
            }
            val reads = AtomicInteger()
            val target = pipe {
                if (reads.incrementAndGet() == 1) { it.putShort(7); 2 } else -1
            }
            Thread.sleep(230)
            val buf = ByteBuffer.allocate(2)
            check(target.read(buf) == 0 && reads.get() == 0)
            reserve.countDown()
            val start = System.nanoTime()
            check(target.awaitFirst { System.nanoTime() - start > 2_000_000_000L })
            check(target.read(buf) == 2 && target.read(buf) == -1 && reads.get() == 2)
            println("B5 PASS: reserve recovered in ${(System.nanoTime() - start) / 1000000} ms")
        } finally {
            reserve.countDown()
            normal.countDown()
            pipes.forEach { it.close() }
        }
        check(stopped.await(2, TimeUnit.SECONDS))
        cases++
    }
    println("DecodeAhead PASS: ${cases + 1} ordering, alignment, error and close cases")
}
