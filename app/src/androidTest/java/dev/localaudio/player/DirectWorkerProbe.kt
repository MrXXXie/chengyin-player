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
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.Random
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
        NONE, NO_PERMISSION, CLOCK_ERROR, LOST_AT_DRAIN, LOST_ON_WRITE, LOST_ON_CLOSE, CLOSE_ERROR,
        BAD_FLAC, WRONG_RATE, HOLD, FAST, CLOCKED
    }

    private val sessions = CopyOnWriteArrayList<Session>()
    @Volatile private var fault = Fault.NONE
    @Volatile private var mode = DsdOutputMode.AUTO
    @Volatile private var stressAudit: DirectStressAudit? = null
    @Volatile private var stressSession: Session? = null
    private val host = object : DirectHost {
        override fun find(context: Context, name: String) =
            DirectDevice("SIMULATED", "0_0", "Probe", { fault != Fault.NO_PERMISSION }) { request ->
                val audit = stressAudit
                check(request == mode && (if (audit == null) sessions.lastOrNull() else stressSession)?.closed?.count != 1L)
                if (audit == null) Session(fault).also(sessions::add)
                else {
                    audit.sessionOpened()
                    Session(fault, audit).also { stressSession = it }
                }
            }
        override fun startService(context: Context) {
            // Simulate an immediate focus grant. No Android audio session is started.
            player.grant(state.focusRequest)
        }
    }

    private class Session(val fault: Fault, val audit: DirectStressAudit? = null) : DirectSession {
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
            val next = Sink(this, format)
            // lastOrNull() reads size and element separately. Do not shrink the list
            // between those reads while a stress seek replaces a closed stream.
            if (audit != null) {
                check(streams.lastOrNull()?.closed != false)
                audit.streamOpened()
                if (streams.isEmpty()) streams.add(next) else streams[0] = next
                check(streams.size == 1)
            } else streams.add(next)
            return next
        }
        override fun close() {
            if (audit != null) check(closed.count != 0L) { "duplicate fake session close" }
            streams.lastOrNull()?.close()
            state.value = DacState.CLOSED
            closed.countDown()
            audit?.sessionClosed()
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
        private var startNs = 0L
        @Volatile var written = 0L
            private set
        private val frame = format.bytesPerFrame
        override val bitPerfect = MutableStateFlow<BitPerfectState>(BitPerfectState.Unverifiable("simulation"))
        override val writableBytes get() = 65536
        override val latencyFrames get() = 0L
        override val playedFrames: Long get() = when {
            owner.state.value == DacState.LOST -> 0L
            owner.fault == Fault.LOST_AT_DRAIN -> minOf(written / frame, 374850L)
            else -> written / frame * if (format.dsdBitRate == null) 1 else format.subslotBytes
        }
        override fun write(buffer: ByteBuffer): Int {
            check(!closed && !flushed && !draining)
            if (owner.fault == Fault.LOST_ON_WRITE && written > 0)
                throw DacException(DacErrorCode.DEVICE_LOST, "synthetic loss")
            if (owner.hold && (owner.audit != null || owner.streams.size == 1) && written > 0) return 0
            owner.audit?.let { audit ->
                val n = minOf(buffer.remaining(), 8192 * frame)
                audit.write(format, buffer, n)
                buffer.position(buffer.position() + n)
                written += n
                return n
            }
            if (++attempts % 11 == 0) return 0
            // Model a consuming bus, including Native's ring (it can absorb short/zero writes).
            if (owner.fault != Fault.FAST && format.encoding == StreamEncoding.DSD_NATIVE && attempts % 6 == 0) Thread.sleep(1)
            val n = minOf(buffer.remaining(), 397 * frame)
            check(n % frame == 0)
            // Extra control group, not a relaxation of the original accelerated one-session test.
            // The SDK ring can otherwise accept the entire 186 ms DSD64 fixture in ~14 ms.
            if (owner.fault == Fault.CLOCKED) {
                if (startNs == 0L) startNs = System.nanoTime()
                val deadline = startNs + (written + n) / frame * 1_000_000_000L / format.sampleRate
                val remaining = deadline - System.nanoTime()
                if (remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining)
            }
            data.write(ByteArray(n).also { buffer.get(it) })
            written += n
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
                owner.audit?.streamClosed(drained, flushed)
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
            idleOnMain() && sessions.all { it.closed.count == 0L }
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
        if (fault == Fault.NONE || fault == Fault.HOLD || fault == Fault.CLOCKED) {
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

    // Wait for the actual production executor as well as its main-thread handoff.
    private fun stressBarrier() {
        val executor = field("requests").get(null) as ExecutorService
        executor.submit {}.get(15, TimeUnit.SECONDS)
        instrumentation.waitForIdleSync()
        executor.submit {}.get(15, TimeUnit.SECONDS)
    }

    // An EOF handler clears current and opens the next worker in the same main-thread
    // callback. Even an idle barrier followed by a background read can see a later
    // track's transient null. Inspect both fields *inside* one main-thread turn.
    private fun idleOnMain(): Boolean {
        var idle = false
        instrumentation.runOnMainSync { idle = current.get(null) == null && !state.active }
        return idle
    }

    private fun stressIdle(sample: (() -> Unit)? = null) {
        val end = SystemClock.elapsedRealtime() + 600_000
        var nextSample = SystemClock.elapsedRealtime() + 5_000
        while (true) {
            if (current.get(null) == null && !state.active) {
                stressBarrier()
                if (idleOnMain()) return
            }
            val now = SystemClock.elapsedRealtime()
            check(now < end) { "stress worker timeout: ${state.message}" }
            if (now >= nextSample) {
                sample?.invoke()
                nextSample = now + 5_000
            }
            Thread.sleep(20)
        }
    }

    private fun liveSession(): Session? {
        val worker = current.get(null) ?: return null
        val f = worker.javaClass.getDeclaredField("session").apply { isAccessible = true }
        return f.get(worker) as? Session
    }

    private fun awaitLive(index: Int): Session {
        await("live stress track $index") {
            val s = liveSession()
            state.trackId == Long.MIN_VALUE + index && state.active && !state.paused &&
                state.focusHeld && s?.closed?.count == 1L &&
                s.streams.lastOrNull()?.let { !it.closed && it.written > 0 } == true
        }
        return checkNotNull(liveSession())
    }

    private fun pcmExpected(name: String): DirectStressAudit.Expected {
        val (rate, bits, slot) = when (name) {
            "stress-a.wav", "stress-b.wav", "same.wav" -> Triple(44100, 16, 2)
            "hi.flac" -> Triple(96000, 32, 4)
            "wide.wav" -> Triple(48000, 32, 4)
            "hi.m4a" -> Triple(192000, 32, 4)
            else -> error("No PCM expectation for $name")
        }
        return DirectStressAudit.Expected(StreamEncoding.PCM, rate, bits, slot, reference(name))
    }

    private fun dsdExpected(name: String, mode: DsdOutputMode): DirectStressAudit.Expected {
        val rate = 44100 * name.takeWhile(Char::isDigit).toInt()
        val raw = reference(name)
        val stride = if (mode == DsdOutputMode.NATIVE) 8 else 4
        val padded = raw + ByteArray((stride - raw.size % stride) % stride) { 0x69 }
        if (mode == DsdOutputMode.NATIVE)
            return DirectStressAudit.Expected(StreamEncoding.DSD_NATIVE, rate / 32, 1, 4, padded)
        val out = ByteArrayOutputStream()
        for (i in padded.indices step 4) for (ch in 0..1) {
            out.write(padded[i + 2 + ch].toInt())
            out.write(padded[i + ch].toInt())
            out.write(if (i % 8 == 0) 5 else 250)
        }
        return DirectStressAudit.Expected(StreamEncoding.DOP, rate / 16, 24, 3, out.toByteArray())
    }

    private fun stressPlay(names: List<String>, mode: DsdOutputMode,
                           expected: List<DirectStressAudit.Expected>, sample: (() -> Unit)? = null) {
        val audit = checkNotNull(stressAudit)
        audit.expect(expected)
        start(names, mode, Fault.FAST)
        stressIdle(sample)
        check(!state.isError && !state.active && !state.focusHeld &&
            player.queue.value.selected?.id == Long.MIN_VALUE + names.lastIndex) {
            "unexpected final track: ${state.trackId}, ${state.message}"
        }
        audit.verify()
        audit.assertReleased()
    }

    private data class StressCounts(var continuous: Int = 0, var controls: Int = 0,
                                    var losses: Int = 0, var stale: Int = 0)

    private fun stressControls(round: Int, counts: StressCounts) {
        val random = Random(0x434859L + round)
        val names = List(3) { "ten.wav" }
        start(names, DsdOutputMode.AUTO, Fault.HOLD)
        awaitLive(0)
        // Each batch first exercises a real running writer, a stale focus grant and
        // a paused seek, then sends a burst of seeded rapid controls.
        repeat(48) {
            val session = checkNotNull(liveSession())
            val oldStream = checkNotNull(session.streams.lastOrNull())
            player.pause()
            check(state.paused && !state.focusHeld)
            player.pauseOrResume()
            val expired = state.focusRequest
            check(expired != 0L)
            player.pause()
            player.grant(expired)
            check(state.paused && !state.focusHeld && state.focusRequest == 0L)
            counts.stale++
            val target = 500L + random.nextInt(8000)
            player.seekTo(target)
            await("paused stress seek") { oldStream.closed }
            check(oldStream.flushed && !oldStream.drained && state.paused && state.positionMs == target)
            player.pauseOrResume()
            val fresh = state.focusRequest
            check(fresh != 0L && fresh != expired)
            player.grant(fresh)
            val index = (state.trackId - Long.MIN_VALUE).toInt()
            awaitLive(index)
            repeat(64) {
                when (random.nextInt(7)) {
                    0 -> player.pause()
                    1 -> {
                        if (state.paused) {
                            player.pauseOrResume()
                            val token = state.focusRequest
                            if (token != 0L) player.grant(token)
                        } else player.pause()
                    }
                    2 -> player.seekTo(1L + random.nextInt(9500))
                    3 -> player.step(context, true)
                    4 -> player.step(context, false)
                    5 -> player.select(context, random.nextInt(3))
                    else -> {
                        val stale = state.focusRequest
                        player.pause()
                        player.grant(stale)
                    }
                }
                counts.controls++
            }
            // Make the final request explicit; do not mistake a queued skip for
            // an exercised decoder. The next batch waits for this exact writer.
            val last = random.nextInt(3)
            player.select(context, last)
            awaitLive(last)
        }
        player.stop()
        stressBarrier()
        check(!state.active && !state.focusHeld && current.get(null) == null)
        checkNotNull(stressAudit).assertReleased()
    }

    private fun stressLosses(counts: StressCounts) {
        repeat(2) { iteration ->
            start(listOf("ten.wav"), DsdOutputMode.AUTO, Fault.HOLD)
            val session = awaitLive(0)
            player.pause()
            var stale = 0L
            if (iteration == 1) {
                player.pauseOrResume()
                stale = state.focusRequest
                check(stale != 0L)
                player.pause()
            }
            session.state.value = DacState.LOST
            if (stale != 0L) {
                player.grant(stale)
                counts.stale++
            }
            stressIdle()
            check(state.isError && state.reselect && !state.active && !state.focusHeld &&
                state.focusRequest == 0L && player.selectedDeviceName().isBlank()) {
                "lost device did not release focus: ${state.message}"
            }
            checkNotNull(stressAudit).assertReleased()
            counts.losses++
        }
    }

    private fun stressFormats() {
        val pcm = listOf("same.wav", "hi.flac", "wide.wav", "hi.m4a", "same.wav")
        stressPlay(pcm, DsdOutputMode.AUTO, pcm.map(::pcmExpected))
        for (mode in listOf(DsdOutputMode.NATIVE, DsdOutputMode.DOP)) {
            for (rate in listOf(64, 128, 256, 512)) {
                val name = "${rate}a.dsf"
                stressPlay(listOf(name), mode, listOf(dsdExpected(name, mode)))
            }
            val mixed = listOf("64a.dsf", "128b.dff", "64c.dsf")
            stressPlay(mixed, mode, mixed.map { dsdExpected(it, mode) })
        }
    }

    fun runStress(rounds: Int, stopUi: (() -> Unit)? = null) {
        require(rounds in 1..20)
        check(dir.isDirectory && current.get(null) == null && player.queue.value.items.isEmpty())
        check((0 until 1024).none { locations.containsKey(Long.MIN_VALUE + it) })
        val audit = DirectStressAudit()
        val counts = StressCounts()
        fun sample(round: Int, stage: String): DirectStressMemory {
            val memory = DirectStressMemory.read(dir)
            report.appendLine("""STRESS_SAMPLE {"round":$round,"stage":"$stage",${memory.json()}}""")
            return memory
        }
        fun stage(round: Int, name: String, block: () -> Unit) {
            val start = SystemClock.elapsedRealtime()
            block()
            val elapsed = SystemClock.elapsedRealtime() - start
            report.appendLine("""STRESS_STAGE {"round":$round,"stage":"$name","elapsed_ms":$elapsed}""")
        }
        field("host").set(null, host)
        stressAudit = audit
        var primary: Throwable? = null
        try {
            PlaybackCheckpoints.init(context)
            player.setEnabled(context, true)
            val a = pcmExpected("stress-a.wav")
            val b = pcmExpected("stress-b.wav")
            stage(0, "warm") {
                stressPlay(List(8) { if (it % 2 == 0) "stress-a.wav" else "stress-b.wav" },
                    DsdOutputMode.AUTO, List(8) { if (it % 2 == 0) a else b })
            }
            val warm = sample(0, "warm")
            for (round in 1..rounds) {
                sample(round, "continuous-start")
                val names = List(1024) { if (it % 2 == 0) "stress-a.wav" else "stress-b.wav" }
                stage(round, "continuous") {
                    stressPlay(names, DsdOutputMode.AUTO, List(1024) { if (it % 2 == 0) a else b }) {
                        sample(round, "continuous-running")
                    }
                }
                counts.continuous += names.size
                sample(round, "continuous-done")
                stage(round, "controls") { stressControls(round, counts) }
                sample(round, "controls-done")
                stage(round, "loss") { stressLosses(counts) }
                sample(round, "loss-done")
                stage(round, "formats") { stressFormats() }
                sample(round, "formats-done")
            }
            player.stop()
            stressBarrier()
            stopUi?.invoke()
            // Let bounded decoder/prefetch pools retire their idle threads.
            stage(rounds, "settle") { Thread.sleep(16_000) }
            stressBarrier()
            val end = sample(rounds, "settled")
            audit.assertReleased()
            check(end.fixtureFd == 0 && end.fd <= warm.fd + 8 && end.threads <= warm.threads + 8) {
                "resources not returned: warm=$warm end=$end"
            }
            report.appendLine("""STRESS_STATS {"source":"${BuildConfig.SOURCE_SHA}","rounds":$rounds,"continuous_tracks":${counts.continuous},"controls":${counts.controls},"losses":${counts.losses},"focus_stale":${counts.stale},${audit.counters()}}""")
        } catch (t: Throwable) {
            primary = t
            throw t
        } finally {
            val cleanup = runCatching {
                // Disable first, even if an interrupted worker cannot be joined.
                player.setEnabled(context, false)
                stressBarrier()
                audit.assertReleased()
            }.exceptionOrNull()
            try {
                stressAudit = null
                stressSession = null
                field("host").set(null, AndroidDirectHost)
                for (i in 0 until 1024) locations.remove(Long.MIN_VALUE + i)
                context.deleteSharedPreferences(dir.name)
            } finally {
                if (cleanup != null) {
                    val original = primary
                    if (original != null) original.addSuppressed(cleanup) else throw cleanup
                }
            }
        }
        report.appendLine("STRESS PASS")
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
            fun crossRate(fault: Fault) {
                val names = listOf("64a.dsf", "128b.dff", "64c.dsf")
                val streams = play(names, mode, fault).streams
                val divider = if (mode == DsdOutputMode.NATIVE) 32 else 16
                check(streams.map { it.format.sampleRate } == listOf(64, 128, 64).map { 44100 * it / divider })
                streams.zip(names).forEach { (s, n) ->
                    check(s.data.toByteArray().contentEquals(expected(reference(n)))) { n }
                }
            }
            test("$mode DSD64-128-64") { crossRate(Fault.NONE) }
            if (mode == DsdOutputMode.NATIVE) test("Native clocked DSD64-128-64") { crossRate(Fault.CLOCKED) }
        }
    }
}
