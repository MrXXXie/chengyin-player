package dev.localaudio.player.playback

import android.content.Intent
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dev.localaudio.player.audio.UsbDirectStore
import kotlin.math.abs

private data class Group(var n:Int=0,var failures:Int=0,var first:String="")
private val groups=linkedMapOf<String,Group>()
internal fun verify(id:String, ok:Boolean, info:()->String){val g=groups.getOrPut(id){Group()};g.n++;if(!ok){if(g.failures++==0)g.first=info()}}
private fun near(a:Float,b:Float)=abs(a-b)<0.0001f

private fun playbackChecks(smooth: Boolean) {
    // Exo repeats at the natural end when repeat-one is selected AND pause-at-end is false.
    // We check the flag we give Exo, not the sound produced by the simulated player.
    for(mode in 0..3)for(first in 0..2)for(next in 0..2)for(last in 0..2){
        val r=Rig(mode);for(x in listOf(first,next,last)){r.main.repeatMode=x
            verify("repeat/pause-at-end iff gap-mode and not repeat-one",r.main.pauseAtEndOfMediaItems==(mode==3&&x!=1)){"mode=$mode repeat=$x"}}
        r.close()
    }
    // Explicit use of two independent owners: run also when grant/read/revoke actions repeat out of order.
    val arb=runCatching{Class.forName("dev.localaudio.player.playback.MediaEndPolicy")}.getOrNull()
    if(arb!=null){val obj=arb.getDeclaredField("INSTANCE").get(null)
        val call=listOf("gap","sleep").map { arb.getDeclaredMethod(it,ExoPlayer::class.java,Boolean::class.javaPrimitiveType) }
        for(word in 0 until 4096){val p=ExoPlayer{0L};val bits=booleanArrayOf(false,false);var w=word
            repeat(6){val op=w and 3;w=w ushr 2;bits[op/2]=op%2==1;call[op/2].invoke(obj,p,bits[op/2])
                verify("end-gate/independent-owners",p.pauseAtEndOfMediaItems==bits.any{it}){"word=$word index=$it op=$op"}}}
        // The timer expires after END but before gap expiry; already-paused player releases the sleep flag immediately.
        for(at in listOf(0L,1L,125L,499L))for(kind in listOf("sleep","interrupt")){
            val r=Rig(3);r.start();r.time.until(1000);r.main.endItem();r.time.until(1000+at)
            if(kind=="sleep"){call[1].invoke(obj,r.main,true);call[1].invoke(obj,r.main,false)}
            else arb.methods.firstOrNull{it.name=="interrupt"}?.invoke(obj,r.main)
            r.time.until(1700);verify("gap/explicit in-gap timer intent is never lost",!r.main.playWhenReady&&r.main.seeks.isEmpty()){"at=$at kind=$kind"}
            r.close()
        }
    }else println("NOT_RUN baseline has no shared end-gate")
    for(mode in 1..3)for(buffer in listOf(false,true))for(wait in listOf(0L,7L,37L,89L,160L))for(cancel in listOf(false,true)){
        val r=Rig(mode);val p=r.main;r.start();r.time.until(400)
        if(buffer){p.playbackState=2;r.mx.onIsPlayingChanged(false)}
        p.currentMediaItemIndex=1;r.mx.onMediaItemTransition(p.currentMediaItem,Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        if(!buffer){r.time.until(407);p.playbackState=2;r.mx.onIsPlayingChanged(false)}
        if(cancel)p.pause()
        r.time.until(r.time.t+wait);p.playbackState=Player.STATE_READY
        if(cancel)p.play() else r.mx.onIsPlayingChanged(true)
        val t=r.time.t;val duration=if(cancel)360 else 120
        if (smooth) {
            // P16 60d5c72: zero endpoint slopes. Check every scheduled tick,
            // including the old 60 ms sample, and both fixed durations.
            var previous = 0f
            for (ms in 0..duration step 12) {
                r.time.until(t + ms)
                val x = ms.toDouble() / duration
                val expected = (3 * x * x - 2 * x * x * x).toFloat()
                val gain = p.volume
                verify("handoff/P16 buffered fade and pause revoke",
                    gain in previous..1f && near(gain, expected) && (ms != duration || gain == 1f)) {
                    "mode=$mode bufferFirst=$buffer wait=$wait cancel=$cancel ms=$ms gain=$gain expected=$expected"
                }
                previous = gain
            }
        } else {
            r.time.until(t+60);val mid=p.volume;r.time.until(t+duration);val end=p.volume
            verify("handoff/cause survives buffering; pause revokes",near(mid,60f/duration)&&near(end,1f)){"mode=$mode bufferFirst=$buffer wait=$wait cancel=$cancel mid=$mid end=$end"}
        }
        r.close()
    }
    // Preserve existing repeat/playlist-changed fade while already playing; natural AUTO stays at unity.
    for(mode in 1..3)for(reason in listOf(0,1,3)){val r=Rig(mode);r.start();r.time.until(400)
        r.mx.onMediaItemTransition(r.main.currentMediaItem,reason);r.time.until(460)
        verify("handoff/non-seek policy unchanged",near(r.main.volume,if(reason==1)1f else 0.5f)){"mode=$mode reason=$reason"}
        r.close()}
    // Simulate a delayed event loop. We demand the endpoint on its first run at/after the deadline, not realtime scheduling.
    for(mode in 1..3)for(late in listOf(361L,530L,900L)){val r=Rig(mode);r.start();r.time.t=late;r.time.until(late)
        verify("ramp/no cumulative late-tick drift",near(r.main.volume,1f)){"mode=$mode late=$late vol=${r.main.volume}"}
        r.mx.toggle();r.time.until(late);r.time.t+=late;r.time.until(r.time.t);r.time.until(r.time.t+800)
        verify("ramp/pause completion exactly once",!r.main.playWhenReady&&r.main.pauses==1){"late=$late pwr=${r.main.playWhenReady}"};r.close()}
    for(cancelAt in listOf(0L,1L,119L,359L)){val r=Rig(1);r.start();r.time.until(400);r.mx.toggle();r.time.until(400+cancelAt)
        r.mx.toggle();r.time.until(1300);verify("ramp/reverse invalidates pause",r.main.playWhenReady&&r.main.pauses==0&&near(r.main.volume,1f)){"cancel=$cancelAt"};r.close()}
    for(n in listOf(1,2,3,7))for(idx in 0 until n)for(rep in listOf(0,2))for(bound in listOf("keep","seek","owner","usb","suppress","route","queue","noisy","repeat","intent","close")){
        val r=Rig(3,n);val p=r.main;p.currentMediaItemIndex=idx;p.repeatMode=rep;r.start();r.time.until(1000);val next=p.nextMediaItemIndex;p.endItem()
        r.time.until(1200)
        when(bound){"seek"->p.seekCurrent(3);"owner"->r.owns=false;"usb"->UsbDirectStore.state=UsbDirectStore.S(true,false)
            "suppress"->p.playbackSuppressionReason=1;"route"->r.c.group="wired";"queue"->p.currentTimeline=Any()
            "noisy"->r.c.receivers.forEach{it.onReceive(r.c,Intent())};"repeat"->p.repeatMode=1
            "intent"->r.mx.onPlayWhenReadyChanged(false,1);"close"->r.mx.close()}
        r.time.until(1499);val before=p.seeks.isEmpty();r.time.until(2200);val expected=next!=-1&&bound=="keep"
        verify("gap/at-most-one authorized advance, never early",before&&p.seeks.size==(if(expected)1 else 0)&&p.playWhenReady==expected&&(!expected||p.currentMediaItemIndex==next)){"n=$n idx=$idx rep=$rep event=$bound seeks=${p.seeks}"}
        UsbDirectStore.state=UsbDirectStore.S();if(bound!="close")r.close()
    }
}
private fun probes(){
    // Neither probe by itself establishes an audible product defect.
    run{val r=Rig(2);r.start();r.time.until(5200);println("OBS overlap tail: outgoingDuration=5200; promotionMs=${r.at}; missingTailMs=${if(r.at>=0)5200-r.at else null}");r.close()}
    run{val r=Rig(2);r.start();r.time.until(5120);val q=r.children.single();val before=q.currentPosition
        r.time.t=5210;r.main.currentMediaItemIndex=1;r.main.basePosition=10;r.main.refTime=5210;r.mx.onMediaItemTransition(r.main.currentMediaItem,Player.MEDIA_ITEM_TRANSITION_REASON_AUTO);r.time.until(5210)
        println("OBS stalled crossfade: secondaryBeforeMs=$before; nextPositionMs=${r.promoted?.currentPosition?:r.main.currentPosition}; childReleased=${q.released}");r.close()}
    run{val r=Rig(3);r.start();r.time.until(1000);r.main.endItem();r.time.until(1130);r.main.pause() // intentionally no callback in this fake when already paused
        r.time.until(1510);println("OBS absence-of-callback: gapRestarted=${r.main.playWhenReady}; not the observed Android MediaController trace");r.close()}
}
fun main(args:Array<String>){
    for (device in listOf(null,0,48000,96000)) for (model in listOf(null,0,48000,96000))
    for (legacy in listOf(null,0,48000,96000)) {
        val values=mapOf("device:rate" to device,"model:rate" to model,"group:rate" to legacy)
        val found=systemMixRate(listOf("device","model","group")){values[it]}
        val expected=if((device?:model?:legacy)==48000)48000 else 0
        verify("rate/explicit follow beats fallback; unknown rates never resample",found==expected &&
            systemMixRate(emptyList()){48000}==0){"$device,$model,$legacy -> $found"}
    }
    for (sys in listOf(false,true)) for (direct in listOf(false,true)) for (active in listOf(false,true))
    for (key in listOf(null,"","bt","speaker")) for (clicked in listOf(null,"","bt","speaker")) {
        val calls=mutableListOf<String>(); var playing=true
        val ok=applyMixerSettings(sys,direct||active,key,clicked,{playing=false;calls+="pause"},
            {calls+=if(playing)"resume" else "paused-rebuild"})
        val want=sys && !(direct||active) && !key.isNullOrBlank() && key==clicked
        verify("apply/no direct or stale-route write; replacement snapshots paused",ok==want &&
            calls==(if(want) listOf("pause","paused-rebuild") else emptyList()) && playing!=want){"$sys/$direct/$active/$key/$clicked"}
    }
    playbackChecks("--p16-smoothstep" in args);ownershipChecks();pcmAccountingChecks();probes()
    groups.forEach{(k,v)->println("${if(v.failures==0)"PASS" else "FAIL"} ${v.n-v.failures}/${v.n} $k ${v.first}")}
    println("TOTAL ${groups.values.sumOf{it.n}} failures=${groups.values.sumOf{it.failures}}")
    check(groups.values.none{it.failures>0})
}
