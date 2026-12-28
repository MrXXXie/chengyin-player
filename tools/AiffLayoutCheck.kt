import dev.localaudio.player.audio.AiffLayout
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

private fun be(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)

private fun extendedRate(rate: Int): ByteArray {
    val e = 31 - Integer.numberOfLeadingZeros(rate)
    val mantissa = rate.toLong() shl (63 - e)
    return be(10).putShort((16383 + e).toShort()).putLong(mantissa).array()
}

private fun chunk(tag: String, payload: ByteArray): ByteArray {
    val pad = payload.size and 1
    return be(8 + payload.size + pad)
        .put(tag.toByteArray(Charsets.US_ASCII)).putInt(payload.size)
        .put(payload).put(ByteArray(pad)).array()
}

private fun aiff(
    aifc: Boolean, formType: String = "AIFF", channels: Short = 2, frames: Int = 4,
    bits: Short = 24, rate: Int = 48000, compression: String? = null,
    offset: Int = 0, dataBytes: Int = frames * 2 * (bits / 8), extraOdd: Boolean = true,
): ByteArray {
    val comm = be(if (aifc) 22 else 18).putShort(channels).putInt(frames)
        .putShort(bits).put(extendedRate(rate)).also {
            if (aifc) it.put(compression!!.toByteArray(Charsets.US_ASCII))
        }.array()
    val ssndPayload = ByteArray(8 + offset + dataBytes)
    val ssndHeader = be(8 + offset + dataBytes).putInt(offset).putInt(0).array()
    ssndHeader.copyInto(ssndPayload)
    val parts = mutableListOf<ByteArray>()
    if (extraOdd) parts += chunk("ANNO", byteArrayOf(1, 2, 3))
    parts += chunk("COMM", comm)
    parts += chunk("SSND", ssndPayload)
    val body = parts.fold(ByteArray(0)) { a, b -> a + b }
    return be(12 + body.size).put("FORM".toByteArray()).putInt(4 + body.size)
        .put(formType.toByteArray(Charsets.US_ASCII)).put(body).array()
}

private fun withLayout(bytes: ByteArray, block: (AiffLayout) -> Unit) {
    val p = Files.createTempFile("aiff-check-", ".bin")
    try {
        Files.write(p, bytes)
        FileChannel.open(p, StandardOpenOption.READ).use { block(AiffLayout.parse(it, 0, bytes.size.toLong())) }
    } finally { Files.deleteIfExists(p) }
}

fun main() {
    var n = 0
    withLayout(aiff(false)) {
        check(it.bigEndian && it.pcm.rate == 48000 && it.pcm.bits == 24 && it.pcm.channels == 2)
        check(it.frames == 4L && it.dataBytes == 24L && it.durationMs == 0L)
        check(it.dataOffset > 12 && it.dataOffset == 12L + (8 + 3 + 1) + (8 + 18) + 8 + 8)
        n++
    }
    for (comp in listOf("NONE", "twos", "sowt")) {
        withLayout(aiff(true, formType = "AIFC", frames = 2, bits = 16, compression = comp)) {
            check(it.bigEndian == (comp != "sowt"))
            check(it.pcm.bits == 16 && it.pcm.frameBytes == 4)
            n++
        }
    }
    for (bits in listOf(16, 24, 32)) {
        val dataBytes = 2 * 2 * (bits / 8)
        withLayout(aiff(false, frames = 2, bits = bits.toShort(), dataBytes = dataBytes, offset = 5)) {
            check(it.pcm.bits == bits && it.dataBytes == dataBytes.toLong())
            n++
        }
    }
    for (width in listOf(24, 32)) {
        withLayout(aiff(true, "AIFC", bits = width.toShort(), compression = "in$width")) {
            check(it.bigEndian && it.pcm.bits == width)
            n++
        }
    }
    val bigForm = aiff(false)
    be(4).putInt(99999).array().copyInto(bigForm, 4)
    val bads = listOf(
        aiff(false).copyOf(20),
        aiff(false).copyOf(aiff(false).size - 1),
        aiff(false, frames = 5, dataBytes = 24),
        bigForm,
        aiff(true, "AIFC", bits = 16, compression = "in24"),
        aiff(true, "AIFC", bits = 24, compression = "in32"),
        aiff(true, formType = "AIFC", compression = "fl32"),
        aiff(true, formType = "AIFC", compression = "ulaw"),
        aiff(false, frames = 0),
        aiff(false, bits = 20),
        aiff(false, frames = 4, dataBytes = 23),
    )
    for (bad in bads) {
        val p = Files.createTempFile("aiff-bad-", ".bin")
        try {
            Files.write(p, bad)
            FileChannel.open(p, StandardOpenOption.READ).use {
                val failed = runCatching { AiffLayout.parse(it, 0, bad.size.toLong()) }.isFailure
                check(failed) { "expected rejection for malformed AIFF" }
            }
            n++
        } finally { Files.deleteIfExists(p) }
    }
    println("AiffLayoutCheck PASS: $n cases (AIFF/AIFC NONE/twos/sowt/in24/in32, 16/24/32-bit, SSND offset, odd chunk padding, truncation/compression rejection)")
}
