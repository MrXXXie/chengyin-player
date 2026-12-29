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

        /** Called on the USB worker, before either PCM or DoP can start.
         * setDb only enqueues a request. A request alone cannot confirm the cap.
         */
        fun confirmVolume(
            readDb: () -> Double, setDb: (Double) -> Unit, cancelled: () -> Boolean,
            waitForWrite: () -> Unit = { Thread.sleep(20) }
        ): Boolean {
            if (cancelled()) return false
            val initial = readDb()
            check(initial.isFinite()) { "无法读取 DAC 硬件音量，已停止开流" }
            val cap = volumeLimit(initial) ?: return !cancelled()
            if (cancelled()) return false
            setDb(cap)
            repeat(25) {
                if (cancelled()) return false
                waitForWrite()
                if (cancelled()) return false
                val measured = readDb()
                if (measured.isFinite() && measured <= cap) return !cancelled()
            }
            error("DAC 硬件音量未确认降至 -8 dB 或更低，已停止开流")
        }

        fun validateDecoder(rate: Int, channels: Int, actualRate: Int, actualChannels: Int) {
            check(rate > 0 && channels > 0 && rate == actualRate && channels == actualChannels) {
                "解码输出 ${actualRate}Hz/${actualChannels}ch 与协商 ${rate}Hz/${channels}ch 不符，已停止写入"
            }
        }

        // Android can reuse a bus path. A delayed broadcast for another VID/PID must not
        // invalidate the new selection. Older installations can have a path only.
        fun detached(selected: String, removed: String, identity: String = "", removedIdentity: String = "") =
            selected.isNotBlank() && selected == removed && (identity.isBlank() || identity == removedIdentity)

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

/** Single writer. Only a completed boundary wait can be attributed to pacing. */
internal class WritePressure {
    private var zeros = 0
    private var pacedNs = 0L
    var peakZeros = 0
        private set
    var maxUnpacedNs = 0L
        private set
    val retryMs: Long get() = if (zeros <= 2) 1L else 2L

    fun blocked() {
        zeros++
        peakZeros = maxOf(zeros, peakZeros)
    }

    fun paced(durationNs: Long) { pacedNs = durationNs.coerceAtLeast(0L) }

    fun accepted(rawGapNs: Long): Long {
        val unpaced = (rawGapNs - pacedNs).coerceAtLeast(0L)
        maxUnpacedNs = maxOf(maxUnpacedNs, unpaced)
        pacedNs = 0L
        zeros = 0
        return unpaced
    }
}
