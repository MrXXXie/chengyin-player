package androidx.media3.common
data class MediaItem(val mediaId:String,val durationMs:Long=5200L)
interface Player{
 class PositionInfo
 interface Listener{fun onRepeatModeChanged(repeatMode:Int){};fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int){};fun onPositionDiscontinuity(oldPosition:PositionInfo,newPosition:PositionInfo,reason:Int){};fun onMediaItemTransition(item:MediaItem?,reason:Int){};fun onIsPlayingChanged(isPlaying:Boolean){}}
 companion object{const val PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM=5;const val REPEAT_MODE_ONE=1;const val STATE_IDLE=1;const val STATE_READY=3;const val PLAYBACK_SUPPRESSION_REASON_NONE=0;const val DISCONTINUITY_REASON_SEEK=1;const val MEDIA_ITEM_TRANSITION_REASON_AUTO=1;const val MEDIA_ITEM_TRANSITION_REASON_SEEK=2}
}