package dev.localaudio.player.playback
class Item(val mediaId:String)
open class P{ companion object { const val REPEAT_MODE_OFF=0;const val REPEAT_MODE_ONE=1;const val REPEAT_MODE_ALL=2;const val STATE_IDLE=1;const val STATE_ENDED=4 };var mediaItemCount=1;var playbackState=3;var currentMediaItem:Item?=Item("7");var playWhenReady=false;var position=-1L;var next=0;var prev=0;var shuffleModeEnabled=false;var repeatMode=0;var pauseAtEndOfMediaItems=false;fun pause(){playWhenReady=false};fun play(){playWhenReady=true};fun seekToNextMediaItem(){next++};fun seekToPreviousMediaItem(){prev++};fun seekTo(ms:Long){position=ms}}
object PlaybackService{var commandPlayer:P?=null
set(v){if(field!==v) CommandReceiver.endSession(field);field=v}}
object DirectService{ var commandOwner:Any?=null
set(v){if(field!==v) CommandReceiver.endSession(field);field=v} }
enum class PlayMode{ORDER,ALL,ONE,SHUFFLE}
