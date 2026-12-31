package dev.localaudio.player.ui

/** Display-only. All time arguments are milliseconds from one monotonic clock. */
internal class PlayheadModel(private val duration: Long) {
    private val end = duration.coerceAtLeast(0L)
    private var actual = 0L
    private var base = 0L
    private var timestamp = 0L
    private var moving = false
    private var running = false
    private var awaiting: Long? = null
    private var expires = 0L

    fun observe(value: Long, advancing: Boolean, now: Long) {
        val next = value.coerceIn(0L, end)
        val previous = actual
        val old = normal(now)
        actual = next
        // A stale service snapshot need not cancel a seek before it can be acknowledged.
        awaiting?.let { target ->
            if (now >= expires || (next != previous && kotlin.math.abs(next - target) <= 600L))
                awaiting = null
        }
        if (next == previous && advancing == moving) return
        val continuous = advancing && moving && next > previous && old - next in 0L..80L
        base = if (continuous) old else next
        timestamp = now
        // Don't invent progress on initial open, paused/buffering state, or backward seek.
        running = advancing && moving && next > previous
        moving = advancing
    }

    fun requested(target: Long, now: Long) {
        awaiting = target.coerceIn(0L, end)
        expires = now + 750L
    }

    private fun normal(now: Long): Long = base + if (running)
        minOf((now - timestamp).coerceIn(0L, 300L), end - base)
    else 0L

    fun shown(now: Long): Long = awaiting?.takeIf { now < expires } ?: normal(now)

    fun animating(now: Long): Boolean = (awaiting != null && now < expires) ||
        (running && now - timestamp < 300L && normal(now) < end)
}

internal enum class PlayerModule(val label: String, val defaultStyles: Int) {
    IMMERSIVE_LYRICS("沉浸歌词", 0b10000),
    ANALYSIS("信号分析快捷入口", 0b11000),
    WAVE_PREVIEW("进度背景显示音频波形", 0)
}

internal object PlayerModules {
    private const val STYLES = 5
    val defaults = PlayerModule.values().fold(0) { bits, m -> bits or (m.defaultStyles shl (m.ordinal * STYLES)) }
    fun on(bits: Int, style: Int, module: PlayerModule): Boolean =
        style in 0 until STYLES && (bits and (1 shl (module.ordinal * STYLES + style))) != 0
    fun set(bits: Int, style: Int, module: PlayerModule, enabled: Boolean): Int {
        if (style !in 0 until STYLES) return bits
        val mask = 1 shl (module.ordinal * STYLES + style)
        return if (enabled) bits or mask else bits and mask.inv()
    }
}

internal enum class SignalSize(val label: String, val chart: Int, val sleeveWidth: Int, val sleeveHeight: Int) {
    COMPACT("紧凑", 136, 112, 32), STANDARD("标准", 202, 142, 38), LARGE("大型", 320, 202, 66);
    companion object {
        fun from(key: String?) = values().firstOrNull { it.name == key } ?: STANDARD
    }
}

/** Shared pixel transform: changing the thumb radius while dragging never changes the time scale. */
internal class SeekScale(width: Float, insetPx: Float) {
    val rightEdge = width.coerceAtLeast(0f)
    val inset = insetPx.coerceIn(0f, rightEdge * .2f)
    val span = rightEdge - 2 * inset
    fun fraction(x: Float): Double = when {
        span <= 0f || x <= inset -> 0.0
        x >= inset + span -> 1.0
        else -> ((x.toDouble()-inset) / span).coerceIn(0.0,1.0)
    }
    fun x(fraction: Double): Float = inset + (span * fraction.coerceIn(0.0,1.0)).toFloat()
    fun delta(dx: Float): Double = if (span <= 0f) 0.0 else dx.toDouble() / span
}

internal fun accessibleFraction(shown: Long, duration: Long): Float {
    if (duration <= 0L || shown <= 0L) return 0f
    if (shown >= duration) return 1f
    val quantum = if (duration < 1000) (duration / 10).coerceAtLeast(1) else 1000L
    return ((shown / quantum * quantum).toDouble() / duration).toFloat()
}


/** Rejects work started by an old rail, even before Compose cancels the old pointer coroutine. */
internal fun currentSeekOwner(captured: PlayheadModel, current: PlayheadModel, enabled: Boolean): Boolean =
    captured === current && enabled
