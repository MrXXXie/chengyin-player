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
