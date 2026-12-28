package dev.localaudio.player.audio

/** One worker consumes the latest target. Closing at EOF and accepting a seek are mutually exclusive. */
internal class DirectSeek {
    @Volatile private var positionMs = -1L
    private var closed = false
    val pending get() = positionMs >= 0

    @Synchronized fun offer(target: Long): Boolean {
        require(target >= 0)
        if (closed) return false
        positionMs = target
        return true
    }

    @Synchronized fun nextOrClose(): Long? {
        val target = positionMs
        if (target < 0) {
            closed = true
            return null
        }
        positionMs = -1
        return target
    }
}

/** Number of whole PCM frames preceding a requested time in this decoded buffer. */
internal fun trimLead(targetUs: Long, ptsUs: Long, rate: Int, available: Int): Int {
    require(available >= 0 && rate > 0)
    if (targetUs < 0L || ptsUs >= targetUs) return 0
    val gap = targetUs - ptsUs
    if (gap < 0 || gap > available * 1_000_000L / rate + 1L) return available
    return ((gap * rate + 500_000L) / 1_000_000L).coerceAtMost(available.toLong()).toInt()
}
