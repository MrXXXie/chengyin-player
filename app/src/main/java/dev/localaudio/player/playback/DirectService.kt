package dev.localaudio.player.playback

import dev.localaudio.player.audio.AudioTrace

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import dev.localaudio.player.audio.DirectLease
import dev.localaudio.player.audio.serviceKey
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

    private val lease = DirectLease({ lock.isHeld }, { lock.acquire(it) }, { lock.release() })

    private fun maintainLease(): Boolean = try {
        lease.maintain(SystemClock.elapsedRealtime())
        true
    } catch (e: RuntimeException) {
        Log.e("DirectService", "Unable to maintain USB wake lock", e)
        pauseDirect()
        UsbDirectStore.update { it.copy(isError = true, message = "后台唤醒锁不可用，已请求暂停") }
        false
    }

    private fun endLease() {
        try { lease.end() }
        catch (e: RuntimeException) { Log.e("DirectService", "USB wake lock release failed", e) }
    }

    private lateinit var session: MediaSession
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private var focus: AudioFocusRequest? = null
    private val hasFocus get() = focus != null

    private fun requestFocus(): Boolean {
        if (hasFocus) return true
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { change ->
                if (focus === request && change < 0) {
                    AudioTrace.record(AudioTrace.Event.FOCUS_LOSS, value = change.toLong())
                    // Pause even for ducking. A later gain never starts USB playback.
                    releaseFocus()
                    endLease()
                    UsbDirectPlayer.pause("音频焦点被占用，已暂停，请手动继续")
                }
            }.build()
        val granted = try {
            audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (e: RuntimeException) {
            Log.w("DirectService", "Focus request failed", e)
            false
        }
        AudioTrace.record(if (granted) AudioTrace.Event.FOCUS_GAIN else AudioTrace.Event.FOCUS_DENIED)
        if (granted) focus = request
        return granted
    }

    private fun pauseDirect() = UsbDirectPlayer.pause()

    private fun releaseFocus() {
        val request = focus ?: return
        focus = null
        try { audio.abandonAudioFocusRequest(request) }
        catch (e: RuntimeException) { Log.w("DirectService", "Focus release failed", e) }
    }

    override fun onBind(intent: Intent?) = null

    private val commandToken = Any()

    override fun onCreate() {
        super.onCreate()
        CommandReceiver.endSession(commandOwner)
        commandOwner = commandToken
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
            while (isActive) {
                delay(DirectLease.CHECK_MS)
                val state = UsbDirectStore.snapshot()
                if (hasFocus && state.active && !state.paused) maintainLease()
            }
        }
        scope.launch {
            UsbDirectStore.state.distinctUntilChangedBy { it.serviceKey }
                .collectLatest { state ->
                    val active=state.active
                    val paused=state.paused
                    val title=state.title
                    if (active && state.focusRequest != 0L) {
                        // A probe admitted before the user selected USB may still be inside nativeOpen.
                        // Wait off the critical audio path; never run a second backend in that window.
                        UsbDirectStore.outputGate.awaitProbeClose()
                        val live = UsbDirectStore.snapshot()
                        if (!live.enabled || !live.active || live.focusRequest != state.focusRequest) return@collectLatest
                        if (!requestFocus()) {
                            endLease()
                            UsbDirectPlayer.pause("未获音频焦点，请稍后手动重试")
                        } else if (maintainLease()) {
                            PlaybackService.beforeDirectGrant()
                            UsbDirectPlayer.grant(state.focusRequest)
                        }
                        return@collectLatest
                    }
                    if (active && !paused && !hasFocus) {
                        UsbDirectPlayer.pause("音频焦点已失效，请手动继续")
                        return@collectLatest
                    }
                    if (paused || state.isError) {
                        endLease()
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
                        // Keep an existing lease through the queue handoff. collectLatest cancels
                        // this block when the next track opens. Never acquire for an idle service.
                        delay(DirectLease.GAP_MS)
                        if (!UsbDirectStore.snapshot().active) {
                            endLease()
                            releaseFocus()
                            stopSelf()
                        }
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
        CommandReceiver.endSession(commandToken)
        if (commandOwner === commandToken) commandOwner = null
        scope.cancel()
        if (UsbDirectStore.snapshot().active) UsbDirectPlayer.interrupt("直连服务已结束，请手动继续")
        try {
            endLease()
            releaseFocus()
            session.release()
        } finally {
            super.onDestroy()
        }
    }

    companion object {
        internal var commandOwner: Any? = null
            private set

        fun start(context:Context) {
            context.startForegroundService(Intent(context, DirectService::class.java))
        }
    }
}
