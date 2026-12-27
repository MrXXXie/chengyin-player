package dev.localaudio.player.audio

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Media3 AudioOutputProvider backed by Oboe/AAudio in EXCLUSIVE mode.
 * Fail-closed: if the opened stream is not exclusive, or the actual sample rate differs
 * from the requested one, initialization throws and the service falls back to mixer.
 */
@OptIn(UnstableApi::class)
class OboeAudioOutputProvider(
    private val deviceId: Int,
    private val performanceMode: Int = 1
) : AudioOutputProvider {

    private val listeners = CopyOnWriteArraySet<AudioOutputProvider.Listener>()

    @Volatile
    var lastError: String = ""
        private set

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        val f = formatConfig.format
        val enc = f.pcmEncoding
        val encodingOk = enc == AudioFormat.ENCODING_PCM_16BIT ||
            enc == AudioFormat.ENCODING_PCM_FLOAT ||
            enc == AudioFormat.ENCODING_DEFAULT
        val mimeOk = f.sampleMimeType == null || f.sampleMimeType == MimeTypes.AUDIO_RAW
        val channels = f.channelCount
        val rate = f.sampleRate
        val ok = OboeNative.available && encodingOk && mimeOk &&
            (channels == 1 || channels == 2) && rate in 8000..384000
        return if (ok) {
            AudioOutputProvider.FormatSupport.Builder()
                .setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY)
                .build()
        } else {
            AudioOutputProvider.FormatSupport.UNSUPPORTED
        }
    }

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        val f = formatConfig.format
        val encoding = if (f.pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            AudioFormat.ENCODING_PCM_FLOAT
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
        val channelMask = if (f.channelCount == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        return AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(encoding)
            .setSampleRate(f.sampleRate)
            .setChannelMask(channelMask)
            .setAudioAttributes(formatConfig.audioAttributes)
            .setAudioSessionId(formatConfig.audioSessionId)
            .build()
    }

    override fun getAudioOutput(outputConfig: AudioOutputProvider.OutputConfig): AudioOutput {
        if (!OboeNative.available) {
            lastError = "Oboe 原生库不可用"
            throw AudioOutputProvider.InitializationException(IllegalStateException(lastError))
        }
        val formatCode = if (outputConfig.encoding == AudioFormat.ENCODING_PCM_FLOAT) 1 else 0
        val channels = if (outputConfig.channelMask == AudioFormat.CHANNEL_OUT_MONO) 1 else 2
        val requestedRate = outputConfig.sampleRate
        // With aaudio.mmap_policy=2 (AUTO), exclusive/MMAP is only granted for low latency requests.
        val perfModes = intArrayOf(performanceMode, if (performanceMode == 1) 0 else 1)
        var lastErr = "AAudio 独占打开失败"
        for (perf in perfModes) {
            val perfName = if (perf == 1) "LOW_LATENCY" else "NONE"
            val handle = OboeNative.nativeOpen(
                sampleRate = requestedRate,
                channelCount = channels,
                formatCode = formatCode,
                deviceId = deviceId,
                performanceMode = perf,
                sharingMode = 0, // EXCLUSIVE
                bufferFrames = 0
            )
            if (handle == 0L) {
                val err = OboeNative.nativeLastError()
                lastErr = "AAudio open 失败 [$perfName]: ${OboeNative.resultName(err)} (code=$err, device=$deviceId, ${requestedRate}Hz)"
                Log.e(TAG, lastErr)
                continue
            }
            val actualSharing = OboeNative.nativeGetSharingMode(handle)
            val actualRate = OboeNative.nativeGetSampleRate(handle)
            val actualFormat = OboeNative.nativeGetFormat(handle)
            val actualChannels = OboeNative.nativeGetChannelCount(handle)
            val actualDevice = OboeNative.nativeGetDeviceId(handle)
            val bufferSize = OboeNative.nativeGetBufferSizeInFrames(handle)
            val evidence = "perf=$perfName requested=${requestedRate}Hz/${channels}ch ${OboeNative.formatName(formatCode)} dev=$deviceId | " +
                "actual=${actualRate}Hz/${actualChannels}ch ${OboeNative.formatName(actualFormat)} " +
                "sharing=${if (actualSharing == 0) "EXCLUSIVE(0)" else "SHARED(1)"} dev=$actualDevice buf=$bufferSize"
            Log.i(TAG, "AAudio stream: $evidence")
            if (actualSharing != 0) {
                OboeNative.nativeClose(handle)
                lastErr = "未获得独占模式（实际为 SHARED），fail-closed。$evidence"
                continue
            }
            if (actualRate != requestedRate) {
                OboeNative.nativeClose(handle)
                lastErr = "实际采样率 ${actualRate}Hz 与请求 ${requestedRate}Hz 不一致，fail-closed。$evidence"
                continue
            }
            OutputStateStore.update { it.copy(activeEvidence = evidence) }
            return OboeAudioOutput(handle, requestedRate, channels, formatCode)
        }
        lastError = lastErr
        throw AudioOutputProvider.InitializationException(IllegalStateException(lastError))
    }

    override fun addListener(listener: AudioOutputProvider.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: AudioOutputProvider.Listener) {
        listeners.remove(listener)
    }

    override fun release() {
        listeners.clear()
    }

    private class OboeAudioOutput(
        private var handle: Long,
        private val sampleRate: Int,
        private val channelCount: Int,
        private val formatCode: Int
    ) : AudioOutput {
        private val listeners = CopyOnWriteArraySet<AudioOutput.Listener>()
        private var scratch: ByteBuffer? = null

        override fun play() {
            if (handle != 0L) OboeNative.nativeStart(handle)
        }

        override fun pause() {
            if (handle != 0L) OboeNative.nativePause(handle)
        }

        override fun write(audioData: ByteBuffer, size: Int, presentationTimeUs: Long): Boolean {
            if (handle == 0L) return false
            if (size <= 0) return true
            val offset: Int
            val buffer: ByteBuffer
            if (audioData.isDirect) {
                offset = audioData.position()
                buffer = audioData
            } else {
                val need = size
                val s = scratch?.takeIf { it.capacity() >= need } ?: ByteBuffer.allocateDirect(need).also { scratch = it }
                s.clear()
                val dup = audioData.duplicate()
                dup.position(audioData.position())
                dup.limit(minOf(audioData.position() + size, audioData.limit()))
                s.put(dup)
                s.flip()
                offset = 0
                buffer = s
            }
            val bytesPerFrame = channelCount * if (formatCode == 1) 4 else 2
            val frames = OboeNative.nativeWrite(handle, buffer, offset, size, 1_500_000_000)
            if (frames < 0) {
                throw AudioOutput.WriteException(frames, false)
            }
            val writtenBytes = frames * bytesPerFrame
            if (writtenBytes != size) {
                throw AudioOutput.WriteException(-1, true)
            }
            return true
        }

        override fun flush() {
            if (handle != 0L) OboeNative.nativeFlush(handle)
        }

        override fun stop() {
            if (handle != 0L) OboeNative.nativeStop(handle)
        }

        override fun release() {
            if (handle != 0L) {
                OboeNative.nativeClose(handle)
                handle = 0L
            }
            listeners.forEach { it.onReleased() }
        }

        override fun setVolume(volume: Float) {
            // In bit-exact exclusive mode volume is controlled by the DAC hardware.
        }

        override fun isOffloadedPlayback(): Boolean = false

        override fun getAudioSessionId(): Int = 0

        override fun getSampleRate(): Int = sampleRate

        override fun getBufferSizeInFrames(): Long =
            if (handle != 0L) OboeNative.nativeGetBufferSizeInFrames(handle).toLong() else 0L

        override fun getPositionUs(): Long =
            if (handle != 0L) OboeNative.nativeGetPositionUs(handle) else 0L

        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT

        override fun isStalled(): Boolean = false

        override fun addListener(listener: AudioOutput.Listener) {
            listeners.add(listener)
        }

        override fun removeListener(listener: AudioOutput.Listener) {
            listeners.remove(listener)
        }

        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        }

        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) {
        }

        override fun setOffloadEndOfStream() {
        }

        override fun attachAuxEffect(effectId: Int) {
        }

        override fun setAuxEffectSendLevel(level: Float) {
        }

        override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) {
        }
    }

    companion object {
        private const val TAG = "OboeOutputProvider"
    }
}
