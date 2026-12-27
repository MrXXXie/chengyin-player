package dev.localaudio.player.audio

/** One worker consumes the latest target. Closing at EOF and accepting a seek are mutually exclusive. */
internal class DirectSeek {
    @Volatile private var frame = -1L
    private var closed = false
    val pending get() = frame >= 0

    @Synchronized fun offer(target: Long): Boolean {
        require(target >= 0)
        if (closed) return false
        frame = target
        return true
    }

    @Synchronized fun nextOrClose(): Long? {
        val target = frame
        if (target < 0) {
            closed = true
            return null
        }
        frame = -1
        return target
    }
}
