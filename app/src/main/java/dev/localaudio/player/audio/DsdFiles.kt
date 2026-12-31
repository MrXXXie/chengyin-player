package dev.localaudio.player.audio

import java.io.Closeable
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal interface DsdSource : Closeable {
    val dsdRate: Int
    val channels: Int
    val totalByteFrames: Long
    val description: String
    /** Writes chronological interleaved DSD bytes (oldest bit in bit 7) for up to [maxByteFrames] 8-bit-per-channel frames. */
    fun read(out: ByteBuffer, maxByteFrames: Int): Int
    /** Positions at a DSD byte-frame (one byte per channel = 8 DSD bits per channel). */
    fun seekToByteFrame(frame: Long): Boolean
}

private fun dsdRateName(rate: Int): String = when (rate) {
    2822400 -> "DSD64"
    5644800 -> "DSD128"
    11289600 -> "DSD256"
    22579200 -> "DSD512"
    else -> "${rate}Hz"
}

private val DSD_BIT_REVERSE: ByteArray = ByteArray(256) { i ->
    var v = i and 0xFF
    var r = 0
    for (b in 0 until 8) {
        r = (r shl 1) or (v and 1)
        v = v shr 1
    }
    r.toByte()
}

private fun dsdLe64(b: ByteArray, o: Int): Long =
    (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
        ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24) or
        ((b[o + 4].toLong() and 0xFF) shl 32) or ((b[o + 5].toLong() and 0xFF) shl 40) or
        ((b[o + 6].toLong() and 0xFF) shl 48) or ((b[o + 7].toLong() and 0xFF) shl 56)

private fun dsdLe32(b: ByteArray, o: Int): Int =
    (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
        ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

private fun dsdBe64(b: ByteArray, o: Int): Long =
    ((b[o].toLong() and 0xFF) shl 56) or ((b[o + 1].toLong() and 0xFF) shl 48) or
        ((b[o + 2].toLong() and 0xFF) shl 40) or ((b[o + 3].toLong() and 0xFF) shl 32) or
        ((b[o + 4].toLong() and 0xFF) shl 24) or ((b[o + 5].toLong() and 0xFF) shl 16) or
        ((b[o + 6].toLong() and 0xFF) shl 8) or (b[o + 7].toLong() and 0xFF)

private fun dsdBe32(b: ByteArray, o: Int): Int =
    ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
        ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

private fun dsdBe16(b: ByteArray, o: Int): Int =
    ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

internal fun dsdReadFullyAt(ch: FileChannel, pos: Long, dst: ByteArray, off: Int, len: Int) {
    val bb = ByteBuffer.wrap(dst, off, len)
    var p = pos
    while (bb.hasRemaining()) {
        val n = ch.read(bb, p)
        if (n <= 0) throw EOFException("DSD 文件读取越界")
        p += n
    }
}

private class DsfSource(
    private val channel: FileChannel,
    private val closeables: List<Closeable>,
    private val baseOffset: Long,
    private val dataStart: Long,
    private val dataSize: Long,
    private val blockSize: Int,
    private val reverseBits: Boolean,
    override val channels: Int,
    override val dsdRate: Int,
    override val totalByteFrames: Long
) : DsdSource {
    private var pos = 0L
    // One contiguous planar group (or several for small blocks). A seek inside
    // the window reuses it. Memory is bounded by the validated DSF block size.
    private val groupBytes = blockSize * channels
    private val groups = maxOf(1, 65536 / groupBytes)
    // Metadata scans never call read(). Only the single decoding worker needs these buffers.
    private val planar by lazy(LazyThreadSafetyMode.NONE) { ByteArray(groups * groupBytes) }
    private val window by lazy(LazyThreadSafetyMode.NONE) { ByteBuffer.wrap(planar) }
    private val interleaved by lazy(LazyThreadSafetyMode.NONE) { ByteArray(8192 * channels) }
    private var firstBlock = -1L
    private var cachedBlocks = 0
    override val description = "DSF ${dsdRateName(dsdRate)}（${dsdRate}Hz · 源 1 bit）"

    private fun refill(block: Long) {
        val remaining = (totalByteFrames - 1) / blockSize + 1 - block
        val count = minOf(groups.toLong(), remaining).toInt()
        window.clear()
        // A writer may omit padding after the last channel only. Never let
        // the read extend into metadata or reuse uninitialized samples.
        window.limit(minOf(count.toLong() * groupBytes, dataSize - block * groupBytes).toInt())
        val offset = baseOffset + dataStart + block * groupBytes
        while (window.hasRemaining()) {
            if (channel.read(window, offset + window.position()) <= 0) throw EOFException("DSF 块读取不完整")
        }
        firstBlock = block
        cachedBlocks = count
    }

    override fun read(out: ByteBuffer, maxByteFrames: Int): Int {
        if (pos >= totalByteFrames) return -1
        val frames = minOf(maxByteFrames, out.remaining() / channels, 8192)
            .toLong().coerceAtMost(totalByteFrames - pos).toInt()
        if (frames <= 0) return 0
        val planar = this.planar
        val interleaved = this.interleaved
        var done = 0
        while (done < frames) {
            val block = pos / blockSize
            if (block < firstBlock || block >= firstBlock + cachedBlocks) refill(block)
            val offset = (pos % blockSize).toInt()
            val n = minOf(frames - done, blockSize - offset)
            for (c in 0 until channels) {
                val from = (block - firstBlock).toInt() * groupBytes + c * blockSize + offset
                var to = done * channels + c
                for (i in from until from + n) {
                    val byte = planar[i]
                    interleaved[to] = if (reverseBits) DSD_BIT_REVERSE[byte.toInt() and 255] else byte
                    to += channels
                }
            }
            done += n
            pos += n
        }
        out.put(interleaved, 0, frames * channels)
        return frames * channels
    }

    override fun seekToByteFrame(frame: Long): Boolean {
        if (frame < 0 || frame > totalByteFrames) return false
        pos = frame
        return true
    }

    override fun close() {
        closeables.forEach { runCatching { it.close() } }
    }
}

private class DffSource(
    private val channel: FileChannel,
    private val closeables: List<Closeable>,
    private val baseOffset: Long,
    private val dataStart: Long,
    override val channels: Int,
    override val dsdRate: Int,
    override val totalByteFrames: Long
) : DsdSource {
    private var pos = 0L
    override val description: String =
        "DFF ${dsdRateName(dsdRate)}（${dsdRate}Hz · 源 1 bit）"

    override fun read(out: ByteBuffer, maxByteFrames: Int): Int {
        if (pos >= totalByteFrames) return -1
        val frames = minOf(
            maxByteFrames.toLong(),
            totalByteFrames - pos,
            (out.remaining() / channels).toLong()
        ).toInt()
        if (frames <= 0) return 0
        val len = frames * channels
        val p0 = out.position()
        val oldLimit = out.limit()
        out.limit(p0 + len)
        var filePos = baseOffset + dataStart + pos * channels
        try {
            while (out.position() < p0 + len) {
                val n = channel.read(out, filePos)
                if (n <= 0) throw EOFException("DFF 数据提前结束")
                filePos += n
            }
        } finally {
            out.limit(oldLimit)
        }
        pos += frames
        return len
    }

    override fun seekToByteFrame(frame: Long): Boolean {
        if (frame < 0 || frame > totalByteFrames) return false
        pos = frame
        return true
    }

    override fun close() {
        closeables.forEach { runCatching { it.close() } }
    }
}

internal fun parseDsf(ch: FileChannel, closeables: List<Closeable>, base: Long, fileLen: Long): DsdSource {
    require(fileLen >= 28) { "DSF 头截断" }
    val header=ByteArray(28)
    dsdReadFullyAt(ch,base,header,0,28)
    require(String(header,0,4,Charsets.US_ASCII)=="DSD " &&
        dsdLe64(header,4)==28L && dsdLe64(header,12) in 28L..fileLen) { "DSF 头或文件长度异常" }
    var off = 28L
    var channels = 0
    var dsdRate = 0
    var blockSize = 0
    var sampleCount = 0L
    var inferredDataSize = false
    var fmtSeen = false
    var reverseBits = true
    var dataStart = -1L
    var dataSize = 0L
    val hdr = ByteArray(12)
    var chunks = 0
    while (off <= fileLen - 12) {
        require(++chunks <= 65536) { "DSD 容器块数超限" }
        dsdReadFullyAt(ch, base + off, hdr, 0, 12)
        val id = String(hdr, 0, 4, Charsets.US_ASCII)
        val sizeField = dsdLe64(hdr, 4)
        val declaredEnd = dsdLe64(header, 12)
        val csize = if (id == "data" && (sizeField == 0L || sizeField == 12L) &&
            declaredEnd < fileLen && declaredEnd > off + 12L) declaredEnd - off else sizeField
        if (sizeField != csize) inferredDataSize = true
        if (csize < 12 || csize > fileLen - off) throw IllegalStateException("DSF chunk 长度异常")
        val payloadLen = csize - 12
        val payload = off + 12
        when (id) {
            "fmt " -> {
                if (payloadLen < 40 || payloadLen > 1024) throw IllegalStateException("DSF fmt chunk 异常")
                val f = ByteArray(payloadLen.toInt())
                dsdReadFullyAt(ch, base + payload, f, 0, f.size)
                val formatVersion = dsdLe32(f, 0)
                val formatId = dsdLe32(f, 4)
                val chCount = dsdLe32(f, 12)
                val rate = dsdLe32(f, 16)
                val bits = dsdLe32(f, 20)
                val samples = dsdLe64(f, 24)
                val bs = dsdLe32(f, 32)
                if (formatVersion != 1) throw IllegalStateException("DSF 版本 $formatVersion 不支持")
                if (formatId != 0) throw IllegalStateException("DSF 编码 $formatId 不支持（仅 DSD raw）")
                if (bits != 1 && bits != 8) throw IllegalStateException("DSF 位深 $bits 异常")
                if (chCount !in 1..8 || rate <= 0 || rate % 16 != 0 || bs !in 1..1048576 || samples <= 0 || samples % 8L != 0L) {
                    throw IllegalStateException("DSF 参数非法：ch=$chCount rate=$rate block=$bs")
                }
                reverseBits = bits == 1
                channels = chCount
                dsdRate = rate
                blockSize = bs
                sampleCount = samples
                fmtSeen = true
                off += csize
            }
            "data" -> {
                dataStart = payload
                val avail = (fileLen - payload).coerceAtLeast(0L)
                dataSize = minOf(if (payloadLen > 0) payloadLen else avail, avail)
                break
            }
            else -> off += csize
        }
    }
    if (!fmtSeen || dataStart < 0) throw IllegalStateException("DSF 缺少 fmt/data 块")
    val blockBytes = blockSize.toLong() * channels
    val declared = dsdLe64(header, 12)
    if (declared != fileLen) {
        // A missing pointer is safe only when the audio boundary independently matches.
        val pointer = dsdLe64(header, 20)
        require(declared == dataStart + dataSize && (pointer == 0L || pointer == declared) &&
            fileLen - declared >= 10) { "DSF 声明长度与数据区不一致" }
        dsdReadFullyAt(ch, base + declared, hdr, 0, 10)
        require(String(hdr, 0, 3, Charsets.US_ASCII) == "ID3") { "DSF 尾部不是标签" }
        if (pointer == 0L || inferredDataSize) {
            require(hdr[3].toInt() in 2..4) { "DSF 尾部标签版本异常" }
            var tagLength = 0L
            for (pos in 6..9) {
                require(hdr[pos] >= 0) { "DSF 标签长度无效" }
                tagLength = (tagLength shl 7) + hdr[pos].toLong()
            }
            val footer = if (hdr[3].toInt() == 4 && (hdr[5].toInt() and 16) != 0) 10 else 0
            require(tagLength + footer == fileLen - declared - 10L) { "DSF 标签边界不确定" }
        }
    }
    val byteFrames = sampleCount / 8
    val lastGroup = (byteFrames - 1) / blockSize
    val lastStride = (channels - 1L) * blockSize + (byteFrames - 1) % blockSize + 1
    require(lastGroup <= dataSize / blockBytes &&
        dataSize - lastGroup * blockBytes >= lastStride) { "DSF 数据块截断" }
    if (byteFrames <= 0) throw IllegalStateException("DSF 没有可播放的 DSD 数据")
    return DsfSource(ch, closeables, base, dataStart, dataSize, blockSize, reverseBits, channels, dsdRate, byteFrames)
}

internal fun parseDff(ch: FileChannel, closeables: List<Closeable>, base: Long, fileLen: Long): DsdSource {
    require(fileLen >= 16) { "DFF 头截断" }
    val form=ByteArray(16)
    dsdReadFullyAt(ch,base,form,0,16)
    require(String(form,0,4,Charsets.US_ASCII)=="FRM8" &&
        String(form,12,4,Charsets.US_ASCII)=="DSD " && dsdBe64(form,4)==fileLen-12) {
        "DFF 容器类型错误或文件截断"
    }
    var off = 16L
    var channels = 0
    var dsdRate = 0
    var compression = ""
    var dataStart = -1L
    var dataSize = 0L
    val hdr = ByteArray(12)
    var chunks = 0
    while (off <= fileLen - 12) {
        require(++chunks <= 65536) { "DSD 容器块数超限" }
        dsdReadFullyAt(ch, base + off, hdr, 0, 12)
        val id = String(hdr, 0, 4, Charsets.US_ASCII)
        val size = dsdBe64(hdr, 4)
        if (size < 0 || size > fileLen - off - 12) throw IllegalStateException("DFF chunk 长度异常")
        val payload = off + 12
        when (id) {
            "DST " -> error("DST 压缩暂不支持")
            "PROP" -> {
                require(size>=4)
                val p4 = ByteArray(4)
                dsdReadFullyAt(ch, base + payload, p4, 0, 4)
                if (String(p4, Charsets.US_ASCII) != "SND ") throw IllegalStateException("DFF PROP 非 SND")
                var sub = payload + 4
                val subEnd = (payload + size).coerceAtMost(fileLen)
                while (sub + 12 <= subEnd) {
                    require(++chunks <= 65536) { "DFF 子块数超限" }
                    val sh = ByteArray(12)
                    dsdReadFullyAt(ch, base + sub, sh, 0, 12)
                    val sid = String(sh, 0, 4, Charsets.US_ASCII)
                    val ssize = dsdBe64(sh, 4)
                    val sp = sub + 12
                    if (ssize < 0 || ssize > subEnd - sp) throw IllegalStateException("DFF 子块越界")
                    when (sid) {
                        "FS  " -> {
                            if (ssize < 4) throw IllegalStateException("DFF FS 块异常")
                            val b = ByteArray(4)
                            dsdReadFullyAt(ch, base + sp, b, 0, 4)
                            dsdRate = dsdBe32(b, 0)
                        }
                        "CHNL" -> {
                            if (ssize < 2) throw IllegalStateException("DFF CHNL 块异常")
                            val b = ByteArray(2)
                            dsdReadFullyAt(ch, base + sp, b, 0, 2)
                            channels = dsdBe16(b, 0)
                        }
                        "CMPR" -> {
                            if (ssize < 4) throw IllegalStateException("DFF CMPR 块异常")
                            val b = ByteArray(4)
                            dsdReadFullyAt(ch, base + sp, b, 0, 4)
                            compression = String(b, Charsets.US_ASCII)
                        }
                    }
                    sub += 12 + ssize + (ssize and 1L)
                }
                off += 12 + size + (size and 1L)
            }
            "DSD " -> {
                dataStart = payload
                val avail = (fileLen - payload).coerceAtLeast(0L)
                dataSize = minOf(size, avail)
                break
            }
            else -> off += 12 + size + (size and 1L)
        }
    }
    if (channels !in 1..8 || dsdRate <= 0 || dsdRate % 16 != 0) {
        throw IllegalStateException("DFF 参数非法：ch=$channels rate=$dsdRate")
    }
    if (compression != "DSD ") {
        throw IllegalStateException("DFF 压缩格式 ${compression.trim()} 暂不支持（仅 DSD raw）")
    }
    if (dataStart < 0) throw IllegalStateException("DFF 缺少 DSD 数据块")
    require(dataSize % channels == 0L) { "DFF 末尾非完整声道帧" }
    val byteFrames = dataSize / channels
    if (byteFrames <= 0) throw IllegalStateException("DFF 没有可播放数据")
    return DffSource(ch, closeables, base, dataStart, channels, dsdRate, byteFrames)
}
