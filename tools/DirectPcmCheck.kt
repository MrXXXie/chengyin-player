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
    val ds64 = ByteBuffer.allocate(28).order(LITTLE_ENDIAN).putLong(5_000_000_128L).putLong(5_000_000_000L)
    check(WavLayout.largeDataBytes(ds64.array()) == 5_000_000_000L)
    check(runCatching { WavLayout.largeDataBytes(ds64.putLong(8, -1L).array()) }.isFailure)
    val cookie = ByteBuffer.allocate(24).put(5, 24).put(9, 2).putInt(20, 96000)
    check(AlacConfig.bitDepth(cookie, 96000, 2) == 24)
    check(runCatching { AlacConfig.bitDepth(cookie, 48000, 2) }.isFailure)
    val atom = ByteBuffer.allocate(36).putInt(36).putInt(0x616c6163).putInt(0).put(cookie)
    atom.flip()
    check(AlacConfig.bitDepth(atom, 96000, 2) == 24)
    val rng = Random(140)
    for (bits in listOf(16,24,32)) {
        val normal = WavLayout.parse(format(bits,bits,extended=false))
        check(normal == WavLayout.parse(format(bits,bits)))
        check(normal == WavLayout.parse(format(bits,0)))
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
    // 24-bit integer samples left-aligned in a 32-bit USB slot: zero low byte, no double shift.
    check(PcmWirePlan.requestDepths(24) == listOf(24, 32))
    check(PcmWirePlan.requestDepths(16) == listOf(16) && PcmWirePlan.requestDepths(32) == listOf(32))
    check(PcmWirePlan.accepts(24, 24, 24, 3) && PcmWirePlan.accepts(24, 24, 24, 4))
    check(PcmWirePlan.accepts(24, 32, 32, 4))
    check(!PcmWirePlan.accepts(24, 24, 32, 4))
    check(!PcmWirePlan.accepts(24, 32, 32, 3) && !PcmWirePlan.accepts(24, 32, 24, 4))
    check(!PcmWirePlan.accepts(16, 32, 32, 4) && !PcmWirePlan.accepts(32, 24, 24, 4))
    val hard24 = listOf(-8388608, -8388607, -1, 0, 1, 8388606, 8388607) + List(1000) { rng.nextInt(-8388608, 8388608) }
    val left32 = ByteBuffer.allocateDirect(hard24.size * 4).order(LITTLE_ENDIAN)
    for (x in hard24) left32.putInt(x shl 8)
    left32.flip()
    val slot4 = ByteBuffer.allocateDirect(hard24.size * 4).order(LITTLE_ENDIAN)
    packLeftAlignedPcm(left32, hard24.size, 24, 4, slot4)
    slot4.flip()
    for (x in hard24) {
        val wire = slot4.getInt()
        check(wire == (x shl 8)) { "24-in-32 mismatch: $x -> $wire" }
        check((wire and 0xFF) == 0) { "24-in-32 low byte must be zero" }
    }
    check(WavLayout.parse(format(32,32,3)).floating)
    val good = format(32,24)
    for (bad in listOf(good.copyOf(15),good.copyOf(39),good.clone().apply { this[39]=0 },
        good.clone().apply { this[12]=6 }, good.clone().apply { this[16]=80 },
        format(32,24,3),format(32,33),format(32,20),format(16,24),format(24,24,7))) {
        check(runCatching { WavLayout.parse(bad) }.isFailure)
    }
    val layout = WavLayout.parse(good)
    check(layout.audioLength(16,32)==16L && layout.audioLength(0xffffffffL,32)==32L)
    for (n in listOf(0L,15L,33L,40L)) check(runCatching { layout.audioLength(n,32) }.isFailure)
    println("WAV layouts, invalid headers, truncation, padding and 60030 USB slot conversions passed")

    check(trimLead(-1, -999, 48000, 1000) == 0)
    check(trimLead(1000000, 990000, 44100, 1024) == 441)
    check(trimLead(1000000, 950000, 48000, 1024) == 1024)
    check(trimLead(1000000, 1000001, 48000, 1024) == 0)
    check(trimLead(1000000, Long.MIN_VALUE, 48000, 1024) == 1024)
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
