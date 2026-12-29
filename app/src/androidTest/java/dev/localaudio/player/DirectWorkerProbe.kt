package dev.localaudio.player

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import dev.localaudio.player.audio.*
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.playbackstate.*
import dev.localaudio.player.playback.PlaybackCheckpoints
import dev.usbdac.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow

/** No real device, focus, Service or user library. Exercise the production worker, not a second pump. */
internal class DirectWorkerProbe(
    private val instrumentation: Instrumentation, private val dir: File, private val report: StringBuilder
) {
    private val context = object : ContextWrapper(instrumentation.targetContext) {
        override fun getApplicationContext() = this
        override fun getFilesDir() = dir
        override fun getSharedPreferences(name: String, mode: Int) =
            baseContext.getSharedPreferences(dir.name, mode)
    }
    private val player = UsbDirectPlayer
    private fun field(name: String) = player.javaClass.getDeclaredField(name).apply { isAccessible = true }
    private val current = field("current")
    @Suppress("UNCHECKED_CAST")
    private val locations = LibraryRepository::class.java.getDeclaredField("locations")
        .apply { isAccessible = true }.get(null) as MutableMap<Long, Uri>
    private val state get() = UsbDirectStore.snapshot()
    private val saved = PlaybackStateStore(File(dir, "state/playback_state.json"))
    private var failures = 0

    private fun await(label: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 5000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < end) { "timeout: $label, ${state.message}" }
            Thread.sleep(4)
        }
    }

    private enum class Fault {
        NONE, NO_PERMISSION, CLOCK_ERROR, LOST_AT_DRAIN, LOST_ON_WRITE, LOST_ON_CLOSE, CLOSE_ERROR, BAD_FLAC, WRONG_RATE, HOLD, FAST
    }

    private val sessions = CopyOnWriteArrayList<Session>()
    private var fault = Fault.NONE
    private var mode = DsdOutputMode.AUTO
    private val host = object : DirectHost {
        override fun find(context: Context, name: String) =
            DirectDevice("SIMULATED", "0_0", "Probe", { fault != Fault.NO_PERMISSION }) { request ->
                check(request == mode && sessions.lastOrNull()?.closed?.count != 1L)
                Session(fault).also(sessions::add)
            }
        override fun startService(context: Context) {
            // Simulate an immediate focus grant. No Android audio session is started.
            player.grant(state.focusRequest)
        }
    }

    private class Session(val fault: Fault) : DirectSession {
        val streams = CopyOnWriteArrayList<Sink>()
        val closed = CountDownLatch(1)
        @Volatile var hold = fault == Fault.HOLD
        override val detached get() = super.detached || (fault == Fault.LOST_ON_CLOSE && closed.count == 0L)
        override val state = MutableStateFlow(DacState.READY)
        override val volume: DacVolume? = null
        override val capabilities = DacCapabilities(UacVersion.V2, LinkSpeed.HIGH, emptyList(),
            emptyList(), listOf(24, 32), listOf(2), true, true, null, true, emptyList(), false, null, false, false)
        @Volatile var negotiations = 0
        override fun negotiate(request: StreamRequest): StreamFormat {
            negotiations++
            check(streams.lastOrNull()?.closed != false) { "negotiated before previous close" }
            if (request.encoding == StreamEncoding.PCM && request.bitDepth == 24)
                throw DacException(DacErrorCode.UNSUPPORTED, "32-bit slots only")
            val rate = request.sampleRate + if (fault == Fault.WRONG_RATE) 1 else 0
            return ProbeFormat.create(request.encoding, rate, request.bitDepth, request.bitDepth / 8, null)
        }
        override fun nativeDsd(rate: Int, channels: Int, k17: Boolean): StreamFormat {
            check(streams.lastOrNull()?.closed != false && channels == 2 && !k17)
            if (fault == Fault.CLOCK_ERROR) throw DacException(DacErrorCode.CLOCK_UNVERIFIED, "clock")
            return ProbeFormat.create(StreamEncoding.DSD_NATIVE, rate / 32, 1, 4, rate)
        }
        override fun openStream(format: StreamFormat): PcmOutput {
            check(state.value == DacState.READY)
            state.value = DacState.STREAMING
            return Sink(this, format).also { streams.add(it) }
        }
        override fun close() {
            streams.lastOrNull()?.close()
            state.value = DacState.CLOSED
            closed.countDown()
            if (fault == Fault.CLOSE_ERROR) throw DacException(DacErrorCode.TRANSFER, "synthetic close")
        }
    }

    private class Sink(val owner: Session, val format: StreamFormat) : PcmOutput {
        val data = ByteArrayOutputStream()
        @Volatile var closed = false
        @Volatile var flushed = false
        @Volatile var drained = false
        private var draining = false
        private var attempts = 0
        private val frame = format.bytesPerFrame
        override val bitPerfect = MutableStateFlow<BitPerfectState>(BitPerfectState.Unverifiable("simulation"))
        override val writableBytes get() = 65536
        override val latencyFrames get() = 0L
        override val playedFrames: Long get() = when {
            owner.state.value == DacState.LOST -> 0L
            owner.fault == Fault.LOST_AT_DRAIN -> minOf(data.size() / frame, 374850).toLong()
            else -> data.size().toLong() / frame * if (format.dsdBitRate == null) 1 else format.subslotBytes
        }
        override fun write(buffer: ByteBuffer): Int {
            check(!closed && !flushed && !draining)
            if (owner.fault == Fault.LOST_ON_WRITE && data.size() > 0)
                throw DacException(DacErrorCode.DEVICE_LOST, "synthetic loss")
            if (owner.hold && owner.streams.size == 1 && data.size() > 0) return 0
            if (++attempts % 11 == 0) return 0
            // Model a consuming bus, including Native's ring (it can absorb short/zero writes).
            if (owner.fault != Fault.FAST && format.encoding == StreamEncoding.DSD_NATIVE && attempts % 6 == 0) Thread.sleep(1)
            val n = minOf(buffer.remaining(), 397 * frame)
            check(n % frame == 0)
            data.write(ByteArray(n).also { buffer.get(it) })
            return n
        }
        override fun pause() {}
        override fun play() { check(!closed && !flushed) }
        override fun flush() { flushed = true }
        override fun drain() { check(!draining && !flushed); draining = true }
        override val isDrained: Boolean get() {
            if (!draining) return false
            if (owner.fault == Fault.LOST_AT_DRAIN) {
                if (UsbDirectStore.snapshot().positionMs != 8500L) return false
                owner.state.value = DacState.LOST // loss races the positive drain acknowledgement
            }
            drained = true
            return true
        }
        override fun close() {
            if (!closed) {
                closed = true
                if (owner.state.value == DacState.STREAMING) owner.state.value = DacState.READY
            }
        }
    }

    private fun track(name: String, id: Long): TrackEntity {
        val file = File(dir, name)
        check(file.isFile)
        locations[id] = Uri.fromFile(file)
        return TrackEntity(id, name, "", "", if (name == "ten.wav") 10000 else 0,
            "audio/" + name.substringAfterLast('.'), file.length(), name)
    }

    private fun start(names: List<String>, mode: DsdOutputMode, fault: Fault) {
        this.fault = fault
        this.mode = mode
        val tracks = names.mapIndexed { i, name -> track(name, Long.MIN_VALUE + i) }
        field("deviceName").set(null, "SIMULATED")
        field("dacIdentity").set(null, "0_0")
        player.setDsdMode(context, mode)
        player.play(context, tracks, 0)
    }

    private fun finish() {
        await("worker exit") {
            if (current.get(null) != null || sessions.isEmpty()) return@await false
            // The main-thread EOF callback may still be replacing the old worker.
            instrumentation.waitForIdleSync()
            current.get(null) == null && sessions.all { it.closed.count == 0L }
        }
        check(!state.active && !state.focusHeld && state.focusRequest == 0L) { state.message }
    }

    private fun play(names: List<String>, mode: DsdOutputMode = DsdOutputMode.AUTO,
                     fault: Fault = Fault.NONE, act: (Session) -> Unit = {}): Session {
        if (fault == Fault.LOST_AT_DRAIN) {
            // Force the main-thread LOST collector to arrive after the writer's cleanup.
            var closed = false
            instrumentation.runOnMainSync {
                start(names, mode, fault)
                val deadline = SystemClock.elapsedRealtime() + 2000
                while (sessions.isEmpty() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(1)
                closed = sessions.firstOrNull()?.closed?.await(2, TimeUnit.SECONDS) == true
            }
            check(closed)
        } else start(names, mode, fault)
        await("session") { sessions.isNotEmpty() }
        act(sessions.first())
        finish()
        if (fault == Fault.NONE || fault == Fault.HOLD) {
            check(!state.isError) { state.message }
            check(sessions.flatMap { it.streams }.all {
                it.closed && (it.drained xor it.flushed) && (fault == Fault.HOLD || it.drained)
            })
        }
        check(sessions.size == 1) { "expected one session; opened ${sessions.size}" }
        return sessions.single()
    }

    private fun test(label: String, block: () -> Unit) {
        try {
            block()
            report.appendLine("PASS $label")
        } catch (e: Throwable) {
            failures++
            report.appendLine("FAIL $label: ${e.message} @${e.stackTrace.firstOrNull()}")
        } finally {
            player.stop()
            await("cleanup") { sessions.all { it.closed.count == 0L } }
            sessions.clear()
        }
    }

    private fun reference(name: String) = File(dir, "$name.ref").readBytes()

    fun run() {
        check(dir.isDirectory && current.get(null) == null && player.queue.value.items.isEmpty())
        report.appendLine("source=${BuildConfig.SOURCE_SHA} simulated USB sink")
        // Replace only the private platform dependency in this disposable instrumentation process.
        field("host").set(null, host)
        PlaybackCheckpoints.init(context)
        player.setEnabled(context, true)
        try {
            test("cold restore unknown catalog duration") {
                val song = track("ten.wav", -33).copy(durationMs = 0)
                val item = PlaybackQueueItem(song.id)
                val memo = PlaybackMemo(source = PlaybackSource.USB, queue = listOf(item),
                    durationMs = 10000, positionMs = 8524)
                val plan = checkNotNull(PlaybackRestorePlanner.plan(memo, mapOf(song.id to item)))
                check(player.restorePaused(listOf(song), 0, plan.positionMs, plan.memo.durationMs, emptyList(), emptyList()))
                check(state.paused && !state.active && state.positionMs == 8524L && state.durationMs == 10000L) {
                    "position=${state.positionMs} duration=${state.durationMs}"
                }
            }
            for (fault in listOf(Fault.LOST_AT_DRAIN, Fault.LOST_ON_WRITE, Fault.LOST_ON_CLOSE)) test(fault.name) {
                val names = if (fault == Fault.LOST_AT_DRAIN) listOf("ten.wav", "hi.flac") else listOf("ten.wav")
                val session = play(names, fault = fault)
                check(session.streams.size == 1 && player.queue.value.selected?.title == "ten.wav")
                check(state.isError && state.reselect && player.selectedDeviceName().isBlank()) {
                    "position=${state.positionMs} reselect=${state.reselect} ${state.message}"
                }
                if (fault == Fault.LOST_AT_DRAIN) {
                    check(state.positionMs == 8500L && state.retryPositionMs == 8500L)
                    await("disconnect checkpoint") {
                        saved.load()?.let { !it.wasPlaying && it.index == 0 && it.queue.size == 2 &&
                            it.positionMs == 8500L && it.durationMs == 10000L } == true
                    }
                    player.toggle(context) // no device: manual retry cannot start or erase the offset
                    check(state.reselect && !state.active && state.retryPositionMs == 8500L && sessions.size == 1)
                } else check("DEVICE_LOST" in state.message)
            }
            test("close error cannot become EOF") {
                play(listOf("ten.wav"), fault = Fault.CLOSE_ERROR)
                check(state.isError && "TRANSFER" in state.message) { state.message }
            }
            test("same PCM WAV FLAC ALAC WV") {
                val names = listOf("same.wav", "same.flac", "same.m4a", "same.wv")
                val sink = play(names).streams.single()
                check(sink.data.toByteArray().contentEquals(names.map(::reference).reduce(ByteArray::plus)))
            }
            test("PCM 44.1-96-48-192-44.1") {
                val names = listOf("same.wav", "hi.flac", "wide.wav", "hi.m4a", "same.wv")
                val streams = play(names).streams
                check(streams.map { it.format.sampleRate } == listOf(44100, 96000, 48000, 192000, 44100))
                streams.zip(names).forEach { (s, n) -> check(s.data.toByteArray().contentEquals(reference(n))) { n } }
            }
            test("permission denied before focus or session") {
                start(listOf("ten.wav"), DsdOutputMode.AUTO, Fault.NO_PERMISSION)
                check(state.isError && "权限" in state.message && !state.active && !state.focusHeld &&
                    state.focusRequest == 0L && sessions.isEmpty())
            }
            test("DSD AUTO: unverified clock cannot fall back to DoP") {
                val rejected = play(listOf("64a.dsf"), fault = Fault.CLOCK_ERROR)
                check(rejected.streams.isEmpty() && state.isError && "CLOCK_UNVERIFIED" in state.message)
                check(state.dsdTransport.isBlank() && !state.streamReady && "DoP" !in state.processingLabel)
            }
            test("reject changed rate before first write") {
                check(play(listOf("ten.wav"), fault = Fault.WRONG_RATE).streams.isEmpty() && state.isError)
            }
            for (name in listOf("bad.flac", "bad-unknown.flac")) test("reject $name") {
                val failed = play(listOf(name), fault = Fault.BAD_FLAC)
                check(state.isError && "CRC" in state.message && failed.streams.none { it.drained }) { state.message }
            }
            test("pause, stale focus grant, repeated seek") {
                val streams = play(listOf("ten.wav"), fault = Fault.HOLD) { session ->
                    await("first write") { session.streams.firstOrNull()?.data?.size() ?: 0 > 0 }
                    player.pause()
                    player.pauseOrResume()
                    val expired = state.focusRequest
                    player.pause()
                    player.grant(expired)
                    check(state.paused && !state.focusHeld)
                    for (ms in listOf(20L, 9700L, 8500L)) player.seekTo(ms)
                    await("flush while paused") { session.streams.first().closed }
                    check(state.paused && session.streams.size == 1 && state.positionMs == 8500L && state.seekRevision == 3L)
                    player.pauseOrResume()
                    player.grant(state.focusRequest)
                }.streams
                check(streams.size == 2 && streams.first().flushed && !streams.first().drained)
                val all = reference("ten.wav")
                check(streams.last().data.toByteArray().contentEquals(all.copyOfRange(374850 * 4, all.size)))
            }
            test("seek again after paused decoder is ready") {
                val s = play(listOf("ten.wav"), fault = Fault.HOLD) { session ->
                    await("initial samples") { session.streams.firstOrNull()?.data?.size() ?: 0 > 0 }
                    player.pause()
                    player.seekTo(2000)
                    await("paused negotiation") { session.negotiations == 2 }
                    player.seekTo(8000)
                    await("latest negotiation") { sessions.sumOf { it.negotiations } == 3 }
                    check(sessions.size == 1) { "second paused seek opened ${sessions.size} sessions" }
                    check(state.paused && state.positionMs == 8000L)
                    player.pauseOrResume()
                    player.grant(state.focusRequest)
                }
                val bytes = reference("ten.wav")
                check(s.streams.size == 2 && s.streams.first().flushed &&
                    s.streams.last().data.toByteArray().contentEquals(bytes.copyOfRange(352800 * 4, bytes.size)))
            }
            test("driver lost during pause") {
                start(listOf("ten.wav"), DsdOutputMode.AUTO, Fault.HOLD)
                await("initial samples") { sessions.firstOrNull()?.streams?.firstOrNull()?.data?.size() ?: 0 > 0 }
                player.pause()
                val session = sessions.single()
                session.state.value = DacState.LOST
                finish()
                check(state.isError && state.reselect && player.selectedDeviceName().isBlank())
                check(!session.streams.single().drained)
            }
            test("remove next track during prefetch") {
                val s = play(listOf("same.wav", "same.flac"), fault = Fault.HOLD) { session ->
                    await("initial samples") { session.streams.firstOrNull()?.data?.size() ?: 0 > 0 }
                    check(state.durationMs == 20001L * 1000 / 44100)
                    player.remove(context, 1)
                    session.hold = false
                }
                check(s.streams.single().data.toByteArray().contentEquals(reference("same.wav")))
                check(player.queue.value.items.size == 1)
            }
            for (delay in listOf(30L, 60L, 100L, 200L)) test("manual skips ${delay}ms") {
                start(listOf("ten.wav", "same.wav", "wide.wav"), DsdOutputMode.AUTO, Fault.HOLD)
                await("initial samples") { sessions.firstOrNull()?.streams?.firstOrNull()?.data?.size() ?: 0 > 0 }
                player.step(context, true)
                Thread.sleep(delay)
                player.step(context, false)
                Thread.sleep(delay)
                player.select(context, 2)
                await("last selected item") {
                    sessions.lastOrNull()?.streams?.firstOrNull()?.let { it.format.sampleRate == 48000 && it.data.size() > 0 } == true
                }
                check(state.title == "wide.wav" && state.active && !state.isError)
                sessions.last().hold = false
                finish()
                check(sessions.dropLast(1).all { s -> s.streams.all { it.closed && it.flushed && !it.drained } })
                check(sessions.last().streams.single().data.toByteArray().contentEquals(reference("wide.wav")))
                report.appendLine("  sessions=${sessions.size} (includes first and last)")
            }
            checkDsd()
            if (File(dir, "pair.ref").exists()) {
                test("WV+WVC pair, offsets, missing, mismatched, truncated and corrupt blocks") {
                    checkHybrid(context, dir)
                }
            } else report.appendLine("NOT RUN WV+WVC (pass --wavpack)")
        } finally {
            field("host").set(null, AndroidDirectHost)
            context.deleteSharedPreferences(dir.name)
        }
        check(failures == 0) { "$failures worker failures" }
        report.appendLine("DIRECT PASS")
    }

    private fun checkDsd() {
        for (mode in listOf(DsdOutputMode.NATIVE, DsdOutputMode.DOP)) {
            fun expected(raw: ByteArray): ByteArray {
                val stride = if (mode == DsdOutputMode.NATIVE) 8 else 4
                val padded = raw + ByteArray((stride - raw.size % stride) % stride) { 0x69 }
                if (mode == DsdOutputMode.NATIVE) return padded
                val out = ByteArrayOutputStream()
                for (i in padded.indices step 4) for (ch in 0..1) {
                    out.write(padded[i+2+ch].toInt())
                    out.write(padded[i+ch].toInt())
                    out.write(if (i % 8 == 0) 5 else 250)
                }
                return out.toByteArray()
            }
            for (rate in listOf(64, 128, 256, 512)) test("$mode DSD$rate odd DSF/DFF/DSF") {
                val names = listOf("${rate}a.dsf", "${rate}b.dff", "${rate}c.dsf")
                val stream = play(names, mode).streams.single()
                check(stream.data.toByteArray().contentEquals(expected(names.map(::reference).reduce(ByteArray::plus))))
            }
            if (mode == DsdOutputMode.NATIVE) test("accelerated Native: separate drain/reopen accounting") {
                val names = listOf("64a.dsf", "64b.dff", "64c.dsf")
                start(names, mode, Fault.FAST)
                finish()
                check(!state.isError && sessions.size in 1..3)
                var offset = 0
                for (s in sessions) {
                    val stream = s.streams.single()
                    check(stream.closed && stream.drained && !stream.flushed)
                    val data = stream.data.toByteArray()
                    val end = (offset + 1..names.size).first { i ->
                        expected(names.subList(offset, i).map(::reference).reduce(ByteArray::plus)).contentEquals(data)
                    }
                    offset = end
                }
                check(offset == names.size)
                report.appendLine("  accelerated sessions=${sessions.size} reopens=${sessions.size - 1}")
            }
            test("$mode DSD64-128-64") {
                val names = listOf("64a.dsf", "128b.dff", "64c.dsf")
                val streams = play(names, mode).streams
                val divider = if (mode == DsdOutputMode.NATIVE) 32 else 16
                check(streams.map { it.format.sampleRate } == listOf(64, 128, 64).map { 44100 * it / divider })
                streams.zip(names).forEach { (s, n) ->
                    check(s.data.toByteArray().contentEquals(expected(reference(n)))) { n }
                }
            }
        }
    }
}
