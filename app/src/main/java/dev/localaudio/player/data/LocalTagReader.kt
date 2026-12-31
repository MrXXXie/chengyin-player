package dev.localaudio.player.data

import android.content.Context
import android.net.Uri
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.channels.FileChannel

/** Metadata + technical info parsed directly from the file header (never trusts MediaStore alone). */
data class LocalAudioTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    val year: Int = 0,
    val genre: String? = null,
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 0,
    val bitrateKbps: Int = 0,
    val codec: String = "",
    val lyrics: String = "",
    val hasEmbeddedArt: Boolean = false,
    val durationMs: Long = 0L,
    val replayGainDb: Float? = null
)

object LocalTagReader {
    data class FlacStreamInfo(val sampleRate: Int, val channels: Int, val bitsPerSample: Int)

    fun read(context: Context, uri: Uri, displayName: String, mime: String): LocalAudioTags {
        val mimeLower = mime.lowercase()
        val nameLower = displayName.lowercase()
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                FileInputStream(asset.fileDescriptor).use { input ->
                    val channel = input.channel
                    val base = asset.startOffset
                    val available = channel.size() - base
                    val length = asset.declaredLength.takeIf { it >= 0 } ?: available
                    require(base >= 0 && length in 1..available)
                    when {
                        nameLower.endsWith(".wav") || nameLower.endsWith(".wave") ||
                            (mimeLower.contains("wav") && !mimeLower.contains("wavpack") && !nameLower.endsWith(".wv")) ->
                            readWav(channel, base, length)
                        nameLower.endsWith(".dsf") || mimeLower == "audio/x-dsf" -> readDsf(channel, base, length)
                        nameLower.endsWith(".dff") || mimeLower == "audio/x-dff" -> LosslessHeaders(channel, base, length).dsd(false)
                        nameLower.endsWith(".wv") || mimeLower.contains("wavpack") -> LosslessHeaders(channel, base, length).wavPack()
                        nameLower.endsWith(".ape") || mimeLower.contains("monkeys-audio") -> LosslessHeaders(channel, base, length).ape()
                        nameLower.endsWith(".m4a") || nameLower.endsWith(".alac") ||
                            mimeLower == "audio/mp4" || mimeLower.contains("alac") -> LosslessHeaders(channel, base, length).mp4()
                        mimeLower.contains("aiff") || mimeLower.contains("aifc") ||
                            nameLower.endsWith(".aif") || nameLower.endsWith(".aiff") || nameLower.endsWith(".aifc") -> {
                            val info = dev.localaudio.player.audio.AiffLayout.parse(channel, base, length)
                            LocalAudioTags(codec = "AIFF", sampleRate = info.pcm.rate, bitDepth = info.pcm.bits,
                                channels = info.pcm.channels, durationMs = info.durationMs)
                        }
                        mimeLower.contains("flac") || nameLower.endsWith(".flac") -> readFlac(Source(channel, base, length))
                        mimeLower.contains("mpeg") || mimeLower.contains("mp3") || nameLower.endsWith(".mp3") ->
                            readMp3(Source(channel, base, length))
                        else -> LocalAudioTags(codec = mime.substringAfter('/').uppercase().take(8))
                    }
                }
            } ?: LocalAudioTags()
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LocalAudioTags()
        }
    }

    private fun readDsf(channel: FileChannel) = readDsf(channel, 0, channel.size())

    private fun readDsf(channel: FileChannel, base: Long, length: Long): LocalAudioTags {
        val technical = LosslessHeaders(channel, base, length).dsd(true)
        // The optional ID3 pointer belongs to the file, not to the planar audio blocks.
        val src = Source(channel, base, length)
        src.position(20)
        val pointer = src.read(8) ?: return technical
        val offset = ByteBuffer.wrap(pointer).order(java.nio.ByteOrder.LITTLE_ENDIAN).long
        if (offset !in 28L..(length - 10)) return technical
        src.position(offset)
        val head = src.read(10) ?: return technical
        if (String(head, 0, 3, StandardCharsets.US_ASCII) != "ID3" ||
            (6..9).any { head[it] < 0 }) return technical
        val bytes = syncsafe(head, 6, 4).toLong() + 10
        if (bytes !in 11L..minOf(8L * 1024 * 1024, length - offset)) return technical
        src.position(offset)
        val tag = parseId3Tag(src.read(bytes.toInt()) ?: return technical) ?: return technical
        return technical.copy(title = tag.title, artist = tag.artist, album = tag.album,
            albumArtist = tag.albumArtist, year = tag.year, genre = tag.genre,
            trackNumber = tag.trackNumber, discNumber = tag.discNumber, lyrics = tag.lyrics,
            hasEmbeddedArt = tag.hasArt)
    }

    /** Only FLAC STREAMINFO: sample rate, channels, bits per sample. */
    fun readFlacStreamInfo(context: Context, uri: Uri): FlacStreamInfo? {
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                FileInputStream(asset.fileDescriptor).use { input ->
                    val base = asset.startOffset
                    val available = input.channel.size() - base
                    val length = asset.declaredLength.takeIf { it >= 0 } ?: available
                    if (base < 0 || length !in 1..available) return null
                    val src = Source(input.channel, base, length)
                    if (src.readString(4) != "fLaC") return null
                    var blocks = 0
                    while (++blocks <= 65536) {
                        val hdr = src.read(4) ?: return null
                        val type = hdr[0].toInt() and 0x7F
                        val len = ((hdr[1].toInt() and 0xFF) shl 16) or
                            ((hdr[2].toInt() and 0xFF) shl 8) or (hdr[3].toInt() and 0xFF)
                        if (len > src.size - src.cursor) return null
                        if (type == 0) {
                            val d = src.read(minOf(len, 34)) ?: return null
                            if (d.size < 18) return null
                            val info = parseStreamInfo(d) ?: return null
                            return FlacStreamInfo(info.sampleRate, info.channels, info.bitDepth)
                        }
                        src.skip(len.toLong())
                        if ((hdr[0].toInt() and 0x80) != 0) return null
                    }
                    null
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Best-effort title from a file name (strip extension, track prefixes, separators, quality tags). */
    fun cleanFilename(displayName: String): String {
        var base = displayName.substringBeforeLast('.')
        base = base.replace('_', ' ').trim()
        base = base.replace(Regex("""^(?:track\s*)?\d{1,3}[\s.\-]+""", RegexOption.IGNORE_CASE), "")
        base = base.replace(
            Regex("""\s*[\[\(](?:320k|192k|128k|flac|ape|wav|hires|hi-res|dsd|24bit|16bit|无损|高品质|高音质)[\]\)]\s*""", RegexOption.IGNORE_CASE),
            " "
        )
        base = base.replace(Regex("""\s+"""), " ").trim().trim('-', '–', '—').trim()
        return base.ifBlank { "未知曲目" }
    }

    // ---------------------------------------------------------------------------------------
    // WAV (RIFF): fmt + LIST/INFO + embedded ID3 chunk
    // ---------------------------------------------------------------------------------------

    private fun readWav(channel: FileChannel) = readWav(channel, 0, channel.size())

    private fun readWav(channel: FileChannel, base: Long, length: Long): LocalAudioTags {
        var id3: Id3Data? = null
        val info = mutableMapOf<String, String>()
        val wav = dev.localaudio.player.audio.WavContainer.parse(channel, base, length) { id, bytes ->
            if (id == "LIST") {
                if (bytes.size >= 4 && String(bytes, 0, 4, StandardCharsets.US_ASCII) == "INFO")
                    info.putAll(parseWavInfo(bytes))
            } else parseId3Tag(bytes)?.takeUnless { it == Id3Data() }?.let { id3 = it }
        }
        val sampleRate = wav.pcm.rate
        val bits = wav.pcm.bits
        val channels = wav.pcm.channels
        val codec = if (wav.pcm.floating) "WAV FLOAT" else "WAV PCM"
        return LocalAudioTags(
            title = firstNonBlank(id3?.title, info["INAM"]),
            artist = firstNonBlank(id3?.artist, info["IART"]),
            album = firstNonBlank(id3?.album, info["IPRD"]),
            albumArtist = firstNonBlank(id3?.albumArtist, info["IART"]),
            trackNumber = id3?.trackNumber ?: parseIntPrefix(info["ITRK"] ?: info["IPRT"]),
            discNumber = id3?.discNumber ?: 0,
            year = id3?.year ?: parseIntPrefix(info["ICRD"]),
            genre = firstNonBlank(id3?.genre, info["IGNR"]),
            sampleRate = sampleRate,
            bitDepth = bits,
            channels = channels,
            codec = codec,
            lyrics = id3?.lyrics.orEmpty(), replayGainDb = id3?.replayGainDb,
            hasEmbeddedArt = id3?.hasArt ?: false,
            durationMs = wav.durationMs
        )
    }

    private fun parseWavInfo(data: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        var off = 4
        while (off + 8 <= data.size) {
            val id = String(data, off, 4, StandardCharsets.US_ASCII)
            val size = le32(data, off + 4).toInt()
            off += 8
            if (size < 0 || size > data.size - off) break
            val value = decodeLegacy(data.copyOfRange(off, off + size))
            if (value.isNotBlank()) out[id] = value
            off += size + (size and 1)
        }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // FLAC: STREAMINFO + VORBIS_COMMENT + PICTURE flag
    // ---------------------------------------------------------------------------------------

    private data class StreamInfo(
        val sampleRate: Int,
        val channels: Int,
        val bitDepth: Int,
        val totalSamples: Long = 0L
    )

    private fun parseStreamInfo(d: ByteArray): StreamInfo? {
        if (d.size < 18) return null
        val b10 = d[10].toInt() and 0xFF
        val b11 = d[11].toInt() and 0xFF
        val b12 = d[12].toInt() and 0xFF
        val b13 = d[13].toInt() and 0xFF
        val sampleRate = (b10 shl 12) or (b11 shl 4) or (b12 ushr 4)
        val channels = ((b12 ushr 1) and 0x07) + 1
        val bits = (((b12 and 0x01) shl 4) or (b13 ushr 4)) + 1
        if (sampleRate <= 0 || channels <= 0 || bits <= 0) return null
        val totalSamples = if (d.size >= 18) {
            ((d[13].toLong() and 0x0F) shl 32) or
                ((d[14].toLong() and 0xFF) shl 24) or
                ((d[15].toLong() and 0xFF) shl 16) or
                ((d[16].toLong() and 0xFF) shl 8) or
                (d[17].toLong() and 0xFF)
        } else 0L
        return StreamInfo(sampleRate, channels, bits, totalSamples)
    }

    private fun readFlac(channel: FileChannel) = readFlac(Source(channel))

    private fun readFlac(src: Source): LocalAudioTags {
        if (src.readString(4) != "fLaC") return LocalAudioTags(codec = "FLAC")
        var info: StreamInfo? = null
        var tags: Map<String, String> = HashMap()
        var hasArt = false
        var guard = 0
        val end = src.size
        while (src.cursor < end) {
            require(++guard <= 65536) { "FLAC 元数据块数超限" }
            val hdr = requireNotNull(src.read(4)) { "FLAC 元数据块头不完整" }
            val last = (hdr[0].toInt() and 0x80) != 0
            val type = hdr[0].toInt() and 0x7F
            val len = ((hdr[1].toInt() and 0xFF) shl 16) or
                ((hdr[2].toInt() and 0xFF) shl 8) or (hdr[3].toInt() and 0xFF)
            require(len <= end - src.cursor) { "FLAC 元数据块截断" }
            when (type) {
                0 -> {
                    val d = src.read(minOf(len, 34)) ?: break
                    info = parseStreamInfo(d)
                    if (len > 34) src.skip((len - 34).toLong())
                }

                4 -> {
                    if (len <= 2 * 1024 * 1024) {
                        val d = src.read(len) ?: break
                        parseVorbisComments(d)?.let { tags = it }
                    } else {
                        src.skip(len.toLong())
                    }
                }

                6 -> {
                    hasArt = true
                    src.skip(len.toLong())
                }

                else -> src.skip(len.toLong())
            }
            if (last) break
        }
        return LocalAudioTags(
            title = tags["TITLE"],
            replayGainDb = gain(tags["REPLAYGAIN_TRACK_GAIN"]),
            artist = tags["ARTIST"],
            album = tags["ALBUM"],
            albumArtist = tags["ALBUMARTIST"] ?: tags["ALBUM ARTIST"],
            trackNumber = parseIntPrefix(tags["TRACKNUMBER"]),
            discNumber = parseIntPrefix(tags["DISCNUMBER"]),
            year = parseIntPrefix(tags["DATE"] ?: tags["YEAR"]),
            genre = tags["GENRE"],
            sampleRate = info?.sampleRate ?: 0,
            bitDepth = info?.bitDepth ?: 0,
            channels = info?.channels ?: 0,
            codec = "FLAC",
            lyrics = tags["LYRICS"] ?: tags["UNSYNCEDLYRICS"].orEmpty(),
            hasEmbeddedArt = hasArt,
            durationMs = if (info != null && info.totalSamples > 0L)
                info.totalSamples * 1000L / info.sampleRate else 0L
        )
    }

    private fun parseVorbisComments(d: ByteArray): Map<String, String>? {
        val out = HashMap<String, String>()
        var off = 0
        if (d.size < 8) return out
        val vendorLen = le32(d, off)
        if (vendorLen > d.size - 8L) return out
        off += 4 + vendorLen.toInt()
        val count = le32(d, off).toInt()
        off += 4
        if (count <= 0) return out
        var i = 0
        while (i < count && off + 4 <= d.size && i < 512) {
            val len = le32(d, off).toInt()
            off += 4
            if (len < 0 || len > d.size - off) break
            val entry = String(d, off, len, StandardCharsets.UTF_8)
            off += len
            val eq = entry.indexOf('=')
            if (eq > 0) {
                val key = entry.substring(0, eq).uppercase().trim()
                val value = entry.substring(eq + 1).trim()
                if (value.isNotEmpty()) {
                    val old = out[key]
                    out[key] = if (old == null) value else "$old / $value"
                }
            }
            i++
        }
        return out
    }

    // ---------------------------------------------------------------------------------------
    // MP3: ID3v2 + first MPEG frame header + ID3v1 tail
    // ---------------------------------------------------------------------------------------

    private fun readMp3(channel: FileChannel) = readMp3(Source(channel))

    private fun readMp3(src: Source): LocalAudioTags {
        val size = src.size
        var id3: Id3Data? = null
        val head = src.read(10)
        if (head != null && head.size == 10 && head[0] == 'I'.code.toByte() &&
            head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()
        ) {
            val major = head[3].toInt() and 0xFF
            val flags = head[5].toInt() and 0xFF
            val tagSize = syncsafe(head, 6, 4)
            val total = minOf(tagSize + 10, 8L * 1024 * 1024)
            if (major in 2..4 && total > 10) {
                val body = src.read((total - 10).toInt())
                if (body != null) {
                    id3 = parseId3Body(body, major, flags)
                }
            }
            // continue after the tag for the MPEG frame header
            src.position(10L + tagSize)
        } else {
            src.position(0)
        }

        var sampleRate = 0
        var channels = 0
        var bitrateKbps = 0
        val probe = src.read(minOf(64 * 1024L, src.size - src.cursor).toInt())
        if (probe != null) {
            var i = 0
            while (i + 4 <= probe.size) {
                val b0 = probe[i].toInt() and 0xFF
                val b1 = probe[i + 1].toInt() and 0xFF
                if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
                    val b2 = probe[i + 2].toInt() and 0xFF
                    val b3 = probe[i + 3].toInt() and 0xFF
                    val verBits = (b1 ushr 3) and 0x03
                    val layerBits = (b1 ushr 1) and 0x03
                    val bitrateIdx = (b2 ushr 4) and 0x0F
                    val srIdx = (b2 ushr 2) and 0x03
                    val chanMode = (b3 ushr 6) and 0x03
                    if (verBits != 1 && layerBits != 0 && srIdx != 3 && bitrateIdx != 0 && bitrateIdx != 15) {
                        val srTable = intArrayOf(44100, 48000, 32000)
                        val base = srTable[srIdx]
                        sampleRate = when (verBits) {
                            3 -> base
                            2 -> base / 2
                            0 -> base / 4
                            else -> base
                        }
                        channels = if (chanMode == 3) 1 else 2
                        if (layerBits == 1) {
                            val brV1L3 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
                            val brV2L3 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
                            bitrateKbps = if (verBits == 3) brV1L3[bitrateIdx] else brV2L3[bitrateIdx]
                        }
                        break
                    }
                }
                i++
            }
        }

        // ID3v1 tail
        var v1Title: String? = null
        var v1Artist: String? = null
        var v1Album: String? = null
        var v1Year = 0
        var v1Track = 0
        if (size >= 128) {
            src.position(size - 128)
            val tail = src.read(128)
            if (tail != null && tail.size == 128 &&
                tail[0] == 'T'.code.toByte() && tail[1] == 'A'.code.toByte() && tail[2] == 'G'.code.toByte()
            ) {
                v1Title = decodeLegacy(tail.copyOfRange(3, 33))
                v1Artist = decodeLegacy(tail.copyOfRange(33, 63))
                v1Album = decodeLegacy(tail.copyOfRange(63, 93))
                v1Year = parseIntPrefix(decodeLegacy(tail.copyOfRange(93, 97)))
                // ID3v1.1: comment bytes 125..126; if byte 125 == 0 and 126 != 0 -> track
                if (tail[125] == 0.toByte() && tail[126] != 0.toByte()) {
                    v1Track = tail[126].toInt() and 0xFF
                }
            }
        }
        return LocalAudioTags(
            title = firstNonBlank(id3?.title, v1Title),
            artist = firstNonBlank(id3?.artist, v1Artist),
            album = firstNonBlank(id3?.album, v1Album),
            albumArtist = id3?.albumArtist,
            trackNumber = id3?.trackNumber?.takeIf { it > 0 } ?: v1Track,
            discNumber = id3?.discNumber ?: 0,
            year = id3?.year?.takeIf { it > 0 } ?: v1Year,
            genre = id3?.genre,
            sampleRate = sampleRate,
            bitDepth = 16,
            channels = channels,
            bitrateKbps = bitrateKbps,
            codec = "MP3",
            lyrics = id3?.lyrics.orEmpty(), replayGainDb = id3?.replayGainDb,
            hasEmbeddedArt = id3?.hasArt ?: false
        )
    }

    private data class Id3Data(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val albumArtist: String? = null,
        val genre: String? = null,
        val trackNumber: Int = 0,
        val discNumber: Int = 0,
        val year: Int = 0,
        val hasArt: Boolean = false,
        val lyrics: String = "",
        val replayGainDb: Float? = null
    )

    private fun parseId3Tag(data: ByteArray): Id3Data? {
        if (data.size < 10) return null
        if (data[0] != 'I'.code.toByte() || data[1] != 'D'.code.toByte() || data[2] != '3'.code.toByte()) {
            // Some WAV chunks may contain a raw ID3v2 body without header; ignore safely.
            return null
        }
        val major = data[3].toInt() and 0xFF
        val flags = data[5].toInt() and 0xFF
        val tagSize = syncsafe(data, 6, 4).toInt()
        if (major !in 2..4 || tagSize <= 0 || tagSize > data.size - 10) return null
        val body = data.copyOfRange(10, 10 + tagSize)
        return parseId3Body(body, major, flags)
    }

    private fun parseId3Body(rawBody: ByteArray, major: Int, flags: Int): Id3Data {
        var body = rawBody
        if ((flags and 0x80) != 0) {
            body = deUnsynchronise(body)
        }
        var off = 0
        // Extended header
        if ((flags and 0x40) != 0 && major >= 3 && body.size >= 4) {
            val extSize = if (major == 4) syncsafe(body, 0, 4).toInt() else be32(body, 0)
            off = if (major == 4) extSize.coerceAtLeast(0) else extSize + 4
            if (off < 0 || off > body.size) off = 0
        }
        val fields = HashMap<String, String>()
        var hasArt = false
        var guard = 0
        while (off < body.size && guard++ < 1024) {
            if (major == 2) {
                if (off + 6 > body.size) break
                val id = String(body, off, 3, StandardCharsets.US_ASCII)
                if (!id.all { it.code in 48..57 || it.code in 65..90 }) break
                val size = ((body[off + 3].toInt() and 0xFF) shl 16) or
                    ((body[off + 4].toInt() and 0xFF) shl 8) or (body[off + 5].toInt() and 0xFF)
                off += 6
                if (size <= 0 || off + size > body.size) break
                val frame = body.copyOfRange(off, off + size)
                off += size
                if (id == "PIC") {
                    hasArt = true
                } else {
                    putId3Frame(fields, id, frame, 2, 0)
                }
            } else {
                if (off + 10 > body.size) break
                val id = String(body, off, 4, StandardCharsets.US_ASCII)
                if (!id.all { it.code in 48..57 || it.code in 65..90 }) break
                val size = if (major == 4) {
                    syncsafe(body, off + 4, 4).toInt()
                } else {
                    be32(body, off + 4)
                }
                val formatFlags = body[off + 9].toInt() and 0xFF
                off += 10
                if (size <= 0 || size > body.size - off) break
                var frame = body.copyOfRange(off, off + size)
                off += size
                if (major == 4 && (formatFlags and 0x02) != 0) {
                    frame = deUnsynchronise(frame)
                }
                if (id == "APIC") {
                    hasArt = true
                } else {
                    putId3Frame(fields, id, frame, major, formatFlags)
                }
            }
        }
        val title = firstNonBlank(pick(fields, "TIT2", "TT2"))
        val artist = firstNonBlank(pick(fields, "TPE1", "TP1"))
        val album = firstNonBlank(pick(fields, "TALB", "TAL"))
        val albumArtist = firstNonBlank(pick(fields, "TPE2", "TP2"))
        val genre = firstNonBlank(pick(fields, "TCON", "TCO"))
        val track = parseIntPrefix(pick(fields, "TRCK", "TRK"))
        val disc = parseIntPrefix(pick(fields, "TPOS", "TPA"))
        val year = parseYear(pick(fields, "TDRC", "TYER", "TYE", "TDAT", "TDA"))
        return Id3Data(title, artist, album, albumArtist, genre, track, disc, year, hasArt, fields["USLT"].orEmpty(), gain(fields["REPLAYGAIN_TRACK_GAIN"]))
    }

    private fun pick(fields: Map<String, String>, vararg ids: String): String? {
        for (id in ids) fields[id]?.let { if (it.isNotBlank()) return it }
        return null
    }

    internal fun gain(value: String?): Float? = value?.trim()?.lowercase()?.removeSuffix("db")
        ?.trim()?.toFloatOrNull()?.takeIf { it in -60f..24f }

    private fun putId3Frame(fields: MutableMap<String, String>, id: String, frame: ByteArray, major: Int, formatFlags: Int) {
        if (frame.isEmpty()) return
        if (major == 4 && (formatFlags and 0x08) != 0) return // compressed frames unsupported
        if (major == 3 && (formatFlags and 0x80) != 0) return // compressed
        val enc = frame[0].toInt() and 255
        val width = if (enc in 1..2) 2 else 1
        fun terminator(start: Int) = (start..frame.size - width step width).firstOrNull {
            frame[it].toInt() == 0 && (width == 1 || frame[it + 1].toInt() == 0)
        }
        if ((id == "USLT" || id == "ULT") && frame.size > 5) {
            terminator(4)?.let { fields["USLT"] = decodeId3Text(enc, frame.copyOfRange(it + width, frame.size)) }
        } else if (id == "TXXX" || id == "TXX") {
            // Match two encoded fields, not a display string containing slash separators.
            val end = terminator(1) ?: return
            fun bom(at: Int) = if (at + 1 >= frame.size) null else when {
                frame[at] == 0xff.toByte() && frame[at+1] == 0xfe.toByte() -> StandardCharsets.UTF_16LE
                frame[at] == 0xfe.toByte() && frame[at+1] == 0xff.toByte() -> StandardCharsets.UTF_16BE
                else -> null
            }
            val charset = when (enc) {
                0 -> StandardCharsets.ISO_8859_1
                1 -> bom(1) ?: StandardCharsets.UTF_16LE
                2 -> StandardCharsets.UTF_16BE
                3 -> StandardCharsets.UTF_8
                else -> return
            }
            if (!String(frame,1,end-1,charset).removePrefix("\uFEFF").equals("REPLAYGAIN_TRACK_GAIN",true)) return
            val start = end + width
            val valueCharset = if (enc == 1) bom(start) ?: charset else charset
            fields["REPLAYGAIN_TRACK_GAIN"] = String(frame,start,frame.size-start,valueCharset).removePrefix("\uFEFF").trimEnd('\u0000')
        } else if (id.startsWith("T")) {
            val text = decodeId3Text(enc, frame.copyOfRange(1, frame.size))
            if (text.isNotBlank()) fields[id] = text
        }
    }

    private fun decodeId3Text(enc: Int, raw: ByteArray): String {
        val s = when (enc) {
            0 -> decodeLegacy(raw)
            1 -> {
                if (raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte()) {
                    String(raw, 2, raw.size - 2, StandardCharsets.UTF_16LE)
                } else if (raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()) {
                    String(raw, 2, raw.size - 2, StandardCharsets.UTF_16BE)
                } else {
                    String(raw, StandardCharsets.UTF_16LE)
                }
            }

            2 -> String(raw, StandardCharsets.UTF_16BE)
            3 -> String(raw, StandardCharsets.UTF_8)
            else -> decodeLegacy(raw)
        }
        return s.replace("\u0000", " / ").replace(Regex("""\s*/\s*$"""), "")
            .replace(Regex("""\s+/\s+"""), " / ").trim().trim('\uFEFF', ' ')
    }

    private fun decodeLegacy(raw: ByteArray): String {
        val end = raw.indexOf(0.toByte()).let { if (it < 0) raw.size else it }
        val bytes = raw.copyOfRange(0, end)
        if (bytes.isEmpty()) return ""
        val asciiOnly = bytes.all { (it.toInt() and 0x80) == 0 }
        if (asciiOnly) return String(bytes, StandardCharsets.US_ASCII).trim()
        val utf8 = decodeStrict(bytes, StandardCharsets.UTF_8)
        if (utf8 != null) return utf8.trim()
        val gb = decodeStrict(bytes, Charset.forName("GB18030"))
        if (gb != null && gb.any { c -> c.code in 0x4E00..0x9FFF || c.code in 0x3000..0x30FF }) return gb.trim()
        return String(bytes, StandardCharsets.ISO_8859_1).trim()
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? {
        return try {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun deUnsynchronise(input: ByteArray): ByteArray {
        val out = ByteArray(input.size)
        var i = 0
        var o = 0
        while (i < input.size) {
            val b = input[i]
            out[o++] = b
            if ((b.toInt() and 0xFF) == 0xFF && i + 1 < input.size && input[i + 1] == 0.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return out.copyOf(o)
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private class Source(
        private val channel: FileChannel,
        private val base: Long = 0,
        val size: Long = channel.size() - base
    ) {
        var cursor = 0L
            private set

        fun position(pos: Long) {
            cursor = pos.coerceIn(0L, size)
        }

        fun skip(n: Long) {
            if (n <= 0) return
            cursor += minOf(n, size - cursor)
        }

        fun read(n: Int): ByteArray? {
            if (n < 0 || n > size - cursor) return null
            if (n == 0) return ByteArray(0)
            val buf = ByteBuffer.allocate(n)
            while (buf.hasRemaining()) {
                val r = channel.read(buf, base + cursor)
                if (r <= 0) return null
                cursor += r
            }
            return buf.array()
        }

        fun readString(n: Int): String? {
            val b = read(n) ?: return null
            return String(b, StandardCharsets.US_ASCII)
        }
    }

    private fun le16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun be32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun syncsafe(b: ByteArray, o: Int, n: Int): Long {
        var v = 0L
        for (i in 0 until n) {
            v = (v shl 7) or (b[o + i].toLong() and 0x7F)
        }
        return v
    }

    private fun firstNonBlank(vararg values: String?): String? =
        values.firstOrNull { !it.isNullOrBlank() && !it.equals("<unknown>", ignoreCase = true) && it.trim() != "—" }?.trim()

    private fun parseIntPrefix(s: String?): Int {
        if (s.isNullOrBlank()) return 0
        val m = Regex("""\d{1,4}""").find(s) ?: return 0
        return m.value.toIntOrNull() ?: 0
    }

    private fun parseYear(s: String?): Int {
        if (s.isNullOrBlank()) return 0
        val m = Regex("""(19|20)\d{2}""").find(s) ?: return 0
        return m.value.toIntOrNull() ?: 0
    }
}
