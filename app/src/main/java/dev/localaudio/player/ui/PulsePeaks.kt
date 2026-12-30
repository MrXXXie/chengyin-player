package dev.localaudio.player.ui

import android.content.Context
import android.media.AudioFormat
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/** Bounded local PCM envelope. Never request a second audio decoder or read from a playback stream. */
internal object PulsePeaks {
    private val cache = LruCache<String, FloatArray>(32)
    private val reader = Dispatchers.IO.limitedParallelism(1)

    suspend fun load(context: Context, id: Long, uri: Uri, duration: Long): FloatArray? = withContext(reader) {
        if (uri.scheme != "content") return@withContext null
        val key = "$id:$uri:$duration"
        cache.get(key)?.let { return@withContext it }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "audio/raw"
            } ?: return@withContext null
            val format = extractor.getTrackFormat(track)
            if (format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                != AudioFormat.ENCODING_PCM_16BIT) return@withContext null
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocateDirect(65536).order(ByteOrder.LITTLE_ENDIAN)
            val samples = FloatArray(56)
            val start = SystemClock.elapsedRealtime()
            for (i in samples.indices) {
                ensureActive()
                if (SystemClock.elapsedRealtime() - start > 1200) return@withContext null
                extractor.seekTo((duration * 1000L / samples.size) * i, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                if (extractor.sampleSize !in 2..buffer.capacity().toLong()) return@withContext null
                buffer.clear()
                val n = extractor.readSampleData(buffer, 0)
                if (n < 2) return@withContext null
                var peak = 0
                for (j in 0 until (n - 1) step 2) peak = maxOf(peak, abs(buffer.getShort(j).toInt()))
                samples[i] = sqrt(peak / 32768f)
            }
            // Relative envelope only. No change to the audio path or playback gain.
            val maximum = samples.maxOrNull() ?: 0f
            if (maximum > 0f) for (i in samples.indices) samples[i] /= maximum
            cache.put(key, samples)
            samples
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally { extractor.release() }
    }
}
