package dev.localaudio.player.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import dev.localaudio.player.data.LocalTagReader
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.looksLikeDsd
import dev.usbdac.DacConfig
import dev.usbdac.DacDeviceInfo
import dev.usbdac.DacException
import dev.usbdac.DacSession
import dev.usbdac.DsdDopOutput
import dev.usbdac.PcmOutput
import dev.usbdac.StreamEncoding
import dev.usbdac.StreamFormat
import dev.usbdac.StreamRequest
import dev.usbdac.UsbDac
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
 * - Other formats (FLAC/MP3/AAC/OGG/...): MediaExtractor + MediaCodec decode to PCM 16-bit
 *   at the source sample rate; wire format is negotiated with the DAC (no resampling).
 */
object UsbDirectPlayer {
    private const val TAG = "UsbDirectPlayer"
    private const val PREFS = "usb_direct_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_DEVICE = "device_name"

    @Volatile
    private var current: Playback? = null

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var deviceName: String = ""

    fun init(context: Context) {
        val app = context.applicationContext
        DspStore.init(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        enabled = prefs.getBoolean(KEY_ENABLED, false)
        deviceName = prefs.getString(KEY_DEVICE, "") ?: ""
        UsbDirectStore.update {
            it.copy(enabled = enabled, dacName = it.dacName)
        }
    }

    fun isEnabled(): Boolean = enabled

    fun setDevice(context: Context, dac: DacDeviceInfo?) {
        val app = context.applicationContext
        deviceName = dac?.deviceName ?: ""
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_DEVICE, deviceName).apply()
        UsbDirectStore.update { it.copy(dacName = dac?.productName ?: "") }
    }

    fun setEnabled(context: Context, value: Boolean) {
        val app = context.applicationContext
        enabled = value
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, value).apply()
        UsbDirectStore.update { it.copy(enabled = value) }
        if (!value) stop()
    }

    fun pauseOrResume() {
        current?.togglePause()
    }

    /** Seek the active UAC playback to [positionMs]; worker reopens the DAC stream at the target frame. */
    fun seekTo(positionMs: Long) {
        current?.requestSeek(positionMs)
    }

    // Main-thread queue ownership. Only one worker may hold a DacSession at a time.
    private val requests = java.util.concurrent.Executors.newSingleThreadExecutor {
        Thread(it, "UsbDirectPlayback").apply { isDaemon = true }
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val playlist = MutableStateFlow(TrackQueue<TrackEntity>())
    val queue = playlist.asStateFlow()

    fun stop() {
        val old = current
        current = null
        old?.stop()
        UsbDirectStore.update {
            it.copy(active = false, paused = false, message = "已停止 UAC 播放", isError = false)
        }
    }

    fun mode(value: PlayMode) { playlist.value = playlist.value.changeMode(value) }

    fun play(context: Context, list: List<TrackEntity>, index: Int) {
        val item = list.getOrNull(index) ?: return
        open(context, TrackQueue(list.toList(), mode = queue.value.mode).select(item), false)
    }

    fun step(context: Context, forward: Boolean) {
        queue.value.step(forward)?.let { open(context, it, UsbDirectStore.snapshot().paused) }
    }

    fun select(context: Context, index: Int) {
        queue.value.items.getOrNull(index)?.let { open(context, queue.value.select(it), false) }
    }

    fun append(tracks: List<TrackEntity>) {
        val ids = queue.value.items.mapTo(hashSetOf()) { it.id }
        val after = queue.value.append(tracks.filter { ids.add(it.id) })
        if (queue.value.selected == null) after.selected?.let { t ->
            UsbDirectStore.update { it.copy(trackId=t.id, title=t.title, artist=t.artist,
                mimeType=t.mimeType,durationMs=t.durationMs,message="已加入队列") }
        }
        playlist.value = after
    }

    fun move(from: Int, to: Int) { playlist.value = queue.value.move(from, to) }

    fun remove(context: Context, index: Int) {
        val before = queue.value
        val item = before.items.getOrNull(index) ?: return
        val after = before.remove(item)
        if (after.selected == null) {
            stop()
            playlist.value = after
            UsbDirectStore.update { UsbDirectState(enabled = enabled, dacName = it.dacName) }
        } else if (item == before.selected) {
            open(context, after, !UsbDirectStore.snapshot().let { it.active && !it.paused })
        } else playlist.value = after
    }

    fun toggle(context: Context) {
        if (UsbDirectStore.snapshot().active) pauseOrResume()
        else open(context, queue.value, false)
    }

    private fun open(context: Context, next: TrackQueue<TrackEntity>, paused: Boolean) {
        if (!enabled) return
        val track = next.selected ?: return
        val app = context.applicationContext
        val old = current
        current = null
        old?.stop()
        playlist.value = next
        UsbDirectStore.update {
            UsbDirectState(enabled = true, trackId = track.id, title = track.title,
                artist = track.artist, mimeType = track.mimeType, durationMs = track.durationMs,
                dsd = track.looksLikeDsd())
        }
        val dacs = UsbDacManager.listDacs(app)
        val dac = if (deviceName.isBlank()) dacs.firstOrNull()
            else dacs.firstOrNull { it.deviceName == deviceName }
        if (dac == null) {
            UsbDirectStore.update {
                it.copy(
                    active = false, paused = false, message = "未检测到所选 USB DAC，请在输出页重新选择设备",
                    isError = true
                )
            }
            return
        }
        if (!UsbDac.hasPermission(app, dac)) {
            UsbDirectStore.update {
                it.copy(
                    active = false, paused = false,
                    message = "未授予 USB 权限：请先在「输出」页点「授权并探测」",
                    isError = true
                )
            }
            return
        }
        val playback = Playback(app, dac, track, paused)
        current = playback
        UsbDirectStore.update {
            it.copy(
                enabled = true,
                active = true,
                paused = paused,
                message = "正在打开 USB DAC…",
                isError = false,
                dacName = dac.productName
            )
        }
        playback.start()
    }

    private class Playback(
        private val context: Context,
        private val dac: DacDeviceInfo,
        private val track: TrackEntity,
        initiallyPaused: Boolean
    ) {
        @Volatile
        private var running = true

        @Volatile
        private var paused = initiallyPaused

        @Volatile
        private var stopRequested = false

        private val lock = ReentrantLock()
        private val cond = lock.newCondition()

        private var worker: java.util.concurrent.Future<*>? = null

        @Volatile
        private var session: DacSession? = null

        @Volatile
        private var output: PcmOutput? = null

        @Volatile
        private var wire: StreamFormat? = null

        private var lastUiUpdate = 0L
        private val crc = CRC32()
        @Volatile
        private var crcHex = ""
        @Volatile
        private var losslessChain = false

        @Volatile
        private var pendingSeekFrame: Long = -1L

        @Volatile
        private var playRate: Int = 0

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

        fun start() {
            worker = requests.submit { if (running) run() }
        }

        private fun update(block: (UsbDirectState) -> UsbDirectState) {
            UsbDirectStore.update { if (current === this) block(it) else it }
        }

        fun togglePause() {
            if (!running) return
            paused = !paused
            if (paused) SpectrumStore.reset()
            val out = output
            try {
                if (paused) out?.pause() else out?.play()
            } catch (_: Throwable) {
            }
            update {
                it.copy(
                    paused = paused,
                    message = if (paused) "已暂停（DAC 保持锁定）" else "正在以 UAC 直连播放"
                )
            }
            lock.withLock { cond.signalAll() }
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
            val rate = playRate
            if (rate <= 0) return
            val dur = track.durationMs.coerceAtLeast(0L)
            val clamped = if (dur > 0) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            val target = ((clamped.toDouble() * rate) / 1000.0).toLong().coerceAtLeast(0L)
            pendingSeekFrame = target
            SpectrumStore.reset()
            update {
                it.copy(
                    positionMs = clamped,
                    pcmCrc32 = "",
                    bitPerfect = "",
                    wireInfo = "",
                    sourceInfo = "",
                    lossless = false,
                    dsd = track.looksLikeDsd(),
                    dsp = false,
                    dspLabel = "",
                    message = if (paused) "正在跳转…（保持暂停）" else "正在跳转…"
                )
            }
            lock.withLock { cond.signalAll() }
        }

        private fun waitWhilePaused() {
            while (running && paused && pendingSeekFrame < 0) {
                lock.withLock {
                    if (running && paused && pendingSeekFrame < 0) {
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
            val now = System.currentTimeMillis()
            if (!force && now - lastUiUpdate < 200) return
            lastUiUpdate = now
            val fmt = wire
            val out = output
            val posMs = if (fmt != null && out != null) {
                val rate = when {
                    posRateOverride > 0 -> posRateOverride
                    fmt.counterRateHz > 0 -> fmt.counterRateHz
                    else -> fmt.sampleRate
                }
                ((baseFrameOffset + out.playedFrames) * 1000L) / rate
            } else {
                0L
            }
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
            update { st ->
                st.copy(
                    active = running || st.active,
                    paused = paused,
                    positionMs = if (fmt != null) posMs.coerceIn(0L, if (track.durationMs > 0) track.durationMs else posMs) else st.positionMs,
                    wireInfo = wireInfo.ifBlank { st.wireInfo },
                    bitPerfect = bp ?: st.bitPerfect,
                    pcmCrc32 = crcHex.ifBlank { st.pcmCrc32 },
                    lossless = losslessChain,
                    dsd = dsdChain,
                    dsp = dspChain,
                    dspLabel = dspLabel
                )
            }
        }

        /**
         * Plays DSD (DSF/DFF) without PCM conversion: usbdac's [DsdDopOutput] packs the raw DSD
         * bits into 24-bit DoP carrier frames (0x05/0xFA markers) at DSD rate / 16 PCM rate.
         * Returns true after EOF + drain, false when interrupted by seek/stop.
         */
        private fun playDsdSegment(startFrame: Long, s: DacSession): Boolean {
            var dsd: DsdSource? = null
            val t0 = System.currentTimeMillis()
            var totalBytesWritten = 0L
            var lastLog = 0L
            try {
                val caps = s.capabilities
                if (!caps.supportsDop) {
                    throw IllegalStateException("当前 DAC 不支持 DoP（DSD over PCM），无法无损播放 DSD")
                }
                val src = openDsdSource(context, track)
                dsd = src
                val dsdRate = src.dsdRate
                val ch = src.channels
                if (ch != 2 && ch != 1) {
                    throw IllegalStateException("多声道 DSD（${ch}ch）暂不支持，仅支持单声道/立体声")
                }
                val maxDop = caps.dopMaxDsdBitRate
                if (maxDop != null && dsdRate > maxDop) {
                    throw IllegalStateException("DAC 的 DoP 上限为 ${maxDop}Hz，源为 ${dsdRate}Hz")
                }
                val byteRate = dsdRate / 8
                playRate = byteRate
                posRateOverride = byteRate
                baseFrameOffset = startFrame
                if (startFrame > 0 && !src.seekToByteFrame(startFrame)) {
                    throw IllegalStateException("DSD 定位失败：frame=$startFrame")
                }
                val request = StreamRequest.dop(dsdRate, ch)
                val fmt = s.negotiate(request)
                Log.i(
                    TAG,
                    "DoP negotiated: startFrame=$startFrame src=DSD ${dsdRate}Hz/${ch}ch (${dsdRate / 16}Hz carrier) " +
                        "-> wire=${fmt.sampleRate}Hz/${fmt.channels}ch/${fmt.validBits}bit subslot=${fmt.subslotBytes}B " +
                        "enc=${fmt.encoding} if=${fmt.interfaceNumber}/alt=${fmt.altSetting} rateDiffers=${fmt.rateDiffersFromRequest}"
                )
                if (fmt.rateDiffersFromRequest || fmt.sampleRate != dsdRate / 16) {
                    throw IllegalStateException(
                        "DAC 不支持 DoP 载波 ${dsdRate / 16}Hz（协商为 ${fmt.sampleRate}Hz），已拒绝重采样"
                    )
                }
                if (fmt.encoding != StreamEncoding.DOP) {
                    throw IllegalStateException("DAC 未协商为 DoP 线格式（${fmt.encoding}），已拒绝 PCM 近似")
                }
                if (fmt.channels != ch || fmt.bytesPerFrame != ch * fmt.subslotBytes || fmt.validBits != 24 || (fmt.subslotBytes != 3 && fmt.subslotBytes != 4)) {
                    throw IllegalStateException(
                        "DoP 线格式异常：channels=${fmt.channels} validBits=${fmt.validBits} subslot=${fmt.subslotBytes}"
                    )
                }
                val stream = s.openStream(fmt)
                val dop = DsdDopOutput(stream, ch, fmt.subslotBytes, true)
                output = dop
                wire = fmt
                dsdChain = true
                losslessChain = true
                dspChain = false
                dspLabel = ""
                if (paused) {
                    try {
                        dop.pause()
                    } catch (_: Throwable) {
                    }
                }
                val dspBypass = DspStore.state.value.enabled
                val desc = "${src.description} · 输出 ${fmt.sampleRate}Hz/${fmt.channels}ch/24bit DoP" +
                    if (dspBypass) " · EQ/DSP 自动旁路（DSD 保持无损）" else ""
                update { it.copy(sourceInfo = desc, dsd = true, lossless = true, dsp = false, dspLabel = "") }
                val durMs = if (track.durationMs > 0) track.durationMs else (src.totalByteFrames * 8000L / dsdRate)
                crc.reset()
                crcHex = ""
                update { it.copy(pcmCrc32 = "", durationMs = durMs) }
                publish(force = true)
                update {
                    it.copy(message = if (paused) "已暂停（DAC 保持锁定）" else "正在以 USB DAC 直连播放")
                }

                val frameChunk = 4096
                val raw = ByteBuffer.allocateDirect(frameChunk * ch)
                val crcScratch = ByteArray(16 * 1024)
                while (running) {
                    if (pendingSeekFrame >= 0) return false
                    waitWhilePaused()
                    if (!running) return false
                    if (pendingSeekFrame >= 0) return false
                    raw.clear()
                    val n = src.read(raw, frameChunk)
                    if (n < 0) break
                    if (n == 0) {
                        Thread.sleep(2)
                        continue
                    }
                    raw.flip()
                    while (raw.hasRemaining() && running) {
                        waitWhilePaused()
                        if (!running) return false
                        if (pendingSeekFrame >= 0) return false
                        val before = raw.position()
                        val accepted = dop.write(raw)
                        if (accepted == 0) {
                            Thread.sleep(2)
                        } else {
                            if (accepted % ch != 0) {
                                throw IllegalStateException("DoP 写入非整字节帧（$accepted 字节）")
                            }
                            totalBytesWritten += accepted
                            val crcDup = raw.duplicate()
                            crcDup.position(before)
                            crcDup.limit(before + accepted)
                            if (accepted <= crcScratch.size) {
                                crcDup.get(crcScratch, 0, accepted)
                                crc.update(crcScratch, 0, accepted)
                            } else {
                                val bytes = ByteArray(accepted)
                                crcDup.get(bytes)
                                crc.update(bytes)
                            }
                            publish()
                        }
                    }
                    publish()
                    val now = System.currentTimeMillis()
                    if (now - lastLog >= 1000) {
                        lastLog = now
                        crcHex = "%08X".format(crc.value)
                        Log.i(
                            TAG,
                            "DoP progress t=${now - t0}ms startFrame=$startFrame written=$totalBytesWritten(dsdBytes) " +
                                "playedByteFrames=${dop.playedFrames} writable=${dop.writableBytes} bp=${dop.bitPerfect.value}"
                        )
                    }
                }
                if (running) {
                    crcHex = "%08X".format(crc.value)
                    Log.i(TAG, "DoP EOF at t=${System.currentTimeMillis() - t0}ms startFrame=$startFrame written=$totalBytesWritten dsdBytes, draining")
                    dop.drain()
                    if (!awaitDrain(dop, 4000L)) return false
                    publish(force = true)
                    if (running) {
                        crcHex = "%08X".format(crc.value)
                        Log.i(TAG, "DoP done at t=${System.currentTimeMillis() - t0}ms drained=${dop.isDrained} bp=${dop.bitPerfect.value}")
                        update { it.copy(message = "播放完成", isError = false) }
                        return true
                    }
                }
                return false
            } finally {
                runCatching { dsd?.close() }
            }
        }


        private fun awaitDrain(stream: PcmOutput, timeoutMs: Long): Boolean {
            var deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
            while (running && pendingSeekFrame < 0) {
                if (paused) {
                    waitWhilePaused()
                    deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
                    continue
                }
                if (stream.isDrained) return true
                check(android.os.SystemClock.elapsedRealtime() < deadline) { "DAC 排空超时，已停止自动切歌" }
                Thread.sleep(20)
                publish()
            }
            return false
        }

        private fun run() {
            var ended = false
            try {
                var startFrame = 0L
                while (running) {
                    val pending = pendingSeekFrame
                    if (pending >= 0) {
                        pendingSeekFrame = -1L
                        startFrame = pending
                    }
                    ended = playSegment(startFrame)
                    if (ended || !running) break
                    if (pendingSeekFrame < 0) break
                }
            } catch (t: Throwable) {
                ended = false
                if (!stopRequested) {
                    val msg = if (t is DacException) {
                        "DAC 错误 ${t.code}: ${t.message}"
                    } else {
                        "${t.javaClass.simpleName}: ${t.message}"
                    }
                    update {
                        it.copy(
                            active = false,
                            paused = false,
                            message = "UAC 播放失败：$msg",
                            isError = true
                        )
                    }
                }
            } finally {
                runCatching { session?.close() }
                session = null
                output = null
                wire = null
                running = false
                if (crc.value != 0L) crcHex = "%08X".format(crc.value)
                SpectrumStore.reset()
                update {
                    it.copy(
                        active = false,
                        paused = false,
                        pcmCrc32 = crcHex.ifBlank { it.pcmCrc32 },
                        message = if (stopRequested && !it.isError) "已停止 UAC 播放" else it.message
                    )
                }
                main.post {
                    if (current === this) {
                        current = null
                        if (ended && !stopRequested && enabled) {
                            queue.value.step(forward = true, automatic = true)?.let {
                                open(context, it, false)
                            }
                        }
                    }
                }
            }
        }

        /**
         * Plays from [startFrame] until EOF (returns true after drain) or until a seek/stop
         * interrupts the segment (returns false). The caller reopens the DAC stream for the next
         * seek target so the USB feedback buffer never carries stale audio from before the jump.
         */
        private fun playSegment(startFrame: Long): Boolean {
            var source: PcmSource? = null
            val t0 = System.currentTimeMillis()
            var totalBytesWritten = 0L
            var lastLog = 0L
            try {
                val s = UsbDac.open(context, dac, DacConfig(requireHardwareVolume = false))
                session = s
                Log.i(TAG, "DAC opened in ${System.currentTimeMillis() - t0}ms: ${dac.productName} startFrame=$startFrame")
                // Hardware volume only: does not scale samples, so transport stays bit-perfect.
                try {
                    s.volume?.setDb(-8.0)
                } catch (_: Throwable) {
                }
                if (track.looksLikeDsd()) {
                    dsdChain = false
                    posRateOverride = 0
                    return playDsdSegment(startFrame, s)
                }
                dsdChain = false
                posRateOverride = 0
                val src = openSource(context, track)
                    ?: throw IllegalStateException("不支持的音频格式 ${track.mimeType}")
                source = src
                playRate = src.sampleRate
                baseFrameOffset = startFrame
                if (startFrame > 0) {
                    if (!src.seekToFrame(startFrame)) {
                        throw IllegalStateException("当前格式暂不支持 UAC 进度跳转")
                    }
                }
                // Only integer WAV PCM and dr_flac FLAC are exact bit-preserving chains.
                // WAV float32 is converted to int32 and is labeled as a conversion (not "位深保持").
                losslessChain = src is FlacPcmSource || (src is WavPcmSource && !src.rawIsFloat)
                val dspSnapshot = DspStore.state.value.takeIf { it.enabled && it.bands.isNotEmpty() && !it.isFlat }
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
                val request = StreamRequest.pcm(src.sampleRate, src.channels, src.bits)
                val fmt = s.negotiate(request)
                Log.i(
                    TAG,
                    "negotiated: startFrame=$startFrame src=${src.sampleRate}Hz/${src.channels}ch target=${src.bits}bit rawFloat=${src.rawIsFloat} " +
                        "-> wire=${fmt.sampleRate}Hz/${fmt.channels}ch/${fmt.validBits}bit subslot=${fmt.subslotBytes} " +
                        "enc=${fmt.encoding} if=${fmt.interfaceNumber}/alt=${fmt.altSetting} rateDiffers=${fmt.rateDiffersFromRequest}"
                )
                if (fmt.rateDiffersFromRequest || fmt.sampleRate != src.sampleRate) {
                    throw IllegalStateException(
                        "DAC 不支持 ${src.sampleRate}Hz（协商为 ${fmt.sampleRate}Hz），已拒绝重采样"
                    )
                }
                val stream = s.openStream(fmt)
                output = stream
                wire = fmt
                if (paused) {
                    try { stream.pause() } catch (_: Throwable) {
                    }
                }
                val srcBytes = src.rawSampleBytes
                val srcFrameBytes = src.channels * srcBytes
                val wireFrameBytes = fmt.bytesPerFrame
                val intMatches = !src.rawIsFloat && fmt.encoding == StreamEncoding.PCM &&
                    fmt.subslotBytes == srcBytes && fmt.validBits == src.bits
                if (fmt.encoding != StreamEncoding.PCM || fmt.validBits != src.bits) {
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
                if (fmt.subslotBytes < targetBytes) {
                    throw IllegalStateException("DAC 槽位 ${fmt.subslotBytes}B 小于目标样本 ${src.bits}bit/${targetBytes}B")
                }
                val needsConvert = !intMatches
                val desc = "${src.description} · 输出 ${src.sampleRate}Hz/${src.channels}ch/${src.bits}bit" +
                    if (dspSnapshot != null) " · DSP:${dspSnapshot.label}（非源码位精确）" else ""
                update {
                    it.copy(sourceInfo = desc, dsp = dspSnapshot != null, dspLabel = dspSnapshot?.label.orEmpty())
                }
                crc.reset()
                crcHex = ""
                update { it.copy(pcmCrc32 = "") }
                publish(force = true)
                update {
                    it.copy(message = if (paused) "已暂停（DAC 保持锁定）" else "正在以 UAC 直连播放")
                }

                val rawFrames = 1024
                val raw = ByteBuffer.allocateDirect(rawFrames * srcFrameBytes).order(ByteOrder.LITTLE_ENDIAN)
                val crcScratch = ByteArray(32 * 1024)
                val analyzer = SpectrumAnalyzer(src.sampleRate)
                var lastSpectrumNs = 0L
                val dsp = dspSnapshot?.let { PeqProcessor(src.sampleRate, src.channels, it.bands, it.preampDb) }
                val useDsp = dsp != null
                val floatScratch = if (useDsp) FloatArray(rawFrames * src.channels) else null
                val wireBuf = if (needsConvert || useDsp) {
                    ByteBuffer.allocateDirect(rawFrames * wireFrameBytes).order(ByteOrder.LITTLE_ENDIAN)
                } else {
                    raw
                }
                while (running) {
                    if (pendingSeekFrame >= 0) return false
                    waitWhilePaused()
                    if (!running) return false
                    if (pendingSeekFrame >= 0) return false
                    raw.clear()
                    val n = src.read(raw, rawFrames * srcFrameBytes)
                    if (n < 0) break
                    if (n == 0) {
                        Thread.sleep(2)
                        continue
                    }
                    val frames = n / srcFrameBytes
                    if (frames <= 0) continue
                    for (f in 0 until frames) {
                        val offset = f * srcFrameBytes
                        val left = readSampleFloat(raw, offset, src)
                        val right = if (src.channels > 1) readSampleFloat(raw, offset + srcBytes, src) else left
                        analyzer.pushSample(left, right)
                    }
                    val nowNs = System.nanoTime()
                    if (nowNs - lastSpectrumNs >= 33_000_000L) {
                        lastSpectrumNs = nowNs
                        SpectrumStore.update(analyzer.compute())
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
                    while (outBuf.hasRemaining() && running) {
                        waitWhilePaused()
                        if (!running) return false
                        if (pendingSeekFrame >= 0) return false
                        val before = outBuf.position()
                        val accepted = stream.write(outBuf)
                        if (accepted == 0) {
                            Thread.sleep(2)
                        } else {
                            if (accepted % wireFrameBytes != 0) {
                                throw IllegalStateException("usbdac 写入了非整帧数据（$accepted 字节）")
                            }
                            totalBytesWritten += accepted
                            val crcDup = outBuf.duplicate()
                            crcDup.position(before)
                            crcDup.limit(before + accepted)
                            if (accepted <= crcScratch.size) {
                                crcDup.get(crcScratch, 0, accepted)
                                crc.update(crcScratch, 0, accepted)
                            } else {
                                val bytes = ByteArray(accepted)
                                crcDup.get(bytes)
                                crc.update(bytes)
                            }
                            publish()
                        }
                    }
                    publish()
                    val now = System.currentTimeMillis()
                    if (now - lastLog >= 1000) {
                        lastLog = now
                        crcHex = "%08X".format(crc.value)
                        Log.i(
                            TAG,
                            "progress t=${now - t0}ms startFrame=$startFrame written=$totalBytesWritten playedFrames=${stream.playedFrames} " +
                                "writable=${stream.writableBytes} bp=${stream.bitPerfect.value}" +
                                (if (useDsp) " dsp=${dspLabel} clipped=${dsp?.peakClipped}" else "")
                        )
                    }
                }
                if (running) {
                    crcHex = "%08X".format(crc.value)
                    Log.i(TAG, "EOF at t=${System.currentTimeMillis() - t0}ms startFrame=$startFrame written=$totalBytesWritten, draining")
                    stream.drain()
                    if (!awaitDrain(stream, 3000L)) return false
                    publish(force = true)
                    if (running) {
                        crcHex = "%08X".format(crc.value)
                        Log.i(TAG, "done at t=${System.currentTimeMillis() - t0}ms drained=${stream.isDrained} bp=${stream.bitPerfect.value}")
                        update { it.copy(message = "播放完成", isError = false) }
                        return true
                    }
                }
                return false
            } finally {
                runCatching { source?.close() }
                runCatching { session?.close() }
                session = null
                output = null
                wire = null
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
                // dr_flac s32 output is left-justified (e.g. 24-bit samples occupy bits 31..8).
                // Shift right to the exact target bit depth, then place it in the wire slot.
                val bits = source.bits
                val shift = 32 - bits
                val srcBytes = (bits + 7) / 8
                val wireBytes = wireSubslotBytes
                val pad = wireBytes - srcBytes
                if (pad < 0) throw IllegalStateException("DAC 槽位 ${wireBytes}B < 目标 $srcBytes B")
                for (f in 0 until frames) {
                    for (c in 0 until channels) {
                        val off = base + (f * channels + c) * 4
                        val v = raw.getInt(off) shr shift
                        for (i in 0 until pad) out.put(0)
                        for (i in 0 until srcBytes) out.put(((v shr (8 * i)) and 0xFF).toByte())
                    }
                }
                raw.position(base + frames * channels * 4)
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

    private interface DsdSource : Closeable {
        val dsdRate: Int
        val channels: Int
        val totalByteFrames: Long
        val description: String
        /** Writes chronological interleaved DSD bytes (oldest bit in bit 7) for up to [maxByteFrames] 8-bit-per-channel frames. */
        fun read(out: ByteBuffer, maxByteFrames: Int): Int
        /** Positions at a DSD byte-frame (one byte per channel = 8 DSD bits per channel). */
        fun seekToByteFrame(frame: Long): Boolean
    }

    private fun dsdRateName(rate: Int): String = when (rate) {
        2822400 -> "DSD64"
        5644800 -> "DSD128"
        11289600 -> "DSD256"
        22579200 -> "DSD512"
        else -> "${rate}Hz"
    }

    private val DSD_BIT_REVERSE: ByteArray = ByteArray(256) { i ->
        var v = i and 0xFF
        var r = 0
        for (b in 0 until 8) {
            r = (r shl 1) or (v and 1)
            v = v shr 1
        }
        r.toByte()
    }

    private fun dsdLe64(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24) or
            ((b[o + 4].toLong() and 0xFF) shl 32) or ((b[o + 5].toLong() and 0xFF) shl 40) or
            ((b[o + 6].toLong() and 0xFF) shl 48) or ((b[o + 7].toLong() and 0xFF) shl 56)

    private fun dsdLe32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun dsdBe64(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 56) or ((b[o + 1].toLong() and 0xFF) shl 48) or
            ((b[o + 2].toLong() and 0xFF) shl 40) or ((b[o + 3].toLong() and 0xFF) shl 32) or
            ((b[o + 4].toLong() and 0xFF) shl 24) or ((b[o + 5].toLong() and 0xFF) shl 16) or
            ((b[o + 6].toLong() and 0xFF) shl 8) or (b[o + 7].toLong() and 0xFF)

    private fun dsdBe32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun dsdBe16(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun dsdReadFullyAt(ch: FileChannel, pos: Long, dst: ByteArray, off: Int, len: Int) {
        val bb = ByteBuffer.wrap(dst, off, len)
        var p = pos
        while (bb.hasRemaining()) {
            val n = ch.read(bb, p)
            if (n <= 0) throw EOFException("DSD 文件读取越界")
            p += n
        }
    }

    private class DsfSource(
        private val channel: FileChannel,
        private val closeables: List<Closeable>,
        private val baseOffset: Long,
        private val dataStart: Long,
        private val blockSize: Int,
        override val channels: Int,
        override val dsdRate: Int,
        override val totalByteFrames: Long
    ) : DsdSource {
        private var pos = 0L
        private val scratch = Array(channels) { ByteArray(8192) }
        override val description: String =
            "DSF ${dsdRateName(dsdRate)}（${dsdRate}Hz → DoP ${dsdRate / 16}Hz/24bit）"

        override fun read(out: ByteBuffer, maxByteFrames: Int): Int {
            if (pos >= totalByteFrames) return -1
            val frames = minOf(
                maxByteFrames.toLong(),
                totalByteFrames - pos,
                (out.remaining() / channels).toLong()
            ).toInt()
            if (frames <= 0) return 0
            if (frames > 8192) throw IllegalStateException("DSF 读取块过大")
            for (c in 0 until channels) {
                val dst = scratch[c]
                var idx = 0
                var j = pos
                while (idx < frames) {
                    val block = j / blockSize
                    val off = (j % blockSize).toInt()
                    val take = minOf(frames - idx, blockSize - off)
                    val fileOff = baseOffset + dataStart + (block * channels + c) * blockSize + off
                    dsdReadFullyAt(channel, fileOff, dst, idx, take)
                    idx += take
                    j += take
                }
            }
            val p0 = out.position()
            for (i in 0 until frames) {
                for (c in 0 until channels) {
                    // DSF stores DSD LSB-first; DoP expects the oldest bit in bit 7.
                    out.put(DSD_BIT_REVERSE[scratch[c][i].toInt() and 0xFF])
                }
            }
            pos += frames
            return out.position() - p0
        }

        override fun seekToByteFrame(frame: Long): Boolean {
            if (frame < 0 || frame > totalByteFrames) return false
            pos = frame
            return true
        }

        override fun close() {
            closeables.forEach { runCatching { it.close() } }
        }
    }

    private class DffSource(
        private val channel: FileChannel,
        private val closeables: List<Closeable>,
        private val baseOffset: Long,
        private val dataStart: Long,
        override val channels: Int,
        override val dsdRate: Int,
        override val totalByteFrames: Long
    ) : DsdSource {
        private var pos = 0L
        override val description: String =
            "DFF ${dsdRateName(dsdRate)}（${dsdRate}Hz → DoP ${dsdRate / 16}Hz/24bit）"

        override fun read(out: ByteBuffer, maxByteFrames: Int): Int {
            if (pos >= totalByteFrames) return -1
            val frames = minOf(
                maxByteFrames.toLong(),
                totalByteFrames - pos,
                (out.remaining() / channels).toLong()
            ).toInt()
            if (frames <= 0) return 0
            val len = frames * channels
            val p0 = out.position()
            val oldLimit = out.limit()
            out.limit(p0 + len)
            var filePos = baseOffset + dataStart + pos * channels
            try {
                while (out.position() < p0 + len) {
                    val n = channel.read(out, filePos)
                    if (n <= 0) throw EOFException("DFF 数据提前结束")
                    filePos += n
                }
            } finally {
                out.limit(oldLimit)
            }
            pos += frames
            return len
        }

        override fun seekToByteFrame(frame: Long): Boolean {
            if (frame < 0 || frame > totalByteFrames) return false
            pos = frame
            return true
        }

        override fun close() {
            closeables.forEach { runCatching { it.close() } }
        }
    }

    private fun openDsdSource(context: Context, track: TrackEntity): DsdSource {
        val uri = LibraryRepository.trackUri(track.id)
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IllegalStateException("无法打开 DSD 文件")
        val fis = FileInputStream(afd.parcelFileDescriptor.fileDescriptor)
        val channel = fis.channel
        val base = afd.startOffset
        val closeables = listOf<Closeable>(channel, fis, afd)
        try {
            val fileLen = (if (afd.length > 0) afd.length else channel.size() - base).coerceAtLeast(0L)
            if (fileLen < 16) throw IllegalStateException("DSD 文件过短")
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

    private fun parseDsf(ch: FileChannel, closeables: List<Closeable>, base: Long, fileLen: Long): DsdSource {
        var off = 28L
        var channels = 0
        var dsdRate = 0
        var blockSize = 0
        var sampleCount = 0L
        var fmtSeen = false
        var dataStart = -1L
        var dataSize = 0L
        val hdr = ByteArray(12)
        while (off + 12 <= fileLen) {
            dsdReadFullyAt(ch, base + off, hdr, 0, 12)
            val id = String(hdr, 0, 4, Charsets.US_ASCII)
            val csize = dsdLe64(hdr, 4)
            if (csize < 12) throw IllegalStateException("DSF chunk 长度异常")
            val payloadLen = csize - 12
            val payload = off + 12
            when (id) {
                "fmt " -> {
                    if (payloadLen < 40 || payloadLen > 1024) throw IllegalStateException("DSF fmt chunk 异常")
                    val f = ByteArray(payloadLen.toInt())
                    dsdReadFullyAt(ch, base + payload, f, 0, f.size)
                    val formatVersion = dsdLe32(f, 0)
                    val formatId = dsdLe32(f, 4)
                    val chCount = dsdLe32(f, 12)
                    val rate = dsdLe32(f, 16)
                    val bits = dsdLe32(f, 20)
                    val samples = dsdLe64(f, 24)
                    val bs = dsdLe32(f, 32)
                    if (formatVersion != 1) throw IllegalStateException("DSF 版本 $formatVersion 不支持")
                    if (formatId != 0) throw IllegalStateException("DSF 编码 $formatId 不支持（仅 DSD raw）")
                    if (bits != 1) throw IllegalStateException("DSF 位深 $bits 异常")
                    if (chCount !in 1..8 || rate <= 0 || rate % 16 != 0 || bs <= 0) {
                        throw IllegalStateException("DSF 参数非法：ch=$chCount rate=$rate block=$bs")
                    }
                    channels = chCount
                    dsdRate = rate
                    blockSize = bs
                    sampleCount = samples
                    fmtSeen = true
                    off += csize
                }
                "data" -> {
                    dataStart = payload
                    val avail = (fileLen - payload).coerceAtLeast(0L)
                    dataSize = minOf(if (payloadLen > 0) payloadLen else avail, avail)
                    break
                }
                else -> off += csize
            }
        }
        if (!fmtSeen || dataStart < 0) throw IllegalStateException("DSF 缺少 fmt/data 块")
        val blockBytes = blockSize.toLong() * channels
        val blocks = dataSize / blockBytes
        var byteFrames = blocks * blockSize
        if (sampleCount > 0) byteFrames = minOf(byteFrames, sampleCount / 8)
        if (byteFrames <= 0) throw IllegalStateException("DSF 没有可播放的 DSD 数据")
        return DsfSource(ch, closeables, base, dataStart, blockSize, channels, dsdRate, byteFrames)
    }

    private fun parseDff(ch: FileChannel, closeables: List<Closeable>, base: Long, fileLen: Long): DsdSource {
        var off = 12L
        var channels = 0
        var dsdRate = 0
        var compression = ""
        var dataStart = -1L
        var dataSize = 0L
        val hdr = ByteArray(12)
        while (off + 12 <= fileLen) {
            dsdReadFullyAt(ch, base + off, hdr, 0, 12)
            val id = String(hdr, 0, 4, Charsets.US_ASCII)
            val size = dsdBe64(hdr, 4)
            if (size < 0) throw IllegalStateException("DFF chunk 长度异常")
            val payload = off + 12
            when (id) {
                "PROP" -> {
                    val p4 = ByteArray(4)
                    dsdReadFullyAt(ch, base + payload, p4, 0, 4)
                    if (String(p4, Charsets.US_ASCII) != "SND ") throw IllegalStateException("DFF PROP 非 SND")
                    var sub = payload + 4
                    val subEnd = (payload + size).coerceAtMost(fileLen)
                    while (sub + 12 <= subEnd) {
                        val sh = ByteArray(12)
                        dsdReadFullyAt(ch, base + sub, sh, 0, 12)
                        val sid = String(sh, 0, 4, Charsets.US_ASCII)
                        val ssize = dsdBe64(sh, 4)
                        val sp = sub + 12
                        if (ssize < 0 || sp + ssize > fileLen) throw IllegalStateException("DFF 子块越界")
                        when (sid) {
                            "FS  " -> {
                                if (ssize < 4) throw IllegalStateException("DFF FS 块异常")
                                val b = ByteArray(4)
                                dsdReadFullyAt(ch, base + sp, b, 0, 4)
                                dsdRate = dsdBe32(b, 0)
                            }
                            "CHNL" -> {
                                if (ssize < 2) throw IllegalStateException("DFF CHNL 块异常")
                                val b = ByteArray(2)
                                dsdReadFullyAt(ch, base + sp, b, 0, 2)
                                channels = dsdBe16(b, 0)
                            }
                            "CMPR" -> {
                                if (ssize < 4) throw IllegalStateException("DFF CMPR 块异常")
                                val b = ByteArray(4)
                                dsdReadFullyAt(ch, base + sp, b, 0, 4)
                                compression = String(b, Charsets.US_ASCII)
                            }
                        }
                        sub += 12 + ssize + (ssize and 1L)
                    }
                    off += 12 + size + (size and 1L)
                }
                "DSD " -> {
                    dataStart = payload
                    val avail = (fileLen - payload).coerceAtLeast(0L)
                    dataSize = minOf(size, avail)
                    break
                }
                else -> off += 12 + size + (size and 1L)
            }
        }
        if (channels !in 1..8 || dsdRate <= 0 || dsdRate % 16 != 0) {
            throw IllegalStateException("DFF 参数非法：ch=$channels rate=$dsdRate")
        }
        if (compression.isNotBlank() && compression != "DSD ") {
            throw IllegalStateException("DFF 压缩格式 ${compression.trim()} 暂不支持（仅 DSD raw）")
        }
        if (dataStart < 0) throw IllegalStateException("DFF 缺少 DSD 数据块")
        val byteFrames = dataSize / channels
        if (byteFrames <= 0) throw IllegalStateException("DFF 没有可播放数据")
        return DffSource(ch, closeables, base, dataStart, channels, dsdRate, byteFrames)
    }

    private fun openSource(context: Context, track: TrackEntity): PcmSource? {
        val mime = track.mimeType.lowercase()
        val name = track.displayName.lowercase()
        val uri = LibraryRepository.trackUri(track.id)
        Log.i(
            TAG,
            "openSource: name=${track.displayName} mime=${track.mimeType} bits=${track.bitDepth} " +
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
        return when {
            mime.contains("wav") || mime.contains("wave") || name.endsWith(".wav") -> openWavSource(context, uri)
            mime.contains("flac") || name.endsWith(".flac") -> {
                try {
                    openFlacNativeSource(context, uri)
                } catch (t: Throwable) {
                    // FLAC is lossless: refuse to fall back to the device's 16-bit PCM extractor.
                    throw IllegalStateException("FLAC 无损解码失败：${t.message}（已拒绝回退 16-bit 路径）")
                }
            }

            else -> {
                if (losslessSource && track.bitDepth <= 0) {
                    throw IllegalStateException(
                        "无法确认无损源位深（${track.codec.ifBlank { track.mimeType }}），已拒绝 16-bit 回退"
                    )
                }
                openCodecSource(context, uri, track.bitDepth, losslessSource)
            }
        }
    }

    // ---- WAV direct reader (preserves source bit depth / sample rate) ----

    private class WavPcmSource(
        private val channel: FileChannel,
        private val closeables: List<Closeable>,
        override val sampleRate: Int,
        override val channels: Int,
        override val bits: Int,
        override val rawIsFloat: Boolean,
        private val dataBytes: Long,
        private val frameBytes: Int,
        private val baseOffset: Long
    ) : PcmSource {
        override val rawSampleBytes: Int = if (rawIsFloat) 4 else ((bits + 7) / 8)
        override val description: String =
            if (rawIsFloat) "WAV 32bit float（float → 32bit 整数）" else "WAV 直读（无解码、无重采样）"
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
                    throw EOFException("WAV 数据提前结束：已读 $framesRead / $expectedFrames 帧")
                }
                return -1
            }
            val aligned = (total / frameBytes) * frameBytes
            framesRead += aligned / frameBytes
            into.position(start + aligned)
            return aligned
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
        fun le16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        fun le32(b: ByteArray, o: Int): Long =
            (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
                ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

        val headerInput = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法打开文件")
        var dataOffset = -1L
        var fmtTag = 0
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var blockAlign = 0
        var dataBytes = -1L
        try {
            var counted = 0L
            fun readFully(n: Int): ByteArray {
                val b = ByteArray(n)
                var off = 0
                while (off < n) {
                    val r = headerInput.read(b, off, n - off)
                    if (r < 0) throw EOFException("WAV 文件不完整")
                    off += r
                }
                counted += n
                return b
            }
            val riff = readFully(12)
            if (String(riff, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(riff, 8, 4, Charsets.US_ASCII) != "WAVE"
            ) {
                throw IllegalStateException("不是有效的 RIFF/WAVE 文件")
            }
            while (true) {
                val hdr = readFully(8)
                val id = String(hdr, 0, 4, Charsets.US_ASCII)
                val size = le32(hdr, 4)
                when (id) {
                    "fmt " -> {
                        val fmt = readFully(size.toInt())
                        fmtTag = le16(fmt, 0)
                        channels = le16(fmt, 2)
                        sampleRate = le32(fmt, 4).toInt()
                        blockAlign = le16(fmt, 12)
                        bits = le16(fmt, 14)
                        if (fmtTag == 0xFFFE && fmt.size >= 26) fmtTag = le16(fmt, 24)
                        if (size % 2 == 1L) readFully(1)
                    }
                    "data" -> {
                        dataBytes = if (size <= 0 || size >= 0xFFFFFFFFL) -1L else size
                        dataOffset = counted
                        break
                    }
                    else -> {
                        var skip = size + (size and 1L)
                        while (skip > 0) {
                            val n = headerInput.skip(skip)
                            if (n <= 0) {
                                if (headerInput.read() < 0) throw EOFException("WAV 截断")
                                skip -= 1
                                counted += 1
                            } else {
                                skip -= n
                                counted += n
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { headerInput.close() }
        }
        val isFloat = fmtTag == 3
        if (fmtTag != 1 && fmtTag != 3) {
            throw IllegalStateException("WAV 编码格式 $fmtTag 暂不支持（仅支持 PCM / IEEE float）")
        }
        if (bits != 16 && bits != 24 && bits != 32) {
            throw IllegalStateException("WAV 位深 $bits 暂不支持（支持 16/24/32）")
        }
        if (isFloat && bits != 32) throw IllegalStateException("WAV 浮点仅支持 32-bit")
        if (channels <= 0 || sampleRate <= 0) throw IllegalStateException("WAV 参数非法")
        val sampleBytes = if (isFloat) 4 else ((bits + 7) / 8)
        val expectedAlign = channels * sampleBytes
        val frameBytes = blockAlign.takeIf { it > 0 } ?: expectedAlign
        if (frameBytes != expectedAlign) {
            throw IllegalStateException("WAV 块对齐 $frameBytes 与声道×采样字节 $expectedAlign 不一致，暂不支持")
        }
        val targetBits = if (isFloat) 32 else bits
        if (dataOffset < 0) throw IllegalStateException("WAV 缺少 data 块")
        val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw IllegalStateException("无法重新打开 WAV 文件")
        val fis = FileInputStream(afd.parcelFileDescriptor.fileDescriptor)
        val channel = fis.channel
        val baseOffset = afd.startOffset + dataOffset
        return try {
            val fileEnd = if (afd.length > 0) afd.startOffset + afd.length else channel.size()
            val available = (fileEnd - baseOffset).coerceAtLeast(0L)
            val declared = if (dataBytes > 0) dataBytes else available
            channel.position(baseOffset)
            WavPcmSource(
                channel = channel,
                closeables = listOf(channel, fis, afd),
                sampleRate = sampleRate,
                channels = channels,
                bits = targetBits,
                rawIsFloat = isFloat,
                dataBytes = declared,
                frameBytes = frameBytes,
                baseOffset = baseOffset
            )
        } catch (t: Throwable) {
            runCatching { channel.close() }
            runCatching { fis.close() }
            runCatching { afd.close() }
            throw t
        }
    }

    // ---- dr_flac native decoder (bit-exact 16/24/32-bit FLAC) ----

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

        override fun read(into: ByteBuffer, maxBytes: Int): Int {
            if (closed) return -1
            val frameBytes = channels * 4
            val maxFrames = maxBytes / frameBytes
            if (maxFrames <= 0) return 0
            if (!into.isDirect) throw IllegalStateException("FLAC 原生解码需要直接缓冲区")
            if (into.position() != 0) throw IllegalStateException("FLAC 原生解码缓冲区需从 0 开始")
            val frames = FlacDirectNative.nativeReadS32(handle, into, maxFrames)
            if (frames < 0) throw IllegalStateException("dr_flac 解码失败（code=$frames）")
            if (frames == 0) {
                if (totalFrames > 0 && framesRead < totalFrames) {
                    throw IllegalStateException("FLAC 解码提前结束：已解 $framesRead / $totalFrames 帧")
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
                runCatching { FlacDirectNative.nativeClose(handle) }
            }
        }

        override fun seekToFrame(frame: Long): Boolean {
            if (closed || frame < 0) return false
            if (totalFrames > 0 && frame >= totalFrames) return false
            val ok = runCatching { FlacDirectNative.nativeSeekToPcmFrame(handle, frame) }.getOrDefault(false)
            if (ok) framesRead = frame
            return ok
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
        private var pending: ByteBuffer? = null
        override fun seekToFrame(frame: Long): Boolean {
            if (frame < 0) return false
            val us = frame * 1_000_000L / sampleRate
            return try {
                extractor.seekTo(us, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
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
                    val dup = p.duplicate()
                    dup.limit(dup.position() + n)
                    into.put(dup)
                    p.position(p.position() + n)
                    if (!p.hasRemaining()) pending = null
                    continue
                }
                if (eof) break
                val buf = ByteBuffer.allocate(64 * 1024)
                val sz = try {
                    extractor.readSampleData(buf, 0)
                } catch (_: Throwable) {
                    -1
                }
                if (sz < 0) {
                    eof = true
                    break
                }
                buf.position(0)
                buf.limit(sz)
                pending = buf
                try {
                    extractor.advance()
                } catch (_: Throwable) {
                    eof = true
                }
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
        override val channels: Int
    ) : PcmSource {
        override val bits: Int = 16
        override val rawIsFloat: Boolean = false
        override val rawSampleBytes: Int = 2
        override val description: String = "MediaCodec 解码 → PCM 16bit 输出"
        private val info = MediaCodec.BufferInfo()
        private var inputDone = false
        private var eos = false
        private var pending: ByteBuffer? = null

        override fun seekToFrame(frame: Long): Boolean {
            if (frame < 0) return false
            val us = frame * 1_000_000L / sampleRate
            return try {
                extractor.seekTo(us, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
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
                    val dup = p.duplicate()
                    dup.limit(dup.position() + n)
                    into.put(dup)
                    p.position(p.position() + n)
                    if (!p.hasRemaining()) pending = null
                    continue
                }
                if (eos) break
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(2_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val size = try {
                            extractor.readSampleData(inBuf, 0)
                        } catch (_: Throwable) {
                            -1
                        }
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            try {
                                extractor.advance()
                            } catch (_: Throwable) {
                            }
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
                    Log.i(TAG, "decoder output encoding=$enc")
                    if (enc != AudioFormat.ENCODING_PCM_16BIT) {
                        throw IllegalStateException("解码器实际输出编码 $enc 非 PCM16，已拒绝写入")
                    }
                } else if (outIdx >= 0) {
                    val outBuf = decoder.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        val copy = ByteBuffer.allocate(info.size)
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        copy.put(outBuf)
                        copy.flip()
                        pending = copy
                    }
                    val eosFlag = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    decoder.releaseOutputBuffer(outIdx, false)
                    if (eosFlag) eos = true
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
        extractor.setDataSource(context, uri, null)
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
            extractor.release()
            throw IllegalStateException("文件中没有音频轨道")
        }
        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/unknown"
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val pcmEnc = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            -1
        }
        Log.i(
            TAG,
            "platform extractor: mime=$mime pcmEnc=$pcmEnc sr=$sampleRate ch=$channels bitsHint=$trackBits lossless=$isLosslessSource"
        )
        if (mime == "audio/raw") {
            if (pcmEnc == AudioFormat.ENCODING_PCM_16BIT || pcmEnc == -1) {
                if (isLosslessSource && trackBits > 16) {
                    extractor.release()
                    throw IllegalStateException(
                        "系统提取器只能给出 16-bit PCM，无法无损传递 ${trackBits}bit 无损源；已拒绝降级"
                    )
                }
                // On this OEM Android 16 build MediaExtractor yields FLAC as decoded PCM16 (audio/raw).
                // Wrap it directly as an honest 16-bit fallback; dr_flac is the primary FLAC path.
                return RawExtractorPcmSource(extractor, sampleRate, channels)
            }
            extractor.release()
            throw IllegalStateException("提取器返回 audio/raw（编码 $pcmEnc），暂不支持")
        }
        if (isLosslessSource && trackBits > 16) {
            extractor.release()
            throw IllegalStateException(
                "该无损格式 ${trackBits}bit 暂只支持原生无损解码路径（WAV 直读 / FLAC dr_flac）；已拒绝降位深"
            )
        }
        val decoder = try {
            MediaCodec.createDecoderByType(mime).also {
                it.configure(format, null, null, 0)
                it.start()
            }
        } catch (t: Throwable) {
            extractor.release()
            throw IllegalStateException("无法创建解码器 $mime: ${t.message}")
        }
        return CodecPcmSource(extractor, decoder, sampleRate, channels)
    }
}
