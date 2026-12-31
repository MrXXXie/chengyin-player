package dev.localaudio.player.audio

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.*

/** A short-lived subscription. Never holds a codec buffer or changes its position. */
internal class SystemScope {
    companion object { @Volatile var visible: SystemScope? = null }
    class Block(val time:Long, val rate:Int, val encoding:Int, val channels:Int, val bytes:ByteBuffer, val epoch:Long)
    private val slots = AtomicReferenceArray<Block?>(96)
    @Volatile var epoch=0L
        private set
    private var next = 0
    @Volatile var clock = Long.MIN_VALUE
    @Volatile var owner:Any? = null
    fun clear() {
        epoch++
        clock = Long.MIN_VALUE
        for (i in 0 until slots.length()) slots.set(i,null)
        next = 0
    }
    fun put(block:Block) {
        slots.set(next,block)
        next = (next+1)%slots.length()
    }
    // Called by the analysis coroutine, never by a playback thread.
    fun latest():Block? {
        val now = clock
        var best:Block? = null
        for (i in 0 until slots.length()) {
            val b = slots.get(i) ?: continue
            if (now >= b.time && now-b.time in 0..150000L && b.time > (best?.time ?: Long.MIN_VALUE)) best=b
        }
        return best
    }
    fun measure(block:Block, analyzer:SpectrumAnalyzer): Pair<List<Float>,SpectrumStore.Levels> {
        val data=block.bytes.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        fun sample():Float = when(block.encoding) {
            C.ENCODING_PCM_FLOAT -> data.float.let { if(it.isFinite()) it else 0f }
            C.ENCODING_PCM_16BIT -> data.short/32768f
            C.ENCODING_PCM_24BIT -> ((data.get().toInt() and 255) or
                ((data.get().toInt() and 255) shl 8) or (data.get().toInt() shl 16))/8388608f
            else -> data.int/2147483648f
        }
        analyzer.beginWindow()
        var n=0
        var peak=0f
        var squares=0.0
        while(data.hasRemaining()) {
            val l=sample()
            val r=if(block.channels==1) l else sample()
            peak=max(peak,max(abs(l),abs(r)))
            squares+=l.toDouble()*l+r.toDouble()*r
            analyzer.pushSample(l,r)
            n++
        }
        return analyzer.compute().toList() to SpectrumStore.Levels(peak,sqrt(squares/(2*n)).toFloat(),
            n,block.time*block.rate/1000000,(clock-block.time)/1000,analyzer.snapshot(n,block.channels==1))
    }
}

@UnstableApi
internal class MeteredRenderers(context: Context, private val rate: Int = 0): DefaultRenderersFactory(context) {
    override fun buildAudioSink(context:Context, enableFloatOutput:Boolean, enableAudioTrackPlaybackParams:Boolean):AudioSink? {
        if (rate != 48000) return super.buildAudioSink(context,enableFloatOutput,enableAudioTrackPlaybackParams)?.let { AnalysisSink(it) }
        val sonic = androidx.media3.common.audio.SonicAudioProcessor().apply { setOutputSampleRateHz(rate) }
        return AnalysisSink(androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(sonic)).build())
    }
}

@UnstableApi
internal class AnalysisSink(delegate: AudioSink, private val audit: AcceptedPcm? = null):ForwardingAudioSink(delegate) {
    private var rate=0
    private var channels=0
    private var encoding=0
    private var stride=0
    private var last=Long.MIN_VALUE
    private val token=Any()
    private fun clearTap() {
        last=Long.MIN_VALUE
        SystemScope.visible?.takeIf { it.owner === token }?.clear()
    }
    override fun configure(config: AudioSink.AudioSinkConfig) {
        super.configure(config)
        clearTap()
        val f=config.format
        channels=f.channelCount
        encoding=f.pcmEncoding
        rate=f.sampleRate
        stride=if(f.sampleMimeType==MimeTypes.AUDIO_RAW && channels in 1..2 && rate>0)
            channels*when(encoding) {
                C.ENCODING_PCM_16BIT -> 2
                C.ENCODING_PCM_24BIT -> 3
                C.ENCODING_PCM_32BIT,C.ENCODING_PCM_FLOAT -> 4
                else -> 0
            } else 0
    }
    override fun flush() { clearTap(); super.flush() }
    override fun reset() { clearTap(); stride=0; super.reset() }
    override fun release() { clearTap(); super.release() }
    override fun getCurrentPositionUs(sourceEnded:Boolean):Long {
        val time=super.getCurrentPositionUs(sourceEnded)
        SystemScope.visible?.takeIf { it.owner===token }?.clock=time
        return time
    }
    override fun handleBuffer(buffer:ByteBuffer, presentationTimeUs:Long, encodedAccessUnitCount:Int):Boolean {
        val tap=SystemScope.visible
        if(tap!=null && stride>0 && presentationTimeUs!=C.TIME_UNSET && buffer.remaining()>=stride) {
            if(tap.owner!==token) { tap.clear(); tap.owner=token; last=Long.MIN_VALUE }
            if(presentationTimeUs<last) clearTap()
            if(last==Long.MIN_VALUE || presentationTimeUs-last>=24000L) {
                val count=min(buffer.remaining()/stride,1024)*stride
                val bytes=ByteArray(count)
                buffer.duplicate().get(bytes)
                tap.put(SystemScope.Block(presentationTimeUs,rate,encoding,channels,ByteBuffer.wrap(bytes),tap.epoch))
                last=presentationTimeUs
            }
        }
        return accountAcceptedPcm(buffer, rate, channels, encoding, if (stride > 0) audit else null) {
            super.handleBuffer(buffer,presentationTimeUs,encodedAccessUnitCount)
        }
    }
}
