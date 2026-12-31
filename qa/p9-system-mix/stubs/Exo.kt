package androidx.media3.exoplayer
import androidx.media3.common.*
class ExoPlayer(val now:()->Long){
 data class PreloadConfiguration(val target:Long)
 class Params(var speed:Float=1f)
 val playbackParameters=Params();var currentTimeline:Any=Any();var pauseAtEndOfMediaItems=false;var repeatMode=0
 set(v){if(field!=v){field=v;listeners.toList().forEach{it.onRepeatModeChanged(v)}}}
 var shuffleModeEnabled=false;var playbackState=Player.STATE_READY;var playbackSuppressionReason=0;var playerError:Any?=null;var released=false;var preload:PreloadConfiguration?=null
 var nextOverride:Int?=null;var currentMediaItemIndex=0;val mediaItemCount get()=items.size;val nextMediaItemIndex get()=nextOverride?:(if(repeatMode==1)currentMediaItemIndex else if(currentMediaItemIndex+1<items.size)currentMediaItemIndex+1 else if(repeatMode==2)0 else -1)
 val items=mutableListOf<MediaItem>();val listeners=mutableListOf<Player.Listener>();val currentMediaItem get()=items.getOrNull(currentMediaItemIndex);val duration get()=currentMediaItem?.durationMs?:0L
 var vol=1f;val levels=mutableListOf<Pair<Long,Float>>();var volume:Float get()=vol;set(v){vol=v;levels+=now() to v}
 var playWhenReady=false;val isPlaying get()=playWhenReady && playbackState==Player.STATE_READY && playbackSuppressionReason==0 && !released
 var refTime=0L;var basePosition=0L;val currentPosition:Long get()=basePosition+if(isPlaying) now()-refTime else 0L
 val seeks=mutableListOf<Pair<Int,Long>>();var plays=0;var pauses=0;var releases=0
 fun setMediaItems(x:List<MediaItem>,i:Int,pos:Long){items.clear();items.addAll(x);currentMediaItemIndex=i;currentTimeline=Any();basePosition=pos;refTime=now()}
 fun getMediaItemAt(i:Int)=items[i];fun prepare(){}
 fun play(){if(!playWhenReady){plays++;refTime=now();playWhenReady=true;listeners.toList().forEach{it.onPlayWhenReadyChanged(true,1);it.onIsPlayingChanged(isPlaying)}}}
 fun pause(){if(playWhenReady){pauses++;basePosition=currentPosition;playWhenReady=false;listeners.toList().forEach{it.onPlayWhenReadyChanged(false,1);it.onIsPlayingChanged(false)}}}
 fun endItem(){basePosition=duration;playWhenReady=false;listeners.toList().forEach{it.onIsPlayingChanged(false);it.onPlayWhenReadyChanged(false,Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)}}
 fun release(){releases++;released=true;playWhenReady=false;listeners.clear()}
 fun addListener(l:Player.Listener){listeners+=l};fun removeListener(l:Player.Listener){listeners.remove(l)}
 fun setPreloadConfiguration(c:PreloadConfiguration){preload=c}
 fun seekToDefaultPosition(i:Int){currentMediaItemIndex=i;basePosition=0;refTime=now();seeks+=i to now()}
 fun seekCurrent(pos:Long){basePosition=pos;refTime=now();listeners.toList().forEach{it.onPositionDiscontinuity(Player.PositionInfo(),Player.PositionInfo(),Player.DISCONTINUITY_REASON_SEEK)}}
}