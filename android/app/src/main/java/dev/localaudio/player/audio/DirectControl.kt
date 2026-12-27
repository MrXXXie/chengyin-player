package dev.localaudio.player.audio

/** Tokens are owned by the main thread. An expired focus grant cannot start a later request. */
internal class DirectControl {
    private var serial = 0L
    private var waiting = 0L

    fun request(): Long = (++serial).also { waiting = it }
    fun cancel() { waiting = 0 }
    fun consume(token: Long): Boolean {
        if (token == 0L || waiting != token) return false
        cancel()
        return true
    }

    companion object {
        fun volumeLimit(currentDb: Double): Double? =
            if (currentDb.isFinite() && currentDb > -8.0) -8.0 else null

        fun detached(selected: String, removed: String) = selected.isNotBlank() && selected == removed

        fun resumePosition(previous: Long, next: Long, position: Long, duration: Long): Long =
            if (previous == next && position > 0 && (duration <= 0 || position < duration)) position else 0

        fun frameAt(position: Long, rate: Int): Long =
            (position.coerceAtLeast(0).toDouble() * rate / 1000.0).toLong()
    }
}

/** A stalled nonblocking sink must not keep the service awake indefinitely. */
internal class WriteProgress(private val timeout: String = "USB 连续 5 秒无法写入，请检查连接后重试") {
    @Volatile private var since = -1L
    fun reset() { since = -1L }

    fun record(count: Int, advanced: Int, frameBytes: Int, now: Long) {
        check(count >= 0 && count == advanced && frameBytes > 0 && count % frameBytes == 0) {
            "USB 写入返回值异常或不是整帧，已停止播放"
        }
        if (count > 0) reset()
        else if (since < 0) since = now
        else check(now - since < 5000) { timeout }
    }
}
