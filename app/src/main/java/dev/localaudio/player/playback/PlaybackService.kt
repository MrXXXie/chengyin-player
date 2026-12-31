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
import dev.localaudio.player.audio.SystemOutputGate
import dev.localaudio.player.audio.UsbDirectStore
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
    private var probeRequest = 0L
    private val gate get() = UsbDirectStore.outputGate
    private var served: SystemOutputGate.Stamp? = null

    // Snapshot the generation at session binding, not when a delayed play reaches the delegate.
    private fun sessionPlayer(exo: ExoPlayer): Player {
        val stamp = gate.ticket()
        return OwnedSessionPlayer(exo) { player === exo && gate.admits(stamp) }
    }

    // Main looper. Retire the previous Exo (and its managed overlap child), preserving
    // the queue and cursor. Returning from USB may prepare a queue but never autoplays it.
    private fun syncOutputOwner() {
        val now = gate.changes.value
        val before = served ?: return
        if (before === now) return
        served = now
        ++outputRequest
        if (before.owner == SystemOutputGate.Owner.SYSTEM || now.owner == SystemOutputGate.Owner.SYSTEM) {
            rebuildPlayer(OutputStateStore.state.value.mode, prefs.getInt(KEY_DEVICE_ID, -1), resume = false)
        }
    }

    // Main thread only. Never start the next route automatically if it requires another
    // rate, gain or transition policy. Preserve the queue and require explicit resume.
    private val routeHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var builtRouteKey: String? = null
    private var builtMixRate = 0
    private var builtEffects = MixerEffects(0, false, 0)
    private fun effectsFor(group: String): MixerEffects {
        val prefs = getSharedPreferences("system_mix", 0)
        return MixerEffects.read(group) { prefs.getInt(it, 0) }
    }
    private fun rateFor(route: dev.localaudio.player.ui.OutputRoute): Int {
        if (!route.isKnown) return 0
        val settings = getSharedPreferences("system_mix", 0)
        return systemMixRate(route.preferenceKeys) { k -> if (settings.contains(k)) settings.getInt(k, 0) else null }
    }
    private var routeRetries = 0
    private val checkRateAfterRoute: Runnable = Runnable {
        val old = player ?: return@Runnable
        val direct = dev.localaudio.player.audio.UsbDirectStore.snapshot()
        if (gate.ticket() == null || direct.enabled || direct.active || OutputStateStore.state.value.mode != OutputMode.MIXER) return@Runnable
        val route = dev.localaudio.player.ui.outputRoute(this)
        if (!route.isKnown) {
            if (routeRetries > 0) {
                routeRetries--
                scheduleRouteCheck()
            }
            return@Runnable
        }
        if (route.key == builtRouteKey) return@Runnable
        val effects = effectsFor(route.group)
        if (!needsMixerRebuild(builtMixRate, mixer?.effects, rateFor(route), effects)) {
            builtRouteKey = route.key
            return@Runnable
        }
        old.pause()
        rebuildPlayer(OutputMode.MIXER, -1)
        OutputStateStore.update { it.copy(lastMessage = "设备混音策略已切换，已保留播放位置；点播放继续") }
    }
    private fun recheckRoute() {
        routeRetries = 3
        scheduleRouteCheck()
    }
    private fun scheduleRouteCheck() {
        routeHandler.removeCallbacks(checkRateAfterRoute)
        routeHandler.postDelayed(checkRateAfterRoute, 180)
    }
    private val routeCallback = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(devices: Array<out android.media.AudioDeviceInfo>) = recheckRoute()
        override fun onAudioDevicesRemoved(devices: Array<out android.media.AudioDeviceInfo>) = recheckRoute()
    }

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
            .add(SessionCommand(ACTION_APPLY_MIXER, Bundle.EMPTY))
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
            val action = customCommand.customAction
            val owner = gate.changes.value.owner
            // The normal "system output" card explicitly deselects USB before SET_MODE.
            // Accept that selection while the retiring USB task drains, but cannot open yet.
            val exitingToMixer = owner == SystemOutputGate.Owner.DRAINING &&
                action == ACTION_SET_MODE && args.getString(EXTRA_MODE) == OutputMode.MIXER.key
            if (owner != SystemOutputGate.Owner.SYSTEM && !exitingToMixer)
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            when (action) {
                ACTION_SET_MODE -> handleSetMode(args.getString(EXTRA_MODE) ?: "")
                ACTION_APPLY_MIXER -> {
                    val direct = dev.localaudio.player.audio.UsbDirectStore.snapshot()
                    val route = dev.localaudio.player.ui.outputRoute(this@PlaybackService)
                    if (!applyMixerSettings(OutputStateStore.state.value.mode == OutputMode.MIXER,
                            direct.enabled || direct.active, route.key.takeIf { route.isKnown },
                            args.getString(EXTRA_ROUTE_KEY), { player?.pause() }, { rebuildPlayer(OutputMode.MIXER, -1, applySettings = true) }))
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    OutputStateStore.update { it.copy(lastMessage = "混音策略已应用，已保留播放位置；点播放继续") }
                }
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
        dev.localaudio.player.audio.UsbDirectPlayer.restoreOutputSelection(this)
        served = gate.changes.value
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.registerAudioDeviceCallback(routeCallback, routeHandler)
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
        commandPlayer = exo
        attachMixer(exo,initialMode)
        val intent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, sessionPlayer(exo))
            .setCallback(sessionCallback)
            .setSessionActivity(pending)
            .build()
        ownerService = this
        scope.launch {
            // Flow conflation is safe: each transition into SYSTEM receives a new stamp.
            gate.changes.collect { routeHandler.post { if (ownerService === this@PlaybackService) syncOutputOwner() } }
        }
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

    private fun attachMixer(p: ExoPlayer, mode: OutputMode) {
        mixer = null
        if (mode != OutputMode.MIXER || gate.ticket() == null) return
        val stamp = gate.ticket() ?: return
        mixer = MixerTransitions(this, builtEffects, scope, p, { player === p && gate.admits(stamp) },
            { buildPlayer(OutputMode.MIXER, -1, false) },
            { boundary ->
                android.util.Log.i("ChengyinMixer", boundary)
                val detail = when (boundary) {
                    "ITEM_END_CURSOR_NOT_VERIFIED" -> "已按曲末事件接续；设备输出帧未验证"
                    "AUTO_RECOVERY_CURSOR_NOT_VERIFIED" -> "已保留下一曲进度；自动切换处的输出帧未验证"
                    "OVERLAP_NOT_READY_SINGLE_OWNER" -> "预读未就绪或曲目过短，本次由单播放器切换"
                    else -> "交叠已取消；输出帧连续性未验证"
                }
                OutputStateStore.update { if (it.mode == OutputMode.MIXER) it.copy(activeEvidence = detail) else it }
            }) { next ->
            val current = checkNotNull(session)
            current.setPlayer(sessionPlayer(next))
            player = next
            CommandReceiver.followMixerHandoff(p, next)
            commandPlayer = next
            p.pause()
            p.release()
            next.setAudioAttributes(audioAttributes(), true)
            attachMixer(next,OutputMode.MIXER)
            mixer?.continueOverlap()
        }.also { it.attach() }
    }

    private fun buildPlayer(mode: OutputMode, deviceId: Int, focus: Boolean = true, applySettings: Boolean = false): ExoPlayer {
        val renderers = if (mode == OutputMode.EXCLUSIVE) {
            OboeRenderersFactory(this, OboeAudioOutputProvider(deviceId))
        } else {
            // A shadow and its promoted owner must render with the same applied policy.
            if (focus) {
                val route = dev.localaudio.player.ui.outputRoute(this)
                if (route.isKnown && (applySettings || route.key != builtRouteKey)) {
                    builtMixRate = rateFor(route)
                    builtEffects = effectsFor(route.group)
                    builtRouteKey = route.key
                }
            }
            dev.localaudio.player.audio.MeteredRenderers(this, builtMixRate)
        }
        val p = ExoPlayer.Builder(this, renderers)
            .setAudioAttributes(audioAttributes(), focus)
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
                if (isPlaying && player === p && mode == OutputMode.MIXER) recheckRoute()
                if (player === p) AudioTrace.record(if (isPlaying) AudioTrace.Event.SYSTEM_PLAY else AudioTrace.Event.SYSTEM_IDLE)
                if (isPlaying && player === p && OutputStateStore.state.value.mode == OutputMode.EXCLUSIVE) {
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

    private fun rebuildPlayer(newMode: OutputMode, newDeviceId: Int, resume: Boolean = true,
                              applySettings: Boolean = false) {
        val pendingPause = mixer?.pausePending == true
        mixer?.close()
        val old = player
        val playWhenReady = resume && !pendingPause && old?.playWhenReady == true
        // Stop the retiring sink before copying a possibly large queue or preparing its successor.
        old?.let { it.volume = 0f; it.pause() }
        val items: List<MediaItem> = if (old == null) {
            emptyList()
        } else {
            val list = ArrayList<MediaItem>(old.mediaItemCount)
            for (i in 0 until old.mediaItemCount) list.add(old.getMediaItemAt(i))
            list
        }
        val index = old?.currentMediaItemIndex ?: 0
        val position = old?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val system = gate.ticket() != null
        val repeatMode = old?.repeatMode ?: Player.REPEAT_MODE_OFF
        val shuffle = old?.shuffleModeEnabled ?: false
        val newPlayer = buildPlayer(newMode, newDeviceId, applySettings = applySettings)
        if (items.isNotEmpty()) {
            newPlayer.setMediaItems(items, index.coerceIn(0, items.size - 1), position)
            newPlayer.repeatMode = repeatMode
            newPlayer.shuffleModeEnabled = shuffle
        }
        player = newPlayer
        session?.setPlayer(sessionPlayer(newPlayer))
        commandPlayer = newPlayer
        old?.release()
        attachMixer(newPlayer,newMode)
        mixer?.onMediaItemTransition(newPlayer.currentMediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        if (items.isNotEmpty() && system) newPlayer.prepare()
        newPlayer.playWhenReady = system && playWhenReady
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

    private fun usbOwnsOutput(): Boolean = dev.localaudio.player.audio.UsbDirectStore.snapshot().let { it.active || it.enabled }

    private fun requestExclusive(id: Int, name: String?) {
        if (usbOwnsOutput()) {
            OutputStateStore.update { it.copy(lastMessage = "请先退出 USB 直连，再请求 AAudio 独占") }
            return
        }
        val generation = gate.ticket() ?: return
        val ticket = ++outputRequest
        OutputStateStore.update { it.copy(lastMessage = "正在探测 AAudio 独占支持…") }
        scope.launch {
            val attempts = withContext(Dispatchers.IO) {
                ExclusiveProbe.probe(id, intArrayOf(48000), generation = generation)
            }
            if (ticket != outputRequest || !gate.admits(generation)) return@launch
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
        if (usbOwnsOutput()) {
            OutputStateStore.update { it.copy(lastMessage = "USB 直连已启用，未执行 AAudio 探测") }
            return
        }
        val generation = gate.ticket() ?: return
        val request = outputRequest
        val probe = ++probeRequest
        scope.launch {
            OutputStateStore.update {
                it.copy(lastMessage = "正在探测 AAudio 独占（44100/48000/96000/192000 Hz）…", attempts = emptyList())
            }
            val attempts = withContext(Dispatchers.IO) { ExclusiveProbe.probe(devId, generation = generation) }
            if (!gate.admits(generation) || request != outputRequest || probe != probeRequest) return@launch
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
        if (ownerService === this) ownerService = null
        audioManager.unregisterAudioDeviceCallback(routeCallback)
        routeHandler.removeCallbacks(checkRateAfterRoute)
        mixer?.close()
        mixer = null
        if (commandPlayer === player) commandPlayer = null
        scope.cancel()
        session?.run {
            player.volume = 0f
            player.pause()
            player.release()
            release()
        }
        session = null
        player = null
        super.onDestroy()
    }

    companion object {
        private var ownerService: PlaybackService? = null
        // Called on the main looper before DirectService grants a new/resumed USB worker.
        internal fun beforeDirectGrant() { ownerService?.syncOutputOwner() }

        private var mixer: MixerTransitions? = null
        internal fun toggleMixer(): Boolean {
            if (UsbDirectStore.outputGate.ticket() == null) return true
            val active = mixer ?: return false
            active.toggle()
            return true
        }
        internal var commandPlayer: ExoPlayer? = null
            private set(value) {
                if (field !== value) CommandReceiver.endSession(field)
                field = value
            }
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
        const val ACTION_APPLY_MIXER = "dev.localaudio.player.action.APPLY_MIXER"
        const val EXTRA_ROUTE_KEY = "route_key"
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
