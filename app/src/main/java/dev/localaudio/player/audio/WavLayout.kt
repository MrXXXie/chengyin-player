package dev.localaudio.player.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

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

    fun audioLength(declared: Long, available: Long, allowUnknown: Boolean = true): Long {
        val bytes = if (allowUnknown && declared == 0xffffffffL) available else declared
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

/** ALACSpecificConfig, FullBox payload (version + flags), or the complete alac atom. */
internal object AlacConfig {
    fun bitDepth(data: ByteBuffer, rate: Int, channels: Int): Int {
        val b = data.slice().order(ByteOrder.BIG_ENDIAN)
        val offset = when (b.remaining()) {
            24 -> 0
            28 -> if (b.getInt(0) == 0) 4 else return 0
            36 -> if (b.getInt(0) == 36 && b.getInt(4) == 0x616c6163 && b.getInt(8) == 0) 12 else return 0
            else -> return 0
        }
        check(b.getInt(offset + 20) == rate && (b.get(offset + 9).toInt() and 255) == channels) {
            "ALAC 配置与音轨规格不一致"
        }
        return b.get(offset + 5).toInt() and 255
    }
}

/** Offsets are relative to the provider's declared asset, not the backing file. */
internal data class WavContainer(val pcm: WavLayout, val dataOffset: Long, val dataBytes: Long) {
    val durationMs: Long get() {
        val frames = dataBytes / pcm.frameBytes
        return frames / pcm.rate * 1000 + frames % pcm.rate * 1000 / pcm.rate
    }

    companion object {
        /** With no metadata consumer, stop at the first data chunk without walking the payload. */
        fun parse(channel: FileChannel, base: Long, length: Long,
                  metadata: ((String, ByteArray) -> Unit)? = null): WavContainer {
            require(base >= 0 && length >= 12 && length <= channel.size() - base) { "WAV 文件范围异常" }
            var limit = length
            fun read(at: Long, size: Int): ByteBuffer {
                require(at >= 0 && size >= 0 && size <= limit - at) { "WAV 块越界" }
                val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
                while (b.hasRemaining()) {
                    if (channel.read(b, base + at + b.position()) <= 0) throw java.io.EOFException("WAV 已截断")
                }
                b.flip()
                return b
            }
            fun ByteBuffer.tag(at: Int) = String(array(), at, 4, Charsets.US_ASCII)
            fun ByteBuffer.uint(at: Int) = getInt(at).toLong() and 0xffffffffL
            val header = read(0, 12)
            val large = header.tag(0) in setOf("RF64", "BW64")
            require((large || header.tag(0) == "RIFF") && header.tag(8) == "WAVE") { "WAV 文件头无效" }
            val declared = header.uint(4)
            // Some RIFF writers count the 8-byte header. Never extend the provider's asset.
            val oversizedRiff = !large && declared != 0xffffffffL && declared > length - 8
            if (!large && declared != 0xffffffffL && declared != 0L) {
                require(declared in 4L..length) { "RIFF 容器长度异常" }
                limit = minOf(length, declared + 8)
            }
            var offset = 12L
            var layout: WavLayout? = null
            var data64: Long? = null
            var result: WavContainer? = null
            var tagBudget = 12L * 1024 * 1024
            var chunks = 0
            while (offset < limit) {
                // Once playback has a complete segment, trailing metadata is optional.
                if (result != null && (limit - offset < 8 || chunks >= 65536)) break
                require(++chunks <= 65536) { "WAV 块数超过安全上限" }
                val h = read(offset, 8)
                val id = h.tag(0)
                offset += 8
                var size = h.uint(4)
                if (result != null && (size > limit - offset || id == "data" || id == "fmt " || id == "ds64")) break
                if (id == "data") {
                    val format = requireNotNull(layout) { "WAV 缺少格式块" }
                    if (large) {
                        val actual = requireNotNull(data64) { "RF64/BW64 缺失 ds64" }
                        require(size == 0xffffffffL || size == actual) { "WAV 数据长度冲突" }
                        size = actual
                    }
                    require(!oversizedRiff || size != 0xffffffffL) { "RIFF 长度异常且数据长度未知" }
                    size = format.audioLength(size, limit - offset, allowUnknown = !large)
                    result = WavContainer(format, offset, size)
                    if (metadata == null) return result
                }
                require(size <= limit - offset) { "WAV 块已截断" }
                when (id) {
                    "ds64" -> {
                        require(large && data64 == null && size in 28L..65536L) { "ds64 块异常" }
                        val body = read(offset, size.toInt())
                        data64 = WavLayout.largeDataBytes(body.array())
                        val riff = body.getLong(0)
                        require(riff in (offset + size - 8)..(length - 8)) { "ds64 容器长度异常" }
                        limit = riff + 8
                    }
                    "fmt " -> {
                        require(layout == null && size in 16L..65553L) { "WAV 格式块异常或重复" }
                        layout = WavLayout.parse(read(offset, size.toInt()).array())
                    }
                    "LIST", "id3 ", "ID3 " -> {
                        val max = (if (id == "LIST") 4L else 8L) * 1024 * 1024
                        if (metadata != null && size in 1..minOf(max, tagBudget)) {
                            metadata(id, read(offset, size.toInt()).array())
                            tagBudget -= size
                        }
                    }
                }
                offset += size
                if (offset < limit) offset += size and 1L
            }
            return requireNotNull(result) { "WAV 缺少音频数据" }
        }
    }
}
