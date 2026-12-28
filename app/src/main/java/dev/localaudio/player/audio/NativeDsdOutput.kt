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
    private val wireFrame = channels * wordBytes
    private val pending = ByteBuffer.allocateDirect(maxOf(wireFrame, (64 * 1024 / wireFrame) * wireFrame))
    private var closed = false
    private var draining = false
    private var targetDrained = false
    private var targetFailure: DacException? = null

    init {
        require(channels in 1..8) { "invalid DSD channel count" }
        require(wordBytes in setOf(1, 2, 4, 8)) { "invalid native DSD word size" }
    }

    private inline fun <T> targetCall(block: () -> T): T {
        targetFailure?.let { throw it }
        return try {
            block()
        } catch (error: DacException) {
            targetFailure = error
            throw error
        }
    }

    override val bitPerfect: StateFlow<BitPerfectState> get() = target.bitPerfect

    private fun pump() {
        val whole = pending.position() / wireFrame * wireFrame
        if (whole == 0) return
        pending.flip()
        val end = pending.limit()
        pending.limit(whole)
        try {
            val n = targetCall { target.write(pending) }
            check(n == pending.position() && n % wireFrame == 0) { "Native DSD 写入未按线帧对齐" }
        } finally {
            pending.limit(end)
            when {
                pending.position() == 0 -> { pending.clear(); pending.position(end) }
                pending.hasRemaining() -> pending.compact()
                else -> pending.clear()
            }
        }
    }

    override fun write(buffer: ByteBuffer): Int = synchronized(lock) {
        if (closed) throw DacException(DacErrorCode.INVALID_STATE, "output is closed or draining")
        targetFailure?.let { throw it }
        if (draining) throw DacException(DacErrorCode.INVALID_STATE, "output is closed or draining")
        pump()
        val count = minOf(buffer.remaining(), pending.remaining()).let { it - it % channels }
        if (count == 0) return 0
        val end = buffer.limit()
        try {
            buffer.limit(buffer.position() + count)
            pending.put(buffer)
        } finally {
            buffer.limit(end)
        }
        try {
            pump()
        } catch (_: DacException) {
            return count
        }
        count
    }

    override val writableBytes: Int get() = synchronized(lock) {
        if (closed) return 0
        targetFailure?.let { throw it }
        if (draining) return 0
        pump()
        minOf(pending.remaining(), (targetCall { target.writableBytes } - pending.position()).coerceAtLeast(0))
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
        pending.clear()
        draining = false
        targetDrained = false
    }

    private fun pumpDrain() {
        pump()
        if (pending.position() == 0 && !targetDrained) {
            targetCall { target.drain() }
            targetDrained = true
        }
    }

    override fun drain() = synchronized(lock) {
        if (closed) throw DacException(DacErrorCode.INVALID_STATE, "output closed")
        while (pending.position() % wireFrame != 0) pending.put(DSD_IDLE)
        draining = true
        pumpDrain()
    }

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
        if (closed) 0 else target.latencyFrames + pending.position() / channels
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
