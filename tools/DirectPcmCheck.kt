import dev.localaudio.player.audio.*
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.random.Random

private fun format(container: Int, valid: Int, tag: Int = 1, extended: Boolean = true): ByteArray {
    val b = ByteBuffer.allocate(if (extended) 40 else 16).order(LITTLE_ENDIAN)
    b.putShort((if (extended) 0xfffe else tag).toShort()).putShort(2).putInt(96000)
    b.putInt(96000 * container / 4).putShort((container / 4).toShort()).putShort(container.toShort())
    if (extended) b.putShort(22).putShort(valid.toShort()).putInt(3).putInt(tag)
        .put(byteArrayOf(0,0,16,0,-128,0,0,-86,0,56,-101,113))
    return b.array()
}

fun main() {
    val rng = Random(140)
    for (bits in listOf(16,24,32)) {
        val normal = WavLayout.parse(format(bits,bits,extended=false))
        check(normal == WavLayout.parse(format(bits,bits)))
        check(normal.channels == 2 && normal.rate == 96000 && normal.frameBytes == bits/4)
        val layout = WavLayout.parse(format(32,bits))
        check(layout.bits == bits && layout.frameBytes == 8)
        val values = listOf(Int.MIN_VALUE,Int.MAX_VALUE,-1,0,1) + List(10000) { rng.nextInt() }
        val raw = ByteBuffer.allocateDirect(values.size*4).order(LITTLE_ENDIAN)
        for (x in values) raw.putInt(x shl (32-bits))
        layout.checkPadding(raw,0,raw.capacity())
        for (slot in bits/8..4) {
            val out = ByteBuffer.allocateDirect(values.size*slot)
            packLeftAlignedPcm(raw,values.size,bits,slot,out)
            check(out.position() == out.capacity())
            out.flip()
            for (x in values) {
                repeat(slot-bits/8) { check(out.get().toInt() == 0) }
                repeat(bits/8) { check(out.get() == (x shr (8*it)).toByte()) }
            }
        }
        check(runCatching { packLeftAlignedPcm(raw,1,bits,bits/8-1,ByteBuffer.allocate(4)) }.isFailure)
        if (bits < 32) {
            raw.put(0,1)
            check(runCatching { layout.checkPadding(raw,0,4) }.isFailure)
        }
    }
    check(WavLayout.parse(format(32,32,3)).floating)
    val good = format(32,24)
    for (bad in listOf(good.copyOf(15),good.copyOf(39),good.clone().apply { this[39]=0 },
        good.clone().apply { this[12]=6 }, good.clone().apply { this[16]=80 },
        format(32,24,3),format(32,0),format(32,20),format(16,24),format(24,24,7))) {
        check(runCatching { WavLayout.parse(bad) }.isFailure)
    }
    val layout = WavLayout.parse(good)
    check(layout.audioLength(16,32)==16L && layout.audioLength(0xffffffffL,32)==32L)
    for (n in listOf(0L,15L,33L,40L)) check(runCatching { layout.audioLength(n,32) }.isFailure)
    println("WAV layouts, invalid headers, truncation, padding and 60030 USB slot conversions passed")

    val seek = DirectSeek()
    repeat(10000) { check(seek.offer(it.toLong())) }
    check(seek.nextOrClose()==9999L && !seek.pending)
    check(seek.offer(0) && seek.nextOrClose()==0L)
    check(seek.nextOrClose()==null && !seek.offer(4))
    val worker = Executors.newSingleThreadExecutor()
    try {
        repeat(2000) {
            val race = DirectSeek()
            val barrier = CyclicBarrier(2)
            val result = worker.submit<Boolean> { barrier.await(); race.offer(123) }
            barrier.await()
            val target = race.nextOrClose()
            check(if (result.get()) target==123L else target==null)
        }
    } finally { worker.shutdownNow() }
    println("Seek coalescing, zero position and 2000 concurrent EOF/seek races passed")
}
