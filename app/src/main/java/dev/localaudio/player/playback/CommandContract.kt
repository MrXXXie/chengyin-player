package dev.localaudio.player.playback

/** Only the six primitive Bundle number types. Reject fractions and saturation BEFORE narrowing. */
internal fun Number?.wholeBetween(lo: Long, hi: Long): Long? {
    val v = when (this) {
        is Byte, is Short, is Int, is Long -> toLong()
        is Float, is Double -> {
            val d = toDouble()
            // 2^63 is the first invalid positive double; Long.MAX_VALUE.toDouble() rounds UP to it.
            if (!d.isFinite() || d < Long.MIN_VALUE.toDouble() || d >= -Long.MIN_VALUE.toDouble() || d % 1.0 != 0.0) return null
            d.toLong()
        }
        else -> return null
    }
    return v.takeIf { it in lo..hi }
}

internal fun Number?.apiGain(): Float? = when (this) {
    is Byte, is Short, is Int, is Long, is Float, is Double -> toDouble().takeIf { it in -12.0..12.0 }?.toFloat()
    else -> null
}

/** Main-looper confined. Each timer arm is a distinct capability, even if its owner is reused. */
internal class CommandTimer {
    class Ticket(owner: Any) {
        var owner: Any = owner
            internal set
        var cancelJob: (() -> Unit)? = null
        var releaseEndGate: (() -> Unit)? = null
    }
    private var current: Ticket? = null

    fun begin(owner: Any?): Ticket? {
        clear()
        return owner?.let { Ticket(it).also { ticket -> current = ticket } }
    }
    fun owns(ticket: Ticket, liveOwner: Any?) = current === ticket && liveOwner === ticket.owner
    // Only a committed same-session mixer transition may move an armed, not-yet-fired
    // timer. A route switch, new session or acquired sleep end gate is never transferred.
    fun followMixerHandoff(old: Any, next: Any) {
        current?.takeIf { it.owner === old && it.releaseEndGate == null }?.owner = next
    }
    fun invalidate(owner: Any?) { if (current?.owner === owner) clear() }
    fun finish(ticket: Ticket) { if (current === ticket) clear() }
    fun clear() {
        val old = current ?: return
        current = null // revoke before cancellation or any cleanup callback can run
        try { old.releaseEndGate?.invoke() } finally { old.cancelJob?.invoke() }
    }
}
