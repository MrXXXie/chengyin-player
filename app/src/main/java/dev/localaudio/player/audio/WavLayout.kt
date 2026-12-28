package dev.localaudio.player.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Keep file stride separate from DAC precision for WAVE_FORMAT_EXTENSIBLE. */
internal data class WavLayout(
    val channels: Int,
    val rate: Int,
    val bits: Int,
    val containerBits: Int,
    val floating: Boolean
) {
    val frameBytes get() = channels * (containerBits / 8)
    val leftAligned32 get() = containerBits == 32 && bits < 32

    fun audioLength(declared: Long, available: Long): Long {
        val bytes = if (declared == 0xffffffffL) available else declared
        require(bytes > 0 && bytes <= available) { "WAV 数据为空或已截断" }
        require(bytes % frameBytes == 0L) { "WAV 数据包含不完整帧" }
        return bytes
    }

    fun checkPadding(raw: ByteBuffer, start: Int, length: Int) {
        if (!leftAligned32) return
        val mask = (1 shl (32 - bits)) - 1
        for (off in start until start + length step 4) {
            require(raw.getInt(off) and mask == 0) { "WAV 填充位非零，已拒绝丢弃有效数据" }
        }
    }

    companion object {
        // KSDATAFORMAT_SUBTYPE_PCM and IEEE_FLOAT differ only in Data1.
        private val guidTail = byteArrayOf(0, 0, 16, 0, -128, 0, 0, -86, 0, 56, -101, 113)

        fun largeDataBytes(ds64: ByteArray): Long {
            require(ds64.size >= 28) { "ds64 不完整" }
            val b = ByteBuffer.wrap(ds64).order(ByteOrder.LITTLE_ENDIAN)
            val riff = b.getLong(0)
            val data = b.getLong(8)
            require(data > 0 && data < riff && b.getInt(24) in 0..((ds64.size - 28) / 12)) {
                "ds64 数据长度异常"
            }
            return data
        }

        fun parse(bytes: ByteArray): WavLayout {
            require(bytes.size >= 16) { "WAV 格式块不完整" }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun word(offset: Int) = buffer.getShort(offset).toInt() and 0xffff
            var tag = word(0)
            val channels = word(2)
            val rate = buffer.getInt(4)
            val container = word(14)
            var valid = container
            if (tag == 0xfffe) {
                require(bytes.size >= 40 && word(16) in 22..(bytes.size - 18)) { "WAV 扩展格式块不完整" }
                require(bytes.copyOfRange(28, 40).contentEquals(guidTail)) { "不支持的 WAV 子格式" }
                tag = buffer.getInt(24)
                valid = word(18).takeUnless { it == 0 } ?: container
            }
            require(tag == 1 || tag == 3) { "WAV 仅支持 PCM 或 IEEE 浮点" }
            require(rate > 0 && channels > 0) { "WAV 采样率或声道数无效" }
            require(container in listOf(16, 24, 32) && valid in listOf(16, 24, 32) &&
                valid <= container && (valid == container || container == 32)) {
                "不支持的 WAV 有效位深 $valid / 容器 $container bit"
            }
            require(tag != 3 || valid == 32) { "WAV 浮点仅支持 32-bit" }
            val result = WavLayout(channels, rate, valid, container, tag == 3)
            require(word(12) == result.frameBytes) { "WAV 块对齐与声道、容器位宽不一致" }
            return result
        }
    }
}

/** Apple Lossless config is 24 bytes, optionally enclosed in an alac full box. */
internal object AlacConfig {
    fun bitDepth(data: ByteBuffer, rate: Int, channels: Int): Int {
        val b = data.slice().order(ByteOrder.BIG_ENDIAN)
        val offset = when (b.remaining()) {
            24 -> 0
            36 -> if (b.getInt(0) == 36 && b.getInt(4) == 0x616c6163) 12 else return 0
            else -> return 0
        }
        check(b.getInt(offset + 20) == rate && (b.get(offset + 9).toInt() and 255) == channels) {
            "ALAC 配置与音轨规格不一致"
        }
        return b.get(offset + 5).toInt() and 255
    }
}
