package dev.localaudio.player.audio
import android.content.Context
import dev.localaudio.player.playback.PlayMode
data class Usb(val enabled:Boolean=false,val active:Boolean=false,val paused:Boolean=false,val trackId:Long=7,val durationMs:Long=2000,val positionMs:Long=300)
object UsbDirectStore{internal val outputGate=SystemOutputGate();var snap=Usb();fun snapshot()=snap}
object UsbDirectPlayer{var log="";fun toggle(c:Context){log="toggle"};fun mode(m:PlayMode){log=m.name};fun step(c:Context,b:Boolean){log="step:$b"};fun seekTo(ms:Long){log="seek:$ms"};fun pause(expectedTrack:Any?=null){if(expectedTrack!=null)beforeTimerPause?.invoke();if(expectedTrack==null||track===expectedTrack) log="pause"}
    var track:Any=Any(); var beforeTimerPause:(()->Unit)?=null
    fun timerTrack():Any?=if(UsbDirectStore.snapshot().active)track else null
    }
data class S(val mode:String="graphic",val graphicGains:List<Float> =List(10){0f},val preampDb:Float=0f,val enabled:Boolean=false,val key:String="",val bands:List<Int> =List(17){it})
class Box(var value:S)
object DspStore{val state=Box(S());fun init(c:Context){};fun applyPreset(k:String, enabled:Boolean=true){state.value=state.value.copy(key=k,enabled=enabled)};fun applyGraphic(g:List<Float>,p:Float,en:Boolean=true){state.value=state.value.copy(graphicGains=g,preampDb=p,enabled=en)};fun updateHeadphoneBandGain(b:Int,g:Float){};fun setEnabled(x:Boolean){state.value=state.value.copy(enabled=x)}}
