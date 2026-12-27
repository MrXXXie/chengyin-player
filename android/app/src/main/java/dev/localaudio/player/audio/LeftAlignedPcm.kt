package dev.localaudio.player.audio

import java.nio.ByteBuffer

/** Write left-aligned 32-bit little-endian samples into the negotiated USB slot. */
internal fun packLeftAlignedPcm(raw: ByteBuffer, samples: Int, bits: Int, slot: Int, out: ByteBuffer) {
    require(bits == 16 || bits == 24 || bits == 32)
    val bytes = bits / 8
    require(slot in bytes..4) { "DAC 槽位不能容纳源位深" }
    require(samples >= 0 && samples <= raw.limit() / 4 && samples <= out.remaining() / slot)
    for (sample in 0 until samples) {
        val first = sample * 4 + (4 - bytes)
        repeat(slot - bytes) { out.put(0) }
        for (i in 0 until bytes) out.put(raw.get(first + i))
    }
    raw.position(samples * 4)
}
