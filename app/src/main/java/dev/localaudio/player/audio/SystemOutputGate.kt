package dev.localaudio.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** Control plane only. One system generation may contain both children of a mixer transition. */
internal class SystemOutputGate {
    enum class Owner { SYSTEM, USB, DRAINING }
    class Stamp(val owner: Owner)
    private val probes = MutableStateFlow(0)
    fun <T> probe(ticket: Stamp?, operation: () -> T): T? {
        synchronized(this) {
            if (!admits(ticket)) return null
            probes.value++
        }
        return try { operation() } finally { synchronized(this) { probes.value-- } }
    }
    suspend fun awaitProbeClose() { probes.first { it == 0 } }

    private var direct = false
    private var retiring: Any? = null
    private val state = MutableStateFlow(Stamp(Owner.SYSTEM))
    val changes = state.asStateFlow()
    fun ticket() = state.value.takeIf { it.owner == Owner.SYSTEM }
    fun admits(ticket: Stamp?) = ticket != null && state.value === ticket && ticket.owner == Owner.SYSTEM

    @Synchronized fun selectUsb(selectedOrActive: Boolean) {
        if (direct != selectedOrActive) { direct = selectedOrActive; publish() }
    }
    @Synchronized fun beginRetirement(): Any = Any().also { retiring = it; publish() }
    @Synchronized fun endRetirement(id: Any) {
        if (retiring === id) { retiring = null; publish() }
    }
    private fun publish() {
        val next = when { direct -> Owner.USB; retiring != null -> Owner.DRAINING; else -> Owner.SYSTEM }
        if (state.value.owner != next) state.value = Stamp(next)
    }
}
