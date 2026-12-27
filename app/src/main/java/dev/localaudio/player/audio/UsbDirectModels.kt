package dev.localaudio.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsbDirectState(
    val enabled: Boolean = false,
    val active: Boolean = false,
    val paused: Boolean = false,
    val trackId: Long = -1L,
    val mimeType: String = "",
    val title: String = "",
    val artist: String = "",
    val sourceInfo: String = "",
    val wireInfo: String = "",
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
