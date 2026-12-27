package dev.localaudio.player.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dev.localaudio.player.MainActivity
import dev.localaudio.player.audio.ExclusiveProbe
import dev.localaudio.player.audio.OboeAudioOutputProvider
import dev.localaudio.player.audio.OboeNative
import dev.localaudio.player.audio.OboeRenderersFactory
import dev.localaudio.player.audio.OutputMode
import dev.localaudio.player.audio.OutputStateStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var audioManager: AudioManager
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private var fallingBack = false

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val savedKey = prefs.getString(KEY_MODE, OutputMode.MIXER.key) ?: OutputMode.MIXER.key
        val savedDeviceId = prefs.getInt(KEY_DEVICE_ID, -1)
        val savedDeviceName = prefs.getString(KEY_DEVICE_NAME, "") ?: ""
        val initialMode = if (savedKey == OutputMode.EXCLUSIVE.key && OboeNative.available) {
            OutputMode.EXCLUSIVE
        } else {
            OutputMode.MIXER
        }
        OutputStateStore.update {
            it.copy(
                mode = initialMode,
                usbDeviceId = savedDeviceId,
                usbDeviceName = savedDeviceName,
                lastMessage = if (savedKey == OutputMode.EXCLUSIVE.key && !OboeNative.available) {
                    "独占原生库不可用，已回退系统混音"
                } else {
                    it.lastMessage
                }
            )
        }
        val exo = buildPlayer(initialMode, savedDeviceId)
        player = exo
        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, exo)
            .setSessionActivity(pending)
            .build()
    }

    private fun audioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private fun buildPlayer(mode: OutputMode, deviceId: Int): ExoPlayer {
        val renderers = if (mode == OutputMode.EXCLUSIVE) {
            OboeRenderersFactory(this, OboeAudioOutputProvider(deviceId))
        } else {
            DefaultRenderersFactory(this)
        }
        val p = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(audioAttributes(), true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setHandleAudioBecomingNoisy(true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackError(error)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && OutputStateStore.state.value.mode == OutputMode.EXCLUSIVE) {
                    OutputStateStore.update {
                        it.copy(
                            lastMessage = "正在以 AAudio 独占播放",
                            activeEvidence = it.activeEvidence
                        )
                    }
                }
            }
        })
        return p
    }

    private fun rebuildPlayer(newMode: OutputMode, newDeviceId: Int) {
        val old = player
        val items: List<MediaItem> = if (old == null) {
            emptyList()
        } else {
            val list = ArrayList<MediaItem>(old.mediaItemCount)
            for (i in 0 until old.mediaItemCount) list.add(old.getMediaItemAt(i))
            list
        }
        val index = old?.currentMediaItemIndex ?: 0
        val position = old?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val playWhenReady = old?.playWhenReady ?: false
        val repeatMode = old?.repeatMode ?: Player.REPEAT_MODE_OFF
        val shuffle = old?.shuffleModeEnabled ?: false
        val newPlayer = buildPlayer(newMode, newDeviceId)
        if (items.isNotEmpty()) {
            newPlayer.setMediaItems(items, index.coerceIn(0, items.size - 1), position)
            newPlayer.repeatMode = repeatMode
            newPlayer.shuffleModeEnabled = shuffle
            newPlayer.prepare()
        }
        newPlayer.playWhenReady = playWhenReady
        session?.setPlayer(newPlayer)
        player = newPlayer
        old?.release()
    }

    private fun handlePlaybackError(error: PlaybackException) {
        if (fallingBack) return
        if (OutputStateStore.state.value.mode != OutputMode.EXCLUSIVE) return
        fallingBack = true
        try {
            val old = player
            val items: List<MediaItem> = if (old == null) {
                emptyList()
            } else {
                val list = ArrayList<MediaItem>(old.mediaItemCount)
                for (i in 0 until old.mediaItemCount) list.add(old.getMediaItemAt(i))
                list
            }
            val index = old?.currentMediaItemIndex ?: 0
            val position = old?.currentPosition?.coerceAtLeast(0L) ?: 0L
            val wasPlaying = old?.playWhenReady ?: true
            val reason = (error.cause?.message ?: error.message ?: "unknown").take(200)
            prefs.edit().putString(KEY_MODE, OutputMode.MIXER.key).apply()
            OutputStateStore.update {
                it.copy(
                    mode = OutputMode.MIXER,
                    lastMessage = "独占输出失败，已回退系统混音：$reason",
                    activeEvidence = ""
                )
            }
            val newPlayer = buildPlayer(OutputMode.MIXER, -1)
            if (items.isNotEmpty()) {
                newPlayer.setMediaItems(items, index.coerceIn(0, items.size - 1), position)
                newPlayer.repeatMode = old?.repeatMode ?: Player.REPEAT_MODE_OFF
                newPlayer.shuffleModeEnabled = old?.shuffleModeEnabled ?: false
                newPlayer.prepare()
            }
            newPlayer.playWhenReady = wasPlaying
            session?.setPlayer(newPlayer)
            player = newPlayer
            old?.release()
        } finally {
            fallingBack = false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_MODE -> {
                val want = intent.getStringExtra(EXTRA_MODE) ?: OutputMode.MIXER.key
                scope.launch {
                    if (want == OutputMode.EXCLUSIVE.key) {
                        val devId = prefs.getInt(KEY_DEVICE_ID, -1)
                        OutputStateStore.update { it.copy(lastMessage = "正在验证 AAudio 独占支持…") }
                        val attempts = withContext(Dispatchers.IO) {
                            ExclusiveProbe.probe(devId, intArrayOf(48000))
                        }
                        if (attempts.any { it.success }) {
                            prefs.edit().putString(KEY_MODE, OutputMode.EXCLUSIVE.key).apply()
                            OutputStateStore.update {
                                it.copy(
                                    mode = OutputMode.EXCLUSIVE,
                                    attempts = attempts,
                                    activeEvidence = "",
                                    lastMessage = "已切换到 AAudio 独占（48000Hz 探测通过）"
                                )
                            }
                            rebuildPlayer(OutputMode.EXCLUSIVE, devId)
                        } else {
                            prefs.edit().putString(KEY_MODE, OutputMode.MIXER.key).apply()
                            OutputStateStore.update {
                                it.copy(
                                    mode = OutputMode.MIXER,
                                    attempts = attempts,
                                    activeEvidence = "",
                                    lastMessage = "当前设备无法获得 AAudio 独占，已按 fail-closed 保持系统混音"
                                )
                            }
                        }
                    } else {
                        prefs.edit().putString(KEY_MODE, OutputMode.MIXER.key).apply()
                        OutputStateStore.update {
                            it.copy(
                                mode = OutputMode.MIXER,
                                lastMessage = "已切换到系统混音输出（48kHz 混音器）",
                                activeEvidence = ""
                            )
                        }
                        rebuildPlayer(OutputMode.MIXER, -1)
                    }
                }
            }

            ACTION_SET_DEVICE -> {
                val id = intent.getIntExtra(EXTRA_DEVICE_ID, -1)
                val name = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: ""
                prefs.edit().putInt(KEY_DEVICE_ID, id).putString(KEY_DEVICE_NAME, name).apply()
                OutputStateStore.update { it.copy(usbDeviceId = id, usbDeviceName = name) }
                val curKey = prefs.getString(KEY_MODE, OutputMode.MIXER.key)
                scope.launch {
                    if (curKey == OutputMode.EXCLUSIVE.key) {
                        val attempts = withContext(Dispatchers.IO) {
                            ExclusiveProbe.probe(id, intArrayOf(48000))
                        }
                        if (attempts.any { it.success }) {
                            OutputStateStore.update {
                                it.copy(attempts = attempts, activeEvidence = "", lastMessage = "输出设备已切换为 $name")
                            }
                            rebuildPlayer(OutputMode.EXCLUSIVE, id)
                        } else {
                            prefs.edit().putString(KEY_MODE, OutputMode.MIXER.key).apply()
                            OutputStateStore.update {
                                it.copy(
                                    mode = OutputMode.MIXER,
                                    attempts = attempts,
                                    lastMessage = "$name 不支持 AAudio 独占，已回退系统混音",
                                    activeEvidence = ""
                                )
                            }
                            rebuildPlayer(OutputMode.MIXER, id)
                        }
                    } else {
                        OutputStateStore.update {
                            it.copy(lastMessage = "已选择输出设备：$name（当前为系统混音）")
                        }
                    }
                }
            }

            ACTION_TEST_EXCLUSIVE -> {
                val devId = intent.getIntExtra(EXTRA_DEVICE_ID, prefs.getInt(KEY_DEVICE_ID, -1))
                scope.launch {
                    OutputStateStore.update {
                        it.copy(lastMessage = "正在探测 AAudio 独占（44100/48000/96000/192000 Hz）…", attempts = emptyList())
                    }
                    val attempts = withContext(Dispatchers.IO) { ExclusiveProbe.probe(devId) }
                    val okCount = attempts.count { it.success }
                    OutputStateStore.update {
                        it.copy(
                            attempts = attempts,
                            lastMessage = "独占探测完成：$okCount/${attempts.size} 个采样率获得 EXCLUSIVE"
                        )
                    }
                }
            }

            else -> return super.onStartCommand(intent, flags, startId)
        }
        return START_NOT_STICKY
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        player = null
        super.onDestroy()
    }

    companion object {
        const val PREFS = "output_prefs"
        const val KEY_MODE = "mode"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_DEVICE_NAME = "device_name"
        const val ACTION_SET_MODE = "dev.localaudio.player.action.SET_MODE"
        const val ACTION_SET_DEVICE = "dev.localaudio.player.action.SET_DEVICE"
        const val ACTION_TEST_EXCLUSIVE = "dev.localaudio.player.action.TEST_EXCLUSIVE"
        const val EXTRA_MODE = "mode"
        const val EXTRA_DEVICE_ID = "device_id"
        const val EXTRA_DEVICE_NAME = "device_name"
    }
}
