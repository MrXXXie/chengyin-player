package dev.localaudio.player.audio

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import dev.localaudio.player.playback.PlaybackCheckpoints
import dev.localaudio.player.data.LocalTagReader
import dev.localaudio.player.data.CueRange
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.looksLikeDsd
import dev.usbdac.DacDeviceInfo
import dev.usbdac.DacErrorCode
import dev.usbdac.DacException
import dev.usbdac.DacStream
import dev.usbdac.DsdDopOutput
import dev.usbdac.PcmOutput
import dev.usbdac.StreamEncoding
import dev.usbdac.StreamFormat
import dev.usbdac.StreamRequest
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import dev.localaudio.player.playback.TrackQueue
import dev.localaudio.player.playback.PlayMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.CRC32
import kotlin.concurrent.withLock
import kotlin.math.roundToLong

/**
 * Standalone USB Audio Class (UAC) playback thread, deliberately independent of the
 * ExoPlayer queue / MediaSession. It decodes local files to PCM and writes the bytes
 * directly to the DAC through usbdac's [PcmOutput] (bypassing AudioFlinger/AudioTrack).
 *
 * - WAV (PCM 16/24/32-bit, IEEE float32): header parsed directly, source layout preserved.
 * - FLAC uses the native integer decoder. Compressed formats use MediaExtractor + MediaCodec
 *   at the source sample rate; wire format is negotiated with the DAC (no resampling).
 */
object UsbDirectPlayer {
    private const val TAG = "UsbDirectPlayer"
    private const val PREFS = "usb_direct_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_DEVICE = "device_name"
    private const val KEY_DAC_IDENTITY = "dac_identity"
    private const val KEY_DSD_MODE_PREFIX = "dsd_mode_"

    @Volatile
    private var current: Playback? = null

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var deviceName: String = ""

    /** Stable per-DAC preference key (vendor:product); blank until a DAC is selected. */
    @Volatile
    private var dacIdentity: String = ""

    private var host: DirectHost = AndroidDirectHost
    private val control = DirectControl()
    private var watching = false
    private val detach = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED) return
            val removed = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
            UsbDacManager.revokeOnDetach(removed)
            queueGate.withLock {
                if (!DirectControl.detached(deviceName, removed.deviceName, dacIdentity,
                        "${removed.vendorId}_${removed.productId}")) return
                current?.saveCursor()
                AudioTrace.record(AudioTrace.Event.DETACH, value = UsbDirectStore.snapshot().positionMs)
                setDevice(context, null)
            }
        }
    }

    fun selectedDeviceName() = deviceName

    fun init(context: Context) {
        val app = context.applicationContext
        PlaybackCheckpoints.init(app)
        if (!watching) {
            observeCheckpoints()
            app.registerReceiver(detach, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED), Context.RECEIVER_NOT_EXPORTED)
            watching = true
        }
        DspStore.init(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled = prefs.getBoolean(KEY_ENABLED, false)
        deviceName = prefs.getString(KEY_DEVICE, "") ?: ""
        dacIdentity = prefs.getString(KEY_DAC_IDENTITY, "") ?: ""
        // Upgrade path: an already-selected DAC has no persisted identity yet. Resolve its
        // vendor/product from the attached device so preferences stay per-DAC.
        if (dacIdentity.isBlank() && deviceName.isNotBlank()) {
            val found = runCatching {
                UsbDacManager.listDacs(app).firstOrNull { it.deviceName == deviceName }
            }.getOrNull()
            if (found != null) {
                dacIdentity = "${found.vendorId}_${found.productId}"
                prefs.edit().putString(KEY_DAC_IDENTITY, dacIdentity).apply()
            }
        }
        // Carry a previous default-mode choice over to the per-DAC key once.
        if (dacIdentity.isNotBlank()) {
            val legacy = prefs.getString(KEY_DSD_MODE_PREFIX + "default", null)
            if (legacy != null && !DsdOutputMode.fromKey(legacy).experimental && prefs.getString(dsdModePrefKey(), null) == null) {
                prefs.edit().putString(dsdModePrefKey(), legacy).apply()
            }
        }
        UsbDirectStore.update {
            it.copy(enabled = enabled, dacName = it.dacName, dsdMode = readDsdMode(app).key)
        }
    }

    // A system media-session client may start the process without opening MainActivity.
    // Restore only the route selection, never USB permissions, a queue or a running stream.
    internal fun restoreOutputSelection(context: Context) = queueGate.withLock {
        val selected = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)
        UsbDirectStore.update { it.copy(enabled = selected) }
    }

    fun isEnabled(): Boolean = enabled

    private fun dsdModePrefKey(identity: String = dacIdentity): String =
        KEY_DSD_MODE_PREFIX + identity.ifBlank { "default" }

    private fun readDsdMode(context: Context, identity: String = dacIdentity): DsdOutputMode =
        DsdOutputMode.fromKey(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(dsdModePrefKey(identity), null)
        )

    /** DSD output preference for the currently selected DAC. */
    fun dsdMode(context: Context): DsdOutputMode = readDsdMode(context.applicationContext)

    /** Saves the DSD output preference for the currently selected DAC only. */
    fun setDsdMode(context: Context, mode: DsdOutputMode): Unit = queueGate.withLock {
        if (mode.experimental && dacIdentity.isBlank()) return@withLock
        val app = context.applicationContext
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(dsdModePrefKey(), mode.key).apply()
        UsbDirectStore.update { it.copy(dsdMode = mode.key) }
    }

    fun setDevice(context: Context, dac: DacDeviceInfo?) =
        selectDevice(context, dac, "USB DAC 已断开，请重新选择并授权后手动继续")

    private fun selectDevice(context: Context, dac: DacDeviceInfo?, reason: String): Unit = queueGate.withLock {
        val app = context.applicationContext
        val identity = dac?.let { "${it.vendorId}_${it.productId}" }.orEmpty()
        val changed = deviceName != dac?.deviceName.orEmpty() || dacIdentity != identity
        if (changed && enabled && (current != null || dac == null)) {
            interrupt(if (dac == null) reason else "输出设备已切换，请手动继续")
        }
        deviceName = dac?.deviceName.orEmpty()
        dacIdentity = identity
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEVICE, deviceName)
            .putString(KEY_DAC_IDENTITY, dacIdentity)
            .apply()
        UsbDirectStore.update {
            it.copy(dacName = dac?.productName.orEmpty(), reselect = dac == null,
                dsdMode = readDsdMode(app).key,
                isError = if (dac != null && changed) false else it.isError,
                message = if (dac != null && changed) "已选择 USB DAC，按播放继续" else it.message)
        }
    }

    fun setEnabled(context: Context, value: Boolean): Unit = queueGate.withLock {
        val app = context.applicationContext
        val retiring = if (!value && (enabled || UsbDirectStore.snapshot().active))
            UsbDirectStore.outputGate.beginRetirement() else null
        enabled = value
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, value).apply()
        UsbDirectStore.update { it.copy(enabled = value) }
        if (!value) {
            stop()
            // cancel(true) need not have closed the native stream yet. The serial worker
            // executes this fence only after the previous playback task has left finally.
            if (retiring != null) requests.execute { UsbDirectStore.outputGate.endRetirement(retiring) }
        }
    }

    fun pauseOrResume(): Unit = queueGate.withLock {
        if (current == null) return@withLock
        if (UsbDirectStore.snapshot().paused) {
            val token = control.request()
            UsbDirectStore.update { it.copy(focusRequest = token, isError = false, message = "等待音频焦点") }
        } else pause()
    }

    /** An old timer cannot pause a new instance, even if its library track ID is identical. */
    internal fun timerTrack(): Any? = current

    internal fun pause(reason: String = "已暂停", expectedTrack: Any? = null): Unit = queueGate.withLock {
        if (expectedTrack != null && current !== expectedTrack) return@withLock
        control.cancel()
        current?.pause(reason)
        checkpointLocked()
    }

    internal fun grant(token: Long): Unit = queueGate.withLock {
        if (control.consume(token)) current?.startOrResume()
    }

    internal fun interrupt(reason: String): Unit = queueGate.withLock {
        control.cancel()
        val old = current
        old?.saveCursor()
        AudioTrace.record(AudioTrace.Event.USB_INTERRUPT, value = UsbDirectStore.snapshot().positionMs)
        current = null
        old?.stop()
        SpectrumStore.reset()
        UsbDirectStore.update {
            it.copy(active = false, paused = false, focusRequest = 0, focusHeld = false,
                retryPositionMs = it.positionMs, outputRate = 0, outputBits = 0, outputChannels = 0, health = null, bitPerfect = "", wireInfo = "",
                decoded = null, hardwareDbAtOpen = null, pcmCrc32 = "", sourceInfo = "",
                dsdTransport = "", dsdWireFormat = "",
                message = reason, isError = true)
        }
        checkpointLocked()
    }

    /** Seek the active UAC playback to [positionMs]; worker reopens the DAC stream at the target frame. */
    fun seekTo(positionMs: Long): Unit = queueGate.withLock {
        current?.requestSeek(positionMs)
    }

    // Serialize queue edits with an EOF handoff. The USB producer never waits for
    // a control operation (some controls may need Binder or device enumeration).
    private val queueGate = ReentrantLock()

    // Only one worker may hold a DacSession at a time.
    private val requests = java.util.concurrent.Executors.newSingleThreadExecutor {
        Thread({
            // Dedicated producer only. The UI, scanner and spectrum worker keep their normal priorities.
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
                .onFailure { Log.w(TAG, "USB audio scheduling priority unavailable") }
            it.run()
        }, "UsbDirectPlayback").apply { isDaemon = true }
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val playlist = MutableStateFlow(TrackQueue<TrackEntity>())
    val queue = playlist.asStateFlow()

    // Only capture the queue and immutable state while holding queueGate. No file IO here.
    private fun checkpointLocked() {
        if (enabled) PlaybackCheckpoints.usb(playlist.value, UsbDirectStore.snapshot())
    }

    private fun observeCheckpoints() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
        scope.launch {
            // Read the live pair under the gate, not an earlier flow emission.
            playlist.collect { queueGate.withLock { checkpointLocked() } }
        }
        scope.launch {
            UsbDirectStore.state.map { it.enabled && it.active && !it.paused }
                .distinctUntilChanged().collectLatest { playing ->
                    if (playing) while (true) {
                        kotlinx.coroutines.delay(1500L)
                        queueGate.withLock { checkpointLocked() }
                    }
                }
        }
    }

    fun stop(): Unit = queueGate.withLock {
        stopLocked()
        checkpointLocked()
    }

    private fun stopLocked() {
        AudioTrace.record(AudioTrace.Event.USB_STOP)
        control.cancel()
        SpectrumStore.reset()
        val old = current
        current = null
        old?.stop()
        UsbDirectStore.update {
            it.copy(active = false, paused = false, focusRequest = 0, focusHeld = false, retryPositionMs = 0, message = "已停止 UAC 播放", isError = false)
        }
    }

    fun mode(value: PlayMode): Unit = queueGate.withLock { playlist.value = playlist.value.changeMode(value) }

    /** Rehydrate UI state only. Never attach, authorize, start a worker or request audio focus. */
    internal fun restorePaused(items: List<TrackEntity>, index: Int, position: Long, savedDuration: Long,
                               past: List<Long>, future: List<Long>): Boolean = queueGate.withLock {
        if (!enabled || current != null || queue.value.items.isNotEmpty() || UsbDirectStore.snapshot().active) return@withLock false
        val track = items.getOrNull(index) ?: return@withLock false
        val lookup = items.associateBy { it.id }
        val mode = queue.value.mode
        val shuffle = mode == PlayMode.SHUFFLE
        val duration = track.durationMs.takeIf { it > 0 } ?: savedDuration.coerceAtLeast(0)
        val at = position.takeIf { it > 0 && it < duration } ?: 0L
        playlist.value = TrackQueue(items.toList(), track, mode,
            if (shuffle) past.mapNotNull(lookup::get) else emptyList(),
            if (shuffle) future.mapNotNull(lookup::get) else emptyList())
        UsbDirectStore.update {
            UsbDirectState(enabled=true, dsdMode=UsbDirectStore.snapshot().dsdMode, active=false, paused=true, trackId=track.id,
                title=track.title, artist=track.artist, mimeType=track.mimeType, dsd=track.looksLikeDsd(),
                durationMs=duration, positionMs=at, retryPositionMs=at,
                message="已恢复 USB 队列，确认设备后按播放继续")
        }
        return@withLock true
    }

    fun play(context: Context, list: List<TrackEntity>, index: Int): Unit = queueGate.withLock {
        val item = list.getOrNull(index) ?: return@withLock
        open(context, TrackQueue(list.toList(), mode = queue.value.mode).select(item), false)
    }

    fun step(context: Context, forward: Boolean): Unit = queueGate.withLock {
        val state = UsbDirectStore.snapshot()
        queue.value.step(forward)?.let { open(context, it, state.paused && state.focusRequest == 0L) }
    }

    fun select(context: Context, index: Int): Unit = queueGate.withLock {
        queue.value.items.getOrNull(index)?.let { open(context, queue.value.select(it), false) }
    }

    fun append(tracks: List<TrackEntity>): Unit = queueGate.withLock {
        val ids = queue.value.items.mapTo(hashSetOf()) { it.id }
        val after = queue.value.append(tracks.filter { ids.add(it.id) })
        if (queue.value.selected == null) after.selected?.let { t ->
            UsbDirectStore.update { it.copy(trackId=t.id, title=t.title, artist=t.artist,
                mimeType=t.mimeType,durationMs=t.durationMs,message="已加入队列") }
        }
        playlist.value = after
    }

    fun playNext(track: TrackEntity): Unit = queueGate.withLock {
        append(listOf(track))
        val q = queue.value
        val index = q.items.indexOfFirst { it.id == track.id }
        if (index >= 0) playlist.value = q.nextUp(q.items[index])
    }

    fun reorder(ids: List<Long>): Boolean = queueGate.withLock {
        val before = queue.value
        val items = before.items.associateBy { it.id }
        if (ids.size != before.items.size || ids.toSet() != items.keys) return@withLock false
        return@withLock playlist.compareAndSet(before, before.copy(items=ids.map(items::getValue)))
    }

    fun move(from: Int, to: Int): Unit = queueGate.withLock { playlist.value = queue.value.move(from, to) }

    fun remove(context: Context, index: Int): Unit = queueGate.withLock {
        val before = queue.value
        val item = before.items.getOrNull(index) ?: return@withLock
        val after = before.remove(item)
        if (after.selected == null) {
            stopLocked()
            playlist.value = after
            UsbDirectStore.update { UsbDirectState(enabled = enabled, dacName = it.dacName, dsdMode = it.dsdMode) }
            if (enabled) PlaybackCheckpoints.emptyUsbQueue()
        } else if (item == before.selected) {
            open(context, after, !UsbDirectStore.snapshot().let { it.active && !it.paused })
        } else playlist.value = after
    }

    fun toggle(context: Context): Unit = queueGate.withLock {
        if (UsbDirectStore.snapshot().active) pauseOrResume()
        else open(context, queue.value, false, retry = true)
    }

    private fun open(context: Context, next: TrackQueue<TrackEntity>, paused: Boolean, retry: Boolean = false): Unit = queueGate.withLock {
        if (!enabled) return@withLock
        AudioTrace.record(AudioTrace.Event.USB_SELECT)
        val track = next.selected ?: return@withLock
        control.cancel()
        val previous = UsbDirectStore.snapshot()
        val duration = track.durationMs.takeIf { it > 0 }
            ?: previous.durationMs.takeIf { retry && previous.trackId == track.id } ?: 0L
        val offset = if (retry) DirectControl.resumePosition(previous.trackId, track.id, previous.retryPositionMs, duration) else 0L
        val app = context.applicationContext
        val old = current
        current = null
        old?.stop()
        playlist.value = next
        UsbDirectStore.update {
            UsbDirectState(enabled = true, dsdMode = it.dsdMode, trackId = track.id, title = track.title, positionMs = offset, retryPositionMs = offset,
                artist = track.artist, mimeType = track.mimeType, durationMs = duration,
                dsd = track.looksLikeDsd())
        }
        val dac = if (deviceName.isBlank()) null else host.find(app, deviceName)
        if (dac == null || dac.deviceName != deviceName || dac.identity != dacIdentity) {
            UsbDirectStore.update {
                it.copy(
                    active = false, paused = false, reselect = true, message = "未检测到所选 USB DAC，请在输出页重新选择设备",
                    isError = true
                )
            }
            return@withLock
        }
        if (!runCatching { dac.hasPermission() }.getOrDefault(false)) {
            UsbDirectStore.update {
                it.copy(
                    active = false, paused = false,
                    message = "未授予 USB 权限，请先在「输出」页点「授权 USB DAC」",
                    isError = true
                )
            }
            return@withLock
        }
        // During rapid manual skips only the last live request should open a USB stream.
        // Natural transitions already release current before invoking open().
        val waitUntil = if (old != null && !paused) android.os.SystemClock.elapsedRealtime() + 85L else 0L
        val playback = Playback(app, dac, track, offset, waitUntil)
        current = playback
        UsbDirectStore.update {
            it.copy(
                enabled = true,
                active = true,
                paused = true,
                focusRequest = if (paused) 0 else control.request(),
                message = if (paused) "已暂停" else "等待音频焦点",
                isError = false,
                dacName = dac.productName
            )
        }
        try {
            host.startService(app)
        } catch (e: Exception) {
            interrupt("无法启动后台播放，请回到应用重试")
        }
    }

    // Never block the USB producer on storage for the next song. Keep just one
    // prepared source, and close it even if a cancellation races the file open.
    private val prefetcher = java.util.concurrent.ThreadPoolExecutor(
        0, 2, 15L, TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { job -> Thread(job, "UsbNextSource").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    )

    // Single playback worker, one candidate at a time. Stop speculative
    // opens at the high-water mark. Never run a provider close inline.
    private val retireSources = java.util.concurrent.ThreadPoolExecutor(
        2, 2, 15L, TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>(),
        java.util.concurrent.ThreadFactory { job -> Thread(job, "UsbRetireSource").apply { isDaemon = true } }
    ).apply { allowCoreThreadTimeOut(true) }

    private fun closeBacklog() = retireSources.activeCount + retireSources.queue.size

    private fun PcmSource.integerDirect() = this is WvPcm || this is ArchivePcm || this is FlacPcmSource ||
        (this is FilePcmSource && !rawIsFloat)

    private class Upcoming<T : Closeable>(
        val original: TrackQueue<TrackEntity>,
        val next: TrackQueue<TrackEntity>
    ) : Closeable {
        private var closed = false
        private var source: T? = null
        private var first: ByteBuffer? = null
        @Volatile var preparing = false
            private set

        @Synchronized fun obsolete() = closed || playlist.value !== original

        fun prepare(open: (TrackEntity) -> T?, prime: (T) -> ByteBuffer?) {
            // Cover dispatch latency too. A short track can reach EOF before
            // the executor has entered the task.
            preparing = true
            try {
                prefetcher.execute {
                    try {
                        if (obsolete()) return@execute
                        val candidate = try {
                            open(next.selected ?: return@execute) ?: return@execute
                        } catch (_: Exception) { return@execute }
                        var keep = false
                        try {
                            val block = prime(candidate) ?: return@execute
                            if (!block.hasRemaining()) return@execute
                            synchronized(this) {
                                if (!closed && playlist.value === original) {
                                    source = candidate
                                    first = block
                                    keep = true
                                }
                            }
                        } catch (_: Exception) {
                            // A rejected candidate goes through normal playback error handling after drain.
                        } finally {
                            if (!keep) runCatching { candidate.close() }
                        }
                    } finally {
                        preparing = false
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                preparing = false
                Log.w(TAG, "USB prefetch saturated; normal drain required")
            }
        }

        @Synchronized fun claim(): Pair<T, ByteBuffer>? {
            val ready = source ?: return null
            val block = first ?: return null
            source = null
            first = null
            closed = true
            return ready to block
        }

        override fun close() {
            val unused = synchronized(this) {
                closed = true
                first = null
                source.also { source = null }
            }
            if (unused != null) retireSources.execute { runCatching { unused.close() } }
        }
    }

    private class Playback(
        private val context: Context,
        private val dac: DirectDevice,
        @Volatile private var track: TrackEntity,
        private val initialMs: Long,
        private val openAfterMs: Long
    ) {
        @Volatile
        private var running = true

        @Volatile
        private var paused = true

        @Volatile
        private var stopRequested = false

        private val lock = ReentrantLock()
        private val cond = lock.newCondition()

        private var worker: java.util.concurrent.Future<*>? = null

        @Volatile
        private var session: DirectSession? = null
        private var sessionMode: DsdOutputMode? = null

        @Volatile
        private var output: PcmOutput? = null

        @Volatile
        private var wire: StreamFormat? = null

        private var lastUiUpdate = 0L
        private var lastClockSample = 0L
        @Volatile private var cursorEpoch = 0L
        @Volatile private var recentClock: Pair<Long, Long>? = null

        // Called under queueGate. Never enter the driver on a detach callback.
        fun saveCursor() {
            val sample = recentClock ?: return
            if (sample.first != cursorEpoch || seeks.pending) return
            update { state ->
                if (state.trackId != track.id) state else state.copy(
                    positionMs = maxOf(sample.second, state.positionMs)
                        .coerceAtMost(state.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE))
            }
        }
        private var driver: DacStream? = null

        // Worker-owned. A new segment (including Seek) starts with no prior evidence.
        private var acceptedBytes = 0L
        private var previousHealth: DirectHealth? = null
        private var segmentStarted = 0L
        private var lastSampleClips = 0L
        private var intervalReadNs = 0L
        @Volatile private var lastWriteNs = 0L
        private var waitingSinceNs = 0L
        private var starvationNoted = false
        private var longestGapNs = 0L
        private var pressure = WritePressure()
        private var peakWriteNs = 0L
        private val writeUs = IntArray(4097) // final bucket includes the overflow tail
        private var writeCount = 0L
        private fun percentile(p: Int): Int {
            if (writeCount == 0L) return 0
            var left = (writeCount * p + 99) / 100
            for (i in writeUs.indices) {
                left -= writeUs[i]
                if (left <= 0L) return i
            }
            return writeUs.lastIndex
        }
        private var zeroWrites = 0L
        private var boundaryNs = 0L
        private var decodedQueue: DecodeAhead? = null

        private fun pcmQueue(src: PcmSource, frames: Int): DecodeAhead {
            val stride = src.channels * src.rawSampleBytes
            return DecodeAhead(src, stride, frames, src.sampleRate) { src.read(it, frames * stride) }
        }

        private fun dsdQueue(src: DsdSource, frames: Int) =
            DecodeAhead(src, src.channels, frames, src.dsdRate / 8) { src.read(it, frames) }

        private fun releaseQueue() {
            decodedQueue?.close()
            decodedQueue = null
        }

        // One monotonic timeline for decoder stalls, driver backpressure and
        // handoffs. A long interval alone does not imply an audible discontinuity.
        private fun noteWrite(startNs: Long, count: Int) {
            val now = System.nanoTime()
            writeUs[((now - startNs) / 1000).coerceIn(0L, 4096L).toInt()]++
            writeCount++
            peakWriteNs = maxOf(peakWriteNs, now - startNs)
            if (now - startNs >= 20_000_000L && AudioTrace.enabled)
                AudioTrace.record(AudioTrace.Event.WRITE_BLOCKED, segmentStarted, (now - startNs) / 1000)
            if (count <= 0) {
                if (count == 0) { zeroWrites++; pressure.blocked() }
                return
            }
            val prior = lastWriteNs
            val rawGap = if (prior == 0L) 0L else now - prior
            longestGapNs = maxOf(longestGapNs, rawGap)
            val gap = pressure.accepted(rawGap)
            if (gap >= 20_000_000L && AudioTrace.enabled)
                AudioTrace.record(AudioTrace.Event.WRITE_GAP, segmentStarted, gap / 1000)
            lastWriteNs = if (paused) 0L else now
            if (boundaryNs != 0L) {
                AudioTrace.record(AudioTrace.Event.HANDOFF_WRITE, segmentStarted, (now - boundaryNs) / 1000)
                Log.i(TAG, "USB boundary first write segment=$segmentStarted handoffUs=${(now - boundaryNs) / 1000} bytes=$count")
                boundaryNs = 0L
            }
        }

        private fun health(played: Long, positionMs: Long, now: Long): DirectHealth? {
            val stream = driver ?: return null
            return try {
                with(stream.stats()) {
                    val prev = previousHealth
                    val advanced = acceptedBytes > 0 && played > (prev?.playedCount ?: 0L)
                    val progress = (prev?.progressSamples ?: 0) + if (advanced) 1 else 0
                    val sample = DirectHealth(feedbackActive, feedbackLocked, feedbackStale, feedbackReports,
                        feedbackAgeMs, feedbackRateHz, feedbackRejected, feedbackEmpty, feedbackTimeouts,
                        feedbackErrors, bufferMs, underruns, lostFrames, longestReadNs / 1_000_000L, slowReads,
                        acceptedBytes, played, progress, prev?.lastEvent.orEmpty())
                    val event = when {
                        sample.underruns > (prev?.underruns ?: 0) || sample.lostFrames > (prev?.lostFrames ?: 0) -> "欠载或丢帧"
                        sample.errors > (prev?.errors ?: 0) || sample.timeouts > (prev?.timeouts ?: 0) -> "反馈错误或超时"
                        !paused && prev?.lockConfirmed == true && !sample.lockConfirmed -> "反馈失锁"
                        clipped > lastSampleClips -> "DSP 削波"
                        else -> null
                    }
                    if (event != null || intervalReadNs >= 20_000_000L || progress == 1 && advanced) {
                        Log.i(TAG, "USB sample segment=$segmentStarted elapsedMs=${now - segmentStarted} " +
                            "positionMs=$positionMs event=${event ?: "sample"} played=$played accepted=$acceptedBytes " +
                            "readMaxUs=${intervalReadNs / 1000} bufferMs=$bufferMs underruns=$underruns lost=$lostFrames " +
                            "locked=$feedbackLocked stale=$feedbackStale errors=$feedbackErrors timeouts=$feedbackTimeouts clipped=$clipped")
                    }
                    if (AudioTrace.enabled && current === this@Playback) {
                        val tag = when {
                            sample.underruns > (prev?.underruns ?: 0) || sample.lostFrames > (prev?.lostFrames ?: 0) -> AudioTrace.Event.XRUN
                            sample.errors > (prev?.errors ?: 0) || sample.timeouts > (prev?.timeouts ?: 0) -> AudioTrace.Event.FEEDBACK_ERROR
                            !paused && prev?.lockConfirmed == true && !sample.lockConfirmed -> AudioTrace.Event.UNLOCK
                            clipped > lastSampleClips -> AudioTrace.Event.CLIP
                            intervalReadNs >= 20_000_000L -> AudioTrace.Event.SLOW_READ
                            else -> AudioTrace.Event.SAMPLE
                        }
                        AudioTrace.record(tag, segmentStarted, stats = AudioTrace.Stats(sample, positionMs,
                            clipped, intervalReadNs / 1000, decodedQueue?.peakDecodeNs?.div(1000L),
                            decodedQueue?.queuedBlocks, peakWriteNs / 1000, longestGapNs / 1000,
                            zeroWrites, closeBacklog(), writeCount, percentile(50), percentile(95)))
                    }
                    lastSampleClips = clipped
                    intervalReadNs = 0L
                    val result = if (event == null) sample else sample.copy(lastEvent = "${positionMs} ms · $event")
                    previousHealth = result
                    result
                }
            } catch (_: Exception) { null }
        }
        private val crc = CRC32()
        @Volatile
        private var crcHex = ""
        @Volatile
        private var losslessChain = false

        private val seeks = DirectSeek()


        @Volatile
        private var baseFrameOffset: Long = 0L

        @Volatile
        private var dsdChain: Boolean = false

        @Volatile
        private var posRateOverride: Int = 0

        @Volatile
        private var dspChain: Boolean = false

        @Volatile
        private var dspLabel: String = ""
        private var clipped = 0L
        private var longestReadNs = 0L
        private var slowReads = 0L

        private inline fun timedRead(read: () -> Int): Int {
            val start = System.nanoTime()
            val result = read()
            val elapsed = System.nanoTime() - start
            if (elapsed > intervalReadNs) intervalReadNs = elapsed
            if (elapsed > longestReadNs) longestReadNs = elapsed
            if (elapsed >= 20_000_000L) slowReads++
            if (AudioTrace.enabled && !paused && running && !seeks.pending) {
                if (result == 0) {
                    if (waitingSinceNs == 0L) waitingSinceNs = start
                    val wait = start + elapsed - waitingSinceNs
                    if (!starvationNoted && wait >= 20_000_000L) {
                        AudioTrace.record(AudioTrace.Event.STARVED, segmentStarted, wait / 1000)
                        starvationNoted = true
                    }
                } else {
                    if (starvationNoted && result > 0)
                        AudioTrace.record(AudioTrace.Event.REFILLED, segmentStarted, (start + elapsed - waitingSinceNs) / 1000)
                    waitingSinceNs = 0L
                    starvationNoted = false
                }
            } else {
                waitingSinceNs = 0L
                starvationNoted = false
            }
            return result
        }

        private val writes = WriteProgress()
        private val reads = WriteProgress("解码器连续 5 秒未输出数据，已停止播放")
        private fun update(block: (UsbDirectState) -> UsbDirectState) {
            UsbDirectStore.update { if (current === this) block(it) else it }
        }

        fun startOrResume() {
            if (!running || !paused) return
            try {
                lastWriteNs = 0L
                AudioTrace.record(AudioTrace.Event.RESUME, segmentStarted)
                if (!seeks.pending) output?.play()
            } catch (_: Exception) {
                interrupt("USB 恢复失败，请检查设备后重试")
                return
            }
            reads.reset()
            writes.reset()
            paused = false
            update { it.copy(paused = false, focusRequest = 0, focusHeld = true,
                message = if (worker == null) "正在打开 USB DAC…" else "正在以 UAC 直连播放") }
            if (worker == null) {
                // Never open a second session while a detached worker is blocked in native I/O.
                // Expire a queued request so it cannot begin playing unexpectedly much later.
                val waiting = java.util.concurrent.atomic.AtomicBoolean(true)
                val timeout = Runnable {
                    if (waiting.compareAndSet(true, false)) queueGate.withLock {
                        if (current === this && running) interrupt("旧 USB 会话尚未退出，本次播放已取消，请稍后重试")
                    }
                }
                main.postDelayed(timeout, 5000L)
                worker = requests.submit {
                    if (waiting.compareAndSet(true, false)) {
                        main.removeCallbacks(timeout)
                        if (running) run()
                    }
                }
            }
            lock.withLock { cond.signalAll() }
        }

        fun pause(reason: String) {
            if (!running) {
                paused = true
                return
            }
            saveCursor()
            AudioTrace.record(AudioTrace.Event.PAUSE, segmentStarted, UsbDirectStore.snapshot().positionMs)
            val wasPaused = paused
            paused = true
            lastWriteNs = 0L
            SpectrumStore.reset()
            try {
                if (!wasPaused) output?.pause()
            } catch (_: Exception) {
                interrupt("USB 暂停失败，已停止直连")
                return
            }
            update { it.copy(paused = true, focusRequest = 0, focusHeld = false, message = reason) }
        }

        fun stop() {
            stopRequested = true
            running = false
            paused = false
            lock.withLock { cond.signalAll() }
            worker?.cancel(true)
        }

        fun requestSeek(positionMs: Long) {
            if (!running) return
            val dur = UsbDirectStore.snapshot().durationMs
            val clamped = if (dur > 0) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            if (AudioTrace.enabled) AudioTrace.record(AudioTrace.Event.SEEK, segmentStarted, clamped)
            if (!seeks.offer(clamped)) return
            cursorEpoch++
            SpectrumStore.reset()
            update {
                it.copy(
                    positionMs = clamped,
                    seekRevision = it.seekRevision + 1,
                    pcmCrc32 = "",
                    bitPerfect = "",
                    health = null,
                    wireInfo = "", outputRate = 0, outputBits = 0, outputChannels = 0,
                    sourceInfo = "", decoded = null, hardwareDbAtOpen = null,
                    dsdTransport = "", dsdWireFormat = "",
                    lossless = false,
                    dsd = track.looksLikeDsd(),
                    dsp = false,
                    dspLabel = "",
                    message = if (paused) "正在跳转…（保持暂停）" else "正在跳转…"
                )
            }
            if (paused) checkpointLocked()
            lock.withLock { cond.signalAll() }
        }

        private fun waitWhilePaused() {
            if (paused) lastWriteNs = 0L
            while (running && paused && !seeks.pending) {
                lock.withLock {
                    if (running && paused && !seeks.pending) {
                        try {
                            cond.await(50, TimeUnit.MILLISECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return
                        }
                    }
                }
            }
        }

        private fun publish(force: Boolean = false) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && now - lastClockSample < 40) return
            lastClockSample = now
            val epoch = cursorEpoch
            val fmt = wire
            val out = output
            val played = out?.playedFrames ?: 0L
            val posMs = if (fmt != null && out != null) {
                val rate = when {
                    posRateOverride > 0 -> posRateOverride
                    fmt.counterRateHz > 0 -> fmt.counterRateHz
                    else -> fmt.sampleRate
                }
                ((baseFrameOffset + played).coerceAtLeast(0L) * 1000L) / rate
            } else {
                0L
            }
            if (fmt != null && out != null && !seeks.pending && epoch == cursorEpoch)
                recentClock = epoch to posMs
            if (!force && now - lastUiUpdate < 200) return
            lastUiUpdate = now
            val bp = try {
                out?.bitPerfect?.value?.let { st -> if (st.isVerified) "Verified" else st.toString() }
            } catch (_: Throwable) {
                null
            }
            val wireInfo = if (fmt != null) {
                "wire=${fmt.sampleRate}Hz/${fmt.channels}ch/${fmt.validBits}bit subslot=${fmt.subslotBytes}B " +
                    "enc=${fmt.encoding} if=${fmt.interfaceNumber}/alt=${fmt.altSetting}"
            } else {
                ""
            }
            val sample = health(played, posMs, now)
            update { st ->
                if (!running || seeks.pending || epoch != cursorEpoch) return@update st
                st.copy(
                    health = sample,
                    paused = paused,
                    // A dying driver may reset its counter before DETACHED. Explicit seeks and
                    // queue handoffs set their own position before this clock may publish again.
                    positionMs = if (fmt != null && out != null) {
                        maxOf(st.positionMs, posMs).coerceAtMost(st.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
                    } else st.positionMs,
                    wireInfo = wireInfo.ifBlank { st.wireInfo },
                    outputRate = fmt?.sampleRate ?: 0,
                    outputBits = fmt?.validBits ?: 0,
                    outputChannels = fmt?.channels ?: 0,
                    bitPerfect = bp.orEmpty(),
                    pcmCrc32 = crcHex.ifBlank { st.pcmCrc32 },
                    lossless = losslessChain,
                    dsd = dsdChain,
                    dsp = dspChain,
                    clipped = clipped,
                    dspLabel = dspLabel
                )
            }
        }

        /**
         * Plays DSD (DSF/DFF/SACD) without PCM conversion. Native DSD uses [NativeDsdOutput] over
         * the SDK's native wire packing; DoP uses [DsdDopOutput] on a 24- or 32-bit PCM carrier
         * (the carrier bit depth follows the DAC's advertised alternate). Returns true after
         * EOF + drain, false when interrupted by seek/stop.
         */
        private fun playDsdSegment(requested: Long, s: DirectSession, mode: DsdOutputMode): Boolean {
            var dsd: DsdSource? = null
            var upcoming: Upcoming<DsdSource>? = null
            val t0 = android.os.SystemClock.elapsedRealtime()
            var totalBytesWritten = 0L
            var lastLog = 0L
            try {
                val warm = stagedDsd
                val src = warm?.first ?: openDsdSource(context, track)
                dsd = src
                stagedDsd = null
                val dsdRate = src.dsdRate
                val ch = src.channels
                if (ch != 2 && ch != 1) {
                    throw IllegalStateException("多声道 DSD（${ch}ch）暂不支持，仅支持单声道/立体声；已拒绝混音或转 PCM")
                }
                val fmt = chooseDsdFormat(s, dsdRate, ch, mode)
                val native = fmt.encoding == StreamEncoding.DSD_NATIVE
                val byteRate = dsdRate / 8
                val startFrame = DirectControl.frameAt(if (requested < 0) initialMs else requested, byteRate)
                    .coerceAtMost(src.totalByteFrames.takeIf { it > 0 }?.minus(1) ?: Long.MAX_VALUE)
                posRateOverride = byteRate
                baseFrameOffset = startFrame
                if (startFrame > 0) {
                    val located = if (src is SacdDstSource) src.seek(startFrame) { !running || seeks.pending }
                        else src.seekToByteFrame(startFrame)
                    if (!running || seeks.pending) return false
                    check(located) { "DSD 定位失败：frame=$startFrame" }
                }
                Log.i(
                    TAG,
                    "DSD negotiated: mode=${mode.key} transport=${if (native) "Native DSD" else "DoP"} " +
                        "startFrame=$startFrame src=DSD ${dsdRate}Hz/${ch}ch enc=${fmt.encoding} " +
                        "-> wire=${fmt.sampleRate}Hz/${fmt.channels}ch/${fmt.validBits}bit subslot=${fmt.subslotBytes}B " +
                        "dsdBitRate=${fmt.dsdBitRate} if=${fmt.interfaceNumber}/alt=${fmt.altSetting} rateDiffers=${fmt.rateDiffersFromRequest}"
                )
                if (!running || seeks.pending) return false
                val frameChunk = dsdBlockFrames(dsdRate)
                val preparedDsd = dsdQueue(src, frameChunk)
                decodedQueue = preparedDsd
                dsd = null
                if (warm == null && !preparedDsd.awaitStartup { !running || seeks.pending }) return false
                upcoming = prepareDsd()
                val raw = ByteBuffer.allocateDirect(frameChunk * ch)
                val crcView = raw.duplicate()
                if (!running || seeks.pending) return false
                waitWhilePaused()
                if (!running || seeks.pending) return false
                val stream = s.openStream(fmt)
                AudioTrace.record(AudioTrace.Event.OPEN, segmentStarted, fmt.sampleRate.toLong())
                Log.i(TAG, "USB stream opened segment=$segmentStarted enc=${fmt.encoding} if=${fmt.interfaceNumber}/alt=${fmt.altSetting}")
                val dsdOutput: PcmOutput = if (native) {
                    NativeDsdOutput(stream, ch, fmt.subslotBytes)
                } else {
                    DsdDopOutput(stream, ch, fmt.subslotBytes, true)
                }
                driver = stream as? DacStream
                output = dsdOutput
                wire = fmt
                dsdChain = true
                losslessChain = true
                dspChain = false
                dspLabel = ""
                reads.reset()
                writes.reset()
                queueGate.withLock { if (paused || seeks.pending) dsdOutput.pause() }
                val dspBypass = DspStore.state.value.enabled
                val transportLabel = if (native) "Native DSD" else "DoP"
                val wireLabel = if (native) {
                    "Native DSD · ${fmt.subslotBytes} B/声道字 · 线帧 ${fmt.sampleRate} Hz · validBits=${fmt.validBits}"
                } else {
                    "DoP ${fmt.validBits} bit · PCM 载波 ${fmt.sampleRate} Hz · slot ${fmt.subslotBytes} B"
                }
                val desc = "${src.description} · 输出 $transportLabel（$wireLabel）" +
                    if (dspBypass) " · EQ/DSP 自动旁路（DSD 保持无损）" else ""
                update {
                    if (seeks.pending) it else it.copy(
                        sourceInfo = desc,
                        decoded = DirectSourceFormat(dsdRate, ch, 1, dsd = true),
                        dsd = true, lossless = true, dsp = false, dspLabel = "",
                        dsdTransport = transportLabel, dsdWireFormat = wireLabel
                    )
                }
                val durMs = if (track.durationMs > 0) track.durationMs else (src.totalByteFrames * 8000L / dsdRate)
                crc.reset()
                crcHex = ""
                update { it.copy(pcmCrc32 = "", durationMs = durMs) }
                // First transport write takes priority over stats and UI. A zero write will
                // also publish, so a backpressured stream does not hide its diagnostics.
                lastUiUpdate = 0L
                update {
                    it.copy(message = if (paused) "已暂停" else "正在以 USB DAC 直连播放")
                }

                var prefetched: ByteBuffer? = warm?.second
                var planned = upcoming != null
                var boundary = 0L
                while (running) {
                    if (seeks.pending) return false
                    waitWhilePaused()
                    if (!running) return false
                    if (seeks.pending) return false
                    raw.clear()
                    if (!planned && totalBytesWritten / ch > boundary) {
                        planned = true
                        upcoming = prepareDsd()
                    }
                    val cached = prefetched
                    val n = if (cached != null) {
                        raw.put(cached)
                        prefetched = null
                        raw.position()
                    } else timedRead { checkNotNull(decodedQueue).read(raw) }
                    // A slow read may finish after a pause, stop, or seek. Never drain an
                    // abandoned segment or publish a false EOF during that transition.
                    waitWhilePaused()
                    if (!running || seeks.pending) return false
                    if (n < 0) {
                        val plan = upcoming ?: break
                        val ready = claimNext(plan, dsdOutput, totalBytesWritten / ch, byteRate) ?: run {
                            AudioTrace.record(AudioTrace.Event.PREFETCH_MISS, segmentStarted)
                            Log.i(TAG, "DSD prefetch unavailable, normal drain")
                            null
                        } ?: break
                        val next = ready.first
                        var adopted = false
                        var nextQueue: DecodeAhead? = null
                        try {
                            Log.i(TAG, "DSD boundary mode=${mode.key} rate=$dsdRate nextRate=${next.dsdRate} ch=$ch nextCh=${next.channels} played=${dsdOutput.playedFrames} end=${totalBytesWritten / ch}")
                            waitWhilePaused()
                            if (!running || seeks.pending) return false
                            if (next.dsdRate != dsdRate || next.channels != ch) {
                                dsdOutput.drain()
                                if (!awaitDrain(dsdOutput, 4000L, end = totalBytesWritten / ch, rate = byteRate)) return false
                                publish(force = true)
                                if (!commitNext(plan, next.description, mode,
                                        next.totalByteFrames * 8000L / next.dsdRate, switching = true)) return true
                                stagedDsd = ready
                                adopted = true
                                return false
                            }
                            // The first block is already reserved. Decode its continuation
                            // while the old stream still has data, before publishing the new item.
                            nextQueue = dsdQueue(next, frameChunk)
                            val end = totalBytesWritten / ch
                            if (!nearBoundary(plan, dsdOutput, end, byteRate)) break
                            val nextDuration = next.totalByteFrames * 1000L / byteRate
                            if (!commitNext(plan, "${next.description} · $transportLabel（$wireLabel）", mode, nextDuration)) break
                            releaseQueue()
                            decodedQueue = nextQueue
                            adopted = true
                            prefetched = ready.second
                            upcoming = null
                            planned = false
                            boundary = end
                            baseFrameOffset = -end
                            // No drain, flush, idle byte or marker reset inside a DSD stream.
                            Log.i(TAG, "DSD gapless enc=${fmt.encoding} byteFrame=$end crc=${"%08X".format(crc.value)}")
                            crc.reset()
                            crcHex = ""
                            longestReadNs = 0
                            slowReads = 0
                            intervalReadNs = 0
                        } finally {
                            if (!adopted) {
                                // Once started, only the decode worker may close the source.
                                if (nextQueue != null) nextQueue.close()
                                else retireSources.execute { runCatching { next.close() } }
                            }
                        }
                        continue
                    }
                    check(n == raw.position() && n % ch == 0) { "DSD 读取未按声道帧对齐" }
                    if (n > 0) reads.reset()
                    if (n == 0) {
                        if (!paused && running && !seeks.pending) {
                            if (dsdOutput is NativeDsdOutput) dsdOutput.servicePending()
                            else dsdOutput.writableBytes // let the SDK DoP adapter move queued frames
                            reads.record(0, 0, 1, android.os.SystemClock.elapsedRealtime())
                            publish()
                        }
                        continue
                    }
                    raw.flip()
                    while (raw.hasRemaining() && running) {
                        waitWhilePaused()
                        if (!running) return false
                        if (seeks.pending) return false
                        val before = raw.position()
                        val writeStart = System.nanoTime()
                        val accepted = dsdOutput.write(raw)
                        noteWrite(writeStart, accepted)
                        writes.record(accepted, raw.position() - before, ch, android.os.SystemClock.elapsedRealtime())
                        if (accepted == 0) {
                            publish()
                            Thread.sleep(pressure.retryMs)
                        } else {
                            if (accepted % ch != 0) {
                                throw IllegalStateException("$transportLabel 写入非整字节帧（$accepted 字节）")
                            }
                            if (acceptedBytes == 0L) AudioTrace.record(AudioTrace.Event.FIRST_WRITE, segmentStarted, accepted.toLong())
                            if (acceptedBytes == 0L) Log.i(TAG, "USB first write segment=$segmentStarted elapsedMs=${android.os.SystemClock.elapsedRealtime() - segmentStarted} bytes=$accepted")
                            totalBytesWritten += accepted
                            acceptedBytes = totalBytesWritten
                            crcView.clear()
                            crcView.limit(before + accepted)
                            crcView.position(before)
                            crc.update(crcView)
                            publish()
                        }
                    }
                    publish()
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastLog >= 1000) {
                        lastLog = now
                        crcHex = "%08X".format(crc.value)
                        Log.i(
                            TAG,
                            "DSD progress ($transportLabel) t=${now - t0}ms startFrame=$startFrame written=$totalBytesWritten(dsdBytes) " +
                                "playedByteFrames=${dsdOutput.playedFrames} bp=${dsdOutput.bitPerfect.value}" + feedback(stream)
                        )
                    }
                }
                waitWhilePaused()
                if (running && !seeks.pending) {
                    crcHex = "%08X".format(crc.value)
                    Log.i(TAG, "DSD EOF ($transportLabel) at t=${android.os.SystemClock.elapsedRealtime() - t0}ms startFrame=$startFrame written=$totalBytesWritten dsdBytes crc=$crcHex, draining")
                    dsdOutput.drain()
                    if (!awaitDrain(dsdOutput, 4000L, end = totalBytesWritten / ch, rate = byteRate)) return false
                    publish(force = true)
                    if (running && !seeks.pending) {
                        crcHex = "%08X".format(crc.value)
                        Log.i(TAG, "DSD done ($transportLabel) at t=${android.os.SystemClock.elapsedRealtime() - t0}ms drained=${dsdOutput.isDrained} bp=${dsdOutput.bitPerfect.value}" + feedback(stream))
                        return true
                    }
                }
                return false
            } finally {
                upcoming?.close()
                releaseQueue()
                runCatching { dsd?.close() }
            }
        }

        private fun negotiateDop(s: DirectSession, dsdRate: Int, ch: Int): StreamFormat {
            check(dsdRate % 16 == 0) { "DSD 速率 ${dsdRate}Hz 不能形成 DoP 载波" }
            val carrier = dsdRate / 16
            val caps = s.capabilities
            check(caps.supportsDop) { "设备未报告可承载 DoP 的 PCM 载波" }
            val maxDop = caps.dopMaxDsdBitRate
            if (maxDop != null && dsdRate > maxDop) {
                throw IllegalStateException("DAC 的 DoP 上限为 ${maxDop}Hz，源为 ${dsdRate}Hz")
            }
            val availableDepths = caps.pcmBitDepths.filter { it == 24 || it == 32 }.distinct()
            val depths = if (availableDepths.isNotEmpty()) {
                availableDepths.sortedBy { if (it == 24) 0 else 1 }
            } else listOf(24, 32)
            val failures = ArrayList<String>()
            for (depth in depths) {
                try {
                    val request = StreamRequest(
                        sampleRate = carrier, channels = ch, bitDepth = depth,
                        encoding = StreamEncoding.DOP, dsdBitRate = dsdRate
                    )
                    val fmt = s.negotiate(request)
                    if (fmt.encoding != StreamEncoding.DOP) throw IllegalStateException("设备未协商为 DoP（${fmt.encoding}）")
                    if (fmt.rateDiffersFromRequest || fmt.sampleRate != carrier) {
                        throw IllegalStateException("DoP 载波不匹配：要求 ${carrier}Hz，协商 ${fmt.sampleRate}Hz")
                    }
                    if (fmt.channels != ch) throw IllegalStateException("DoP 声道不匹配：${fmt.channels}ch")
                    if (fmt.validBits != depth) throw IllegalStateException("DoP 位深不匹配：要求 ${depth}bit，协商 ${fmt.validBits}bit")
                    if (fmt.subslotBytes !in 3..4 || (depth == 32 && fmt.subslotBytes != 4)) {
                        throw IllegalStateException("DoP 子槽异常：${fmt.subslotBytes}B")
                    }
                    if (fmt.bytesPerFrame != fmt.channels * fmt.subslotBytes) {
                        throw IllegalStateException("DoP 帧宽异常：${fmt.bytesPerFrame}B")
                    }
                    Log.i(TAG, "DoP negotiated: depth=${depth}bit carrier=${fmt.sampleRate}Hz slot=${fmt.subslotBytes}B enc=${fmt.encoding}")
                    return fmt
                } catch (t: DacException) {
                    if (t.code.toString() != "UNSUPPORTED") throw t
                    failures.add("${depth}bit 载波：${t.message ?: t.javaClass.simpleName}")
                    Log.i(TAG, "DoP ${depth}bit negotiate failed: ${t.message}")
                }
            }
            throw IllegalStateException("DoP 协商失败（载波 ${carrier}Hz）：${failures.joinToString("；")}")
        }

        /**
         * Integer PCM negotiation. Prefer the exact source depth; when only a 32-bit
         * resolution endpoint exists, 24-bit integer PCM is carried left-aligned in a
         * 32-bit slot (zero low bits), which preserves every source sample losslessly.
         * Any other mismatch is refused instead of truncating or resampling.
         */
        private fun negotiatePcm(s: DirectSession, src: PcmSource): StreamFormat {
            val failures = ArrayList<String>()
            var rateFailure: String? = null
            for (depth in PcmWirePlan.requestDepths(src.bits)) {
                try {
                    val fmt = s.negotiate(StreamRequest.pcm(src.sampleRate, src.channels, depth))
                    if (fmt.encoding != StreamEncoding.PCM || fmt.channels != src.channels ||
                        fmt.bytesPerFrame != fmt.channels * fmt.subslotBytes) {
                        failures.add("${depth}bit 线格式 ${fmt.encoding}/${fmt.validBits}bit/${fmt.subslotBytes}B/${fmt.channels}ch")
                        continue
                    }
                    if (fmt.rateDiffersFromRequest || fmt.sampleRate != src.sampleRate) {
                        rateFailure = "DAC 不支持 ${src.sampleRate}Hz（协商为 ${fmt.sampleRate}Hz），已拒绝重采样"
                        failures.add("${depth}bit 采样率 ${fmt.sampleRate}Hz")
                        continue
                    }
                    if (!PcmWirePlan.accepts(src.bits, depth, fmt.validBits, fmt.subslotBytes)) {
                        failures.add("${depth}bit 协商为 ${fmt.validBits}bit/${fmt.subslotBytes}B，非无损线格式")
                        continue
                    }
                    if (depth != src.bits) {
                        Log.i(TAG, "PCM widening negotiated: source=${src.bits}bit -> wire=${fmt.validBits}bit/subslot=${fmt.subslotBytes}B " +
                            "if=${fmt.interfaceNumber}/alt=${fmt.altSetting}")
                    }
                    return fmt
                } catch (t: DacException) {
                    if (t.code.toString() != "UNSUPPORTED") throw t
                    failures.add("${depth}bit: ${t.message ?: t.javaClass.simpleName}")
                    Log.i(TAG, "PCM ${depth}bit negotiate failed: ${t.message}")
                }
            }
            if (rateFailure != null) throw IllegalStateException(rateFailure)
            throw IllegalStateException(
                "DAC 不支持 ${src.bits}bit PCM 线格式（${failures.joinToString("；")}），已拒绝降级或重采样"
            )
        }

        private fun chooseDsdFormat(s: DirectSession, dsdRate: Int, ch: Int, mode: DsdOutputMode): StreamFormat {
            return when (mode) {
                DsdOutputMode.K17_RAW -> s.nativeDsd(dsdRate, ch, k17 = true)
                DsdOutputMode.SOURCE_NATIVE, DsdOutputMode.NATIVE -> s.nativeDsd(dsdRate, ch, k17 = false)
                DsdOutputMode.DOP -> negotiateDop(s, dsdRate, ch)
                DsdOutputMode.AUTO -> {
                    val caps = s.capabilities
                    val reason = when {
                        !caps.supportsNativeDsd -> "设备未报告 Native DSD 支持"
                        caps.nativeDsdBitRates.isNotEmpty() && dsdRate !in caps.nativeDsdBitRates ->
                            "Native DSD 不支持 ${dsdRate}Hz"
                        else -> try {
                            return s.nativeDsd(dsdRate, ch, k17 = false)
                        } catch (t: DacException) {
                            // Only a capability rejection allows AUTO to try another
                            // transport. Clock, disconnect and descriptor errors are fatal.
                            if (t.code.toString() != "UNSUPPORTED") throw t
                            t.message ?: "Native DSD 规格不支持"
                        }
                    }
                    Log.i(TAG, "DSD AUTO: $reason, requesting DoP")
                    negotiateDop(s, dsdRate, ch)
                }
            }
        }

        private fun feedback(stream: PcmOutput): String = runCatching {
            with((stream as? DacStream ?: return " stats=unavailable").stats()) {
                " locked=$feedbackLocked active=$feedbackActive stale=$feedbackStale reports=$feedbackReports" +
                    " ageMs=$feedbackAgeMs rateHz=$feedbackRateHz rejected=$feedbackRejected empty=$feedbackEmpty" +
                    " timeouts=$feedbackTimeouts errors=$feedbackErrors bufferMs=$bufferMs underruns=$underruns lost=$lostFrames" +
                    " maxReadUs=${longestReadNs / 1000} readsOver20ms=$slowReads" +
                    " writes=$writeCount p50WriteUs=${percentile(50)} p95WriteUs=${percentile(95)} peakWriteUs=${peakWriteNs / 1000} maxAcceptGapUs=${longestGapNs / 1000}" +
                    " decodePeakUs=${(decodedQueue?.peakDecodeNs ?: 0L) / 1000} readyBlocks=${decodedQueue?.queuedBlocks ?: 0}" +
                    " zeroWrites=$zeroWrites peakZeroRun=${pressure.peakZeros} maxUnpacedGapUs=${pressure.maxUnpacedNs / 1000} closeBacklog=${closeBacklog()}" +
                    (output as? NativeDsdOutput)?.diagnostics().orEmpty()
            }
        }.getOrDefault(" stats=unavailable")

        // Worker-owned. Only a positive driver drain acknowledgement marks a clean exit.
        private var drainedOutput = false

        private fun awaitDrain(stream: PcmOutput, timeoutMs: Long, meter: SpectrumStore.Meter? = null,
                               end: Long, rate: Int): Boolean {
            var deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
            while (running && !seeks.pending) {
                if (paused) {
                    waitWhilePaused()
                    deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
                    continue
                }
                val played = stream.playedFrames
                meter?.advance(played)
                checkConnected()
                if (stream.isDrained) {
                    if (!running || seeks.pending) return false
                    checkConnected()
                    drainedOutput = true
                    AudioTrace.record(AudioTrace.Event.DRAIN, segmentStarted)
                    Log.i(TAG, "USB drained segment=$segmentStarted elapsedMs=${android.os.SystemClock.elapsedRealtime() - segmentStarted} played=${stream.playedFrames}")
                    return true
                }
                check(android.os.SystemClock.elapsedRealtime() < deadline) { "DAC 排空超时，已停止自动切歌" }
                // A backpressured native tail still needs active writes before hardware drain.
                // Only accelerate polling at the tail. A clock estimate never
                // authorizes closing a stream: isDrained above remains mandatory.
                val delay = when {
                    stream is NativeDsdOutput && stream.needsDrainWrite -> 2L
                    end - played <= rate / 40L -> 2L
                    end - played <= rate / 16L -> 8L
                    else -> 20L
                }
                Thread.sleep(delay)
                publish()
            }
            return false
        }

        // Owned only by the writer. The next decoder has already consumed its first
        // block. Keep source and block together until the new wire format is open.
        private var stagedPcm: Pair<PcmSource, ByteBuffer>? = null
        private var stagedDsd: Pair<DsdSource, ByteBuffer>? = null
        private val switching get() = stagedPcm != null || stagedDsd != null

        private fun discardStaged() {
            runCatching { stagedPcm?.first?.close() }
            runCatching { stagedDsd?.first?.close() }
            stagedPcm = null
            stagedDsd = null
        }

        // A LOST emission can be conflated with CLOSED before the main-thread observer runs.
        // Check it at the actual commit points too, including the SDK's USB hand-back.
        private var deviceLost = false
        private var closeFailure: Throwable? = null

        private fun checkConnected() {
            if (session?.detached == true) throw DacException(DacErrorCode.DEVICE_LOST, "USB DAC 已断开")
            check(session?.authorized != false) { "当前 DAC 连接的音量保护授权已失效" }
        }

        private fun releaseSession() {
            val old = session ?: return
            deviceLost = deviceLost || old.detached
            closeFailure = runCatching { old.close() }.exceptionOrNull()
            deviceLost = deviceLost || old.detached || (closeFailure as? DacException)?.code == DacErrorCode.DEVICE_LOST
            if (deviceLost) old.revokeProtectionOnLost()
            session = null
            sessionMode = null
        }

        // Called under queueGate on the main thread. A stale worker cannot clear a new selection.
        private fun disconnect() {
            if (current !== this) return
            if (deviceName != dac.deviceName || dacIdentity != dac.identity) {
                interrupt("输出设备已切换，请手动继续")
                return
            }
            saveCursor()
            AudioTrace.record(AudioTrace.Event.DEVICE_LOST, segmentStarted, UsbDirectStore.snapshot().positionMs)
            AudioTrace.record(AudioTrace.Event.DETACH, segmentStarted, UsbDirectStore.snapshot().positionMs)
            selectDevice(context, null, "USB DAC 已断开 · DEVICE_LOST，请重新选择并授权后手动继续")
        }

        private fun run() {
            var ended = false
            try {
                val delay = openAfterMs - android.os.SystemClock.elapsedRealtime()
                if (delay > 0) Thread.sleep(delay)
                if (!running || current !== this) return
                waitWhilePaused()
                var requestedMs = -1L
                while (running) {
                    ended = playSegment(requestedMs)
                    if (!running) break
                    closeFailure?.let { throw it }
                    if (deviceLost) break
                    if (switching && !seeks.pending) {
                        requestedMs = 0L
                        ended = false
                        continue
                    }
                    discardStaged()
                    requestedMs = seeks.nextOrClose() ?: break
                    ended = false
                }
            } catch (t: Throwable) {
                ended = false
                if (t is DacException && t.code == DacErrorCode.DEVICE_LOST) {
                    deviceLost = true
                    session?.revokeProtectionOnLost()
                }
                if (!stopRequested) {
                    AudioTrace.record(AudioTrace.Event.ERROR, segmentStarted)
                    val msg = if (t is DacException) {
                        Log.w(TAG, "DAC rejected playback code=${t.code} message=${t.message}")
                        val reason = when (t.code.toString()) {
                            "CLOCK_UNVERIFIED" -> "无法回读设备时钟，已拒绝播放"
                            "UNSUPPORTED" -> "设备不支持所请求的输出规格，已拒绝播放"
                            else -> "DAC 错误"
                        }
                        "$reason · ${t.code} · ${t.message}"
                    } else {
                        "${t.javaClass.simpleName}: ${t.message}"
                    }
                    if (!deviceLost) update {
                        it.copy(
                            active = false,
                            paused = false,
                            message = "UAC 播放失败：$msg",
                            isError = true
                        )
                    }
                }
            } finally {
                discardStaged()
                releaseSession()
                if (deviceLost) ended = false
                output = null
                wire = null
                running = false
                if (crc.value != 0L) crcHex = "%08X".format(crc.value)
                SpectrumStore.reset()
                // Let the detach handler release focus and keep the retry position under queueGate.
                // Do not publish a transient successful EOF before it runs.
                if (!deviceLost) update {
                    it.copy(
                        active = false,
                        paused = false, focusHeld = false, focusRequest = 0,
                        positionMs = if (ended && !stopRequested) 0L else it.positionMs,
                        retryPositionMs = if (it.isError) it.positionMs else 0,
                        pcmCrc32 = crcHex.ifBlank { it.pcmCrc32 },
                        message = when {
                            stopRequested && !it.isError -> "已停止 UAC 播放"
                            ended -> "播放完成"
                            else -> it.message
                        }
                    )
                }
                main.post {
                    queueGate.withLock {
                        if (current === this@Playback) {
                            if (deviceLost) {
                                disconnect()
                                return@withLock
                            }
                            current = null
                            checkpointLocked()
                            if (ended && !stopRequested && enabled) {
                                queue.value.step(forward = true, automatic = true)?.let {
                                    open(context, it, paused)
                                }
                            }
                        }
                    }
                }
            }
        }

        private fun <T : Closeable> nextPlan(dsd: Boolean): Upcoming<T>? {
            if (closeBacklog() >= 8) return null
            val before = playlist.value
            if (before.selected?.id != track.id || before.mode !in listOf(PlayMode.ORDER, PlayMode.ALL)) return null
            val next = before.step(true, automatic = true) ?: return null
            val item = next.selected ?: return null
            if (item.id == track.id || item.looksLikeDsd() != dsd) return null
            return Upcoming(before, next)
        }

        private fun PcmSource.durationMs(): Long =
            if (frameLimit in 1..Long.MAX_VALUE / 1000 && sampleRate > 0) frameLimit * 1000 / sampleRate else 0L

        // Keep the capped decode queue close to its 80 ms target at high PCM rates.
        // Integer PCM may retain the existing filter state only under an unchanged policy.
        private fun pcmBlockFrames(rate: Int) = when {
            rate >= 384000 -> 4096
            rate >= 192000 -> 2048
            else -> 1024
        }

        private fun prepareNext(src: PcmSource): Upcoming<PcmSource>? {
            if (!src.integerDirect()) return null
            val plan = nextPlan<PcmSource>(false) ?: return null
            plan.prepare({ next ->
                openSource(context, next) { stopRequested || !running || plan.obsolete() || Thread.currentThread().isInterrupted }
            }) { candidate ->
                if (!candidate.integerDirect()) return@prepare null
                val stride = candidate.channels * candidate.rawSampleBytes
                val block = ByteBuffer.allocateDirect(pcmBlockFrames(candidate.sampleRate) * stride).order(ByteOrder.LITTLE_ENDIAN)
                val count = candidate.read(block, block.capacity())
                if (count <= 0 || count % stride != 0 || block.position() != count) return@prepare null
                block.flip()
                block
            }
            return plan
        }

        private fun dsdBlockFrames(rate: Int) = if (rate >= 11289600) 8192 else 4096

        private fun prepareDsd(): Upcoming<DsdSource>? {
            val plan = nextPlan<DsdSource>(true) ?: return null
            plan.prepare({ openDsdSource(context, it) }) { candidate ->
                if (candidate.channels !in 1..2) return@prepare null
                val frames = dsdBlockFrames(candidate.dsdRate)
                val block = ByteBuffer.allocateDirect(frames * candidate.channels)
                val count = candidate.read(block, frames)
                if (count <= 0 || count % candidate.channels != 0 || block.position() != count) return@prepare null
                block.flip()
                block
            }
            return plan
        }

        // EOF here means decoder EOF, not an empty USB pipe. Give an already running
        // prefetch a bounded chance while the DAC is advancing and >120 ms remain.
        // Never wait on a codec, a future, a short first track or a stopped clock.
        private fun <T : Closeable> claimNext(plan: Upcoming<T>, out: PcmOutput, end: Long, rate: Int): Pair<T, ByteBuffer>? {
            plan.claim()?.let { return it }
            val start = System.nanoTime()
            var lastAdvance = start
            var played = out.playedFrames
            while (plan.preparing && running && !paused && !seeks.pending && playlist.value === plan.original) {
                if (played <= 0 || end - played <= rate * 120L / 1000L || System.nanoTime() - start >= 32_000_000L) break
                if (dsdChain) out.writableBytes // service any pending DoP or Native frames
                Thread.sleep(2)
                val next = out.playedFrames
                // Feedback counters can advance in batches. One unchanged tick
                // is not a stalled DAC; retain the 32 ms and 120 ms safety limits.
                if (next < played) break
                if (next > played) lastAdvance = System.nanoTime()
                else if (System.nanoTime() - lastAdvance >= (if (dsdChain) 16_000_000L else 8_000_000L)) break
                played = next
            }
            return if (running && !paused && !seeks.pending && playlist.value === plan.original) plan.claim() else null
        }

        private fun nearBoundary(plan: Upcoming<*>, out: PcmOutput, end: Long, rate: Int,
                                 meter: SpectrumStore.Meter? = null): Boolean {
            val start = android.os.SystemClock.elapsedRealtime()
            val pacingStart = System.nanoTime()
            var played = out.playedFrames
            val initial = played
            // A tiny first track may never start the DAC clock by itself. Supply the
            // next compatible track before the threshold instead of waiting for a stall.
            if (played == 0L && end in 1L until (rate.toLong() * UsbDacManager.START_THRESHOLD_MS / 1000L))
                return running && !paused && !seeks.pending && playlist.value === plan.original
            // Native can queue almost a second in one burst. Only time *without*
            // counter progress is a stall. The counter is in DSD bytes per channel.
            val clock = BoundaryClock(end, initial, rate)
            var activeMs = 0L
            var last = start
            while (running && !seeks.pending && playlist.value === plan.original) {
                if (paused) {
                    waitWhilePaused()
                    last = android.os.SystemClock.elapsedRealtime()
                    continue
                }
                if (meter == null) out.writableBytes else meter.advance(played)
                val now = android.os.SystemClock.elapsedRealtime()
                activeMs += now - last
                last = now
                played = out.playedFrames
                val ready = clock.poll(played, activeMs)
                if (ready != null) {
                    if (ready) pressure.paced(System.nanoTime() - pacingStart)
                    Log.i(TAG, "USB boundary ready=$ready initial=$initial played=$played end=$end rate=$rate waitedMs=$activeMs budgetMs=${clock.budget}")
                    return ready
                }
                publish()
                Thread.sleep(4)
            }
            return false
        }

        // No Handler round trip on the supply thread. If an edit wins, drain
        // normally and let the EOF handler resolve the next item from the live queue.
        private fun commitNext(plan: Upcoming<*>, description: String, mode: DsdOutputMode? = null,
                               duration: Long = 0L, switching: Boolean = false, appliedDsp: DspSnapshot? = null): Boolean {
            if (!queueGate.tryLock()) {
                AudioTrace.record(AudioTrace.Event.CONTROL_BUSY, segmentStarted)
                Log.i(TAG, "USB boundary: control busy, draining")
                return false
            }
            try {
                if (current !== this || !running || paused || seeks.pending || !enabled ||
                    playlist.value !== plan.original) return false
                if (mode == null) {
                    val activeDsp = DspStore.state.value.takeIf { it.enabled && !it.isFlat }
                    if (!switching && activeDsp != appliedDsp) return false
                } else if (UsbDirectStore.snapshot().dsdMode != mode.key) return false
                val item = plan.next.selected ?: return false
                checkConnected()
                AudioTrace.record(if (switching) AudioTrace.Event.SWITCH else AudioTrace.Event.GAPLESS, segmentStarted)
                boundaryNs = System.nanoTime()
                cursorEpoch++
                track = item
                playlist.value = plan.next
                update { it.copy(trackId = item.id, title = item.title, artist = item.artist,
                    mimeType = item.mimeType, durationMs = item.durationMs.takeIf { ms -> ms > 0 } ?: duration, positionMs = 0,
                    retryPositionMs = 0, pcmCrc32 = "", sourceInfo = description,
                    outputRate = if (switching) 0 else it.outputRate,
                    outputBits = if (switching) 0 else it.outputBits,
                    outputChannels = if (switching) 0 else it.outputChannels,
                    decoded = if (switching) null else it.decoded,
                    wireInfo = if (switching) "" else it.wireInfo,
                    dsdTransport = if (switching) "" else it.dsdTransport,
                    dsdWireFormat = if (switching) "" else it.dsdWireFormat,
                    message = if (switching) "正在切换输出规格…" else it.message,
                    health = null, bitPerfect = "") }
                return true
            } finally {
                queueGate.unlock()
            }
        }

        /**
         * Plays from [startFrame] until EOF (returns true after drain) or until a seek/stop
         * interrupts the segment (returns false). The caller reopens the DAC stream for the next
         * seek target so the USB feedback buffer never carries stale audio from before the jump.
         */
        private fun playSegment(requested: Long): Boolean {
            var source: PcmSource? = null
            var upcoming: Upcoming<PcmSource>? = null
            drainedOutput = false
            val incomingPcm = stagedPcm
            val incomingDsd = stagedDsd
            var deviceWatch: kotlinx.coroutines.Job? = null
            val t0 = android.os.SystemClock.elapsedRealtime()
            var totalBytesWritten = 0L
            var lastLog = 0L
            try {
                if (!running || seeks.pending) return false
                crc.reset()
                crcHex = ""
                segmentStarted = android.os.SystemClock.elapsedRealtime()
                AudioTrace.record(AudioTrace.Event.SEGMENT, segmentStarted)
                previousHealth = null
                acceptedBytes = 0L
                lastWriteNs = 0L
                waitingSinceNs = 0L
                starvationNoted = false
                longestGapNs = 0L
                pressure = WritePressure()
                writeUs.fill(0)
                writeCount = 0L
                peakWriteNs = 0L
                zeroWrites = 0L
                lastSampleClips = 0L
                clipped = 0L
                intervalReadNs = 0L
                longestReadNs = 0L
                slowReads = 0L
                // A reused Android USB device path must not inherit another DAC's RAW policy.
                val identity = dac.identity
                check(dacIdentity == identity && deviceName == dac.deviceName) { "USB 设备身份已变更，请重新选择 DAC" }
                val mode = if (track.looksLikeDsd()) readDsdMode(context, identity) else DsdOutputMode.AUTO
                // A retained claim must not carry an experimental RAW policy into a different mode.
                check(sessionMode == null || sessionMode == mode) { "DSD 输出配置已变，请重新播放" }
                val retained = session != null
                val s = session ?: dac.connect(mode)
                session = s
                sessionMode = mode
                checkConnected()
                Log.i(TAG, "DAC ${if (retained) "retained" else "opened"} in ${android.os.SystemClock.elapsedRealtime() - t0}ms: ${dac.productName} requestedMs=$requested")
                // A DAC can disappear from the driver before Android delivers USB_DETACHED.
                deviceWatch = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                    s.state.first { it == dev.usbdac.DacState.LOST }
                    s.revokeProtectionOnLost()
                    queueGate.withLock {
                        if (session === s) disconnect()
                    }
                }
                // Keep the existing hardware cap but never raise a lower setting on seek/reconnect.
                var measuredDb: Double? = null
                s.volume?.takeIf { it.available }?.let { volume ->
                    if (!DirectControl.confirmVolume(
                            readDb = { volume.refresh().db.also { measuredDb = it } },
                            setDb = { volume.setDb(it) },
                            cancelled = { !running || seeks.pending || !s.authorized }
                        )) return false
                }
                if (!running || seeks.pending) return false
                update { if (seeks.pending) it else it.copy(hardwareDbAtOpen = measuredDb) }
                if (track.looksLikeDsd()) {
                    dsdChain = false
                    posRateOverride = 0
                    return playDsdSegment(requested, s, mode)
                }
                dsdChain = false
                posRateOverride = 0
                val warm = stagedPcm
                val src = warm?.first ?: openSource(context, track) {
                    stopRequested || !running || seeks.pending || Thread.currentThread().isInterrupted
                } ?: run {
                    if (seeks.pending || !running) return false
                    throw IllegalStateException("不支持的音频格式 ${track.mimeType}")
                }
                source = src
                stagedPcm = null
                val startFrame = DirectControl.frameAt(if (requested < 0) initialMs else requested, src.sampleRate)
                    .coerceAtMost(src.frameLimit.takeIf { it > 0 }?.minus(1) ?: Long.MAX_VALUE)
                baseFrameOffset = startFrame
                if (startFrame > 0) {
                    val located = when (src) {
                        is FlacPcmSource -> src.skipTo(startFrame) { !running || seeks.pending }
                        is ArchivePcm -> src.skipTo(startFrame) { !running || seeks.pending }
                        is WvPcm -> src.skipTo(startFrame) { !running || seeks.pending }
                        else -> src.seekCancellable(startFrame) { !running || seeks.pending }
                    }
                    if (!running || seeks.pending) return false
                    if (!located) {
                        throw IllegalStateException("当前格式暂不支持 UAC 进度跳转")
                    }
                }
                // Only known integer paths opt into the direct chain.
                // WAV float32 is converted to int32 and is labeled as a conversion (not "位深保持").
                losslessChain = src.integerDirect()
                val dspSnapshot = DspStore.state.value.takeIf { it.enabled && !it.isFlat }
                if (dspSnapshot != null) {
                    // App-side PEQ works even though Android AudioEffects cannot attach to the
                    // exclusive UAC path. Enabling DSP intentionally gives up source bit-exactness.
                    losslessChain = false
                    dspChain = true
                    dspLabel = dspSnapshot.label
                } else {
                    dspChain = false
                    dspLabel = ""
                }
                val fmt = negotiatePcm(s, src)
                val wireWidened = src.bits == 24 && fmt.validBits == 32 && fmt.subslotBytes == 4
                Log.i(
                    TAG,
                    "negotiated: startFrame=$startFrame src=${src.sampleRate}Hz/${src.channels}ch target=${src.bits}bit rawFloat=${src.rawIsFloat} widened=$wireWidened " +
                        "-> wire=${fmt.sampleRate}Hz/${fmt.channels}ch/${fmt.validBits}bit subslot=${fmt.subslotBytes} " +
                        "enc=${fmt.encoding} if=${fmt.interfaceNumber}/alt=${fmt.altSetting} rateDiffers=${fmt.rateDiffersFromRequest}"
                )
                if (fmt.rateDiffersFromRequest || fmt.sampleRate != src.sampleRate) {
                    throw IllegalStateException(
                        "DAC 不支持 ${src.sampleRate}Hz（协商为 ${fmt.sampleRate}Hz），已拒绝重采样"
                    )
                }
                if (!running || seeks.pending) return false
                val wireFrameBytes = fmt.bytesPerFrame
                if (fmt.encoding != StreamEncoding.PCM || (fmt.validBits != src.bits && !wireWidened)) {
                    throw IllegalStateException(
                        "DAC 未提供 ${src.bits}bit PCM 线格式（协商结果 ${fmt.encoding}/${fmt.validBits}bit），已拒绝降级"
                    )
                }
                if (fmt.channels != src.channels ||
                    fmt.bytesPerFrame != fmt.channels * fmt.subslotBytes
                ) {
                    throw IllegalStateException(
                        "DAC 协商声道/帧宽异常：channels=${fmt.channels} (源 ${src.channels}), " +
                            "bytesPerFrame=${fmt.bytesPerFrame}, subslot=${fmt.subslotBytes}；已拒绝播放"
                    )
                }
                val targetBytes = (src.bits + 7) / 8
                check(fmt.subslotBytes in targetBytes..4) {
                    "DAC 槽位 ${fmt.subslotBytes}B 与目标样本 ${src.bits}bit 不兼容"
                }
                val rawFrames = if (src.integerDirect()) pcmBlockFrames(src.sampleRate) else 1024
                kotlin.run {
                    val preparedPcm = pcmQueue(src, rawFrames)
                    decodedQueue = preparedPcm
                    source = null
                    if (warm == null && !preparedPcm.awaitStartup { !running || seeks.pending }) return false
                }
                upcoming = prepareNext(src)
                // Allocate scratch space and initialize the analyzer before the DAC clock starts.
                val raw = ByteBuffer.allocateDirect(rawFrames * src.channels * 4).order(ByteOrder.LITTLE_ENDIAN)
                clipped = 0L
                val meter = SpectrumStore.Meter(src.sampleRate)
                val dsp = dspSnapshot?.let { PeqProcessor(src.sampleRate, src.channels, it.bands, it.preampDb, it.autoHeadroom) }
                val useDsp = dsp != null
                val floatScratch = if (useDsp) FloatArray(rawFrames * src.channels) else null
                val wireBuf = ByteBuffer.allocateDirect(rawFrames * wireFrameBytes).order(ByteOrder.LITTLE_ENDIAN)
                val rawCrcView = raw.duplicate()
                val wireCrcView = wireBuf.duplicate()
                if (!running || seeks.pending) return false
                waitWhilePaused()
                if (!running || seeks.pending) return false
                val stream = s.openStream(fmt)
                AudioTrace.record(AudioTrace.Event.OPEN, segmentStarted, fmt.sampleRate.toLong())
                Log.i(TAG, "USB stream opened segment=$segmentStarted enc=${fmt.encoding} if=${fmt.interfaceNumber}/alt=${fmt.altSetting}")
                driver = stream as? DacStream
                output = stream
                wire = fmt
                reads.reset()
                writes.reset()
                queueGate.withLock { if (paused || seeks.pending) stream.pause() }
                val desc = "${src.description} · 输出 ${src.sampleRate}Hz/${src.channels}ch/${src.bits}bit" +
                    (if (wireWidened) " · 32bit 槽无损承载" else "") +
                    (if (dspSnapshot != null) " · DSP:${dspSnapshot.label}（非源码位精确）" else "")
                update {
                    if (seeks.pending) it else it.copy(sourceInfo = desc,
                        durationMs = track.durationMs.takeIf { ms -> ms > 0 } ?: src.durationMs().takeIf { ms -> ms > 0 } ?: it.durationMs,
                        decoded = DirectSourceFormat(src.sampleRate, src.channels, src.bits, src.rawIsFloat),
                        dsp = dspSnapshot != null, dspLabel = dspSnapshot?.label.orEmpty())
                }
                crc.reset()
                crcHex = ""
                update { it.copy(pcmCrc32 = "") }
                // First transport write takes priority over stats and UI. A zero write will
                // also publish, so a backpressured stream does not hide its diagnostics.
                lastUiUpdate = 0L
                update {
                    it.copy(message = if (paused) "已暂停" else "正在以 UAC 直连播放")
                }

                var activeSource = src
                var prefetched: ByteBuffer? = warm?.second
                var planned = upcoming != null
                var boundaryFrames = 0L
                while (running) {
                    if (seeks.pending) return false
                    waitWhilePaused()
                    if (!running || seeks.pending) return false
                    val src = activeSource
                    val srcBytes = src.rawSampleBytes
                    val srcFrameBytes = src.channels * srcBytes
                    // FilePcmSource has already validated WAV padding. Preserve its
                    // zero-copy route. Normalize narrow samples from native decoders.
                    val needsConvert = src.rawIsFloat || fmt.subslotBytes != srcBytes ||
                        (src !is FilePcmSource && src.rawLeftJustified32 && src.bits < 32)
                    if (!planned && totalBytesWritten / wireFrameBytes > boundaryFrames) {
                        planned = true
                        upcoming = prepareNext(src)
                    }
                    raw.clear()
                    val cached = prefetched
                    val n = if (cached != null) {
                        raw.put(cached)
                        prefetched = null
                        raw.position()
                    } else timedRead { checkNotNull(decodedQueue).read(raw) }
                    // A slow read may finish after a pause, stop, or seek. Never drain an
                    // abandoned segment or publish a false EOF during that transition.
                    waitWhilePaused()
                    if (!running || seeks.pending) return false
                    if (n < 0) {
                        val plan = upcoming ?: break
                        val prepared = claimNext(plan, stream, totalBytesWritten / wireFrameBytes, src.sampleRate) ?: run {
                            AudioTrace.record(AudioTrace.Event.PREFETCH_MISS, segmentStarted)
                            Log.i(TAG, "PCM prefetch unavailable, normal drain")
                            null
                        } ?: break
                        val nextSource = prepared.first
                        var adopted = false
                        var nextQueue: DecodeAhead? = null
                        try {
                            waitWhilePaused()
                            if (!running || seeks.pending) return false
                            val changed = DspStore.state.value.takeIf { it.enabled && !it.isFlat } != dspSnapshot
                            if (changed || nextSource.sampleRate != fmt.sampleRate || nextSource.channels != fmt.channels ||
                                nextSource.bits != src.bits) {
                                stream.drain()
                                if (!awaitDrain(stream, 3000L, meter, totalBytesWritten / wireFrameBytes, src.sampleRate)) return false
                                publish(force = true)
                                if (!commitNext(plan, nextSource.description, duration = nextSource.durationMs(), switching = true)) return true
                                stagedPcm = prepared
                                adopted = true
                                return false
                            }
                            nextQueue = pcmQueue(nextSource, rawFrames)
                            if (!nearBoundary(plan, stream, totalBytesWritten / wireFrameBytes, src.sampleRate, meter)) break
                            if (!commitNext(plan, nextSource.description, duration = nextSource.durationMs(), appliedDsp = dspSnapshot)) break
                            releaseQueue()
                            decodedQueue = nextQueue
                            adopted = true
                            activeSource = nextSource
                            prefetched = prepared.second
                            planned = false
                            upcoming = null
                            boundaryFrames = totalBytesWritten / wireFrameBytes
                            // The wire clock and FFT frame numbers never restart at a gapless boundary.
                            baseFrameOffset = -boundaryFrames
                            Log.i(TAG, "USB gapless boundaryFrames=$boundaryFrames crc=${"%08X".format(crc.value)}")
                            crc.reset()
                            crcHex = ""
                            longestReadNs = 0
                            slowReads = 0
                            intervalReadNs = 0
                        } finally {
                            if (!adopted) {
                                // Once started, only the decode worker may close the source.
                                if (nextQueue != null) nextQueue.close()
                                else retireSources.execute { runCatching { nextSource.close() } }
                            }
                        }
                        continue
                    }
                    if (n > 0) reads.reset()
                    if (n == 0) {
                        if (!paused) reads.record(0, 0, 1, android.os.SystemClock.elapsedRealtime())
                        // DecodeAhead.read already waited for input. Retry without a second sleep.
                        continue
                    }
                    check(n % srcFrameBytes == 0) { "解码输出包含不完整 PCM 帧，已停止写入" }
                    val frames = n / srcFrameBytes
                    if (frames <= 0) continue
                    // The analyzer accepts at most 1024 frames. Preserve its sampling
                    // cadence and timestamps even when high-rate USB blocks are larger.
                    var windowStart = 0
                    while (windowStart < frames) {
                        val windowFrames = minOf(1024, frames - windowStart)
                        if (meter.begin(windowFrames, totalBytesWritten / wireFrameBytes + windowStart)) {
                            for (f in 0 until windowFrames) {
                                val offset = (windowStart + f) * srcFrameBytes
                                val left = readSampleFloat(raw, offset, src)
                                val right = if (src.channels > 1) readSampleFloat(raw, offset + srcBytes, src) else left
                                meter.write(f, left, right)
                            }
                            meter.submit()
                        }
                        windowStart += windowFrames
                    }
                    val outBuf: ByteBuffer
                    if (useDsp) {
                        val channels = src.channels
                        val scratch = floatScratch!!
                        val srcBytes = src.rawSampleBytes
                        for (i in 0 until frames * channels) {
                            scratch[i] = readSampleFloat(raw, i * srcBytes, src)
                        }
                        dsp!!.process(scratch, frames, channels)
                        clipped = dsp.peakClipped
                        wireBuf.clear()
                        for (i in 0 until frames * channels) {
                            writeWireFloat(wireBuf, scratch[i], fmt.validBits, fmt.subslotBytes)
                        }
                        wireBuf.flip()
                        outBuf = wireBuf
                    } else if (needsConvert) {
                        wireBuf.clear()
                        convertToWire(raw, frames, src, fmt.subslotBytes, wireBuf)
                        wireBuf.flip()
                        outBuf = wireBuf
                    } else {
                        raw.position(0)
                        raw.limit(frames * srcFrameBytes)
                        outBuf = raw
                    }
                    val crcView = if (outBuf === raw) rawCrcView else wireCrcView
                    while (outBuf.hasRemaining() && running) {
                        waitWhilePaused()
                        if (!running) return false
                        if (seeks.pending) return false
                        val before = outBuf.position()
                        val writeStart = System.nanoTime()
                        val accepted = stream.write(outBuf)
                        noteWrite(writeStart, accepted)
                        writes.record(accepted, outBuf.position() - before, wireFrameBytes, android.os.SystemClock.elapsedRealtime())
                        if (!paused) meter.advance(stream.playedFrames)
                        if (accepted == 0) {
                            publish()
                            Thread.sleep(pressure.retryMs)
                        } else {
                            if (accepted % wireFrameBytes != 0) {
                                throw IllegalStateException("usbdac 写入了非整帧数据（$accepted 字节）")
                            }
                            if (acceptedBytes == 0L) AudioTrace.record(AudioTrace.Event.FIRST_WRITE, segmentStarted, accepted.toLong())
                            if (acceptedBytes == 0L) Log.i(TAG, "USB first write segment=$segmentStarted elapsedMs=${android.os.SystemClock.elapsedRealtime() - segmentStarted} bytes=$accepted")
                            totalBytesWritten += accepted
                            acceptedBytes = totalBytesWritten
                            crcView.clear()
                            crcView.limit(before + accepted)
                            crcView.position(before)
                            crc.update(crcView)
                            publish()
                        }
                    }
                    publish()
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastLog >= 1000) {
                        lastLog = now
                        crcHex = "%08X".format(crc.value)
                        Log.i(
                            TAG,
                            "progress t=${now - t0}ms startFrame=$startFrame written=$totalBytesWritten playedFrames=${stream.playedFrames} " +
                                "writable=${stream.writableBytes} bp=${stream.bitPerfect.value}" + feedback(stream) +
                                (if (useDsp) " dsp=${dspLabel} clipped=${dsp?.peakClipped}" else "")
                        )
                    }
                }
                waitWhilePaused()
                if (running && !seeks.pending) {
                    crcHex = "%08X".format(crc.value)
                    Log.i(TAG, "EOF at t=${android.os.SystemClock.elapsedRealtime() - t0}ms startFrame=$startFrame written=$totalBytesWritten crc=$crcHex, draining")
                    stream.drain()
                    if (!awaitDrain(stream, 3000L, meter, totalBytesWritten / wireFrameBytes, src.sampleRate)) return false
                    publish(force = true)
                    if (running && !seeks.pending) {
                        crcHex = "%08X".format(crc.value)
                        Log.i(TAG, "done at t=${android.os.SystemClock.elapsedRealtime() - t0}ms drained=${stream.isDrained} bp=${stream.bitPerfect.value}" + feedback(stream))
                        return true
                    }
                }
                return false
            } finally {
                upcoming?.close()
                releaseQueue()
                deviceWatch?.cancel()
                driver = null
                val previous = output
                output = null
                wire = null
                val outgoing = stagedPcm !== incomingPcm && stagedPcm != null ||
                    stagedDsd !== incomingDsd && stagedDsd != null
                if (outgoing && running && !seeks.pending) {
                    // An explicit, completed drain is required before releasing the old
                    // stream. Retain USB ownership and hardware volume, never the old clock.
                    source?.let { old -> retireSources.execute { runCatching { old.close() } } }
                    check(drainedOutput) { "USB 切换前未确认排空" }
                    checkNotNull(previous).close()
                    SpectrumStore.reset()
                    Log.i(TAG, "USB rate transition drained; retained session, fresh negotiation required")
                } else if (running && seeks.pending && session != null) {
                    // A second seek may supersede the decoder before a stream exists (e.g. paused).
                    // Keep the claim in both cases, but never reuse a stream or its queued samples.
                    discardStaged()
                    runCatching { source?.close() }
                    if (previous != null) {
                        try {
                            previous.pause()
                            previous.flush()
                        } finally {
                            previous.close()
                        }
                        Log.i(TAG, "USB seek flushed; retained session")
                    }
                } else {
                    // Failed or aborted playback must not release a live endpoint with queued
                    // stale frames. Never drain or pad a failed segment as though it reached EOF.
                    if (!drainedOutput && previous != null) {
                        runCatching { previous.pause() }
                        runCatching { previous.flush() }
                    }
                    discardStaged()
                    runCatching { source?.close() }
                    releaseSession()
                }
            }
        }

        companion object {
        fun convertToWire(
            raw: ByteBuffer,
            frames: Int,
            source: PcmSource,
            wireSubslotBytes: Int,
            out: ByteBuffer
        ) {
            val channels = source.channels
            // The pump clears the raw buffer before read(); data always starts at offset 0.
            val base = 0
            if (source.rawLeftJustified32) {
                packLeftAlignedPcm(raw, frames * channels, source.bits, wireSubslotBytes, out)
                return
            }
            if (source.rawIsFloat) {
                // Convert float32 samples to exact integer PCM (24 or 32-bit), then left-justify in the wire slot.
                val bits = source.bits
                val srcBytes = (bits + 7) / 8
                val wireBytes = wireSubslotBytes
                val pad = wireBytes - srcBytes
                if (pad < 0) throw IllegalStateException("DAC 槽位 ${wireBytes}B < 目标 $srcBytes B")
                val fullScale = if (bits == 24) 8388608.0 else 2147483648.0
                val minV = if (bits == 24) -8388608L else Int.MIN_VALUE.toLong()
                val maxV = if (bits == 24) 8388607L else Int.MAX_VALUE.toLong()
                for (f in 0 until frames) {
                    for (c in 0 until channels) {
                        val off = base + (f * channels + c) * 4
                        val sample = raw.getFloat(off)
                        val scaled = sample.toDouble() * fullScale
                        val v = if (scaled.isNaN()) 0L else scaled.roundToLong().coerceIn(minV, maxV)
                        for (i in 0 until pad) out.put(0)
                        for (i in 0 until srcBytes) out.put(((v shr (8 * i)) and 0xFF).toByte())
                    }
                }
                raw.position(base + frames * channels * 4)
                return
            }
            val srcBytes = source.rawSampleBytes
            val wireBytes = wireSubslotBytes
            val pad = wireBytes - srcBytes
            if (pad < 0) throw IllegalStateException("DAC 槽位 ${wireBytes}B < 源 $srcBytes B")
            for (f in 0 until frames) {
                val frameOff = base + f * channels * srcBytes
                for (c in 0 until channels) {
                    val off = frameOff + c * srcBytes
                    for (i in 0 until pad) out.put(0)
                    for (i in 0 until srcBytes) out.put(raw.get(off + i))
                }
            }
        }
        }
    }

    // ---------------------------------------------------------------------------------------
    // PCM sources
    // ---------------------------------------------------------------------------------------

    private interface PcmSource : Closeable {
        val sampleRate: Int
        val frameLimit: Long get() = 0L
        val channels: Int
        /** Target integer PCM bit depth requested from the DAC (16/24/32). */
        val bits: Int
        /** True when [read] returns little-endian IEEE float32 samples. */
        val rawIsFloat: Boolean
        /** Bytes per sample in the buffer returned by [read]. */
        val rawSampleBytes: Int
        /** True when [read] returns left-justified int32 samples (e.g. dr_flac s32 output). */
        val rawLeftJustified32: Boolean get() = false
        val description: String

        /** Fills [into] with up to [maxBytes] bytes of source PCM; returns bytes written, 0, or -1 at EOF. */
        fun read(into: ByteBuffer, maxBytes: Int): Int

        /** Positions the decoder at an exact PCM frame (0-based) when supported. */
        fun seekToFrame(frame: Long): Boolean = false
        fun seekCancellable(frame: Long, cancelled: () -> Boolean): Boolean =
            !cancelled() && seekToFrame(frame)
    }

    private fun readSampleFloat(buf: ByteBuffer, off: Int, source: PcmSource): Float = when {
        source.rawLeftJustified32 -> buf.getInt(off) / 2147483648f
        source.rawIsFloat -> buf.getFloat(off)
        source.rawSampleBytes == 2 -> buf.getShort(off) / 32768f
        source.rawSampleBytes == 3 -> {
            val b0 = buf.get(off).toInt() and 0xFF
            val b1 = buf.get(off + 1).toInt() and 0xFF
            val b2 = buf.get(off + 2).toInt() and 0xFF
            val v = b0 or (b1 shl 8) or (b2 shl 16)
            val signed = if ((v and 0x800000) != 0) v or 0xFF000000.toInt() else v
            signed / 8388608f
        }

        else -> buf.getInt(off) / 2147483648f
    }

    /**
     * Debug-only self test: runs the exact PcmSource + convertToWire path without opening a DAC,
     * returning decoded frame count, wire byte count and CRC32 of the PCM bytes that would be queued.
     */
    internal fun debugPcmCrc(context: Context, track: TrackEntity, wireSubslotBytes: Int): String {
        var src: PcmSource? = null
        try {
            val source = openSource(context, track) ?: return "openSource=null"
            src = source
            val frameBytes = source.channels * source.rawSampleBytes
            val raw = ByteBuffer.allocateDirect(1024 * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
            val wire = ByteBuffer.allocateDirect(1024 * source.channels * wireSubslotBytes).order(ByteOrder.LITTLE_ENDIAN)
            val crc = CRC32()
            var framesTotal = 0L
            var bytesTotal = 0L
            while (true) {
                raw.clear()
                val n = source.read(raw, raw.capacity())
                if (n < 0) break
                if (n == 0) continue
                val frames = n / frameBytes
                wire.clear()
                Playback.convertToWire(raw, frames, source, wireSubslotBytes, wire)
                wire.flip()
                val chunk = ByteArray(wire.remaining())
                wire.get(chunk)
                crc.update(chunk)
                framesTotal += frames
                bytesTotal += chunk.size
            }
            return "frames=$framesTotal bytes=$bytesTotal crc=%08X bits=${source.bits} rawFloat=${source.rawIsFloat} rawLeft32=${source.rawLeftJustified32} subslot=$wireSubslotBytes desc=${source.description}".format(crc.value)
        } catch (t: Throwable) {
            return "error=${t.javaClass.simpleName}: ${t.message}"
        } finally {
            runCatching { src?.close() }
        }
    }

    // ---------------------------------------------------------------------------------------
    // DSD straight to the DAC via DoP (DSD over PCM): DSF/DFF -> usbdac DsdDopOutput -> DAC
    // ---------------------------------------------------------------------------------------

    private fun openDsdSource(context: Context, track: TrackEntity): DsdSource {
        val uri = LibraryRepository.trackUri(track.id)
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IllegalStateException("无法打开 DSD 文件")
        val fis = FileInputStream(afd.parcelFileDescriptor.fileDescriptor)
        val channel = fis.channel
        val base = afd.startOffset
        val closeables = listOf<Closeable>(channel, fis, afd)
        try {
            val available = channel.size() - base
            val fileLen = afd.declaredLength.takeIf { it >= 0 } ?: available
            require(base >= 0 && fileLen in 16L..available) { "DSD 文件过短或授权范围无效" }
            if(track.mimeType=="audio/x-dsd-iso") {
                val image=SacdImage(channel,base,fileLen)
                val item=image.stereo().getOrNull(track.trackNumber-1) ?: error("SACD 曲序失效，请重扫")
                if (item.dst) return SacdDstSource(image.DstPackets(item), item.lengthFrames, closeables)
                val audio=image.Audio(item)
                return object : DsdSource {
                    override val dsdRate=2822400
                    override val channels=2
                    override val totalByteFrames=audio.frames
                    override val description="SACD ISO · 双声道 DSD64 · 第 ${track.trackNumber} 轨"
                    override fun read(out:ByteBuffer,maxByteFrames:Int):Int {
                        val n=audio.read(out,maxByteFrames)
                        return if(n<0) -1 else n*2
                    }
                    override fun seekToByteFrame(frame:Long)=audio.seek(frame)
                    override fun close() { closeables.forEach { runCatching { it.close() } } }
                }
            }
            val magic = ByteArray(4)
            dsdReadFullyAt(channel, base, magic, 0, 4)
            val id = String(magic, Charsets.US_ASCII)
            return when (id) {
                "DSD " -> parseDsf(channel, closeables, base, fileLen)
                "FRM8" -> parseDff(channel, closeables, base, fileLen)
                else -> throw IllegalStateException("不是有效的 DSF/DFF 文件（magic=${id.trim()}）")
            }
        } catch (t: Throwable) {
            closeables.forEach { runCatching { it.close() } }
            throw t
        }
    }

    private fun openSource(context: Context, track: TrackEntity, cancelled: () -> Boolean = { Thread.currentThread().isInterrupted }): PcmSource? {
        val uri = LibraryRepository.trackUri(track.id)
        val cue = CueRange.parse(uri.fragment) ?: return openPcmFile(context, track, uri, cancelled)
        require(cue.endMs <= 864000000L) // existing USB clip duration guard
        val file = openPcmFile(context, track, uri.buildUpon().fragment(null).build(), cancelled) ?: return null
        try {
            val window = cue.pcmWindow(file.sampleRate, file.frameLimit)
            if (window.first != 0L && !file.seekCancellable(window.first, cancelled)) {
                if (!cancelled()) error("解码器不支持 CUE 精确定位")
                file.close()
                return null
            }
            return object : PcmSource by file {
                override val frameLimit = window.frameLimit
                override fun seekToFrame(frame: Long) = window.seek(frame) { file.seekToFrame(it) }
                override fun seekCancellable(frame: Long, cancelled: () -> Boolean) =
                    window.seek(frame) { file.seekCancellable(it, cancelled) }
                override fun read(into: ByteBuffer, maxBytes: Int): Int =
                    window.read(maxBytes, channels * rawSampleBytes) { file.read(into, it) }
            }
        } catch (failure: Throwable) {
            file.close()
            throw failure
        }
    }

    private fun openPcmFile(context: Context, track: TrackEntity, uri: Uri, cancelled: () -> Boolean): PcmSource? {
        val mime = track.mimeType.lowercase()
        val name = track.displayName.lowercase()
        Log.i(
            TAG,
            "openSource: mime=${track.mimeType} bits=${track.bitDepth} " +
                "sr=${track.sampleRate} codec=${track.codec}"
        )
        val losslessSource = mime.contains("wav") || mime.contains("wave") ||
            mime.contains("flac") || mime.contains("alac") || mime.contains("ape") ||
            mime.contains("aiff") || mime.contains("x-aiff") || mime.contains("wavpack") ||
            mime.contains("dsd") || mime.contains("dsf") || mime.contains("dff") ||
            name.endsWith(".wav") || name.endsWith(".flac") || name.endsWith(".ape") ||
            name.endsWith(".aiff") || name.endsWith(".aif") || name.endsWith(".wv") ||
            name.endsWith(".dsf") || name.endsWith(".dff") ||
            track.codec in setOf("FLAC", "WAV PCM", "WAV FLOAT", "ALAC", "APE", "AIFF", "WV", "DSF", "DFF")
        val kind = when {
            name.endsWith(".ape") || mime.contains("monkeys-audio") || mime in setOf("audio/ape", "audio/x-ape") -> 2
            name.endsWith(".wv") || mime.contains("wavpack") || mime == "audio/wv" -> 3
            name.endsWith(".m4a") || name.endsWith(".alac") || mime.contains("alac") ||
                mime in setOf("audio/mp4", "audio/m4a", "audio/x-m4a") -> 1
            else -> 0
        }
        if (kind == 3) {
            val info = LongArray(5)
            val cacheDir = context.cacheDir
            return WvPcm(WavPackNative.openFile(context, uri, info), info, cacheDir, cancelled)
        }
        if (kind != 0) {
            if (LosslessNative.available) {
                openArchive(context, uri, kind)?.let { return it }
                return openCodecSource(context, uri, 0, false) // positively identified AAC
            }
            check(kind == 1) { "此构建未包含 APE 解码库，请使用完整音频版" }
        }
        return when {
            name.endsWith(".aif") || name.endsWith(".aiff") || name.endsWith(".aifc") ||
                mime.contains("aiff") || mime.contains("aifc") -> openAiffSource(context, uri)
            name.endsWith(".wav") || name.endsWith(".wave") ||
                (mime.contains("wav") && !mime.contains("wavpack") && !name.endsWith(".wv")) -> openWavSource(context, uri)
            mime.contains("flac") || name.endsWith(".flac") -> {
                try {
                    openFlacNativeSource(context, uri)
                } catch (t: Throwable) {
                    // FLAC is lossless: refuse to fall back to the device's 16-bit PCM extractor.
                    throw IllegalStateException("FLAC 无损解码失败：${t.message}（已拒绝回退 16-bit 路径）")
                }
            }

            else -> {
                openCodecSource(context, uri, track.bitDepth, losslessSource || name.endsWith(".alac"))
            }
        }
    }

    private class WvPcm(
        private var handle: Long, info: LongArray, cacheDir: java.io.File, cancelled: () -> Boolean
    ) : PcmSource {
        override val sampleRate = info[0].toInt()
        override val channels = info[1].toInt()
        override val bits = info[2].toInt()
        private val frames = info[3]
        override val frameLimit get() = frames
        override val rawIsFloat = false
        override val rawLeftJustified32 = true
        override val rawSampleBytes = 4
        // Keep the same integer-direct source type for gapless preparation and USB packing.
        // Only pure WV streams read the decoder directly. Hybrid streams replay the verified bytes;
        // never reopen the (potentially mutable) SAF documents after preflight.
        private val checked = if (info[4] == 0L) null else try {
            VerifiedHybridPcm.create(cacheDir, frames, channels, bits, WavPackNative.sourceDigest(handle),
                { target, count -> WavPackNative.read(handle, target, count) }, { cancelled() })
        } finally {
            WavPackNative.close(handle)
            handle = 0L
        }
        override val description = if (checked != null) "WavPack 混合 · 原始 PCM 整曲核验"
            else "WavPack · 整数 PCM 无损解码"
        private var position = 0L

        override fun read(into: ByteBuffer, maxBytes: Int): Int {
            checked?.let { return it.read(into, maxBytes) }
            check(handle != 0L && into.isDirect && into.position() == 0)
            val stride = channels * 4
            val capacity = minOf(maxBytes, into.remaining()) / stride
            if (capacity == 0) return 0
            val count = WavPackNative.read(handle, into, capacity)
            check(count in 0..capacity && (count > 0 || position == frames)) {
                "WavPack 块损坏、校正不完整或帧数异常，已停止输出"
            }
            if (count == 0) return -1
            position += count
            into.position(count * stride)
            return count * stride
        }

        override fun seekToFrame(frame: Long) = skipTo(frame) { false }

        fun skipTo(frame: Long, cancelled: () -> Boolean): Boolean {
            checked?.let { return !cancelled() && !Thread.currentThread().isInterrupted && it.seek(frame) }
            if (frame !in position..frames || handle == 0L) return false
            while (position < frame) {
                if (cancelled() || Thread.currentThread().isInterrupted) return false
                val count = WavPackNative.read(handle, null, minOf(frame - position, 32768L).toInt())
                if (count <= 0) return false
                position += count
            }
            return true
        }

        override fun close() {
            checked?.close()
            if (handle != 0L) WavPackNative.close(handle)
            handle = 0L
        }
    }

    private fun openArchive(context: Context, uri: Uri, kind: Int): ArchivePcm? {
        val info = IntArray(3)
        val afd = checkNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r"))
        val handle = try {
            val size = afd.declaredLength.takeIf { it >= 0 } ?: (afd.parcelFileDescriptor.statSize - afd.startOffset)
            require(size > 0) { "无损解码需要可定位的本地文件" }
            LosslessNative.openPcm(afd.parcelFileDescriptor.fd, afd.startOffset, size, kind, info)
        } finally {
            runCatching { afd.close() }
        }
        // Tagged 64-bit native addresses may be negative.
        if (handle == 0L && kind == 1) return null
        check(handle !in -9L..0L) { archiveError(handle.toInt()) }
        return ArchivePcm(handle, info, if (kind == 1) "ALAC" else "APE")
    }

    private fun archiveError(code: Int) = when (code) {
        -2 -> "仅支持单声道或双声道 16/24/32 位整数 PCM"
        -3 -> "曲目中途改变规格，已停止直连"
        -4 -> "解码器返回无效帧，已停止输出"
        -5 -> "音频包损坏或文件读取失败"
        -7 -> "解码器拒绝音频包"
        -8 -> "解码帧数与容器时长不一致"
        -9 -> "有效位深与解码数据不符"
        else -> "无损文件无法解析或校验失败（$code）"
    }

    private class ArchivePcm(private var handle: Long, info: IntArray, codec: String) : PcmSource {
        override val sampleRate = info[0]
        override val channels = info[1]
        override val bits = info[2]
        override val rawIsFloat = false
        override val rawLeftJustified32 = true
        override val rawSampleBytes = 4
        override val description = "$codec · 原生整数解码 · ${bits} bit"
        private var started = false

        override fun read(into: ByteBuffer, maxBytes: Int): Int {
            check(handle != 0L && into.isDirect && into.position() == 0)
            val stride = channels * 4
            val count = minOf(maxBytes, into.remaining()) / stride
            if (count == 0) return 0
            started = true
            val n = LosslessNative.readPcm(handle, into, count)
            check(n in 0..count) { archiveError(n) }
            if (n == 0) return -1
            into.position(n * stride)
            return n * stride
        }

        override fun seekToFrame(frame: Long): Boolean = skipTo(frame) { false }

        fun skipTo(frame: Long, cancelled: () -> Boolean): Boolean {
            if (started || handle == 0L || frame < 0) return false
            started = true
            var left = frame
            while (left > 0) {
                if (cancelled() || Thread.currentThread().isInterrupted) return false
                val n = LosslessNative.skipPcm(handle, minOf(left, 32768L))
                check(n in 1L..left) { archiveError(n.toInt()) }
                left -= n
            }
            return true
        }

        override fun close() {
            if (handle != 0L) LosslessNative.release(handle)
            handle = 0L
        }
    }

    private fun openAiffSource(context: Context, uri: Uri): PcmSource {
        val afd = checkNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r")) { "无法打开 AIFF" }
        try {
            val input = FileInputStream(afd.parcelFileDescriptor.fileDescriptor)
            try {
                val channel = input.channel
                val base = afd.startOffset
                val length = afd.declaredLength.takeIf { it >= 0L } ?: (channel.size() - base)
                val info = AiffLayout.parse(channel, base, length)
                val offset = base + info.dataOffset
                channel.position(offset)
                return FilePcmSource(channel, listOf(input, afd), info.pcm, info.dataBytes, offset, info)
            } catch (t: Throwable) {
                runCatching { input.close() }
                throw t
            }
        } catch (t: Throwable) {
            runCatching { afd.close() }
            throw t
        }
    }

    // ---- WAV and AIFF integer PCM share frame boundaries and exact seeking. ----

    private class FilePcmSource(
        private val channel: FileChannel,
        private val closeables: List<Closeable>,
        private val layout: WavLayout,
        private val dataBytes: Long,
        private val baseOffset: Long,
        private val aiff: AiffLayout? = null
    ) : PcmSource {
        override val sampleRate = layout.rate
        override val channels = layout.channels
        override val bits = layout.bits
        override val rawIsFloat = layout.floating
        override val rawLeftJustified32 = layout.leftAligned32
        override val rawSampleBytes = layout.containerBits / 8
        private val frameBytes = layout.frameBytes
        override val frameLimit get() = dataBytes / frameBytes
        private val containerName = if (aiff == null) "WAV" else "AIFF"
        override val description: String =
            if (aiff != null) "AIFF/AIFC 整数 PCM 直读（保留原位深与采样率）"
            else if (rawIsFloat) "WAV 32bit float（float → 32bit 整数）" else "WAV 直读（无解码、无重采样）"
        private var framesRead = 0L
        private val expectedFrames = if (dataBytes > 0) dataBytes / frameBytes else -1L
        private var closed = false

        override fun read(into: ByteBuffer, maxBytes: Int): Int {
            if (closed) return -1
            if (expectedFrames > 0 && framesRead >= expectedFrames) return -1
            val maxFrames = maxBytes / frameBytes
            if (maxFrames <= 0) return 0
            var frames = maxFrames
            if (expectedFrames > 0) frames = minOf(frames.toLong(), expectedFrames - framesRead).toInt()
            if (frames <= 0) return -1
            val start = into.position()
            val lim = into.limit()
            val want = minOf(frames * frameBytes, lim - start)
            if (want <= 0) return 0
            into.limit(start + want)
            var total = 0
            try {
                while (total < want) {
                    val n = channel.read(into)
                    if (n < 0) break
                    if (n == 0) break
                    total += n
                }
            } finally {
                into.limit(lim)
            }
            if (total == 0) {
                if (expectedFrames > 0 && framesRead < expectedFrames) {
                    throw EOFException("$containerName 数据提前结束：已读 $framesRead / $expectedFrames 帧")
                }
                return -1
            }
            if (total % frameBytes != 0) throw EOFException("$containerName 数据截断在帧内")
            if (aiff?.bigEndian == true) {
                for (i in start until start + total step rawSampleBytes) {
                    val last = i + rawSampleBytes - 1
                    val first = into.get(i)
                    into.put(i, into.get(last))
                    into.put(last, first)
                    if (rawSampleBytes == 4) {
                        val second = into.get(i + 1)
                        into.put(i + 1, into.get(i + 2))
                        into.put(i + 2, second)
                    }
                }
            }
            layout.checkPadding(into, start, total)
            framesRead += total / frameBytes
            return total
        }

        override fun seekToFrame(frame: Long): Boolean {
            if (closed || frame < 0) return false
            if (expectedFrames > 0 && frame > expectedFrames) return false
            return try {
                channel.position(baseOffset + frame * frameBytes.toLong())
                framesRead = frame
                true
            } catch (_: Throwable) {
                false
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            closeables.forEach { runCatching { it.close() } }
        }
    }

    private fun openWavSource(context: Context, uri: Uri): PcmSource {
        val afd = checkNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r")) { "无法打开 WAV" }
        try {
            val input = FileInputStream(afd.parcelFileDescriptor.fileDescriptor)
            try {
                val channel = input.channel
                val base = afd.startOffset
                val length = afd.declaredLength.takeIf { it >= 0L } ?: (channel.size() - base)
                val info = WavContainer.parse(channel, base, length)
                val offset = base + info.dataOffset
                channel.position(offset)
                return FilePcmSource(channel, listOf(input, afd), info.pcm, info.dataBytes, offset)
            } catch (t: Throwable) {
                runCatching { input.close() }
                throw t
            }
        } catch (t: Throwable) {
            runCatching { afd.close() }
            throw t
        }
    }

    // ---- dr_flac native decoder (bit-exact 16/24/32-bit FLAC) ----

    // One background reader, no waiting queue. Never retain a library-sized map or
    // give a second job the live playback descriptor. Busy or short playback can
    // leave the skipped range unverified, which is reported separately.
    private val auditWorker by lazy {
        java.util.concurrent.ThreadPoolExecutor(0, 1, 15L, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.SynchronousQueue<Runnable>(),
            java.util.concurrent.ThreadFactory { job ->
                Thread(job, "FlacAudit").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
            })
    }

    private class FlacPcmSource(
        private val handle: Long,
        override val sampleRate: Int,
        override val channels: Int,
        override val bits: Int,
        override val description: String,
        private val totalFrames: Long
    ) : PcmSource {
        override val rawIsFloat: Boolean = false
        override val rawLeftJustified32: Boolean = true
        override val rawSampleBytes: Int = 4
        private var closed = false
        private var framesRead = 0L
        private var auditRequested = false
        private var retryAfterFrame = 0L
        @Volatile private var auditFailure = false
        @Volatile private var retired = false

        private fun auditPrefix(limit: Long) {
            if (auditRequested || limit <= 32768L || limit < retryAfterFrame || totalFrames <= 0L) return
            auditRequested = true
            AudioTrace.record(AudioTrace.Event.FLAC_WINDOW, value = limit)
            val copy = FlacDirectNative.nativeOpenAudit(handle)
            if (copy == 0L) return
            try {
                auditWorker.execute {
                    try {
                        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                        val block = ByteBuffer.allocateDirect(65536)
                        val capacity = block.capacity() / (4 * channels)
                        var at = 0L
                        while (!retired && at < limit) {
                            val n = FlacDirectNative.nativeReadS32(copy, block, minOf(limit - at, capacity.toLong()).toInt())
                            if (n <= 0) {
                                if (!retired) {
                                    auditFailure = true
                                    AudioTrace.record(AudioTrace.Event.FLAC_ERROR, value = at)
                                }
                                return@execute
                            }
                            at += n
                            if (!retired) Thread.sleep(1L)
                        }
                        if (!retired) AudioTrace.record(AudioTrace.Event.FLAC_PREFIX, value = at)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    } catch (_: Exception) {
                        if (!retired) auditFailure = true
                    } finally {
                        FlacDirectNative.nativeClose(copy)
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                FlacDirectNative.nativeClose(copy)
                // The previous track may still be retiring. Never wait or queue more work.
                retryAfterFrame = limit + sampleRate
                auditRequested = false
            }
        }
        override val frameLimit get() = totalFrames

        override fun read(into: ByteBuffer, maxBytes: Int): Int {
            if (closed) return -1
            val frameBytes = channels * 4
            val maxFrames = maxBytes / frameBytes
            if (maxFrames <= 0) return 0
            if (!into.isDirect) throw IllegalStateException("FLAC 原生解码需要直接缓冲区")
            if (into.position() != 0) throw IllegalStateException("FLAC 原生解码缓冲区需从 0 开始")
            if (framesRead > 32768L && jumped) auditPrefix(framesRead)
            check(!auditFailure) { "FLAC 跳过区间校验失败，已停止输出" }
            val frames = FlacDirectNative.nativeReadS32(handle, into, maxFrames)
            if (frames < 0) AudioTrace.record(AudioTrace.Event.FLAC_ERROR, value = framesRead)
            if (frames == -3) error("FLAC 帧 CRC 或位置校验失败，已停止输出")
            if (frames == -4) error("FLAC 总帧数或音频校验不符，可能已截断")
            if (frames == -5) error("FLAC 文件读取失败")
            if (frames < 0) throw IllegalStateException("dr_flac 解码失败（code=$frames）")
            if (frames == 0) {
                if (totalFrames > 0 && framesRead < totalFrames) {
                    throw IllegalStateException("FLAC 解码提前结束：已解 $framesRead / $totalFrames 帧")
                }
                if (totalFrames == 0L && !FlacDirectNative.nativeHasDigest(handle)) {
                    AudioTrace.record(AudioTrace.Event.FLAC_UNVERIFIED_EOF, value = framesRead)
                }
                return -1
            }
            framesRead += frames
            val bytes = frames * frameBytes
            into.position(bytes)
            return bytes
        }

        override fun close() {
            if (!closed) {
                closed = true
                retired = true
                runCatching { FlacDirectNative.nativeClose(handle) }
            }
        }

        private var jumped = false
        override fun seekCancellable(frame: Long, cancelled: () -> Boolean) = skipTo(frame, cancelled)
        override fun seekToFrame(frame: Long) = skipTo(frame) { Thread.currentThread().isInterrupted }

        fun skipTo(frame: Long, cancel: () -> Boolean): Boolean {
            if (closed || frame < 0 || totalFrames > 0 && frame >= totalFrames) return false
            while (framesRead != frame) {
                if (cancel() || Thread.currentThread().isInterrupted) return false
                val next = if (totalFrames > 0) frame else minOf(frame, framesRead + 65536L)
                if (next > framesRead + 32768L) jumped = true
                if (!FlacDirectNative.nativeSeekToPcmFrame(handle, next)) {
                    AudioTrace.record(AudioTrace.Event.FLAC_SEEK_FAILED, value = next)
                    error("FLAC 定位或区间完整性检查失败，已停止输出")
                }
                framesRead = next
            }
            return !cancel()
        }
    }

    private fun openFlacNativeSource(context: Context, uri: Uri): PcmSource {
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IllegalStateException("无法打开 FLAC 文件")
        val handle = try {
            FlacDirectNative.nativeOpen(afd.parcelFileDescriptor.fd, afd.startOffset, afd.length)
        } finally {
            runCatching { afd.close() }
        }
        if (handle == 0L) throw IllegalStateException("dr_flac 无法解码该 FLAC 文件")
        val sr = FlacDirectNative.nativeSampleRate(handle)
        val ch = FlacDirectNative.nativeChannels(handle)
        val srcBits = FlacDirectNative.nativeBitsPerSample(handle)
        val frames = FlacDirectNative.nativeTotalFrames(handle)
        if (frames == 0L) AudioTrace.record(AudioTrace.Event.FLAC_UNKNOWN_LENGTH)
        if (sr <= 0 || ch <= 0 || srcBits <= 0) {
            runCatching { FlacDirectNative.nativeClose(handle) }
            throw IllegalStateException("FLAC 头部信息无效")
        }
        val targetBits = when {
            srcBits <= 16 -> 16
            srcBits <= 24 -> 24
            else -> 32
        }
        Log.i(TAG, "dr_flac opened: ${sr}Hz/${ch}ch/${srcBits}bit frames=$frames targetBits=$targetBits")
        return FlacPcmSource(
            handle,
            sr,
            ch,
            targetBits,
            "FLAC ${srcBits}bit（dr_flac 原生解码 → 精确 ${targetBits}bit PCM）",
            frames
        )
    }

    // ---- Platform fallback: decoded-PCM extractor or MediaCodec 16-bit ----

    private class RawExtractorPcmSource(
        private val extractor: MediaExtractor,
        override val sampleRate: Int,
        override val channels: Int
    ) : PcmSource {
        override val bits: Int = 16
        override val rawIsFloat: Boolean = false
        override val rawSampleBytes: Int = 2
        override val description: String = "系统提取器已解码 PCM16（16-bit 回退）"
        private var eof = false
        private var trimBeforeUs = -1L
        private val sampleBuffer = ByteBuffer.allocateDirect(64 * 1024)
        private var pending: ByteBuffer? = null
        override fun seekToFrame(frame: Long): Boolean {
            if (frame < 0) return false
            val us = frame * 1_000_000L / sampleRate
            return try {
                extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                trimBeforeUs = us
                eof = false
                pending = null
                true
            } catch (_: Throwable) {
                false
            }
        }

        override fun read(into: ByteBuffer, maxBytes: Int): Int {
            val start = into.position()
            val limit = start + maxBytes
            while (into.position() < limit) {
                val p = pending
                if (p != null && p.hasRemaining()) {
                    val n = minOf(p.remaining(), limit - into.position())
                    val end = p.limit()
                    p.limit(p.position() + n)
                    into.put(p)
                    p.limit(end)
                    if (!p.hasRemaining()) pending = null
                    continue
                }
                if (eof) break
                val buf = sampleBuffer.apply { clear() }
                val sz = extractor.readSampleData(buf, 0)
                if (sz < 0) {
                    eof = true
                    break
                }
                val stride = channels * rawSampleBytes
                check(sz % stride == 0) { "提取器 PCM 帧不完整" }
                val trim = trimLead(trimBeforeUs, extractor.sampleTime, sampleRate, sz / stride)
                buf.limit(sz)
                buf.position(trim * stride)
                if (buf.hasRemaining()) {
                    trimBeforeUs = -1L
                    pending = buf
                }
                if (!extractor.advance()) eof = true
            }
            val written = into.position() - start
            return if (written == 0 && eof) -1 else written
        }

        override fun close() {
            runCatching { extractor.release() }
        }
    }

    private class CodecPcmSource(
        private val extractor: MediaExtractor,
        private val decoder: MediaCodec,
        override val sampleRate: Int,
        override val channels: Int,
        override val bits: Int,
        private val encoding: Int,
        codec: String
    ) : PcmSource {
        override val rawIsFloat = false
        override val rawSampleBytes = bits / 8
        override val description = "$codec · MediaCodec → PCM ${bits}bit（解码精度未独立验证）"
        private var scratch = ByteBuffer.allocate(16384)
        private var confirmed = false
        private var trimBeforeUs = -1L
        private val info = MediaCodec.BufferInfo()
        private var inputDone = false
        private var eos = false
        private var pending: ByteBuffer? = null

        override fun seekToFrame(frame: Long): Boolean {
            if (frame < 0) return false
            val us = frame * 1_000_000L / sampleRate
            return try {
                extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                trimBeforeUs = us
                decoder.flush()
                inputDone = false
                eos = false
                pending = null
                true
            } catch (t: Throwable) {
                Log.w(TAG, "codec seek failed: ${t.message}")
                false
            }
        }

        override fun read(into: ByteBuffer, maxBytes: Int): Int {
            val start = into.position()
            val limit = start + maxBytes
            var guard = 0
            while (into.position() < limit && guard++ < 128) {
                val p = pending
                if (p != null && p.hasRemaining()) {
                    val n = minOf(p.remaining(), limit - into.position())
                    val end = p.limit()
                    p.limit(p.position() + n)
                    into.put(p)
                    p.limit(end)
                    if (!p.hasRemaining()) pending = null
                    continue
                }
                if (eos) break
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(2_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, 2_000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = decoder.outputFormat
                    val enc = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else {
                        AudioFormat.ENCODING_PCM_16BIT
                    }
                    DirectControl.validateDecoder(sampleRate, channels,
                        of.getInteger(MediaFormat.KEY_SAMPLE_RATE), of.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    Log.i(TAG, "decoder output encoding=$enc")
                    check(enc == encoding) { "解码器实际编码 $enc 不符合 PCM ${bits}bit 要求，已拒绝写入" }
                    confirmed = true
                } else if (outIdx >= 0) {
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val outBuf = checkNotNull(decoder.getOutputBuffer(outIdx)) { "解码缓冲不可用" }
                            check(confirmed) { "解码器未确认输出格式" }
                            check(info.size % (rawSampleBytes * channels) == 0) { "PCM 解码帧不完整" }
                            if (scratch.capacity() < info.size) scratch = ByteBuffer.allocate(info.size)
                            val copy = scratch.apply { clear() }
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            copy.put(outBuf)
                            copy.flip()
                            if (trimBeforeUs >= 0L) {
                                val stride = rawSampleBytes * channels
                                val trim = trimLead(trimBeforeUs, info.presentationTimeUs, sampleRate, info.size / stride)
                                copy.position(trim * stride)
                                if (!copy.hasRemaining()) {
                                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) eos = true
                                    continue
                                }
                                trimBeforeUs = -1L
                            }
                            pending = copy
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) eos = true
                    } finally {
                        decoder.releaseOutputBuffer(outIdx, false)
                    }
                }
                if (pending == null && eos) break
            }
            val written = into.position() - start
            return if (written == 0 && eos) -1 else written
        }

        override fun close() {
            runCatching { decoder.stop() }
            runCatching { decoder.release() }
            runCatching { extractor.release() }
        }
    }

    private fun openCodecSource(context: Context, uri: Uri, trackBits: Int, isLosslessSource: Boolean): PcmSource {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            return platformSource(extractor, trackBits, isLosslessSource)
        } catch (t: Throwable) {
            runCatching { extractor.release() }
            throw t
        }
    }

    private fun platformSource(extractor: MediaExtractor, trackBits: Int, isLosslessSource: Boolean): PcmSource {
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val m = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        if (trackIndex < 0 || format == null) {
            throw IllegalStateException("文件中没有音频轨道")
        }
        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/unknown"
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        check(sampleRate > 0 && channels in 1..32) { "提取器返回无效采样率或声道数" }
        val pcmEnc = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            -1
        }
        Log.i(
            TAG,
            "platform extractor: mime=$mime pcmEnc=$pcmEnc sr=$sampleRate ch=$channels bitsHint=$trackBits lossless=$isLosslessSource"
        )
        val alac = mime.contains("alac", ignoreCase = true)
        val lossless = isLosslessSource || alac || mime.contains("flac", ignoreCase = true)
        val containerBits = if (format.containsKey("bits-per-sample")) format.getInteger("bits-per-sample") else 0
        val cookieBits = if (alac && format.containsKey("csd-0")) format.getByteBuffer("csd-0")?.let {
            AlacConfig.bitDepth(it, sampleRate, channels)
        } ?: 0 else 0
        val hints = listOf(cookieBits, containerBits, trackBits).filter { it > 0 }.distinct()
        if (lossless) check(hints.size == 1 && hints.first() in setOf(16, 24, 32)) {
            "无法唯一确认 $mime 的有效位深 $hints，已拒绝降级"
        }
        val depth = if (lossless) hints.first() else 16
        if (mime == "audio/raw") {
            if (pcmEnc == AudioFormat.ENCODING_PCM_16BIT || pcmEnc == -1) {
                if (lossless && depth > 16) {
                    throw IllegalStateException(
                        "系统提取器只能给出 16-bit PCM，无法无损传递 ${depth}bit 无损源；已拒绝降级"
                    )
                }
                // On this OEM Android 16 build MediaExtractor yields FLAC as decoded PCM16 (audio/raw).
                // Wrap it directly as an honest 16-bit fallback; dr_flac is the primary FLAC path.
                return RawExtractorPcmSource(extractor, sampleRate, channels)
            }
            throw IllegalStateException("提取器返回 audio/raw（编码 $pcmEnc），暂不支持")
        }
        val encoding = when (depth) {
            24 -> AudioFormat.ENCODING_PCM_24BIT_PACKED
            32 -> AudioFormat.ENCODING_PCM_32BIT
            else -> AudioFormat.ENCODING_PCM_16BIT
        }
        if (depth > 16) format.setInteger(MediaFormat.KEY_PCM_ENCODING, encoding)
        val decoder = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            throw IllegalStateException("此系统未提供 $mime 解码器，无法直连播放", e)
        }
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            return CodecPcmSource(extractor, decoder, sampleRate, channels, depth, encoding, if (alac) "ALAC" else mime)
        } catch (t: Throwable) {
            runCatching { decoder.release() }
            throw IllegalStateException("无法启动解码器 $mime", t)
        }
    }
}
