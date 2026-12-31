package dev.localaudio.player.playback

import androidx.media3.common.Player
import dev.localaudio.player.audio.AcceptedPcm
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.audio.accountAcceptedPcm
import java.nio.ByteBuffer
import kotlin.random.Random

/** Production transition code, controlled listener order/dispatch, not a physical cursor. */
internal fun ownershipChecks() {
    for (length in listOf(4000L,5200L,11013L)) for (lag in listOf(0L,1L,60L,90L,888L))
    for (terminal in listOf("ready-first","playing-first","late-auto"))
    for (event in listOf("keep","pause","seek","repeat","shuffle","speed","queue","sleep","focus","route","usb","close")) {
        val r=Rig(2,n=3,first=length); val p=r.main
        r.start();r.time.until(length-15)
        val q=r.children.single()
        verify("handoff/no early promotion; gate fences both players",
            r.promoted==null && !p.released && p.pauseAtEndOfMediaItems && q.pauseAtEndOfMediaItems && q.currentPosition>0) {
            "n=$length child="+q.currentPosition }
        val head=q.currentPosition; r.time.t=length+lag
        when(event){
            "pause" -> p.pause()
            "seek" -> p.seekCurrent(200)
            "repeat" -> p.repeatMode=Player.REPEAT_MODE_ONE
            "shuffle" -> p.shuffleModeEnabled=true
            "speed" -> p.playbackParameters.speed=1.5f
            "queue" -> p.currentTimeline=Any()
            "sleep" -> MediaEndPolicy.sleep(p,true)
            "focus" -> p.playbackSuppressionReason=1
            "route" -> r.c.group="usb"
            "usb" -> UsbDirectStore.state=UsbDirectStore.S(true,false)
            "close" -> r.mx.close()
        }
        if(terminal=="late-auto"){
            p.basePosition=lag;p.refTime=r.time.t;p.currentMediaItemIndex=1
            r.mx.onMediaItemTransition(p.currentMediaItem,Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }else{
            p.basePosition=length;p.playWhenReady=false
            if(terminal=="playing-first") r.mx.onIsPlayingChanged(false)
            r.mx.onPlayWhenReadyChanged(false,Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
            if(terminal=="ready-first") r.mx.onIsPlayingChanged(false)
        }
        r.time.until(r.time.t+1)
        val want=event=="keep"
        verify("handoff/only authorised END or AUTO transfers identical successor cursor",if(want)
            r.promoted===q && p.releases==1 && !q.released && q.currentPosition>=head && q.seeks.isEmpty() &&
                !q.pauseAtEndOfMediaItems && !p.pauseAtEndOfMediaItems
            else r.promoted==null && q.releases==1 && !p.released && (!p.pauseAtEndOfMediaItems || event=="sleep")){
            "n=$length lag=$lag terminal=$terminal event=$event cursor=$head next="+q.currentPosition }
        UsbDirectStore.state=UsbDirectStore.S();r.close()
    }
    for(n in listOf(2,3)) {
        val r=Rig(2,n=n);r.start();r.time.until(5170);val q=r.children.single()
        r.time.t=12000;q.endItem();r.main.endItem()
        verify("handoff/late dual EOS never replays the completed shadow",
            r.promoted===q && (if(n==2) q.currentMediaItemIndex==1 && !q.playWhenReady && q.seeks.isEmpty()
                else q.currentMediaItemIndex==2 && q.playWhenReady && q.seeks.size==1)) { "n=$n" }
        r.close()
    }
    // Main-looper observers can report the same live transport more than once. A
    // re-observation is not a seek, queue replacement, route change or new output owner.
    for (at in listOf(2700L,3900L,4210L,4700L,5170L)) for (n in listOf(1,4,11)) {
        val r=Rig(2);r.start();r.time.until(at)
        val q=r.children.single()
        repeat(n) { r.mx.continueOverlap();r.time.until(r.time.t) }
        r.time.until(5199);r.main.endItem()
        verify("handoff/reobserving the same transaction never reopens B or drops its cursor",
            r.children.size==1 && r.promoted===q && q.plays==1 && !q.released && q.seeks.isEmpty()) {
            "at=$at observations=$n generations="+r.children.size+" firstReleased="+q.released }
        r.close()
    }
    // A genuine seek, even within the same track, must revoke the old generation.
    // Following callbacks for that seek may only reobserve the new one.
    for (at in listOf(3000L,4210L,4900L)) {
        val r=Rig(2);r.start();r.time.until(at)
        val old=r.children.single()
        r.main.seekCurrent(2700);r.time.until(at)
        repeat(3) { r.mx.continueOverlap();r.time.until(at) }
        r.time.until(at+2499);r.main.endItem()
        verify("handoff/seek invalidates old generation without revoking new lease",
            old.releases==1 && r.children.size==2 && r.promoted===r.children.last() &&
            r.promoted!==old && r.promoted?.plays==1){"at=$at children="+r.children.size}
        r.close()
    }
    for (at in listOf(0L, 2500L)) for (boundary in listOf("usb","sleep","suppress","owner")) {
        val r=Rig(2);r.start();r.time.until(at)
        when(boundary) {
            "usb"->UsbDirectStore.state=UsbDirectStore.S(true,false)
            "sleep"->MediaEndPolicy.sleep(r.main,true)
            "suppress"->r.main.playbackSuppressionReason=1
            "owner"->r.owns=false
        }
        r.time.until(5100)
        verify("handoff/invalid owner never creates a prebuffering second sink",
            r.children.isEmpty() && r.promoted==null){"at=$at boundary=$boundary children="+r.children.size}
        UsbDirectStore.state=UsbDirectStore.S();r.close()
    }
    for(n in listOf(0L,1L,999L,3001L,3999L)) {
        val r=Rig(2,first=n);r.start();r.time.until(6000)
        verify("handoff/short or unknown duration retains single owner",r.children.isEmpty() && !r.main.pauseAtEndOfMediaItems){"length=$n"}
        r.close()
    }
}

/** Check every byte in order; a matching aggregate duration or CRC is not enough. */
internal fun pcmAccountingChecks() {
    for(seed in 0 until 120) {
        val rng=Random(seed);val sink=ArrayList<Byte>();val expected=ArrayList<Byte>()
        for((i,frames) in listOf(0,1,2,31,0,rng.nextInt(200,801)).withIndex()){
            val frameBytes=listOf(2,4,6,8)[(seed+i)%4];val rate=listOf(44100,48000,96000)[i%3]
            val source=ByteArray(frames*frameBytes){ k -> (k*73+i*37+seed).toByte() }
            expected.addAll(source.toList())
            val buf=ByteBuffer.allocateDirect(source.size+7).put(ByteArray(7)).put(source)
            buf.flip().position(7)
            val observe=AcceptedPcm{b,r,ch,enc->
                check(b.isReadOnly && r==rate && ch==2 && enc==frameBytes)
                while(b.hasRemaining())sink+=b.get()
            }
            do{
                val want=if(rng.nextInt(5)==0)0 else minOf(buf.remaining(),rng.nextInt(1,111))
                val before=buf.position()
                val result=accountAcceptedPcm(buf,rate,2,frameBytes,observe){
                    buf.position(before+want); !buf.hasRemaining()
                }
                check(result==!buf.hasRemaining() && buf.position()==before+want)
            }while(buf.hasRemaining())
        }
        verify("PCM/input accounting invariant across partial/retry/zero/format changes", sink==expected){"seed=$seed"}
    }
}
