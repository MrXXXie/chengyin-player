package dev.localaudio.player.audio

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single producer and single consumer per source. Only the producer touches
 * a started decoder, including close. A job removed before startup transfers
 * its unopened reader to the retirement worker. Never close a JNI handle in
 * parallel with read, even when an old provider ignores cancellation.
 */
internal class DecodeAhead(
    private val source: Closeable,
    private val stride: Int,
    frames: Int,
    rate: Int,
    private val readBlock: (ByteBuffer) -> Int
) : Closeable {
    private val depth = ((rate.toLong() * 80 / 1000 + frames - 1) / frames).coerceIn(3, 24).toInt()
    // Reserve one wake-up slot per queue without allocating extra audio blocks.
    private val free = ArrayBlockingQueue<ByteBuffer>(depth + 1)
    private val ready = ArrayBlockingQueue<ByteBuffer>(depth + 1)
    // A blocked provider may ignore cancellation indefinitely. Reserve two
    // workers for requests actually awaited by a consumer. Only the executor
    // which removes the exact queued Runnable may adopt its source.
    private val pendingSince = System.nanoTime()
    @Volatile private var started = false
    private var rescueRequested = false
    private var lastAttemptNs = pendingSince
    private val producer = Runnable { started = true; produce() }

    private fun rescueIfStarved() {
        if (started || rescueRequested || cancelled) return
        val now = System.nanoTime()
        if (now - pendingSince < 200_000_000L || now - lastAttemptNs < 50_000_000L) return
        lastAttemptNs = now
        rescueRequested = true
        try {
            rescue.execute {
                if (pool.remove(producer)) producer.run()
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Retry only on demand after 50 ms. Only pool.remove can transfer ownership.
            rescueRequested = false
        }
    }
    private val firstReady = CountDownLatch(1)
    // Nominal 12 ms at the source rate, capped by the existing queue. A short
    // track, error or cancellation releases the wait without synthesizing frames.
    private val primeBlocks = ((rate.toLong() * 12 + frames * 1000L - 1) / (frames * 1000L))
        .coerceIn(1L, depth.toLong()).toInt()
    private val primed = CountDownLatch(1)
    private val closed = AtomicBoolean()
    private val cancelled get() = closed.get()
    @Volatile private var done = false
    @Volatile private var failure: Throwable? = null
    @Volatile var peakDecodeNs = 0L
        private set
    val queuedBlocks get() = (ready.size - if (done) 1 else 0).coerceAtLeast(0)

    init {
        require(stride in 1..8 && frames in 1..8192 && rate > 0)
        repeat(depth) {
            free.add(ByteBuffer.allocateDirect(frames * stride).order(ByteOrder.LITTLE_ENDIAN))
        }
        // Saturation must fail before ownership transfers, never run on the USB thread.
        try {
            pool.execute(producer)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // The normal pool rejected ownership. A free reserve may accept it
            // directly without removing or closing another producer's reader.
            try {
                rescue.execute(producer)
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                throw IllegalStateException("旧解码器仍被存储阻塞，预读队列已满，请稍后重试", e)
            }
        }
    }

    private fun produce() {
        try {
            var toPrime = primeBlocks
            var first = true
            var emptySince = 0L
            while (!cancelled) {
                val block = free.take()
                if (block === end || cancelled) break
                block.clear()
                val start = System.nanoTime()
                val n = readBlock(block)
                peakDecodeNs = maxOf(peakDecodeNs, System.nanoTime() - start)
                if (cancelled) break
                if (n == -1 && block.position() == 0) break
                check(n >= 0 && n == block.position() && n % stride == 0) { "解码数据未按帧对齐" }
                if (n == 0) {
                    if (emptySince == 0L) emptySince = start
                    check(System.nanoTime() - emptySince < 3_000_000_000L) { "解码器持续无数据" }
                    free.add(block)
                    Thread.sleep(2)
                    continue
                }
                emptySince = 0L
                block.flip()
                ready.add(block)
                if (toPrime > 0 && --toPrime == 0) primed.countDown()
                if (first) {
                    first = false
                    firstReady.countDown()
                }
            }
        } catch (t: Throwable) {
            failure = t
        } finally {
            ready.add(end) // Signal EOF/error before a potentially slow source close.
            done = true
            primed.countDown()
            firstReady.countDown()
            runCatching { source.close() }
        }
    }

    /** Do not start the device clock until a real first block exists. */
    fun awaitFirst(cancel: () -> Boolean): Boolean {
        val since = System.nanoTime()
        while (!done && ready.isEmpty()) {
            if (cancelled || cancel()) return false
            check(System.nanoTime() - since < 5_000_000_000L) { "解码器首块超时" }
            rescueIfStarved()
            firstReady.await(5, TimeUnit.MILLISECONDS)
        }
        if (cancelled || cancel()) return false
        if (ready.isEmpty() || ready.peek() === end) {
            failure?.let { throw it }
            error("没有可输出的音频帧")
        }
        return true
    }

    /** Cold open only. Never wait for priming on an active USB stream or a warm handoff. */
    fun awaitStartup(cancel: () -> Boolean): Boolean {
        if (!awaitFirst(cancel)) return false
        val start = System.nanoTime()
        while (!done && primed.count > 0L && !cancelled && !cancel()) {
            val left = 12_000_000L - (System.nanoTime() - start)
            if (left <= 0L) break
            primed.await(minOf(left, 2_000_000L), TimeUnit.NANOSECONDS)
        }
        return !cancelled && !cancel()
    }

    /** Negative means actual EOF. A bounded wait lets the writer service pause/seek. */
    fun read(into: ByteBuffer): Int {
        if (cancelled) return -1
        if (!started) rescueIfStarved()
        val block = ready.poll() ?: if (done) ready.poll() ?: end
            else ready.poll(3, TimeUnit.MILLISECONDS) ?: return 0
        if (block === end) {
            failure?.let { throw it }
            return -1
        }
        try {
            if (cancelled) return -1
            val bytes = block.remaining()
            into.put(block)
            return bytes
        } finally {
            free.add(block)
        }
    }

    override fun close() {
        // Never interrupt JNI or close a source concurrently with its reader.
        if (!closed.compareAndSet(false, true)) return
        firstReady.countDown()
        primed.countDown()
        free.add(end)
        // Only successful removal proves no producer can touch this reader.
        // If cleanup itself stalls, keep the job in the bounded producer queue.
        // It will skip readBlock and run its own finally when a worker returns.
        if (done || !retireSlots.tryAcquire()) return
        if (!pool.remove(producer)) {
            retireSlots.release()
            return
        }
        val unused = source
        retire.execute {
            try { runCatching { unused.close() } }
            finally { retireSlots.release() }
        }
    }

    private companion object {
        val end = ByteBuffer.allocate(0)
        // Bound pending + running closes. Never run provider code on the USB writer.
        val retireSlots = Semaphore(16)
        val retire = ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(16),
            java.util.concurrent.ThreadFactory { job -> Thread(job, "UsbUnusedReader").apply { isDaemon = true } }
        ).apply { allowCoreThreadTimeOut(true) }
        val rescue = ThreadPoolExecutor(0, 2, 15, TimeUnit.SECONDS,
            java.util.concurrent.SynchronousQueue<Runnable>(),
            java.util.concurrent.ThreadFactory { job -> Thread(job, "UsbReadReserve").apply { isDaemon = true } })
        val pool = ThreadPoolExecutor(4, 4, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(16),
            java.util.concurrent.ThreadFactory { task -> Thread(task, "UsbDecodeAhead").apply { isDaemon = true } }).apply { allowCoreThreadTimeOut(true) }
    }
}
