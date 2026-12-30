package dev.localaudio.player.playback

import dev.localaudio.player.audio.AudioTrace

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.provider.MediaStore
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
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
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
    private var outputRequest = 0L

    // ---------------------------------------------------------------------------------------
    // S1：MediaSession 连接 / 命令 / 媒体条目收口
    // PlaybackService 是 MediaSessionService，需保持 exported=true（系统媒体键、媒体控件绑定），
    // 所以不能给整个 Service 加权限，而是在 Callback 层做白名单 + 最小命令集。
    // 白名单保守最小集：本 App + SystemUI（通知/锁屏媒体控件）+ 蓝牙（蓝牙媒体键/AVRCP）。
    // Android Auto / 车机（如 com.google.android.projection.gearhead）等其它系统包默认拒绝（未验证）；
    // 若后续需要支持，必须在目标设备实测后逐项加入，不要泛化成“所有系统应用”。
    // ---------------------------------------------------------------------------------------
    private val ownSessionCommands: SessionCommands =
        MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
            .add(SessionCommand(ACTION_SET_MODE, Bundle.EMPTY))
            .add(SessionCommand(ACTION_SET_DEVICE, Bundle.EMPTY))
            .add(SessionCommand(ACTION_TEST_EXCLUSIVE, Bundle.EMPTY))
            .build()

    private val sessionCallback = object : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            if (!isTrustedController(controller)) {
                return MediaSession.ConnectionResult.reject()
            }
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (isOwnUiController(controller)) {
                // 本 App 的 UI 通过 MediaController.setMediaItems/addMediaItems 建队列，
                // 必须保留 COMMAND_SET_MEDIA_ITEM / COMMAND_CHANGE_MEDIA_ITEMS：Media3 1.11.2 的
                // MediaControllerImplBase 在命令缺失时会静默丢弃 setMediaItems（已用 javap 核对字节码），
                // 若一并移除会导致本 App 自己无法播放。条目内容由 onSetMediaItems/onAddMediaItems 再校验。
                builder.setAvailableSessionCommands(ownSessionCommands)
            } else {
                // 系统媒体控制（SystemUI / 蓝牙）以及 Media3 内部通知控制器只保留播放控制，
                // 不允许注入/替换媒体条目，也不暴露自用会话命令。
                // 注意：MediaSessionService.onStartCommand 会把 CUSTOM_NOTIFICATION_ACTION Intent 交给
                // MediaNotificationManager.onCustomAction，再由内部通知控制器 sendCustomCommand；
                // 若不排除通知控制器，外部显式 Intent 可能借此绕过包名校验执行自用命令（1.11.2 已 javap 核对）。
                builder.setAvailablePlayerCommands(
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                        .remove(Player.COMMAND_SET_MEDIA_ITEM)
                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .build()
                )
            }
            return builder.build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            // 自用输出控制命令（SET_MODE / SET_DEVICE / TEST_EXCLUSIVE）仅本 App 可执行。
            // 内部通知控制器虽与 App 同包名，但不允许经它执行这些命令。
            if (!isOwnUiController(controller)) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            when (customCommand.customAction) {
                ACTION_SET_MODE -> handleSetMode(args.getString(EXTRA_MODE) ?: "")
                ACTION_SET_DEVICE -> handleSetDevice(
                    args.getInt(EXTRA_DEVICE_ID, -1),
                    args.getString(EXTRA_DEVICE_NAME) ?: ""
                )
                ACTION_TEST_EXCLUSIVE -> handleTestExclusive(
                    args.getInt(EXTRA_DEVICE_ID, prefs.getInt(KEY_DEVICE_ID, -1))
                )
                else -> return Futures.immediateFuture(SessionResult(androidx.media3.session.SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            if (!allowsMediaItems(controller, mediaItems)) {
                return Futures.immediateFailedFuture<List<MediaItem>>(SecurityException(MEDIA_ITEMS_DENIED))
            }
            return Futures.immediateFuture<List<MediaItem>>(mediaItems)
        }

        override fun onSetMediaItems(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (!allowsMediaItems(controller, mediaItems)) {
                return Futures.immediateFailedFuture<MediaSession.MediaItemsWithStartPosition>(
                    SecurityException(MEDIA_ITEMS_DENIED)
                )
            }
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val savedKey = prefs.getString(KEY_MODE, OutputMode.MIXER.key) ?: OutputMode.MIXER.key
        val savedDeviceId = prefs.getInt(KEY_DEVICE_ID, -1)
        val savedDeviceName = prefs.getString(KEY_DEVICE_NAME, "") ?: ""
        val initialMode = if (savedKey == OutputMode.EXCLUSIVE.key) {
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
                    "独占原生库不可用，请手动选择其他输出"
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
            .setCallback(sessionCallback)
            .setSessionActivity(pending)
            .build()
    }

    private fun isTrustedController(controller: MediaSession.ControllerInfo): Boolean =
        when (controller.packageName) {
            packageName, "com.android.systemui", "com.android.bluetooth" -> true
            else -> false
        }

    // 与 Media3 1.11.2 MediaSessionImpl.isMediaNotificationController() 相同的判定：
    // MediaSessionService 内部通知控制器携带该 connectionHints 键（controllerVersion != 0）。
    private fun isNotificationController(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == packageName &&
            controller.controllerVersion != 0 &&
            (controller.connectionHints?.getBoolean(NOTIFICATION_CONTROLLER_HINT, false) ?: false)

    private fun isOwnUiController(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == packageName && !isNotificationController(controller)

    /**
     * 仅放行本 App 下发的本地媒体条目：scheme 必须是 content，authority 必须是 MediaStore("media")
     * 或本 App 曲库导入接受的系统 SAF 文档提供方（与 LibraryRepository.localProviders 保持一致）。
     * http/https/file/android.resource/第三方 App content URI 以及无本地配置的条目一律拒绝。
     */
    private fun allowsMediaItems(
        controller: MediaSession.ControllerInfo,
        items: List<MediaItem>
    ): Boolean = isOwnUiController(controller) && items.all { acceptsLocalItem(it) }

    private fun audioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    private fun buildPlayer(mode: OutputMode, deviceId: Int): ExoPlayer {
        val renderers = if (mode == OutputMode.EXCLUSIVE) {
            OboeRenderersFactory(this, OboeAudioOutputProvider(deviceId))
        } else {
            dev.localaudio.player.audio.MeteredRenderers(this)
        }
        val p = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(audioAttributes(), true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setHandleAudioBecomingNoisy(true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (player === p) {
                    AudioTrace.record(AudioTrace.Event.SYSTEM_ERROR, value = error.errorCode.toLong())
                    handlePlaybackError(error)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player === p && playbackState == Player.STATE_BUFFERING)
                    AudioTrace.record(AudioTrace.Event.SYSTEM_BUFFERING)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player === p) AudioTrace.record(if (isPlaying) AudioTrace.Event.SYSTEM_PLAY else AudioTrace.Event.SYSTEM_IDLE)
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
        if (OutputStateStore.state.value.mode != OutputMode.EXCLUSIVE) return
        player?.pause()
        val reason = (error.cause?.message ?: error.message ?: "未知原因").take(200)
        OutputStateStore.update {
            it.copy(lastMessage = "独占播放失败，已暂停。请重试或手动切换输出。$reason", activeEvidence = "")
        }
    }

    private fun handleSetMode(want: String) {
        when (want) {
            OutputMode.EXCLUSIVE.key -> requestExclusive(prefs.getInt(KEY_DEVICE_ID, -1), null)
            OutputMode.MIXER.key -> {
                ++outputRequest
                prefs.edit().putString(KEY_MODE, want).apply()
                OutputStateStore.update {
                    it.copy(mode = OutputMode.MIXER, lastMessage = "已选择系统混音输出", activeEvidence = "")
                }
                rebuildPlayer(OutputMode.MIXER, -1)
            }
        }
    }

    private fun requestExclusive(id: Int, name: String?) {
        val ticket = ++outputRequest
        OutputStateStore.update { it.copy(lastMessage = "正在探测 AAudio 独占支持…") }
        scope.launch {
            val attempts = withContext(Dispatchers.IO) {
                ExclusiveProbe.probe(id, intArrayOf(48000))
            }
            if (ticket != outputRequest) return@launch
            if (attempts.none { it.success }) {
                OutputStateStore.update {
                    it.copy(attempts = attempts, lastMessage = "独占探测未通过，保留原设备和输出模式")
                }
                return@launch
            }
            val editor = prefs.edit().putString(KEY_MODE, OutputMode.EXCLUSIVE.key)
            if (name != null) editor.putInt(KEY_DEVICE_ID, id).putString(KEY_DEVICE_NAME, name)
            editor.apply()
            OutputStateStore.update {
                it.copy(mode = OutputMode.EXCLUSIVE, usbDeviceId = id, usbDeviceName = name ?: it.usbDeviceName,
                    attempts = attempts, activeEvidence = "", lastMessage = "48 kHz 独占探测通过，实际规格以播放时为准")
            }
            rebuildPlayer(OutputMode.EXCLUSIVE, id)
        }
    }

    private fun handleSetDevice(id: Int, name: String) {
        if (OutputStateStore.state.value.mode == OutputMode.EXCLUSIVE) {
            requestExclusive(id, name)
            return
        }
        ++outputRequest
        prefs.edit().putInt(KEY_DEVICE_ID, id).putString(KEY_DEVICE_NAME, name).apply()
        OutputStateStore.update {
            it.copy(usbDeviceId = id, usbDeviceName = name, lastMessage = "已选择设备 $name（当前为系统混音）")
        }
    }

    private fun handleTestExclusive(devId: Int) {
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 自用输出控制动作已迁移到 MediaSession.Callback.onCustomCommand（仅本 App 可调用）。
        // 这里只保留 MediaSessionService 的默认行为（媒体键 / 通知等路径）；
        // 外部显式 startService 这些旧 action 不再改变任何状态、不触发探测/重建。
        return super.onStartCommand(intent, flags, startId)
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
        internal fun acceptsLocalItem(item: MediaItem): Boolean {
            val uri = item.localConfiguration?.uri ?: return false
            if (!"content".equals(uri.scheme, ignoreCase = true)) return false
            val authority = uri.authority?.lowercase() ?: return false
            return authority in ALLOWED_MEDIA_AUTHORITIES
        }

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

        private const val MEDIA_ITEMS_DENIED = "不允许外部媒体条目"
        private const val NOTIFICATION_CONTROLLER_HINT = "androidx.media3.session.MediaNotificationManager"

        // MediaStore.AUTHORITY("media") + LibraryRepository.localProviders 中的系统 SAF 文档提供方
        // （externalstorage / providers.media.documents / providers.downloads.documents）。
        // 均为系统组件；第三方 App 的 content URI、http/https/file/android.resource 一律拒绝。
        private val ALLOWED_MEDIA_AUTHORITIES = setOf(
            MediaStore.AUTHORITY,
            "com.android.externalstorage.documents",
            "com.android.providers.media.documents",
            "com.android.providers.downloads.documents"
        )
    }
}
