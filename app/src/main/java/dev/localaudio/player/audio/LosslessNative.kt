package dev.localaudio.player.audio

import java.nio.ByteBuffer

/** Handles are worker-confined. All inputs use duplicated local descriptors. */
internal object LosslessNative {
    val available = try {
        System.loadLibrary("cylossless")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    external fun openPcm(fd: Int, base: Long, length: Long, kind: Int, info: IntArray): Long
    external fun readPcm(handle: Long, output: ByteBuffer, frames: Int): Int
    external fun skipPcm(handle: Long, frames: Long): Long
    external fun openDst(): Long
    external fun decodeDst(handle: Long, data: ByteArray, length: Int, output: ByteArray): Boolean
    external fun release(handle: Long)
}
