package dev.localaudio.player.data

import dev.localaudio.player.audio.AlacConfig
import dev.localaudio.player.audio.parseDff
import dev.localaudio.player.audio.parseDsf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Scan only bounded headers. No codec, USB session, artwork decode or audio read-ahead. */
internal class LosslessHeaders(
    private val file: FileChannel,
    private val base: Long,
    private val length: Long
) {
    constructor(file: FileChannel) : this(file, 0, file.size())

    init { require(base >= 0 && length > 0 && length <= file.size() - base) }
    private var remainingHeaders = 8192

    private fun read(offset: Long, count: Int): ByteBuffer {
        require(--remainingHeaders >= 0 && offset >= 0 && count in 1..64 && count <= length - offset)
        val bytes = ByteBuffer.allocate(count)
        while (bytes.hasRemaining()) require(file.read(bytes, base + offset + bytes.position()) > 0)
        bytes.flip()
        return bytes
    }

    private fun ByteBuffer.u16(i: Int) = getShort(i).toInt() and 65535
    private fun ByteBuffer.u32(i: Int) = getInt(i).toLong() and 0xffffffffL
    private fun ByteBuffer.tag(i: Int) = String(array(), i, 4, Charsets.US_ASCII)

    private fun tags(codec: String, rate: Int, bits: Int, channels: Int, samples: Long = 0): LocalAudioTags {
        require(rate >= 0 && channels in 0..256 && bits in 0..64)
        val duration = if (samples > 0 && rate > 0 && samples <= Long.MAX_VALUE / 1000)
            samples * 1000 / rate else 0L
        return LocalAudioTags(codec = codec, sampleRate = rate, bitDepth = bits,
            channels = channels, durationMs = duration)
    }

    fun dsd(dsf: Boolean): LocalAudioTags {
        val source = if (dsf) parseDsf(file, emptyList(), base, length)
            else parseDff(file, emptyList(), base, length)
        return source.use {
            tags(if (dsf) "DSF" else "DFF", it.dsdRate, 1, it.channels, it.totalByteFrames * 8)
        }
    }

    fun ape(): LocalAudioTags {
        val descriptor = read(0, 16).order(ByteOrder.LITTLE_ENDIAN)
        require(descriptor.tag(0) == "MAC ")
        // Older APE streams use a different header layout.
        if (descriptor.u16(4) < 3980) return LocalAudioTags(codec = "APE")
        val start = descriptor.u32(8)
        require(start >= 52 && descriptor.u32(12) in 24..(length - start))
        val h = read(start, 24).order(ByteOrder.LITTLE_ENDIAN)
        val blocks = h.u32(4)
        val last = h.u32(8)
        val frames = h.u32(12)
        require(blocks > 0 && last in 1..blocks && frames in 1..(Long.MAX_VALUE / blocks))
        return tags("APE", h.getInt(20), h.u16(16), h.u16(18), (frames - 1) * blocks + last)
    }

    fun wavPack(): LocalAudioTags {
        val h = read(0, 32).order(ByteOrder.LITTLE_ENDIAN)
        require(h.tag(0) == "wvpk" && h.u32(4) in 24..(length - 8))
        val flags = h.getInt(24)
        // DSD and custom rates require extended metadata. Never guess from the PCM table.
        if (flags < 0) return LocalAudioTags(codec = "WV")
        val index = (flags ushr 23) and 15
        val rate = intArrayOf(6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000,
            32000, 44100, 48000, 64000, 88200, 96000, 192000, 0)[index]
        val bits = ((flags and 3) + 1) * 8 - ((flags ushr 13) and 31)
        val channels = if ((flags and 0x1800) != 0x1800) 0
            else if (flags and 4 != 0 && flags and 0x40000000 == 0) 1 else 2
        val samples = if (h.get(11).toInt() == 0 && h.getInt(12) != -1) h.u32(12) else 0L
        return tags("WV", rate, bits, channels, samples)
    }

    // Track-local media time. Unknown duration must not hide a valid decoder configuration.
    private fun mediaDuration(body: Long, size: Long): Long {
        if (size < 24) return 0
        val mdhd = read(body, minOf(size, 36L).toInt())
        val version = mdhd.get(0).toInt()
        val ticks: Long
        val scale: Long
        when {
            version == 0 -> {
                scale = mdhd.u32(12)
                ticks = mdhd.u32(16)
                if (ticks == 0xffffffffL) return 0
            }
            version == 1 && size >= 36 -> {
                scale = mdhd.u32(20)
                ticks = mdhd.getLong(24)
            }
            else -> return 0
        }
        if (scale == 0L || ticks !in 1..(Long.MAX_VALUE / 1000)) return 0
        return ticks * 1000 / scale
    }

    // Follow only the audio sample description path. Never search an mdat payload for magic.
    fun mp4(): LocalAudioTags {
        val route = listOf("moov", "trak", "mdia", "minf", "stbl", "stsd", "alac", "alac")
        fun find(start: Long, end: Long, depth: Int): LocalAudioTags? {
            var pos = start
            var durationMs = 0L
            var audio: LocalAudioTags? = null
            while (end - pos >= 8) {
                val header = read(pos, 8)
                val size = header.u32(0)
                val headerSize = if (size == 1L) 16 else 8
                val bytes = when (size) {
                    0L -> end - pos
                    1L -> { require(end - pos >= 16); read(pos + 8, 8).getLong(0) }
                    else -> size
                }
                require(bytes in headerSize.toLong()..(end - pos))
                // minf and mdhd may appear in either order. Never borrow a video track's duration.
                if (depth == 3 && header.tag(4) == "mdhd") {
                    durationMs = mediaDuration(pos + headerSize, bytes - headerSize)
                }
                if (header.tag(4) == route[depth] && audio == null) {
                    val body = pos + headerSize
                    val stop = pos + bytes
                    if (depth == route.lastIndex) {
                        if (stop - body != 28L) return null
                        val config = read(body, 28)
                        val rate = config.getInt(24)
                        val channels = config.get(13).toInt() and 255
                        val bits = AlacConfig.bitDepth(config, rate, channels)
                        if (rate <= 0 || channels == 0 || bits !in setOf(16, 20, 24, 32)) return null
                        return tags("ALAC", rate, bits, channels)
                    }
                    val skip = when (depth) {
                        5 -> 8 // stsd version, flags, entry count
                        6 -> {
                            if (stop - body < 28) return null
                            when (read(body, 10).u16(8)) {
                                0 -> 28
                                1 -> 44
                                2 -> 64
                                else -> return null
                            }
                        }
                        else -> 0
                    }
                    if (skip <= stop - body) find(body + skip, stop, depth + 1)?.let {
                        if (depth != 3) return it
                        audio = it
                    }
                }
                if (audio != null && durationMs > 0) break
                pos += bytes
            }
            return audio?.copy(durationMs = durationMs)
        }
        return find(0, length, 0) ?: LocalAudioTags(codec = "MP4")
    }
}
