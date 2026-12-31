package dev.localaudio.player.audio

import java.nio.ByteBuffer

/** In-memory permission for the current USB attachment only; app restarts start read-only. */
internal class AttachedConsent {
    data class Ticket(val key: String, val generation: Long)
    private var attachment: String? = null
    private var generation = 0L
    @Synchronized fun ticket(key: String) = Ticket(key, generation)
    @Synchronized fun grant(ticket: Ticket): Boolean {
        if (ticket.generation != generation || ticket.key.isBlank()) return false
        generation++
        attachment = ticket.key
        return true
    }
    @Synchronized fun allows(key: String): Boolean = attachment == key
    fun <T> open(key: String, action: () -> T): T {
        check(allows(key)) { "只读保护生效：请在声音输出中允许本次连接的硬件音量保护，再开始播放。" }
        return action()
    }
    @Synchronized fun revoke(key: String) {
        generation++ // Also invalidate any still-visible confirmation, even before its first grant.
        if (attachment == key) attachment = null
    }
    @Synchronized fun revokeAll() { generation++; attachment = null }
}

/** Values below describe the opened stream, not what comes out of the DAC. */
internal fun exactExclusive(rate: Int, channels: Int, format: Int, device: Int,
    actualRate: Int, actualChannels: Int, actualFormat: Int, actualDevice: Int, sharing: Int): Boolean =
    rate > 0 && channels in 1..2 && format in 0..3 && sharing == 0 && actualRate == rate &&
        actualChannels == channels && actualFormat == format && actualDevice > 0 &&
        (device <= 0 || actualDevice == device)

/** PCM contract: the original position advances by exactly the confirmed complete frames.
 * A short/zero write retains the tail for Media3. An access-unit count is never a byte count.
 */
internal class PcmWindowWriter(private val frameBytes: Int) {
    init { require(frameBytes in 1..8) }
    private var scratch: ByteBuffer? = null
    inline fun writeFrames(source: ByteBuffer, write: (ByteBuffer, Int, Int) -> Int): Boolean {
        val remaining = source.remaining()
        if (remaining == 0) return true
        require(remaining % frameBytes == 0) { "PCM 数据未按帧对齐" }
        val size = minOf(remaining, (65536 / frameBytes) * frameBytes)
        val buffer: ByteBuffer
        val offset: Int
        if (source.isDirect) {
            buffer = source; offset = source.position()
        } else {
            val staging = scratch?.takeIf { it.capacity() >= size } ?: ByteBuffer.allocateDirect(size).also { scratch = it }
            val sourceView = source.duplicate()
            sourceView.limit(sourceView.position() + size)
            staging.clear()
            staging.put(sourceView)
            staging.flip()
            buffer = staging; offset = 0
        }
        val frames = write(buffer, offset, size)
        require(frames in 0..size / frameBytes) { "底层写入帧数无效" }
        source.position(source.position() + frames * frameBytes)
        return !source.hasRemaining()
    }
}
