package dev.localaudio.player.audio

/** One driver snapshot. Missing feedback is distinct from a measured zero. */
data class DirectHealth(
    val active: Boolean, val locked: Boolean, val stale: Boolean,
    val reports: Long, val ageMs: Long?, val rateHz: Double?,
    val rejected: Long, val empty: Long, val timeouts: Long, val errors: Long,
    val bufferMs: Long, val underruns: Long, val lostFrames: Long,
    val maxReadMs: Long = 0, val slowReads: Long = 0,
    val acceptedBytes: Long = 0, val playedCount: Long = 0,
    val progressSamples: Int = 0, val lastEvent: String = ""
) {
    val streamEvidence get() = when {
        acceptedBytes == 0L -> "已开流 · 等待写入"
        progressSamples == 0 -> "已写入 · 等待播放计数"
        else -> "播放计数已推进 $progressSamples 次 · 最新 $playedCount"
    }
    val lockConfirmed get() = active && locked && !stale && reports > 0
    val clockLabel get() = when {
        stale -> "反馈已过期"
        !active -> "反馈未启用"
        reports <= 0 -> "尚无反馈报告"
        !locked -> "反馈未锁定"
        else -> "反馈已锁定"
    }
    val transportClean get() = underruns == 0L && lostFrames == 0L && errors == 0L && timeouts == 0L
    val clockDetails get() = buildString {
        append(clockLabel)
        rateHz?.takeIf { it.isFinite() && it > 0 }?.let { append(" · ").append(it.toLong()).append(" Hz") }
        ageMs?.takeIf { it >= 0 }?.let { append(" · ").append(it).append(" ms 前") }
    }
}

/** Non-reference-counted Android wake lock. Renew before expiry without a release gap. */
internal class DirectLease(
    private val held: () -> Boolean,
    private val acquire: (Long) -> Unit,
    private val release: () -> Unit
) {
    private var renewAt = 0L
    fun maintain(nowMs: Long) {
        if (nowMs < renewAt && held()) return
        acquire(TIMEOUT_MS)
        check(held()) { "USB 唤醒锁获取失败" }
        renewAt = nowMs + TIMEOUT_MS / 2
    }

    fun end() {
        renewAt = 0L
        if (held()) release()
    }

    companion object {
        const val TIMEOUT_MS = 120_000L
        const val CHECK_MS = 15_000L
        const val GAP_MS = 800L
    }
}
