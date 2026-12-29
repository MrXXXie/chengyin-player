package dev.localaudio.player.audio

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.io.EOFException
import java.nio.charset.Charset
import java.util.Locale

/**
 * Reads an unencrypted SACD ISO (2048-byte logical sectors) with a narrow, fail-closed subset:
 * stereo area (TWOCHTOC) carrying DSD or DST.
 *
 * - Parses Master TOC at LSN 510, stereo area pointer at offset 0x40, multi-channel pointer at
 *   offset 0x48, then the area TOC, SACDTRL1 (LSNs/sector lengths) and SACDTRL2 (frame
 *   start/length time codes).
 * - Track payload is read streaming sector-by-sector; a track may start or end in the middle of
 *   a 1/75 s frame block, so no whole-block alignment is required. The payload volume is capped
 *   at the track's TRL2 frame count when present.
 * - DST is returned as complete encoded packets, never passed to the raw reader.
 */
internal class SacdImage(private val channel: FileChannel, private val base: Long, length: Long) {
    companion object {
        /** Only an absent signature is a non-disc. Provider I/O failures must propagate. */
        fun hasMasterToc(channel: FileChannel, base: Long, length: Long): Boolean {
            val offset = 510L * 2048
            require(base >= 0 && length >= 0 && length <= channel.size() - base) { "ISO 范围无效" }
            if (length < offset + 8) return false
            val tag = ByteBuffer.allocate(8)
            while (tag.hasRemaining()) {
                if (channel.read(tag, base + offset + tag.position()) <= 0) throw EOFException("ISO 读取中断")
            }
            return String(tag.array(), Charsets.US_ASCII) == "SACDMTOC"
        }
    }

    data class Track(
        val start: Int,
        val sectors: Int,
        val startFrame: Int = 0,
        val lengthFrames: Int = 0,
        val payloadPerSector: Int = 2016,
        val dst: Boolean = false,
    ) {
        val durationMs: Long
            get() = if (lengthFrames > 0) lengthFrames * 1000L / 75L
            else sectors.toLong() * payloadPerSector * 1000L / 705600L
    }

    private val block = ByteBuffer.allocate(2048)
    private val limit = (length / 2048L).toInt()
    private var payload = ByteArray(2048)
    private var payloadLen = 0

    init {
        require(base >= 0 && length >= 2048L && length <= channel.size() - base) { "SACD ISO 长度异常" }
    }

    private fun sector(number: Int): ByteBuffer {
        require(number >= 0 && number < limit) { "SACD 扇区越界" }
        block.clear()
        while (block.hasRemaining()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (channel.read(block, base + number * 2048L + block.position()) <= 0) throw EOFException()
        }
        block.flip()
        return block
    }

    private fun tag(value: String) = value.indices.all { block.get(it).toInt() == value[it].code }
    private fun u(i: Int) = block.get(i).toInt() and 255
    private fun u16(i: Int) = (block.getShort(i).toInt() and 65535)

    /** Android API 34 lacks ByteBuffer.get(int, byte[]) (Java 13); copy through an absolute-position view. */
    private fun copyBlock(index: Int, dst: ByteArray, offset: Int = 0, length: Int = dst.size) {
        val view = block.duplicate()
        view.position(index)
        view.get(dst, offset, length)
    }

    private fun mainToc(): Pair<Int, Int> {
        sector(510)
        require(tag("SACDMTOC")) { "非 SACD ISO（缺少 SACDMTOC）" }
        val stereo = block.getInt(64) // 0x40
        val multi = block.getInt(72) // 0x48
        return stereo to multi
    }

    /** Called during indexing only. Optional text must never prevent decoding a valid disc. */
    fun metadata(trackCount: Int): SacdTags {
        fun copySector(number: Int) = ByteArray(2048).also { sector(number).get(it) }
        return try {
            val (stereo, _) = mainToc()
            val master = copySector(510)
            val area = copySector(stereo)
            val size = ((area[10].toInt() and 255) shl 8) or (area[11].toInt() and 255)
            if (size !in 2..64) return SacdTags()
            val albums = List(8) { copySector(511 + it) }
            // Track text offsets are relative to the first SACDTTxt sector and may point past
            // 2048 (real discs can place the text 4096+ bytes into a multi-sector text area).
            val toc = ByteArray(size * 2048)
            for (i in 0 until size) copySector(stereo + i).copyInto(toc, i * 2048)
            val tracks = mutableListOf<ByteArray>()
            for (i in 1 until size) {
                val at = i * 2048
                if (String(toc, at, 8, Charsets.US_ASCII) == "SACDTTxt") tracks.add(toc.copyOfRange(at, toc.size))
                if (tracks.size == 8) break
            }
            SacdText.parse(master, area, albums, tracks, trackCount)
        } catch (e: InterruptedException) {
            throw e
        } catch (_: java.io.IOException) {
            SacdTags()
        } catch (_: IllegalArgumentException) {
            SacdTags()
        }
    }

    /** Parses the stereo area TOC. Rejects multi-channel-only images. */
    fun stereo(): List<Track> {
        val (stereoArea, multiArea) = mainToc()
        if (stereoArea < 520) {
            if (multiArea >= 520) {
                sector(multiArea)
                if (tag("MULCHTOC")) {
                    val ch = u(32)
                    val fmt = u(21) and 15
                    val what = if (fmt == 0) "DST 压缩" else "未压缩 DSD"
                    throw IllegalStateException("SACD 仅包含多声道区域（${ch}ch，$what），当前输出不支持多声道 DSD，已拒绝混音或转 PCM")
                }
            }
            throw IllegalStateException("SACD 缺少双声道区域 TOC（TWOCHTOC）")
        }
        sector(stereoArea)
        require(tag("TWOCHTOC")) { "SACD 双声道区域表缺失（TWOCHTOC）" }
        val channels = u(32)
        val frameFormat = u(21) and 15
        val dst = frameFormat == 0
        require(dst || frameFormat == 2 || frameFormat == 3) { "SACD 区域帧格式未知（$frameFormat）" }
        require(channels == 2) { "SACD 双声道区域声道数异常（${channels}ch）" }
        val payloadPerSector = if (frameFormat == 2) 2016 else 1764
        val tocSectors = u16(10)
        val count = u(69)
        val audioStart = block.getInt(72)
        val audioEnd = block.getInt(76)
        require(tocSectors in 2..64 && count in 1..255) { "SACD 区域表字段异常" }
        require(stereoArea.toLong() + tocSectors <= audioStart.toLong() && audioEnd >= audioStart && audioEnd < limit) {
            "SACD 区域范围异常"
        }
        var trl1: ByteArray? = null
        var trl2: ByteArray? = null
        for (i in 1 until tocSectors) {
            sector(stereoArea + i)
            if (tag("SACDTRL1")) {
                trl1 = ByteArray(2048).also { copyBlock(0, it) }
            } else if (tag("SACDTRL2")) {
                trl2 = ByteArray(2048).also { copyBlock(0, it) }
            }
        }
        requireNotNull(trl1) { "SACD 缺少分曲表（SACDTRL1）" }
        val l1 = trl1!!
        val l2 = trl2
        fun be32(b: ByteArray, o: Int): Int =
            ((b[o].toInt() and 255) shl 24) or ((b[o + 1].toInt() and 255) shl 16) or
                ((b[o + 2].toInt() and 255) shl 8) or (b[o + 3].toInt() and 255)
        fun frameAt(b: ByteArray?, o: Int): Int? {
            if (b == null || o + 3 > b.size) return null
            val m = b[o].toInt() and 255
            val s = b[o + 1].toInt() and 255
            val f = b[o + 2].toInt() and 255
            if (s >= 60 || f >= 75) return null
            return (m * 60 + s) * 75 + f
        }
        var previousLsn = audioStart.toLong()
        var previousFrame = -1
        val tracks = ArrayList<Track>(count)
        for (index in 0 until count) {
            val lsn = be32(l1, 8 + 4 * index)
            val sectors = be32(l1, 1028 + 4 * index)
            val startFrame = frameAt(l2, 8 + 4 * index)
            val lengthFrames = frameAt(l2, 1028 + 4 * index)
            require(lsn.toLong() >= previousLsn && sectors in 1..2100000 &&
                lsn.toLong() + sectors <= audioEnd + 1L &&
                lsn >= audioStart) { "SACD 分曲表异常（第 ${index + 1} 轨）" }
            require(startFrame != null && lengthFrames != null && lengthFrames > 0) {
                "SACD 分曲表缺少帧时间码（第 ${index + 1} 轨）"
            }
            require(startFrame >= previousFrame) { "SACD 曲目时间码重叠" }
            previousLsn = lsn.toLong() + sectors
            previousFrame = startFrame + lengthFrames
            // Frames are 1/75 s: 588 samples * 8 bits per channel * 2 channels = 9408 bytes.
            val maxPayload = sectors.toLong() * payloadPerSector
            val neededPayload = lengthFrames.toLong() * 9408L
            require(if (dst) lengthFrames <= sectors * 7 else neededPayload <= maxPayload) {
                "SACD 曲目帧数超出扇区范围（第 ${index + 1} 轨）"
            }
            if (dst) {
                sector(lsn)
                require(u(0) and 1 == 1 && u(0) ushr 5 > 0) { "DST 轨首扇区与目录不符" }
            }
            tracks.add(Track(lsn, sectors, startFrame, lengthFrames, payloadPerSector, dst))
        }
        return tracks
    }

    /** Stateful per-track reader. Frame start time and packet count must both agree.
     * A frame is never completed by borrowing a sector from the following track.
     */
    private data class DstMark(val sector: Int, val packet: Int, val info: Int, val data: Int)

    inner class DstPackets(private val track: Track) {
        private var lsn = track.start
        private var packets = 0
        private var packet = 0
        private var info = 0
        private var data = 0
        private var nextTime = track.startFrame
        // Only validated frame boundaries are indexed. A sector can contain
        // multiple starts, so restoring the LSN alone would duplicate packets.
        private val marks = java.util.TreeMap<Int, DstMark>()

        init { require(track.dst) }

        private fun load() {
            require(lsn < track.start + track.sectors) { "DST 轨道提前结束" }
            sector(lsn++)
            packets = u(0) ushr 5
            require(packets > 0 && u(0) and 1 == 1) { "DST 扇区标记异常" }
            packet = 0
            info = 1 + 2 * packets
            val starts = (u(0) ushr 2) and 7
            data = info + 4 * starts
            var end = data
            var actual = 0
            for (i in 0 until packets) {
                val desc = u16(1 + 2 * i)
                val len = desc and 2047
                when ((desc ushr 11) and 7) {
                    2 -> {
                        require(len > 0) { "DST 空音频包" }
                        actual += desc ushr 15
                    }
                    3, 7 -> Unit
                    else -> error("DST 包类型异常")
                }
                end += len
            }
            require(actual == starts && end <= 2048) { "DST 包目录损坏" }
        }

        fun position(frame: Int, cancelled: () -> Boolean): Boolean {
            require(frame in 0..track.lengthFrames)
            if (cancelled() || Thread.currentThread().isInterrupted) return false
            val mark = marks.floorEntry(frame)
            if (mark == null) {
                lsn = track.start
                packets = 0
                packet = 0
                nextTime = track.startFrame
            } else {
                val saved = mark.value
                lsn = saved.sector
                load()
                require(saved.packet <= packets && saved.data <= 2048)
                packet = saved.packet
                info = saved.info
                data = saved.data
                nextTime = track.startFrame + mark.key
            }
            while (nextTime - track.startFrame < frame) {
                if (cancelled() || Thread.currentThread().isInterrupted) return false
                next(null)
            }
            return true
        }

        fun next(target: ByteArray?): Int {
            require(nextTime < track.startFrame + track.lengthFrames)
            var left = 0
            var size = 0
            val first = lsn
            while (true) {
                if (packet == packets) {
                    require(lsn - first <= 32) { "DST 帧跨越过多扇区" }
                    load()
                }
                val desc = u16(1 + 2 * packet++)
                val len = desc and 2047
                val from = data
                data += len
                if ((desc ushr 11) and 7 != 2) continue
                if (desc and 0x8000 != 0) {
                    require(left == 0 && u(info + 1) < 60 && u(info + 2) < 75) { "DST 帧边界异常" }
                    val time = (u(info) * 60 + u(info + 1)) * 75 + u(info + 2)
                    val count = (u(info + 3) ushr 2) and 31
                    info += 4
                    if (time < track.startFrame && nextTime == track.startFrame) continue
                    require(time == nextTime && count > 0) { "DST 时间码或包数不匹配" }
                    left = count
                }
                if (left == 0 && nextTime == track.startFrame) continue
                require(left > 0 && size + len <= 65536) { "DST 音频包不完整" }
                if (target != null) copyBlock(from, target, size, len)
                size += len
                if (--left == 0) {
                    nextTime++
                    val index = nextTime - track.startFrame
                    if (index % 75 == 0 || index == 1) {
                        marks[index] = DstMark(lsn - 1, packet, info, data)
                    }
                    return size
                }
            }
        }
    }

    inner class Audio(val track: Track) {
        private val payloadPerSector = track.payloadPerSector
        private val totalBytes: Long =
            if (track.lengthFrames > 0) track.lengthFrames.toLong() * 9408L
            else track.sectors.toLong() * payloadPerSector
        private var pos = 0L
        private var loaded = -1

        init {
            require(!track.dst) { "DST 必须先解压为原始 DSD" }
            require(totalBytes > 0 && totalBytes % 2L == 0L) { "SACD 轨道无有效音频" }
            require(totalBytes <= track.sectors.toLong() * payloadPerSector) { "SACD 轨道数据不足" }
        }

        val frames: Long get() = totalBytes / 2L

        /** Unpacks sector [index] of the track into [payload]; validates the packet layout. */
        private fun unpackSector(index: Int) {
            require(index in 0 until track.sectors) { "SACD 轨道扇区越界" }
            sector(track.start + index)
            require(u(0) and 3 == 0) {
                "SACD 扇区为 DST 或未知格式（u0=0x%02x），拒绝直通".format(u(0))
            }
            val packets = u(0) ushr 5
            val times = (u(0) ushr 2) and 7
            var at = 1 + packets * 2 + times * 3
            var bytes = 0
            if (payload.size < payloadPerSector) payload = ByteArray(payloadPerSector)
            for (p in 0 until packets) {
                val descriptor = block.getShort(1 + p * 2).toInt() and 65535
                val length = descriptor and 2047
                require(length > 0 && at + length <= 2048) { "SACD 数据包越界" }
                when ((descriptor ushr 11) and 7) {
                    2 -> {
                        require(bytes + length <= payload.size) { "SACD 扇区音频载荷溢出" }
                        copyBlock(at, payload, bytes, length)
                        bytes += length
                    }
                    3, 7 -> Unit
                    else -> error("不支持的 SACD 数据包类型（${(descriptor ushr 11) and 7}）")
                }
                at += length
            }
            require(bytes == payloadPerSector) {
                "SACD 扇区载荷长度异常：$bytes（期望 $payloadPerSector）"
            }
            payloadLen = bytes
        }

        fun seek(byteFrame: Long): Boolean {
            if (byteFrame !in 0..frames) return false
            pos = byteFrame * 2L
            return true
        }

        fun read(out: ByteBuffer, maxByteFrames: Int): Int {
            if (pos >= totalBytes) return -1
            val wantedFrames = minOf(
                maxByteFrames.toLong(),
                out.remaining() / 2L,
                (totalBytes - pos) / 2L
            )
            if (wantedFrames <= 0) return 0
            var left = wantedFrames * 2L
            while (left > 0) {
                val sectorIndex = (pos / payloadPerSector).toInt()
                val offset = (pos % payloadPerSector).toInt()
                if (loaded != sectorIndex) {
                    unpackSector(sectorIndex)
                    loaded = sectorIndex
                }
                val take = minOf(left, (payloadLen - offset).toLong()).toInt()
                out.put(payload, offset, take)
                pos += take
                left -= take
            }
            return wantedFrames.toInt()
        }
    }
}

/** Optional, bounded SACD text extraction. Audio sector addressing never uses these offsets. */
internal data class SacdTags(
    val album: String = "", val artist: String = "", val year: Int = 0, val disc: Int = 0,
    val titles: Map<Int, String> = emptyMap(), val performers: Map<Int, String> = emptyMap()
)

internal object SacdText {
    private val encodings = listOf("UTF-8", "US-ASCII", "ISO-8859-1", "Shift_JIS",
        "EUC-KR", "GB2312", "Big5", "ISO-8859-1")

    private fun ByteArray.byte(i: Int) = this[i].toInt() and 255
    private fun ByteArray.word(i: Int) = byte(i) * 256 + byte(i + 1)
    private fun ByteArray.tag(name: String) = size >= 8 && name.indices.all { byte(it) == name[it].code }

    private class Page(val bytes: ByteArray, val toc: ByteArray, val localeAt: Int) {
        val language = String(toc, localeAt, 2, Charsets.US_ASCII).lowercase(Locale.ROOT)
        private val encoding = encodings[toc.byte(localeAt + 2) and 7]
        fun read(start: Int, end: Int = bytes.size): String {
            if (start !in 1 until end || end > bytes.size) return ""
            var last = start
            while (last < end && bytes[last].toInt() != 0) last++
            if (last == start || last == end) return ""
            val decoded = runCatching {
                Charset.forName(encoding).newDecoder().decode(ByteBuffer.wrap(bytes, start, last-start)).toString()
            }.getOrNull() ?: return ""
            return decoded.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
                .trim().take(512)
        }

        fun albumField(offset: Int): String {
            val start = bytes.word(offset)
            if (start !in 48 until bytes.size) return ""
            // A missing NUL must not join adjacent title and performer fields.
            val end = (16..46 step 2).map { bytes.word(it) }
                .filter { it > start && it < bytes.size }.minOrNull() ?: bytes.size
            return read(start, end)
        }

        fun tracks(count: Int, titles: MutableMap<Int,String>, artists: MutableMap<Int,String>) {
            val tableEnd = 8 + count * 2
            val offsets = List(count) { bytes.word(8 + it * 2) }
            val valid = offsets.filter { it in tableEnd until bytes.size }.distinct().sorted()
            for ((index, start) in offsets.withIndex()) {
                if (start !in tableEnd until bytes.size) continue
                val end = valid.firstOrNull { it > start } ?: bytes.size
                var at = start + 4
                if (at > end) continue
                for (field in 0 until bytes.byte(start)) {
                    if (at + 2 >= end) break
                    val kind = bytes.byte(at)
                    at += 2
                    val value = read(at, end)
                    if (value.isNotBlank()) when (kind) {
                        1 -> titles.putIfAbsent(index, value)
                        2 -> artists.putIfAbsent(index, value)
                    }
                    while (at < end && bytes.byte(at) != 0) at++
                    while (at < end && bytes.byte(at) == 0) at++
                }
            }
        }
    }

    fun parse(master: ByteArray, area: ByteArray, albums: List<ByteArray>, texts: List<ByteArray>, count: Int): SacdTags {
        if (!master.tag("SACDMTOC") || !area.tag("TWOCHTOC") || count !in 1..255) return SacdTags()
        val language = Locale.getDefault().language
        fun pages(list: List<ByteArray>, toc: ByteArray, base: Int, tag: String) =
            list.take(8).mapIndexedNotNull { i, bytes ->
                if (bytes.tag(tag)) Page(bytes, toc, base + i * 4) else null
            }.sortedByDescending { it.language == language }
        val albumPages = pages(albums, master, 136, "SACDText")
        fun field(a: Int, b: Int) = albumPages.firstNotNullOfOrNull {
            it.albumField(a).ifBlank { it.albumField(b) }.takeIf(String::isNotBlank)
        }.orEmpty()
        val titles = mutableMapOf<Int,String>()
        val artists = mutableMapOf<Int,String>()
        for (page in pages(texts, area, 88, "SACDTTxt")) page.tracks(count, titles, artists)
        return SacdTags(field(16,32), field(18,34), master.word(120).takeIf { it in 1900..2200 } ?: 0,
            master.word(18).takeIf { it in 1..master.word(16) } ?: 0, titles, artists)
    }
}
