package dev.localaudio.player.audio

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Single producer and single consumer per source. Only the producer touches
 * the decoder after transfer, including close. Never close a JNI handle in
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
    private val free = ArrayBlockingQueue<ByteBuffer>(depth)
    private val ready = ArrayBlockingQueue<ByteBuffer>(depth)
    @Volatile private var cancelled = false
    @Volatile private var done = false
    @Volatile private var failure: Throwable? = null
    @Volatile var peakDecodeNs = 0L
        private set
    val queuedBlocks get() = ready.size

    init {
        require(stride in 1..8 && frames in 1..8192 && rate > 0)
        repeat(depth) {
            free.add(ByteBuffer.allocateDirect(frames * stride).order(ByteOrder.LITTLE_ENDIAN))
        }
        // Saturation must fail before ownership transfers, never run on the USB thread.
        try {
            pool.execute { produce() }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            throw IllegalStateException("旧解码器仍被存储阻塞，预读队列已满，请稍后重试", e)
        }
    }

    private fun produce() {
        try {
            var emptySince = 0L
            while (!cancelled) {
                val block = free.poll(10, TimeUnit.MILLISECONDS) ?: continue
                if (cancelled) break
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
            }
        } catch (t: Throwable) {
            failure = t
        } finally {
            done = true
            runCatching { source.close() }
        }
    }

    /** Do not start the device clock until a real first block exists. */
    fun awaitFirst(cancel: () -> Boolean): Boolean {
        val since = System.nanoTime()
        while (!done && ready.isEmpty()) {
            if (cancelled || cancel()) return false
            check(System.nanoTime() - since < 5_000_000_000L) { "解码器首块超时" }
            Thread.sleep(1)
        }
        if (cancelled || cancel()) return false
        if (ready.isEmpty()) {
            failure?.let { throw it }
            error("没有可输出的音频帧")
        }
        return true
    }

    /** Negative means actual EOF. A bounded wait lets the writer service pause/seek. */
    fun read(into: ByteBuffer): Int {
        if (cancelled) return -1
        val block = ready.poll() ?: if (done) {
            // Recheck after acquiring the terminal flag: a final block may have raced poll().
            ready.poll() ?: run {
                failure?.let { throw it }
                return -1
            }
        } else ready.poll(3, TimeUnit.MILLISECONDS) ?: return 0
        try {
            if (cancelled) return -1
            val bytes = block.remaining()
            into.put(block)
            return bytes
        } finally {
            free.add(block)
        }
    }

    override fun close() { cancelled = true }

    private companion object {
        val pool = ThreadPoolExecutor(4, 4, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(16),
            java.util.concurrent.ThreadFactory { task -> Thread(task, "UsbDecodeAhead").apply { isDaemon = true } }).apply { allowCoreThreadTimeOut(true) }
    }
}
