package dev.localaudio.player.qa

import dev.localaudio.player.data.LocalAudioTags
import dev.localaudio.player.data.LocalTagReader
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random

// Host regression for the production file-header readers. No recordings or Android device required.
private fun length(n: Int, count: Int, bits: Int) =
    ByteArray(count) { ((n ushr (bits * (count - 1 - it))) and ((1 shl bits) - 1)).toByte() }
private val name = "REPLAYGAIN_TRACK_GAIN"
private fun frame(version: Int, enc: Int, le: Boolean, secondBom: Boolean,
                  key: String, value: String, separator: Boolean = true): ByteArray {
    val cs = when (enc) {
        0 -> Charsets.ISO_8859_1
        1 -> if (le) Charsets.UTF_16LE else Charsets.UTF_16BE
        2 -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    val bom = if (enc == 1) "\uFEFF".toByteArray(cs) else byteArrayOf()
    val body = byteArrayOf(enc.toByte()) + bom + key.toByteArray(cs) +
        (if (separator) "\u0000".toByteArray(cs) else byteArrayOf()) +
        (if (secondBom) bom else byteArrayOf()) + value.toByteArray(cs)
    val f = if (version == 2) "TXX".toByteArray() + length(body.size, 3, 8) + body else
        "TXXX".toByteArray() + length(body.size, 4, if (version == 4) 7 else 8) + byteArrayOf(0, 0) + body
    return "ID3".toByteArray() + byteArrayOf(version.toByte(), 0, 0) + length(f.size, 4, 7) + f
}
private fun le(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
private fun comments(vararg text: String) = text.fold(le(0) + le(text.size)) { b, s ->
    val v = s.toByteArray(); b + le(v.size) + v
}
private fun flac(comment: ByteArray): ByteArray {
    val info = ByteArray(34)
    // Actual STREAMINFO field layout: 44100 Hz / 2 ch / 16 bit, 44100 sample frames.
    ByteBuffer.wrap(info, 10, 8).putLong((44100L shl 44) or (1L shl 41) or (15L shl 36) or 44100L)
    return "fLaC".toByteArray() + byteArrayOf(0,0,0,34) + info +
        byteArrayOf(0x84.toByte()) + length(comment.size, 3, 8) + comment
}
fun main(args: Array<String>) {
    require(args.size == 1) { "Pass a writable directory for the synthetic file." }
    val file = Files.createTempFile(Path.of(args[0]), "gain-", ".synthetic")
    val valid = sortedMapOf<String,Int>()
    val fails = mutableListOf<String>()
    val random = Random(98731)
    val mpeg = byteArrayOf(0xff.toByte(),0xfb.toByte(),0x90.toByte(),0x64.toByte()) + ByteArray(413)
    try {
        RandomAccessFile(file.toFile(), "rw").use { raf ->
            val methods = listOf("readMp3","readFlac").associateWith {
                LocalTagReader::class.java.getDeclaredMethod(it, FileChannel::class.java).apply { isAccessible = true }
            }
            fun verify(group: String, bytes: ByteArray, wanted: Float?, flac: Boolean = false) {
                valid[group] = (valid[group] ?: 0) + 1
                raf.setLength(0); raf.seek(0); raf.write(bytes); raf.seek(0)
                val result = runCatching {
                    methods.getValue(if (flac) "readFlac" else "readMp3").invoke(LocalTagReader, raf.channel) as LocalAudioTags
                }
                val tag = result.getOrNull()
                if (tag == null || tag.replayGainDb != wanted || flac && (tag.sampleRate != 44100 || tag.channels != 2))
                    fails += "$group #${valid[group]} wanted=$wanted got=${tag?.replayGainDb} error=${result.exceptionOrNull()?.cause?.javaClass?.simpleName}"
            }
            for (v in 2..4) for (enc in 0..(if (v == 4) 3 else 1))
                for (little in if (enc == 1) listOf(false, true) else listOf(false))
                    for (bom in if (enc == 1) listOf(false, true) else listOf(false)) {
                        val g = "MP3/v${v}-encoding$enc"
                        for (i in 0..19) {
                            val x = when(i) { 0 -> -60f; 1 -> 24f; 2 -> 0f; else -> random.nextInt(-600, 241) / 10f }
                            val key = name.map { if (random.nextBoolean()) it.lowercaseChar() else it }.joinToString("")
                            val value = "  $x " + if (i % 2 == 0) "dB\u0000" else "DB "
                            verify(g, frame(v,enc,little,bom,key,value) + mpeg, x)
                        }
                        for (bad in listOf("", "NaN", "Infinity", "-60.1 dB", "24.1 dB", "0 dB / 5", "-3\u0000x"))
                            verify("MP3/invalid", frame(v,enc,little,bom,name,bad) + mpeg, null)
                        for (key in listOf("REPLAYGAIN_ALBUM_GAIN", "REPLAYGAIN_TRACK_PEAK", "OTHER", name + "X"))
                            verify("MP3/unrelated", frame(v,enc,little,bom,key,"-9 dB") + mpeg, null)
                        verify("MP3/no-delimiter", frame(v,enc,little,bom,name," / -8 dB",false) + mpeg, null)
                        val tag = frame(v,enc,little,bom,name,"-4 dB")
                        for (cut in listOf(0,3,9,13,tag.size - 1))
                            verify("MP3/truncated", tag.copyOf(cut), null)
                    }
            verify("MP3/no-tag", mpeg, null)
            verify("MP3/unknown-encoding", frame(4,9,false,false,name,"-3 dB") + mpeg, null)
            for (i in 0..100) {
                val x = random.nextInt(-600,241) / 10f
                verify("FLAC/valid", flac(comments("TITLE=QA", "replaygain_track_gain=$x dB")), x, true)
            }
            for (kv in listOf("REPLAYGAIN_ALBUM_GAIN=-3.5 dB", "REPLAYGAIN_TRACK_PEAK=1.0",
                "$name=NaN", "$name=-60.1 dB", "$name=24.1 dB", "$name=4 junk", "TITLE=QA"))
                verify("FLAC/invalid-or-absent", flac(comments(kv)), null, true)
            verify("FLAC/missing", flac(comments()), null, true)
            for (n in listOf(Int.MAX_VALUE, -1, 15))
                verify("FLAC/bounded-vendor", flac(le(n) + le(1) + le(0)), null, true)
            for (n in listOf(Int.MAX_VALUE, -1, 15))
                verify("FLAC/bounded-comment", flac(le(0) + le(1) + le(n)), null, true)
        }
    } finally { Files.deleteIfExists(file) }
    println(valid.entries.joinToString(" ") { (k,v) -> "$k=$v" })
    println("Total=${valid.values.sum()} Failed=${fails.size}")
    fails.take(24).forEach(::println)
    check(fails.isEmpty()) { "Synthetic tag-reader regression" }
}
