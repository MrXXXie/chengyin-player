package dev.localaudio.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    val dsp: Boolean = false,
    val dspLabel: String = "",
    val clipped: Long = 0,
    val message: String = "",
    val isError: Boolean = false,
    val dacName: String = ""
)

/** In-process state shared by UsbDirectPlayer, the output page and the player page. */
object UsbDirectStore {
    private val _state = MutableStateFlow(UsbDirectState())
    val state: StateFlow<UsbDirectState> = _state.asStateFlow()

    @Synchronized
    fun update(transform: (UsbDirectState) -> UsbDirectState) {
        _state.value = transform(_state.value)
    }

    fun snapshot(): UsbDirectState = _state.value
}

internal val UsbDirectState.streamReady: Boolean
    get() = enabled && active && !isError && outputRate > 0 && outputBits > 0 && outputChannels > 0

internal val UsbDirectState.driverVerified: Boolean
    get() = streamReady && bitPerfect == "Verified" && health?.let {
        it.transportClean && !it.stale && (!it.active || it.lockConfirmed)
    } == true

internal val UsbDirectState.processingLabel: String
    get() = when {
        !streamReady -> "等待协商"
        dsd -> "DoP 封装 · DSP 旁路"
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
