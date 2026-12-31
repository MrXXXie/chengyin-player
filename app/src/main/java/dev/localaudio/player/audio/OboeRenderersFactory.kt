package dev.localaudio.player.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink

@OptIn(UnstableApi::class)
class OboeRenderersFactory(
    context: Context,
    private val outputProvider: AudioOutputProvider
) : DefaultRenderersFactory(context) {

    // Check the ORIGINAL input format, before a platform decoder can default to 16-bit.
    // Until the high-resolution path has a source-to-sink precision contract, never route
    // a compressed/unknown/high-depth source through this 16-bit-only experimental adapter.
    override fun buildAudioRenderers(context: Context, extensionRendererMode: Int,
        mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
        enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: android.os.Handler,
        eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
        out: ArrayList<androidx.media3.exoplayer.Renderer>) {
        out += object : androidx.media3.exoplayer.audio.MediaCodecAudioRenderer(
            context, mediaCodecSelector, false, eventHandler, eventListener, audioSink) {
            override fun onInputFormatChanged(formatHolder: androidx.media3.exoplayer.FormatHolder):
                    androidx.media3.exoplayer.DecoderReuseEvaluation? {
                val f = formatHolder.format
                if (f == null || f.sampleMimeType != androidx.media3.common.MimeTypes.AUDIO_RAW ||
                    f.pcmEncoding != androidx.media3.common.C.ENCODING_PCM_16BIT ||
                    f.channelCount !in 1..2 || f.sampleRate !in 8000..384000) {
                    throw createRendererException(IllegalArgumentException(
                        "此实验独占路径仅接收位宽明确的 16 位原始 PCM；未切换到其他输出。"), f,
                        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
                }
                return super.onInputFormatChanged(formatHolder)
            }
        }
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        return AnalysisSink(DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(outputProvider)
            .build())
    }
}
