package dev.localaudio.player.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** A bounded view of a single uncompressed AIFF/AIFC sound chunk. */
internal data class AiffLayout(
    val pcm: WavLayout, val dataOffset: Long, val frames: Long, val bigEndian: Boolean
) {
    val dataBytes get() = frames * pcm.frameBytes
    val durationMs get() = frames * 1000L / pcm.rate

    companion object {
        private fun ByteBuffer.uint(at: Int) = getInt(at).toLong() and 0xffffffffL

        // 80-bit extended positive integer, with an explicit leading significand bit.
        private fun rate(b: ByteBuffer): Int {
            val exponent = (b.getShort(8).toInt() and 0xffff) - 16383
            val mantissa = b.getLong(10)
            require(exponent in 0..30 && mantissa < 0L) { "AIFF 采样率无效" }
            val shift = 63 - exponent
            val value = mantissa ushr shift
            require((value shl shift) == mantissa && value <= 1536000L) { "AIFF 不支持此采样率" }
            return value.toInt()
        }

        fun parse(channel: FileChannel, base: Long, length: Long): AiffLayout {
            require(base >= 0 && length >= 12 && base <= Long.MAX_VALUE - length)
            val buf = ByteBuffer.allocate(22).order(ByteOrder.BIG_ENDIAN)
            fun read(at: Long, count: Int): ByteBuffer {
                require(at >= 0 && at <= length - count) { "AIFF 块越界" }
                buf.clear()
                buf.limit(count)
                while (buf.hasRemaining()) {
                    require(channel.read(buf, base + at + buf.position()) > 0) { "AIFF 已截断" }
                }
                buf.flip()
                return buf
            }
            read(0, 12)
            val aifc = buf.getInt(8) == 0x41494643
            require(buf.getInt(0) == 0x464f524d && (aifc || buf.getInt(8) == 0x41494646)) {
                "不是 AIFF 或 AIFC 容器"
            }
            val end = 8 + buf.uint(4)
            require(end in 12L..length) { "AIFF FORM 长度异常" }
            var cursor = 12L
            var chunks = 0
            var format: WavLayout? = null
            var frames = 0L
            var data = -1L
            var bytes = 0L
            var bigEndian = true
            while (cursor < end) {
                require(++chunks <= 4096 && end - cursor >= 8) { "AIFF 块目录异常" }
                read(cursor, 8)
                val tag = buf.getInt(0)
                val size = buf.uint(4)
                val start = cursor + 8
                cursor = start + size + (size and 1L)
                require(cursor <= end) { "AIFF 数据块越界" }
                when (tag) {
                    0x434f4d4d -> { // COMM
                        val needed = if (aifc) 22 else 18
                        require(format == null && size >= needed) { "AIFF COMM 重复或不完整" }
                        read(start, needed)
                        val channels = buf.getShort(0).toInt()
                        frames = buf.uint(2)
                        val bits = buf.getShort(6).toInt()
                        require(channels in 1..8 && frames > 0 && bits in setOf(16, 24, 32)) {
                            "AIFF 声道、帧数或位深不支持"
                        }
                        if (aifc) bigEndian = when (buf.getInt(18)) {
                            0x4e4f4e45, 0x74776f73 -> true // NONE, twos
                            0x696e3234 -> { require(bits == 24) { "in24 位宽不符" }; true }
                            0x696e3332 -> { require(bits == 32) { "in32 位宽不符" }; true }
                            0x736f7774 -> false // sowt
                            else -> error("AIFC 仅支持整数 PCM，已拒绝按原始采样读取压缩数据")
                        }
                        format = WavLayout(channels, rate(buf), bits, bits, false)
                    }
                    0x53534e44 -> { // SSND
                        require(data < 0 && size >= 8) { "AIFF SSND 重复或不完整" }
                        val offset = read(start, 8).uint(0)
                        require(offset <= size - 8) { "AIFF SSND 起点越界" }
                        data = start + 8 + offset
                        bytes = size - 8 - offset
                    }
                }
            }
            val layout = AiffLayout(requireNotNull(format) { "AIFF 缺少 COMM" }, data, frames, bigEndian)
            require(data >= 0 && layout.dataBytes <= bytes) { "AIFF 音频数据不完整" }
            return layout
        }
    }
}
