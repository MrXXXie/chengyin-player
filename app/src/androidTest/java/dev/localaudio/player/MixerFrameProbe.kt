package dev.localaudio.player

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import dev.localaudio.player.audio.AcceptedPcm
import dev.localaudio.player.audio.AnalysisSink
import dev.localaudio.player.playback.MixerTransitions
import dev.localaudio.player.playback.MixerEffects
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

/** AVD only. Local synthetic, low-level nonmusic. No service, user library or shared output
 * settings. Each private AudioTrack is forcibly silent. This tests decoder -> sink INPUT,
 * not post-volume PCM, physical uninterrupted time, AudioTrack drain or DAC bit accuracy. */
@UnstableApi
internal class MixerFrameProbe(private val ins: Instrumentation, private val report: StringBuilder) {
    private data class Clip(val tag: Int, val rate: Int, val frames: Int) {
        val data = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (i in 0 until frames) {
                putShort((i % 509 - 254).toShort())
                putShort(((tag * 137 + i / 509) % 509 - 254).toShort())
            }
        }.array()
        fun write(f: File) {
            val h=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt(data.size+36).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(2).putInt(rate).putInt(rate*4)
                .putShort(4).putShort(16).put("data".toByteArray()).putInt(data.size)
            f.outputStream().use { it.write(h.array()); it.write(data) }
        }
    }
    private class Ordered(private val source: List<Clip>): AcceptedPcm {
        var bytes=0; var first:String?=null; private var item=0; private var offset=0
        override fun consume(bytes: ByteBuffer, rate: Int, channels: Int, encoding: Int) {
            while(bytes.hasRemaining()) {
                while(item < source.size && offset == source[item].data.size) { item++; offset=0 }
                val v=bytes.get()
                val c=source.getOrNull(item)
                if (first==null && (c==null || c.data[offset]!=v || c.rate!=rate ||
                    channels!=2 || encoding!=C.ENCODING_PCM_16BIT))
                    first="byte="+this.bytes+" trackOrdinal="+item+" byteInTrack="+offset+
                        " rate="+rate+" channels="+channels+" encoding="+encoding
                this.bytes++; if(c!=null) offset++
            }
        }
        val expected get()=source.sumOf{it.data.size}
    }

    // Probe only. A call to play and an AudioSink clock are not an acoustic observation.
    // The real AudioTrack below is forcibly muted even when the requested mix gain is > 0.
    private class Life {
        var plays=0;var pauses=0;var resets=0;var armed=false;var requestedGain=0f
        var firstPositionUs:Long?=null;var lastPositionUs:Long?=null
        val events=ArrayList<String>()
        fun mark(s:String) {
            if (events.size<40) events.add(s+"@"+android.os.SystemClock.elapsedRealtime())
        }
        fun clock(us:Long) {
            if (armed && requestedGain>0f && us>=0) {
                if (firstPositionUs==null) firstPositionUs=us
                lastPositionUs=us
            }
        }
    }

    fun run(which:String) {
        check(which in setOf("all","same","rate","short","overlap"))
        val cases=listOf(
            Triple("same",0,listOf(Clip(1,48000,12031),Clip(2,48000,3827),Clip(3,48000,19001))),
            Triple("rate",0,listOf(Clip(1,44100,9943),Clip(2,48000,11017),Clip(3,32000,8765))),
            Triple("short",0,listOf(Clip(1,48000,0),Clip(2,48000,1),Clip(3,48000,31),Clip(4,48000,4019))),
            Triple("overlap",2,listOf(Clip(1,32000,166400),Clip(2,32000,176000))))
        val failed=mutableListOf<String>()
        for((name,mode,clips) in cases.filter{which=="all"||which==it.first}) {
            runCatching { one(name,mode,clips) }.onFailure {
                failed+=name;report.appendLine("FAIL $name "+it.message)
            }.onSuccess { report.appendLine("PASS $name at decoder -> sink INPUT only") }
        }
        check(failed.isEmpty()) {"failed="+failed.joinToString()}
    }

    private fun one(name:String, mode:Int, clips:List<Clip>) {
        val ctx=ins.targetContext
        val dir=Files.createTempDirectory(ctx.cacheDir.toPath(),"dot-pcm-").toFile()
        val prefKey=dir.name
        val scope=CoroutineScope(Dispatchers.Main.immediate+SupervisorJob())
        val testContext=object:ContextWrapper(ctx) {
            override fun getSharedPreferences(name:String, mode:Int): SharedPreferences =
                if(name=="system_mix" || name=="track_gain") ctx.getSharedPreferences(prefKey,0)
                else super.getSharedPreferences(name,mode)
        }
        val files=ArrayList<File>(); val counts=ArrayList<Ordered>()
        val end=CountDownLatch(1); val cues=mutableListOf<String>()
        val lives=ArrayList<Life>();val ids=java.util.IdentityHashMap<ExoPlayer,Int>();var promotedId=-1
        var error:String?=null; var promoted=0; var owner:ExoPlayer?=null;var mx:MixerTransitions?=null
        try {
            clips.forEachIndexed { i,c -> val f=File(dir,"$i.wav");files+=f;c.write(f) }
            ctx.getSharedPreferences(prefKey,0).edit().putInt("probe:transition",mode).commit()
            ins.runOnMainSync {
                fun build(expect:List<Clip>):ExoPlayer {
                    val sinkAudit=Ordered(expect);counts+=sinkAudit
                    val id=counts.lastIndex;val life=Life();lives+=life
                    val renderers=object:DefaultRenderersFactory(ctx) {
                        override fun buildAudioSink(context:Context, enableFloatOutput:Boolean,
                            enableAudioTrackPlaybackParams:Boolean):AudioSink {
                            val real=checkNotNull(super.buildAudioSink(context,enableFloatOutput,enableAudioTrackPlaybackParams))
                            real.setVolume(0f)
                            val silent=object:ForwardingAudioSink(real) {
                                override fun setVolume(volume:Float) {
                                    life.requestedGain=volume;super.setVolume(0f)
                                }
                                override fun play() {
                                    super.play();life.armed=true;life.plays++
                                }
                                override fun pause() {
                                    super.pause();life.armed=false;life.pauses++
                                }
                                override fun reset() {
                                    super.reset();life.armed=false;life.resets++
                                }
                                override fun getCurrentPositionUs(sourceEnded:Boolean):Long =
                                    super.getCurrentPositionUs(sourceEnded).also(life::clock)
                            }
                            return AnalysisSink(silent,sinkAudit)
                        }
                    }
                    val p=ExoPlayer.Builder(ctx,renderers).build()
                    ids[p]=id;life.mark("created")
                    p.addListener(object:Player.Listener {
                        override fun onTimelineChanged(timeline:Timeline,reason:Int) {
                            life.mark("timeline/"+reason+"/index="+p.currentMediaItemIndex)
                        }
                        override fun onPositionDiscontinuity(oldPosition:Player.PositionInfo,
                            newPosition:Player.PositionInfo,reason:Int) {
                            life.mark("discontinuity/"+reason+"/index="+newPosition.mediaItemIndex)
                        }
                        override fun onIsPlayingChanged(isPlaying:Boolean) {
                            life.mark("playing="+isPlaying+"/state="+p.playbackState)
                        }
                        override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                            life.mark("intent="+playWhenReady+"/reason="+reason)
                        }
                        override fun onPlaybackStateChanged(playbackState:Int) {
                            if(owner===p && playbackState==Player.STATE_ENDED) end.countDown()
                        }
                        override fun onPlayerError(e:PlaybackException) {
                            error="Media3 error="+e.errorCodeName; end.countDown()
                        }
                    })
                    return p
                }
                val p=build(if(mode==2) clips.take(1) else clips);owner=p
                mx=MixerTransitions(testContext,MixerEffects.read("probe"){ testContext.getSharedPreferences("system_mix", 0).getInt(it, 0) },scope,p,{owner===p},{build(clips.drop(1))},{cues+=it}) { q->
                    promoted++;promotedId=ids.getValue(q);lives[promotedId].mark("promoted");owner=q;p.release()
                    // No more overlaps are possible in this two-item case.
                }.also{it.attach()}
                p.setMediaItems(files.map {MediaItem.fromUri(Uri.fromFile(it))});p.prepare();p.play()
            }
            check(end.await(35,TimeUnit.SECONDS)){"timeout; cues="+cues}
            check(error==null) {error ?: "unknown"}
        } finally {
            ins.runOnMainSync { mx?.close(); scope.cancel(); owner?.release();owner=null }
            files.forEach { it.delete() };dir.delete();ctx.deleteSharedPreferences(prefKey)
        }
        require(counts.isNotEmpty())
        counts.forEachIndexed { i,o ->
            val life=lives[i]
            report.appendLine("$name generation=$i promoted="+(i==promotedId)+
                " sinkPlay="+life.plays+" sinkPause="+life.pauses+" sinkReset="+life.resets+
                " positiveRequestedGainClockUs="+life.firstPositionUs+".."+life.lastPositionUs+
                " playerEvents="+life.events)
            report.appendLine("$name sink=$i acceptedFrames="+o.bytes/4+" expectedFrames="+o.expected/4+
                " firstMismatch="+(o.first ?: "none")+" promotions="+promoted+" cues="+cues)
        }
        check(counts.all{it.bytes==it.expected&&it.first==null}){"ordered PCM mismatch"}
        check(if(mode==2) promoted==1 && counts.size==2 && cues.contains("ITEM_END_CURSOR_NOT_VERIFIED")
            else promoted==0 && counts.size==1){"handoff/endpoint mismatch"}
    }
}
