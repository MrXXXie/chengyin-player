package dev.localaudio.player.audio

import android.os.SystemClock
import dev.localaudio.player.BuildConfig
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** No paths, titles, device identifiers or raw samples. CSV rendering happens only after stop. */
internal object AudioTrace {
    enum class Event {
        START, STOP, SYNC, POP, INTERRUPTION, USB_SELECT, USB_STOP, USB_INTERRUPT, DETACH,
        SEEK, PAUSE, RESUME, FOCUS_LOSS, FOCUS_DENIED, FOCUS_GAIN, SEGMENT, OPEN, FIRST_WRITE,
        SAMPLE, WRITE_GAP, WRITE_BLOCKED, STARVED, REFILLED, XRUN, FEEDBACK_ERROR, UNLOCK, CLIP, SLOW_READ, DRAIN, GAPLESS, SWITCH,
        HANDOFF_WRITE, PREFETCH_MISS, CONTROL_BUSY, ERROR, SYSTEM_PLAY, SYSTEM_IDLE,
        SYSTEM_BUFFERING, SYSTEM_ERROR, FLAC_ERROR, FLAC_SEEK_FAILED, FLAC_UNKNOWN_LENGTH, DEVICE_LOST, FLAC_WINDOW, FLAC_PREFIX, FLAC_UNVERIFIED_EOF
    }

    data class Stats(
        val health: DirectHealth, val positionMs: Long, val clips: Long,
        val readUs: Long, val decoderPeakUs: Long?, val blocks: Int?,
        val writeUs: Long, val gapUs: Long, val zeros: Long, val backlog: Int,
        val writes: Long, val p50: Int, val p95: Int
    )

    private data class Point(
        val seq: Int, val mono: Long, val wall: Long, val event: Event, val segment: Long,
        val value: Long?, val source: DirectSourceFormat?, val rate: Int?, val bits: Int?,
        val transport: String?, val dsp: Boolean?, val stats: Stats?
    )

    private const val CAP = 18000
    private class Session {
        val origin = SystemClock.elapsedRealtimeNanos()
        val wall = System.currentTimeMillis()
        val count = AtomicInteger()
        val writers = AtomicInteger()
        val ring = AtomicReferenceArray<Point>(CAP)
        fun add(event: Event, segment: Long, value: Long?, stats: Stats?) {
            val mono = SystemClock.elapsedRealtimeNanos()
            val observed = System.currentTimeMillis()
            val state = UsbDirectStore.snapshot()
            val valid = state.active && state.streamReady && !event.name.startsWith("SYSTEM_")
            val id = count.getAndIncrement()
            val point = Point(id, mono, observed, event, segment, value,
                if (valid) state.decoded else null, if (valid) state.outputRate else null,
                if (valid) state.outputBits else null,
                if (!valid) null else if (!state.dsd) "PCM" else when (state.dsdTransport) {
                    "Native DSD" -> "NATIVE"
                    "DoP" -> "DOP"
                    else -> null
                }, if (valid) state.dsp else null, stats)
            val slot = id % CAP
            while (true) {
                val previous = ring.get(slot)
                if (previous != null && previous.seq > id) break
                if (ring.compareAndSet(slot, previous, point)) break
            }
        }
    }

    enum class Phase { EMPTY, RECORDING, STOPPED }
    private val status = MutableStateFlow(Phase.EMPTY)
    val phase = status.asStateFlow()
    @Volatile private var active: Session? = null
    @Volatile private var saved: Session? = null
    val enabled get() = active != null
    val count get() = (active ?: saved)?.count?.get() ?: 0
    val capacity get() = CAP
    val startMs get() = (active ?: saved)?.wall ?: 0L

    @Synchronized fun start() {
        if (active != null || saved != null) return
        val s = Session()
        s.add(Event.START, 0, null, null)
        active = s
        status.value = Phase.RECORDING
    }
    @Synchronized fun stop() {
        val s = active ?: return
        active = null
        s.add(Event.STOP, 0, null, null)
        saved = s
        status.value = Phase.STOPPED
    }
    @Synchronized fun discard() {
        if (active != null) return
        saved = null
        status.value = Phase.EMPTY
    }
    fun record(event: Event, segment: Long = 0, value: Long? = null, stats: Stats? = null) {
        val s = active ?: return
        s.writers.incrementAndGet()
        try {
            if (active === s) s.add(event, segment, value, stats)
        } finally {
            s.writers.decrementAndGet()
        }
    }

    fun export(stream: OutputStream) {
        val s = checkNotNull(saved) { "请先停止记录" }
        val deadline = System.nanoTime() + 2_000_000_000L
        while (s.writers.get() != 0) {
            check(System.nanoTime() < deadline) { "记录正在收尾，请重试" }
            Thread.sleep(2)
        }
        val end = s.count.get()
        val lost = (end - CAP).coerceAtLeast(0)
        val points = (lost until end).map { checkNotNull(s.ring.get(it % CAP)) }.sortedBy { it.mono }
        stream.bufferedWriter(Charsets.UTF_8).use { out ->
            out.write("seq,epoch_ms,elapsed_us,wall_observed_ms,wall_shift_ms,event,segment_ms,value,source_hz,source_bits,channels,wire_hz,wire_bits,transport,dsp,position_ms,accepted_bytes,played_frames,buffer_ms,feedback_active,locked,stale,feedback_hz,feedback_age_ms,underruns,lost_frames,feedback_errors,timeouts,clips,read_window_us,decoder_peak_us,ready_blocks,write_peak_us,accept_gap_peak_us,zero_writes,close_backlog,overwritten,source_sha,versionCode,schema_version,write_count,write_p50_us,write_p95_us\n")
            for (p in points) {
                val us = (p.mono - s.origin) / 1000
                val epoch = s.wall + us / 1000
                val t = p.stats
                val h = t?.health
                val row = listOf(p.seq, epoch, us, p.wall, p.wall - epoch, p.event.name,
                    p.segment.takeIf { it != 0L }, p.value, p.source?.rateHz, p.source?.bits,
                    p.source?.channels, p.rate, p.bits, p.transport, p.dsp, t?.positionMs,
                    h?.acceptedBytes, h?.playedCount, h?.bufferMs, h?.active, h?.locked, h?.stale,
                    h?.rateHz?.takeIf { it.isFinite() }, h?.ageMs, h?.underruns, h?.lostFrames,
                    h?.errors, h?.timeouts, t?.clips, t?.readUs, t?.decoderPeakUs, t?.blocks,
                    t?.writeUs, t?.gapUs, t?.zeros, t?.backlog, lost, BuildConfig.SOURCE_SHA, BuildConfig.VERSION_CODE,
                    BuildConfig.SCHEMA_VERSION, t?.writes, t?.p50, t?.p95)
                out.write(row.joinToString(",") { it?.toString().orEmpty() })
                out.newLine()
            }
        }
    }
}
