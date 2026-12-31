package dev.localaudio.player.audio

import java.nio.ByteBuffer

/** Software evidence at decoder -> sink input, before processing, trim, queuing and DAC.
 * No listener is installed by the app; tests inject one into an isolated sink. Synchronous:
 * the observer must not retain the codec buffer, alter playback or perform blocking IO. */
internal fun interface AcceptedPcm {
    fun consume(bytes: ByteBuffer, rate: Int, channels: Int, encoding: Int)
}

internal inline fun accountAcceptedPcm(buffer: ByteBuffer, rate: Int, channels: Int, encoding: Int,
    observer: AcceptedPcm?, accept: () -> Boolean): Boolean {
    if (observer == null) return accept()
    val start = buffer.position()
    val result = accept()
    val end = buffer.position()
    // False can still advance the cursor. On retry report only newly accepted bytes.
    if (end > start) {
        val window = buffer.asReadOnlyBuffer()
        window.limit(end).position(start)
        observer.consume(window.slice().asReadOnlyBuffer().order(buffer.order()), rate, channels, encoding)
    }
    return result
}
