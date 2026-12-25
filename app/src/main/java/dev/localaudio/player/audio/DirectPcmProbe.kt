package dev.localaudio.player.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Attempts to play a tone through a plain AudioTrack (PERFORMANCE_MODE_NONE) with
 * native sample rate and 24-bit packed / float encoding, avoiding ULL/RAW flags.
 * The goal is to see whether ColorOS routes it to the direct_pcm port or keeps it
 * in the 48 kHz deep_buffer mixer (verified externally with dumpsys audio_flinger).
 */
object DirectPcmProbe {
    private const val TAG = "DirectPcmProbe"

    fun playTone(
        sampleRate: Int = 96000,
        encoding: Int = AudioFormat.ENCODING_PCM_24BIT_PACKED,
        seconds: Int = 8
    ): String {
        val channelMask = AudioFormat.CHANNEL_OUT_STEREO
        val json = StringBuilder()
        var track: AudioTrack? = null
        try {
            val bytesPerSample = when (encoding) {
                AudioFormat.ENCODING_PCM_FLOAT -> 4
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                AudioFormat.ENCODING_PCM_32BIT -> 4
                else -> 2
            }
            val bytesPerFrame = bytesPerSample * 2
            val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
            val framesPerChunk = 1024
            val chunkBytes = framesPerChunk * bytesPerFrame
            val bufferBytes = max(minBuf, chunkBytes * 4)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(encoding)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build()
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                .build()
            val t = track
            Log.i(
                TAG,
                "created session=${t.audioSessionId} rate=${t.sampleRate} enc=$encoding " +
                    "bufFrames=${t.bufferSizeInFrames} bufferSize=$bufferBytes minBuf=$minBuf perf=${t.performanceMode}"
            )
            t.play()
            val chunk = ByteArray(chunkBytes)
            val totalChunks = (seconds.toLong() * sampleRate / framesPerChunk).toInt()
            var written = 0
            val startNs = SystemClock.elapsedRealtimeNanos()
            for (ci in 0 until totalChunks) {
                // 440 Hz stereo sine
                var off = 0
                for (i in 0 until framesPerChunk) {
                    val sampleIndex = (ci.toLong() * framesPerChunk + i)
                    val v = sin(2.0 * PI * 440.0 * sampleIndex / sampleRate) * 0.2
                    for (ch in 0 until 2) {
                        when (encoding) {
                            AudioFormat.ENCODING_PCM_FLOAT -> {
                                val f = v.toFloat()
                                val bits = java.lang.Float.floatToIntBits(f)
                                chunk[off++] = (bits and 0xFF).toByte()
                                chunk[off++] = ((bits shr 8) and 0xFF).toByte()
                                chunk[off++] = ((bits shr 16) and 0xFF).toByte()
                                chunk[off++] = ((bits shr 24) and 0xFF).toByte()
                            }
                            AudioFormat.ENCODING_PCM_32BIT -> {
                                val s = (v * Int.MAX_VALUE).toInt()
                                chunk[off++] = (s and 0xFF).toByte()
                                chunk[off++] = ((s shr 8) and 0xFF).toByte()
                                chunk[off++] = ((s shr 16) and 0xFF).toByte()
                                chunk[off++] = ((s shr 24) and 0xFF).toByte()
                            }
                            AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                var s = (v * 8388607).toInt()
                                if (s < 0) s += 1 shl 24
                                chunk[off++] = (s and 0xFF).toByte()
                                chunk[off++] = ((s shr 8) and 0xFF).toByte()
                                chunk[off++] = ((s shr 16) and 0xFF).toByte()
                            }
                            else -> {
                                val s = (v * 32767).toInt()
                                chunk[off++] = (s and 0xFF).toByte()
                                chunk[off++] = ((s shr 8) and 0xFF).toByte()
                            }
                        }
                    }
                }
                val n = t.write(chunk, 0, chunkBytes)
                if (n < 0) {
                    json.append("writeError=$n")
                    break
                }
                written += n
                // Pace at real-time to keep the stream active for inspection.
                val targetNs = startNs + (ci + 1).toLong() * framesPerChunk * 1_000_000_000L / sampleRate
                val sleepNs = targetNs - SystemClock.elapsedRealtimeNanos()
                if (sleepNs > 0) SystemClock.sleep(min(sleepNs / 1_000_000L, 200L))
            }
            json.append("writtenBytes=$written ")
        } catch (t: Throwable) {
            Log.e(TAG, "AudioTrack probe failed", t)
            json.append("error=${t.javaClass.simpleName}: ${t.message}")
        } finally {
            try {
                track?.stop()
            } catch (_: Throwable) {
            }
            try {
                track?.release()
            } catch (_: Throwable) {
            }
        }
        val result = json.toString().ifBlank { "done" }
        Log.i(TAG, "result: $result")
        return result
    }
}
