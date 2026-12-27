package dev.localaudio.player.playback

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import dev.localaudio.player.MainActivity
import dev.localaudio.player.audio.UsbDirectPlayer
import dev.localaudio.player.audio.UsbDirectStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** A direct USB session has no active ExoPlayer to keep MediaSessionService foreground. */
class DirectService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Chengyin:USB")
            .apply { setReferenceCounted(false) }
    }

    private lateinit var session: MediaSession
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private var hasFocus = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { change ->
            // Never attenuate direct PCM/DoP or resume unexpectedly after an interruption.
            if (change < 0) pauseDirect()
        }.build()

    private fun pauseDirect() {
        val state=UsbDirectStore.snapshot()
        if (state.active && !state.paused) UsbDirectPlayer.pauseOrResume()
    }

    private fun releaseFocus() {
        if (hasFocus) audio.abandonAudioFocusRequest(focus)
        hasFocus=false
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("direct", "USB 直连播放", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this,1,Intent(this,DirectService::class.java)
            .setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession(this,"Chengyin USB").apply {
            setSessionActivity(open)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    if (UsbDirectStore.snapshot().paused) UsbDirectPlayer.pauseOrResume()
                }
                override fun onPause() = pauseDirect()
                override fun onStop() = UsbDirectPlayer.stop()
                override fun onSkipToNext() = UsbDirectPlayer.step(applicationContext,true)
                override fun onSkipToPrevious() = UsbDirectPlayer.step(applicationContext,false)
                override fun onSeekTo(pos:Long) = UsbDirectPlayer.seekTo(pos)
            })
        }
        val builder = Notification.Builder(this,"direct")
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken))
            .setSmallIcon(android.R.drawable.ic_media_play).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(Notification.Action.Builder(null,"停止",stop).build())
        startForeground(203,builder.setContentTitle("USB DAC 直连").build())
        scope.launch {
            UsbDirectStore.state.distinctUntilChangedBy { listOf(it.active,it.paused,it.trackId,it.title) }
                .collectLatest { state ->
                    val active=state.active
                    val paused=state.paused
                    val title=state.title
                    if (active && !paused) {
                        if (!hasFocus) hasFocus = audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                        if (!hasFocus) {
                            pauseDirect()
                            return@collectLatest
                        }
                        if (!lock.isHeld) lock.acquire()
                    } else {
                        if (lock.isHeld) lock.release()
                        releaseFocus()
                    }
                    session.setMetadata(MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE,title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST,state.artist)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION,state.durationMs).build())
                    session.setPlaybackState(PlaybackState.Builder().setActions(
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO)
                        .setState(when {
                            !active -> PlaybackState.STATE_STOPPED
                            paused -> PlaybackState.STATE_PAUSED
                            else -> PlaybackState.STATE_PLAYING
                        },state.positionMs,if(active && !paused) 1f else 0f).build())
                    session.isActive=active
                    if (!active) {
                        delay(800) // allow gap between adjacent tracks
                        if (!UsbDirectStore.snapshot().active) stopSelf()
                    } else notifications.notify(203,builder.setContentTitle(title)
                        .setContentText(if (paused) "USB DAC · 已暂停" else "USB DAC · 直连播放").build())
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action=="stop") UsbDirectPlayer.stop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        session.release()
        releaseFocus()
        if (lock.isHeld) lock.release()
        super.onDestroy()
    }

    companion object {
        fun start(context:Context) {
            context.startForegroundService(Intent(context, DirectService::class.java))
        }
    }
}
