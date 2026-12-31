package dev.localaudio.player

import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.localaudio.player.ui.Look
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Complement, not a replacement for the unchanged LibraryBenchmark and ProbeUi. */
internal class HomeBenchmark(private val runner: Instrumentation, private val rows: Int) {
    private val context = runner.targetContext
    init {
        require(rows == 10000 || rows == 30000 || rows == 50000)
        check(File(context.filesDir, "cy-synthetic-${rows / 1000}k-v1").isFile)
    }

    fun selectSurface(surface: String) {
        // Only the isolated synthetic package, never change device IME or animations.
        val style = when (surface) {
            "library" -> 3
            "home" -> 4
            else -> error("Unknown benchmark surface")
        }
        check(context.getSharedPreferences("appearance", 0).edit()
            .putInt("preview162Style", style).putString("themeMode", "dark").commit())
        check(Look.load(context).style == style)
    }

    fun measure(report: StringBuilder) {
        check(Look.load(context).style == 4)
        val ui = ProbeUi(runner)
        val result = JSONObject().put("source", BuildConfig.SOURCE_SHA).put("rows", rows)
        fun now() = SystemClock.elapsedRealtimeNanos() / 1000
        fun key(i: Int) = "QA" + i.toString().padStart(5, '0')
        fun ps() = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        val title = "Delta " + key(rows - 1)
        val queries = JSONArray()
        val start = now()
        val activity = ui.start()
        try {
            ui.await("newest song on home") { it.text?.toString() == title }
            result.put("launch_to_row_us", now() - start)
            result.put("loaded_pss_kib", ps())
            val button = ui.await("home search") { it.contentDescription?.toString() == "搜索曲库" }
            val tap = now()
            ui.click(button)
            repeat(25) { j ->
                val i = (101 + 374 * j * (rows / 10000)) % rows + 1
                val prefix = listOf("", "星河 ", "xinghe ", "xh ")[j % 4]
                val target = "星河 " + key(i)
                val field = ui.await("home editor") { it.isEditable }
                val args = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, prefix + key(i)) }
                val sent = now()
                if (j == 0) result.put("tap_to_edit_us", sent - tap)
                check(field.performAction(Node.ACTION_SET_TEXT, args))
                ui.await("home result $j") { !it.isEditable && it.text?.toString() == target }
                queries.put(now() - sent)
            }
            result.put("search_us", queries).put("search_pss_kib", ps())
            report.appendLine("HOME $result")
        } finally {
            runner.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }
}
