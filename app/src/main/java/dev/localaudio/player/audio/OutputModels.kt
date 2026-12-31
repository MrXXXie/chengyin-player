package dev.localaudio.player.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OutputMode(val key: String, val label: String) {
    MIXER("MIXER", "系统混音"),
    EXCLUSIVE("EXCLUSIVE", "AAudio 独占")
}

/** One observed attempt to open an AAudio stream in EXCLUSIVE mode. */
data class ExclusiveAttempt(
    val sampleRate: Int,
    val formatCode: Int,
    val requestedDeviceId: Int,
    val performanceMode: Int = 0, // 0 = None, 1 = LowLatency
    val actualSharingMode: Int, // 0 = EXCLUSIVE, 1 = SHARED, -1 = open failed
    val actualSampleRate: Int,
    val actualFormatCode: Int,
    val actualChannelCount: Int,
    val actualDeviceId: Int,
    val bufferSizeFrames: Int,
    val bufferCapacityFrames: Int,
    val errorCode: Int,
    val success: Boolean,
    val timestampMs: Long
) {
    fun summary(): String {
        val mode = "SHARED(1)"
        val sharing = when (actualSharingMode) {
            0 -> "EXCLUSIVE(0)"
            1 -> mode
            else -> "OPEN_FAILED"
        }
        val perf = if (performanceMode == 1) "LOW_LATENCY" else "NONE"
        return if (success) {
            "✓ ${sampleRate}Hz ${OboeNative.formatName(formatCode)} [$perf] → " +
                "sharing=$sharing actual=${actualSampleRate}Hz ${OboeNative.formatName(actualFormatCode)} " +
                "${actualChannelCount}ch dev=$actualDeviceId buf=$bufferSizeFrames/$bufferCapacityFrames"
        } else {
            "✗ ${sampleRate}Hz ${OboeNative.formatName(formatCode)} [$perf] → " +
                if (actualSharingMode == 1) {
                    "实际为 SHARED(1)（实际 ${actualSampleRate}Hz ${OboeNative.formatName(actualFormatCode)} dev=$actualDeviceId），非独占（fail-closed）"
                } else if (actualSharingMode == 0) {
                    "实际 ${actualSampleRate}Hz ${OboeNative.formatName(actualFormatCode)} ${actualChannelCount}ch dev=$actualDeviceId，不符合请求，已关闭"
                } else {
                    "open 失败 ${OboeNative.resultName(errorCode)} (code=$errorCode)"
                }
        }
    }
}

data class OutputState(
    val mode: OutputMode = OutputMode.MIXER,
    val usbDeviceId: Int = -1,
    val usbDeviceName: String = "",
    val lastMessage: String = "",
    val attempts: List<ExclusiveAttempt> = emptyList(),
    val activeEvidence: String = ""
)

/** In-process shared state between PlaybackService and the UI (same app process). */
object OutputStateStore {
    private val _state = MutableStateFlow(OutputState())
    val state: StateFlow<OutputState> = _state.asStateFlow()

    @Synchronized fun update(transform: (OutputState) -> OutputState) {
        _state.value = transform(_state.value)
    }
}
