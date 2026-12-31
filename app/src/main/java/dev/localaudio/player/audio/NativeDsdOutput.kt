package dev.localaudio.player.audio

import dev.usbdac.BitPerfectState
import dev.usbdac.DacErrorCode
import dev.usbdac.DacException
import dev.usbdac.PcmOutput
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

/**
 * Adapts chronological interleaved DSD byte-frames (oldest bit in bit 7, one byte per channel)
 * to a native DSD [dev.usbdac.DacStream]. The SDK's USB encoder packs these chronological bytes
 * into the device's negotiated native wire word order; this wrapper only collects whole wire
 * words and pads an incomplete final word with ALSA's DSD idle byte 0x69 on drain.
 *
 * Behavior mirrors the usbdac 0.2.6 internal `NativeDsdInputOutput` adapter (usbdac is
 * GPL-3.0-only, the same license as this application), because that class is not public API.
 */
internal class NativeDsdOutput(
    private val target: PcmOutput,
    private val channels: Int,
    wordBytes: Int,
) : PcmOutput {
    private val lock = Any()
    init {
        require(channels in 1..8) { "invalid DSD channel count" }
        require(wordBytes == 1 || wordBytes == 2 || wordBytes == 4 || wordBytes == 8) {
            "invalid native DSD word size"
        }
    }

    private val wireFrame = channels * wordBytes
    private val capacity = (64 * 1024 / wireFrame) * wireFrame
    private val pending = ByteBuffer.allocateDirect(capacity)
    private val send = pending.duplicate()
    private var head = 0
    private var queued = 0
    private var submittedBytes = 0L
    private var shortWrites = 0L
    private var blockedWrites = 0L
    private var idlePadding = 0
    private var highWaterBytes = 0
    private var closed = false
    private var draining = false
    private var targetDrained = false
    private var targetFailure: Exception? = null

    private inline fun <T> targetCall(block: () -> T): T {
        targetFailure?.let { throw it }
        return try {
            block()
        } catch (error: Exception) {
            targetFailure = error
            throw error
        }
    }

    override val bitPerfect: StateFlow<BitPerfectState> get() = target.bitPerfect

    // Ring capacity and head are wire-frame aligned. A partial USB write
    // only advances head; even at high DSD rates no unread tail is relocated.
    // If a full contiguous span was accepted, submit the wrapped span now.
    // Never loop on short or zero writes.
    private fun pump() {
        if (sendSpan()) sendSpan()
    }

    private fun sendSpan(): Boolean {
        targetFailure?.let { throw it }
        val whole = queued - queued % wireFrame
        if (whole == 0) return false
        val span = minOf(whole, capacity - head)
        send.clear()
        send.position(head)
        send.limit(head + span)
        val n = submit(send, span)
        head = (head + n) % capacity
        queued -= n
        if (queued == 0) head = 0
        return n == span && queued >= wireFrame
    }

    private fun submit(buffer: ByteBuffer, span: Int): Int {
        val start = buffer.position()
        val n = targetCall {
            val accepted = target.write(buffer)
            check(accepted in 0..span && accepted == buffer.position() - start && accepted % wireFrame == 0) {
                "Native DSD 写入未按线帧对齐"
            }
            accepted
        }
        submittedBytes += n
        if (n == 0) blockedWrites++ else if (n < span) shortWrites++
        return n
    }

    override fun write(buffer: ByteBuffer): Int = synchronized(lock) {
        if (closed || draining) throw DacException(DacErrorCode.INVALID_STATE, "output is closed or draining")
        pump()
        val count = minOf(buffer.remaining(), capacity - queued).let { it - it % channels }
        if (count == 0) return 0
        val start = buffer.position()
        val queuedBefore = queued
        val submittedBefore = submittedBytes
        val end = buffer.limit()
        var direct = false
        try {
            var left = count
            // The decoder already hands us a direct buffer. If there is no older
            // tail, offer whole wire words in place. A short write stages only
            // its unsent suffix, retaining the same bounded acceptance contract.
            val whole = count - count % wireFrame
            if (queued == 0 && whole > 0 && buffer.isDirect && buffer.position() % wireFrame == 0) {
                buffer.limit(buffer.position() + whole)
                try {
                    left -= submit(buffer, whole)
                } catch (e: Exception) {
                    buffer.position(start)
                    throw e
                }
                direct = true
            }
            while (left > 0) {
                val tail = (head + queued) % capacity
                val span = minOf(left, capacity - tail)
                buffer.limit(buffer.position() + span)
                pending.position(tail)
                pending.put(buffer)
                queued += span
                left -= span
            }
        } finally {
            buffer.limit(end)
        }
        highWaterBytes = maxOf(highWaterBytes, queued)
        // Do not immediately retry a short direct write on the same USB tick.
        if (!direct) {
            try {
                pump()
            } catch (e: Exception) {
                // A rejected first word must still throw synchronously. Undo only
                // the private staging, never replay bytes accepted by the driver.
                if (queuedBefore == 0 && submittedBytes == submittedBefore) {
                    queued = 0
                    buffer.position(start)
                    throw e
                }
                // An existing fragment or partial submission commits this append.
                // targetCall latched the transport error; the next operation (including
                // drain) must fail before accepting anything more.
                if (targetFailure !== e || e is java.util.concurrent.CancellationException ||
                    e is InterruptedException) throw e
            }
        }
        count
    }

    // Called by the writer on a decoder poll timeout. A temporarily empty input
    // queue must not strand already decoded whole words behind a previous short write.
    fun servicePending() = synchronized(lock) {
        if (!closed && !draining && queued >= wireFrame) pump()
    }

    // App acceptance can lead transport acceptance by the ring occupancy.
    // Reading diagnostics must not advance the transport.
    fun diagnostics(): String = synchronized(lock) {
        " nativeSubmittedBytes=$submittedBytes nativePendingBytes=$queued nativePeakBytes=$highWaterBytes" +
            " nativeShortWrites=$shortWrites nativeBlockedWrites=$blockedWrites nativePadBytes=$idlePadding"
    }

    override val writableBytes: Int get() = synchronized(lock) {
        if (closed) return 0
        targetFailure?.let { throw it }
        if (draining) return 0
        pump()
        minOf(capacity - queued, (targetCall { target.writableBytes } - queued).coerceAtLeast(0))
            .let { it - it % channels }
    }

    override fun play() = synchronized(lock) {
        if (closed) throw DacException(DacErrorCode.INVALID_STATE, "output closed")
        targetCall { target.play() }
    }

    override fun pause() = synchronized(lock) {
        if (closed) throw DacException(DacErrorCode.INVALID_STATE, "output closed")
        targetCall { target.pause() }
    }

    override fun flush() = synchronized(lock) {
        if (closed) throw DacException(DacErrorCode.INVALID_STATE, "output closed")
        targetCall { target.flush() }
        head = 0
        queued = 0
        submittedBytes = 0L
        shortWrites = 0L
        blockedWrites = 0L
        idlePadding = 0
        highWaterBytes = 0
        pending.clear()
        draining = false
        targetDrained = false
    }

    private fun pumpDrain() {
        pump()
        if (queued == 0 && !targetDrained) {
            targetCall { target.drain() }
            targetDrained = true
        }
    }

    override fun drain() = synchronized(lock) {
        if (closed) throw DacException(DacErrorCode.INVALID_STATE, "output closed")
        targetFailure?.let { throw it }
        while (queued % wireFrame != 0) {
            pending.put((head + queued) % capacity, DSD_IDLE)
            queued++
            idlePadding++
        }
        draining = true
        pumpDrain()
    }

    // Until target.drain() is issued we are still supplying the DAC.
    val needsDrainWrite: Boolean get() = synchronized(lock) { draining && !targetDrained && !closed }

    override val isDrained: Boolean get() = synchronized(lock) {
        if (closed) false else {
            targetFailure?.let { throw it }
            if (!draining) false else {
                pumpDrain()
                targetDrained && targetCall { target.isDrained }
            }
        }
    }

    override val playedFrames: Long get() = synchronized(lock) {
        if (closed) 0 else target.playedFrames
    }

    override val latencyFrames: Long get() = synchronized(lock) {
        if (closed) 0 else target.latencyFrames + queued / channels
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            target.close()
        }
    }
}

/** ALSA's DSD idle byte (silence pattern) used only to complete a drained native wire word. */
private const val DSD_IDLE: Byte = 0x69

/** Both quantities are PCM frames or DSD byte frames per channel, never USB wire words. */
internal class BoundaryClock(end: Long, initial: Long, rate: Int) {
    private val threshold = end - rate / 10L
    val budget = 700L + (end - initial).coerceAtLeast(0) * 1000L / rate
    private var peak = initial
    private var lastAdvance = 0L

    /** null means keep pumping. activeMs excludes user pauses. */
    fun poll(played: Long, activeMs: Long): Boolean? {
        if (played > 0 && played >= threshold) return true
        if (played > peak) {
            peak = played
            lastAdvance = activeMs
        }
        if (activeMs - lastAdvance >= 700L || activeMs >= budget) return false
        return null
    }
}
