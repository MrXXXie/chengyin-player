package dev.localaudio.player.audio

import java.nio.ByteBuffer

/** JNI bridge to the Oboe/AAudio exclusive engine (liboboeengine.so). */
object OboeNative {
    @Volatile
    var loadError: String = ""
        private set

    val available: Boolean = try {
        System.loadLibrary("oboeengine")
        true
    } catch (t: Throwable) {
        loadError = "${t.javaClass.simpleName}: ${t.message}"
        false
    }

    // formatCode: 0 = PCM_I16, 1 = PCM_FLOAT, 2 = PCM_I24, 3 = PCM_I32
    // performanceMode: 0 = None, 1 = LowLatency
    // sharingMode: 0 = Exclusive, 1 = Shared
    external fun nativeLastError(): Int
    external fun nativeOpen(
        sampleRate: Int,
        channelCount: Int,
        formatCode: Int,
        deviceId: Int,
        performanceMode: Int,
        sharingMode: Int,
        bufferFrames: Int
    ): Long

    external fun nativeStart(handle: Long): Int
    external fun nativePause(handle: Long): Int
    external fun nativeStop(handle: Long): Int
    external fun nativeFlush(handle: Long): Int
    external fun nativeClose(handle: Long)
    external fun nativeWrite(handle: Long, buffer: ByteBuffer, offset: Int, size: Int, timeoutNanos: Int): Int
    external fun nativeGetSharingMode(handle: Long): Int
    external fun nativeGetSampleRate(handle: Long): Int
    external fun nativeGetFormat(handle: Long): Int
    external fun nativeGetChannelCount(handle: Long): Int
    external fun nativeGetDeviceId(handle: Long): Int
    external fun nativeGetBufferSizeInFrames(handle: Long): Int
    external fun nativeGetBufferCapacityInFrames(handle: Long): Int
    external fun nativeGetXRunCount(handle: Long): Int
    external fun nativeGetPositionUs(handle: Long): Long
    external fun nativeGetFramesWritten(handle: Long): Long

    fun formatName(code: Int): String = when (code) {
        0 -> "PCM_I16"
        1 -> "PCM_FLOAT"
        2 -> "PCM_I24"
        3 -> "PCM_I32"
        else -> "UNKNOWN($code)"
    }

    fun resultName(code: Int): String = when (code) {
        0 -> "OK"
        -899 -> "DISCONNECTED"
        -898 -> "ILLEGAL_ARGUMENT"
        -896 -> "INTERNAL"
        -895 -> "INVALID_STATE"
        -892 -> "INVALID_HANDLE"
        -890 -> "UNIMPLEMENTED"
        -889 -> "UNAVAILABLE"
        -888 -> "NO_FREE_HANDLES"
        -887 -> "NO_MEMORY"
        -886 -> "NULL"
        -885 -> "TIMEOUT"
        -884 -> "WOULD_BLOCK"
        -883 -> "INVALID_FORMAT"
        -882 -> "OUT_OF_RANGE"
        -881 -> "NO_SERVICE"
        -880 -> "INVALID_RATE"
        -869 -> "CLOSED"
        else -> "ERROR($code)"
    }
}
