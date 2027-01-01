package dev.localaudio.player

import android.app.Instrumentation
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.Recomposer
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** Extra routes in a separate process so they cannot prewarm the cold or editor measurements. */
internal class NavigationCostProbe(private val runner: Instrumentation) {
    fun run(rows: Int, report: StringBuilder) {
        requireBenchmarkSize(rows)
        check(File(runner.targetContext.filesDir, "cy-synthetic-${rows / 1000}k-v1").isFile)
        val ui = ProbeUi(runner)
        val marks = JSONObject()
        fun label(text: String) = ui.await(text) {
            it.text?.toString() == text || it.contentDescription?.toString() == text
        }
        fun now() = SystemClock.elapsedRealtimeNanos() / 1000
        fun open(route: String, button: String, checkPage: () -> Unit) {
            // The home counter has the same text as its navigation chip but no action.
            val view = ui.await("action $button") { node ->
                (node.text?.toString() == button || node.contentDescription?.toString() == button) &&
                    generateSequence(node) { it.parent }.any { it.isClickable }
            }
            val start = now()
            ui.click(view)
            checkPage()
            marks.put(route, now() - start)
        }
        val start = now()
        val activity = ui.start()
        try {
            label("Delta QA" + (rows - 1).toString().padStart(5, '0'))
            marks.put("visible", now() - start)
            label((rows / 20).toString())
            label(minOf(rows / 20, 100).toString())
            marks.put("home_counts", now() - start)
            open("artists", "歌手") {
                ui.await("artist row") { it.text?.startsWith("Artist ") == true }
            }
            open("folders", "文件夹") {
                ui.await("folder row") { it.text == "Benchmark" || it.text?.startsWith("Series ") == true }
            }
            open("playlists", "歌单") { label("＋ 新建歌单") }
            open("songs", "歌曲") { label("全部播放 · $rows") }
        } finally {
            runner.runOnMainSync { activity.finishAndRemoveTask() }
        }
        val style = HomeBenchmark(runner, rows)
        style.selectSurface("library")
        try {
            val direct = ui.start()
            try {
                label("全部播放 · $rows")
                ui.click(label("曲库分类"))
                open("empty_queue", "播放队列") { label("队列是空的") }
            } finally {
                runner.runOnMainSync { direct.finishAndRemoveTask() }
            }
        } finally {
            style.selectSurface("home")
        }
        report.appendLine("ROUTES " + JSONObject().put("rows", rows).put("us", marks))
    }
}

// Recomposer.changeCount counts apply passes, not individual composable function invocations.
// Heartbeat is wall time waiting to run on main, including scheduler starvation.
internal class EditorObserver : Runnable {
    private val main = Handler(Looper.getMainLooper())
    private val longest = AtomicLong()
    private val start = changes()
    private var due = SystemClock.uptimeMillis()

    init { main.post(this) }

    private fun changes() = Recomposer.runningRecomposers.value.sumOf { it.changeCount }
    override fun run() {
        val now = SystemClock.uptimeMillis()
        longest.set(maxOf(longest.get(), now - due))
        due = now + 16
        main.postAtTime(this, due)
    }

    fun sample(out: JSONObject) {
        out.put("apply_passes", changes() - start).put("max_main_lag_ms", longest.get())
    }

    fun stop() = main.removeCallbacks(this)
}
