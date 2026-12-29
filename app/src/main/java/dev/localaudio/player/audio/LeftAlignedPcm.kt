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

/**
 * Negotiation plan for integer PCM wire formats. A DAC may expose only 16/32-bit
 * `wBitResolution` alternates (e.g. FIIO K17); 24-bit integer samples are then placed
 * left-aligned in a 32-bit slot with zero low bits. This is lossless widening: the
 * source value is never truncated, shifted twice or resampled.
 */
internal object PcmWirePlan {
    /** Requested `wBitResolution` values in preference order. */
    fun requestDepths(sourceBits: Int): List<Int> = when (sourceBits) {
        24 -> listOf(24, 32)
        else -> listOf(sourceBits)
    }

    /** True when a negotiated PCM format can carry the source bit depth losslessly. */
    fun accepts(sourceBits: Int, requestBits: Int, wireBits: Int, subslotBytes: Int): Boolean {
        if (sourceBits !in setOf(16, 24, 32)) return false
        if (requestBits != wireBits) return false
        if (wireBits != sourceBits) {
            // Only 24-bit integer PCM is widened into a 32-bit slot. 16->32 would need a
            // separate documented policy and is intentionally not accepted silently.
            return sourceBits == 24 && requestBits == 32 && wireBits == 32 && subslotBytes == 4
        }
        val bytes = (sourceBits + 7) / 8
        return subslotBytes in bytes..4
    }
}
