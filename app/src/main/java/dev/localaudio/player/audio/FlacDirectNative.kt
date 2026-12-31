package dev.localaudio.player.audio

import java.nio.ByteBuffer

/**
 * JNI bridge to dr_flac (public domain / MIT-0). Decodes FLAC straight from a file
 * descriptor to left-justified int32 PCM, preserving 24-bit precision that Android's
 * MediaExtractor/MediaCodec path on this device reduces to 16-bit.
 */
object FlacDirectNative {
    init {
        System.loadLibrary("flacdirect")
    }

    external fun nativeOpen(fd: Int, offset: Long, length: Long): Long
    external fun nativeSampleRate(handle: Long): Int
    external fun nativeChannels(handle: Long): Int
    external fun nativeBitsPerSample(handle: Long): Int
    external fun nativeTotalFrames(handle: Long): Long
    external fun nativeSeekToPcmFrame(handle: Long, frameIndex: Long): Boolean
    external fun nativeReadS32(handle: Long, buffer: ByteBuffer, frames: Int): Int
    external fun nativeHasDigest(handle: Long): Boolean
    external fun nativeOpenAudit(handle: Long): Long
    external fun nativeClose(handle: Long)
}
