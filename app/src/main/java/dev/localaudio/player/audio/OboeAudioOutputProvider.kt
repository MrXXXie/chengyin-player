package dev.localaudio.player.audio

import android.media.AudioDeviceInfo
import android.media.AudioFormat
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
 * Any route/format mismatch fails closed. Only an explicit user action changes to the mixer.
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
        val encodingOk = enc == AudioFormat.ENCODING_PCM_16BIT
        val mimeOk = f.sampleMimeType == MimeTypes.AUDIO_RAW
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
        if (getFormatSupport(formatConfig) == AudioOutputProvider.FormatSupport.UNSUPPORTED) {
            throw AudioOutputProvider.ConfigurationException("独占路径拒绝未知或不支持的 PCM 规格")
        }
        val encoding = f.pcmEncoding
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
        if (UsbDirectStore.snapshot().let { it.enabled || it.active }) {
            throw AudioOutputProvider.InitializationException(IllegalStateException("USB 直连已启用，未打开 AAudio"))
        }
        if (!OboeNative.available) {
            lastError = "Oboe 原生库不可用"
            throw AudioOutputProvider.InitializationException(IllegalStateException(lastError))
        }
        if (outputConfig.encoding != AudioFormat.ENCODING_PCM_16BIT ||
            outputConfig.channelMask !in setOf(AudioFormat.CHANNEL_OUT_MONO, AudioFormat.CHANNEL_OUT_STEREO) ||
            outputConfig.sampleRate !in 8000..384000) {
            throw AudioOutputProvider.InitializationException(IllegalArgumentException("未支持的独占格式"))
        }
        val formatCode = 0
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
            if (!exactExclusive(requestedRate, channels, formatCode, deviceId,
                    actualRate, actualChannels, actualFormat, actualDevice, actualSharing)) {
                OboeNative.nativeClose(handle)
                lastErr = "独占设备或 PCM 参数回读不符，已关闭。$evidence"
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

    internal class OboeAudioOutput(
        private var handle: Long,
        private val sampleRate: Int,
        private val channelCount: Int,
        private val formatCode: Int,
        private val writeNative: (Long, ByteBuffer, Int, Int, Int) -> Int = OboeNative::nativeWrite
    ) : AudioOutput {
        private val listeners = CopyOnWriteArraySet<AudioOutput.Listener>()
        private val writer = PcmWindowWriter(channelCount * if (formatCode == 1) 4 else 2)
        private var playing = false
        private var zeroSinceMs = 0L

        override fun play() {
            if (handle != 0L) {
                check(OboeNative.nativeStart(handle) == 0) { "AAudio 开始播放失败" }
                playing = true
                zeroSinceMs = 0L
            }
        }

        override fun pause() {
            playing = false
            if (handle != 0L) OboeNative.nativePause(handle)
        }

        override fun write(audioData: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            if (handle == 0L) throw AudioOutput.WriteException(-1, false)
            try {
                return writer.writeFrames(audioData) { buffer, offset, count ->
                    val frames = writeNative(handle, buffer, offset, count, 0)
                    if (frames < 0) throw AudioOutput.WriteException(frames, false)
                    if (frames > 0 || !playing) zeroSinceMs = 0L else {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (zeroSinceMs == 0L) zeroSinceMs = now
                        else if (now - zeroSinceMs >= 5000L) throw AudioOutput.WriteException(-1, false)
                    }
                    frames
                }
            } catch (e: IllegalArgumentException) {
                throw AudioOutput.WriteException(-1, false)
            }
        }

        override fun flush() {
            zeroSinceMs = 0L
            if (handle != 0L) OboeNative.nativeFlush(handle)
        }

        override fun stop() {
            playing = false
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
            // This experimental route never changes hardware volume.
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
