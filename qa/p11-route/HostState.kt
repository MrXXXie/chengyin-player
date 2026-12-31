package dev.localaudio.player.audio

// Only the Android device owner and diagnostic UI store are stubbed. No native device is opened.
internal data class HostOwner(val enabled: Boolean = false, val active: Boolean = false)
internal object UsbDirectStore { val outputGate = SystemOutputGate(); fun snapshot() = HostOwner() }
internal data class HostState(val activeEvidence: String = "")
internal object OutputStateStore { fun update(fn: (HostState) -> HostState) { fn(HostState()) } }
