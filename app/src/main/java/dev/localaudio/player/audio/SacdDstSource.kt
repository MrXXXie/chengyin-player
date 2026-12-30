package dev.localaudio.player.audio

import java.io.Closeable
import java.nio.ByteBuffer

/** Only two-channel DSD64 at 75 frames/s. The decoder must return chronological
 * interleaved raw DSD, never decimated or floating-point output. */
internal class SacdDstSource(
    private val packets: SacdImage.DstPackets,
    frameCount: Int,
    private val resources: List<Closeable>
) : DsdSource {
    override val dsdRate = 2822400
    override val channels = 2
    override val totalByteFrames = frameCount * 4704L
    override val description = "SACD DST · 无损解压至双声道 DSD64"
    private val encoded = ByteArray(65536)
    private val decoded = ByteArray(9408)
    private var at = 0L
    private var loaded = false
    private var handle: Long

    init {
        check(LosslessNative.available) { "此构建缺少 DST 解码库，请使用完整音频版" }
        handle = LosslessNative.openDst()
        check(handle != 0L) { "DST 解码器未确认原始 DSD 输出" }
    }

    override fun read(out: ByteBuffer, maxByteFrames: Int): Int {
        check(handle != 0L)
        if (at == totalByteFrames) return -1
        val offset = (at % 4704L).toInt()
        val frames = minOf(maxByteFrames, out.remaining() / 2, 4704 - offset)
        if (frames <= 0) return 0
        if (!loaded) {
            val n = packets.next(encoded)
            check(LosslessNative.decodeDst(handle, encoded, n, decoded)) {
                "DST 第 ${at / 4704 + 1} 帧解压异常，已停止输出"
            }
            loaded = true
        }
        out.put(decoded, offset * 2, frames * 2)
        at += frames
        if (offset + frames == 4704) loaded = false
        return frames * 2
    }

    override fun seekToByteFrame(frame: Long): Boolean = seek(frame) { false }

    fun seek(frame: Long, cancelled: () -> Boolean): Boolean {
        if (frame !in 0..totalByteFrames || handle == 0L) return false
        if (!packets.position((frame / 4704).toInt(), cancelled)) return false
        loaded = false
        at = frame
        return true
    }

    override fun close() {
        if (handle == 0L) return
        LosslessNative.release(handle)
        handle = 0L
        resources.forEach { runCatching { it.close() } }
    }
}
