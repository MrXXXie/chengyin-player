package dev.localaudio.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Actual decoder input to the transport. Container tags alone cannot populate this. */
data class DirectSourceFormat(
    val rateHz: Int, val channels: Int, val bits: Int, val floating: Boolean = false,
    val dsd: Boolean = false
) {
    val label get() = "${rateHz} Hz · ${channels} ch · " + when {
        dsd -> "DSD 1 bit"
        floating -> "浮点 PCM ${bits} bit"
        else -> "整数 PCM ${bits} bit"
    }
}

data class UsbDirectState(
    val enabled: Boolean = false,
    val active: Boolean = false,
    val paused: Boolean = false,
    val focusRequest: Long = 0L,
    val focusHeld: Boolean = false,
    val reselect: Boolean = false,
    val retryPositionMs: Long = 0L,
    val trackId: Long = -1L,
    val mimeType: String = "",
    val title: String = "",
    val artist: String = "",
    val sourceInfo: String = "",
    val decoded: DirectSourceFormat? = null,
    val hardwareDbAtOpen: Double? = null,
    val wireInfo: String = "",
    val outputRate: Int = 0,
    val outputBits: Int = 0,
    val outputChannels: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bitPerfect: String = "",
    val health: DirectHealth? = null,
    val pcmCrc32: String = "",
    val lossless: Boolean = false,
    val dsd: Boolean = false,
    /** Selected DSD output mode key ("auto"/"native"/"dop") for the selected DAC. */
    val dsdMode: String = "auto",
    /** Actual negotiated DSD transport: "Native DSD" or "DoP" (blank before negotiation). */
    val dsdTransport: String = "",
    /** Actual negotiated wire format description for DSD (native word size or DoP carrier). */
    val dsdWireFormat: String = "",
    val dsp: Boolean = false,
    val dspLabel: String = "",
    val clipped: Long = 0,
    val message: String = "",
    val isError: Boolean = false,
    val dacName: String = "",
    /** Re-anchor MediaSession on explicit seeks, not on every progress tick. */
    val seekRevision: Long = 0L
)

/** In-process state shared by UsbDirectPlayer, the output page and the player page. */
object UsbDirectStore {
    private val _state = MutableStateFlow(UsbDirectState())
    val state: StateFlow<UsbDirectState> = _state.asStateFlow()

    internal val outputGate = SystemOutputGate()

    @Synchronized
    fun update(transform: (UsbDirectState) -> UsbDirectState) {
        val previous = _state.value
        val next = transform(previous)
        if ((previous.enabled || previous.active) != (next.enabled || next.active))
            outputGate.selectUsb(next.enabled || next.active)
        _state.value = next
    }

    fun snapshot(): UsbDirectState = _state.value
}

internal val UsbDirectState.serviceKey
    get() = listOf(active, paused, trackId, title, durationMs, focusRequest, isError, seekRevision)

internal val UsbDirectState.streamReady: Boolean
    get() = enabled && active && !isError && outputRate > 0 && outputBits > 0 && outputChannels > 0 &&
        (!dsd || dsdTransport == "Native DSD" || dsdTransport == "DoP")

internal val UsbDirectState.driverVerified: Boolean
    get() = streamReady && !paused && focusHeld && focusRequest == 0L && bitPerfect == "Verified" && health?.let {
        it.acceptedBytes > 0 && it.progressSamples > 0 && it.transportClean && !it.stale && (!it.active || it.lockConfirmed)
    } == true

internal val UsbDirectState.transportLabel: String
    get() = if (!streamReady) "" else
        if (dsd) {
            if (dsdTransport == "Native DSD") "Native DSD · $outputChannels ch"
            else "$outputRate Hz · $outputBits bit · $outputChannels ch DoP"
        } else {
            "$outputRate Hz · $outputBits bit · $outputChannels ch PCM"
        }

internal val UsbDirectState.processingLabel: String
    get() = when {
        dsd && !streamReady -> "DSD · DSP 旁路 · 暂无活动传输"
        !streamReady -> "等待协商"
        dsd -> "$dsdTransport 直通 · DSP 旁路"
        dsp -> "PEQ · 非源码位精确"
        lossless -> "PCM 位深保持 · DSP 旁路"
        else -> "PCM 转换 · DSP 旁路"
    }

internal val UsbDirectState.focusLabel: String
    get() = when {
        focusRequest != 0L -> "等待焦点"
        active && !paused && focusHeld -> "已获焦点"
        else -> "未占用"
    }
