package dev.localaudio.player.playback
import android.content.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.*
import kotlin.coroutines.*
import java.util.PriorityQueue
import kotlin.math.*

/** Kotlin coroutines are real; simulated time and ExoPlayer callbacks are test doubles. No DAC/audio output. */
@OptIn(InternalCoroutinesApi::class)
internal class VTime:CoroutineDispatcher(),Delay{
 var t=0L; var seq=0L
 private class E(val at:Long,val pos:Long,val run:Runnable):Comparable<E>{var gone=false;override fun compareTo(o:E)=if(at==o.at)pos.compareTo(o.pos)else at.compareTo(o.at)}
 private val q=PriorityQueue<E>()
 private fun queue(at:Long,r:Runnable):DisposableHandle{val e=E(at,++seq,r);q+=e;return DisposableHandle{e.gone=true}}
 override fun dispatch(context:CoroutineContext,block:Runnable){queue(t,block)}
 override fun scheduleResumeAfterDelay(timeMillis:Long,continuation:CancellableContinuation<Unit>){val h=queue(t+timeMillis,Runnable{if(continuation.isActive)continuation.resume(Unit)});continuation.invokeOnCancellation{h.dispose()}}
 override fun invokeOnTimeout(timeMillis:Long,block:Runnable,context:CoroutineContext):DisposableHandle=queue(t+timeMillis,block)
 fun until(end:Long){require(end>=t);var n=0;while(q.peek()!=null && q.peek().at<=end){check(n++<100000);val e=q.remove();t=maxOf(t,e.at);if(!e.gone)e.run.run()};t=end}
}
internal class Rig(mode:Int,n:Int=2,first:Long=5200,second:Long=5500,replay:Boolean=false,val rate:Float=1f){
 val time=VTime();val scope=CoroutineScope(time+SupervisorJob());val c=Context();val main=ExoPlayer{time.t};val children=mutableListOf<ExoPlayer>();var owns=true;var promoted:ExoPlayer?=null;var at=-1L;val mx:MixerTransitions
 init{android.os.SystemClock.now={time.t};val pref=c.getSharedPreferences("system_mix",0);pref.values["speaker:transition"]=mode;pref.values["speaker:rg"]=if(replay)1 else 0;pref.values["speaker:fallback"]=-9;c.getSharedPreferences("track_gain",0).values["0"]=-12f; main.setMediaItems(List(n){MediaItem(it.toString(),if(it==0)first else second)},0,0);main.playbackParameters.speed=rate
 mx=MixerTransitions(c,MixerEffects.read("speaker"){pref.getInt(it,0)},scope,main,{owns},{ExoPlayer{time.t}.also{children+=it}}, {}, {promoted=it;at=time.t;owns=false;main.release()});mx.attach()}
 fun start(){main.play();time.until(time.t)}
 fun close(){mx.close();scope.cancel();time.until(time.t)}
}
