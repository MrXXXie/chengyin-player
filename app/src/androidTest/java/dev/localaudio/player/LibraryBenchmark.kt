package dev.localaudio.player

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.localaudio.player.data.AppDatabase
import dev.localaudio.player.data.AlbumGrouping
import dev.localaudio.player.data.LibraryRepository
import dev.localaudio.player.data.TrackEntity
import dev.localaudio.player.data.TrackEnrichment
import dev.localaudio.player.data.validCoverFile
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal fun requireBenchmarkSize(rows: Int) {
    require(rows in setOf(1000, 10000, 30000, 50000, 100000))
}

// Preserve the original 10/30/50k sequence. The stride must not be zero at 1k.
internal fun benchmarkSong(rows: Int, edit: Int) =
    (102 + 374 * edit * (rows / 10000).coerceAtLeast(1)) % rows

/** Disposable emulator only. Never overwrite, migrate by hand, or clear an existing library. */
internal class LibraryBenchmark(private val runner: Instrumentation, private val report: StringBuilder,
                                private val rows: Int) {
    init { requireBenchmarkSize(rows) }
    private val ctx = runner.targetContext
    private val marker = File(ctx.filesDir, "cy-synthetic-${rows / 1000}k-v1")
    private val albums = rows / 20
    private fun key(i: Int) = "QA" + i.toString().padStart(5, '0')
    private fun name(i: Int) = (if (i % 2 == 0) "星河 " else "Delta ") + key(i)
    private fun track(i: Int): TrackEntity {
        val album = i / 20
        val artist = "Artist ${album % 100}"
        return TrackEntity(1_000_000L + i, name(i), artist, "Series $album", 180000L, "audio/flac",
            10485760L, "${key(i)}.flac", albumArtist = artist, trackNumber = i % 20 + 1,
            year = 2000 + album % 24, sampleRate = 44100, bitDepth = 16, channels = 2,
            folder = "Benchmark/Series $album", tagSource = "embedded", addedOrder = i + 1L)
    }

    private fun seed() = runBlocking {
        val dao = AppDatabase.get(ctx).trackDao()
        val tracks = List(rows, ::track)
        val covers = File(ctx.filesDir, "cy-qa-covers")
        val art = List(albums) { i -> TrackEnrichment(tracks[i * 20].id,
            coverFile = File(covers, "$i.png").path, source = "benchmark") }
        if (!marker.isFile) {
            check(dao.count() == 0 && dao.corrections().isEmpty() && covers.mkdir()) { "Use a fresh QA emulator" }
            val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            for ((i, row) in art.withIndex()) {
                bitmap.eraseColor(0xff000000.toInt() or ((i * 45671) and 0xffffff))
                File(row.coverFile).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            }
            bitmap.recycle()
            dao.upsertAll(tracks)
            dao.saveAlbumArt(art)
            check(marker.createNewFile())
        }
        check(dao.snapshot() == tracks && dao.corrections() == art && art.all { validCoverFile(it.coverFile) })
        val shown = LibraryRepository(ctx).tracks.first()
        val index = AlbumGrouping.index(shown)
        check(shown.size == rows && shown.groupBy { index.keyOf(it.id) }.let {
            it.size == albums && it.values.all { group -> group.size == 20 }
        })
    }

    private fun memory(): JSONObject {
        val m = Debug.MemoryInfo()
        Debug.getMemoryInfo(m)
        return JSONObject().put("pss_kib", m.totalPss).put("java_pss_kib", m.dalvikPss)
            .put("native_pss_kib", m.nativePss).put("graphics_kib", m.getMemoryStat("summary.graphics")?.toLongOrNull())
            .put("java_used_kib", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024)
            .put("native_used_kib", Debug.getNativeHeapAllocatedSize() / 1024)
            .put("gc_count", Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull())
            .put("allocated", Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull())
            .put("gc_ms", Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull())
            .put("blocking_gc_ms", Debug.getRuntimeStat("art.gc.blocking-gc-time")?.toLongOrNull())
    }

    fun run(mode: String) {
        if (mode == "seed") return seed()
        check(marker.isFile)
        val ui = ProbeUi(runner)
        val stats = JSONObject().put("source", BuildConfig.SOURCE_SHA).put("rows", rows)
        val samples = JSONObject()
        val frames = Collections.synchronizedList(mutableListOf<Long>())
        val dropped = AtomicInteger()
        val thread = HandlerThread("qa-frame-metrics").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, frame, misses ->
            frames.add(frame.getMetric(FrameMetrics.TOTAL_DURATION) / 1000)
            dropped.addAndGet(misses)
        }
        fun now() = SystemClock.elapsedRealtimeNanos() / 1000
        val title = Regex("(Delta|星河) QA[0-9]{5}")
        fun row() = ui.await("song") { it.text?.toString()?.matches(title) == true }
        fun click(text: String) = ui.click(ui.await(text) {
            it.text?.toString() == text || it.contentDescription?.toString() == text
        })
        fun sample(label: String) { samples.put(label, memory()) }
        val begin = now()
        val activity = ui.start()
        try {
            runner.runOnMainSync { activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper)) }
            row()
            stats.put("launch_to_row_us", now() - begin)
            ui.await("$rows library") { it.text?.toString() == "曲库 · $rows" }
            stats.put("full_us", now() - begin)
            sample("loaded")
            click("搜索")
            val search = JSONArray()
            repeat(25) { j ->
                // Same 25 inputs at 10k; spread the larger runs across their full ranges.
                val i = benchmarkSong(rows, j)
                val prefix = listOf("", "星河 ", "xinghe ", "xh ")[j % 4]
                val term = prefix + key(i)
                val field = ui.await("search") { it.isEditable }
                val args = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, term) }
                val start = now()
                check(field.performAction(Node.ACTION_SET_TEXT, args))
                ui.await("query $j") { !it.isEditable && it.text?.toString() == name(i) }
                search.put(now() - start)
            }
            stats.put("search_us", search)
            sample("search")
            click("退出搜索")
            ui.await("unfiltered") { it.text?.toString() == "全部播放 · $rows" }
            val first = row().text.toString()
            repeat(24) { step ->
                val list = ui.await("scrollable rows") { it.isScrollable && it.childCount > 2 }
                check(list.performAction(Node.ACTION_SCROLL_FORWARD))
                SystemClock.sleep(130)
                if (step % 3 == 2) sample("scroll${step + 1}")
            }
            SystemClock.sleep(350)
            check(first != row().text.toString()) { "Scroll did not change the visible row" }
            val albumsStart = now()
            repeat(30) { i ->
                click("专辑")
                ui.await("$albums albums") { it.text?.toString() == "找专辑 · $albums" }
                ui.await("album") { it.contentDescription?.startsWith("专辑：Series ") == true }
                if (i == 0) stats.put("albums_us", now() - albumsStart)
                click("歌曲")
                row()
                if ((i + 1) % 5 == 0) sample("cycle${i + 1}")
            }
            runner.runOnMainSync { activity.window.removeOnFrameMetricsAvailableListener(listener) }
            check(frames.size >= 30)
            val sorted = synchronized(frames) { frames.sorted() }
            fun pct(n: Int) = sorted[(sorted.size * n + 99) / 100 - 1]
            stats.put("frames", sorted.size).put("missed_metrics", dropped.get())
                .put("over_16667us", sorted.count { it > 16_667 })
                .put("frame_max_us", sorted.last())
                .put("frame_p95_us", pct(95)).put("frame_p99_us", pct(99))
            val rotation = ui.automation
            try {
                check(rotation.setRotation(UiAutomation.ROTATION_FREEZE_90))
                ui.await("landscape") { ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                    it.text?.contains(" QA") == true }
                sample("rotated")
            } finally {
                check(rotation.setRotation(UiAutomation.ROTATION_UNFREEZE))
            }
            ui.await("portrait") { ctx.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                it.text?.contains(" QA") == true }
            ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SystemClock.sleep(900)
            check(ui.automation.rootInActiveWindow?.packageName?.toString()?.let { it != ctx.packageName } == true)
            sample("background")
            val resume = now()
            ctx.startActivity(Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            row()
            stats.put("resume_to_row_us", now() - resume)
            sample("resumed")
            report.appendLine("LIBRARY " + stats.put("samples", samples))
        } finally {
            thread.quitSafely()
        }
    }
}
