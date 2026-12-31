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

/** Supplement HomeBenchmark without moving its finish line. Each edit must yield
 * both the right title and a new secondary count; previous counts are not results. */
internal class HomeCompletionProbe(private val runner: Instrumentation) {
    fun run(report: StringBuilder) {
        val ctx = runner.targetContext
        check(File(ctx.filesDir, "cy-synthetic-10k-v1").isFile && Look.load(ctx).style == 4)
        val ui = ProbeUi(runner)
        fun now() = SystemClock.elapsedRealtimeNanos() / 1000
        fun text(s: String) = ui.await(s) { !it.isEditable && it.text?.toString() == s }
        fun tap(label: String) = ui.click(ui.await(label) { it.contentDescription?.toString() == label })
        fun edit(node: Node, input: String) {
            val args = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, input) }
            check(node.performAction(Node.ACTION_SET_TEXT, args))
        }
        fun editor() = ui.await("editor") { it.isEditable }
        val song = JSONArray()
        val complete = JSONArray()
        val samples = JSONArray()
        fun sample(step: String) {
            val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            fun counter(k: String) = checkNotNull(Debug.getRuntimeStat("art.gc.$k")).toLong()
            samples.put(JSONObject().put("step", step).put("pss_kib", info.totalPss)
                .put("allocated", counter("bytes-allocated")).put("freed", counter("bytes-freed"))
                .put("gc", counter("gc-count")))
        }

        val activity = ui.start()
        try {
            text("Delta QA09999")
            sample("loaded")
            tap("搜索曲库")
            repeat(75) { i ->
                val key = "QA" + ((102 + 374 * i) % 10000).toString().padStart(5, '0')
                val query = listOf("", "星河 ", "xinghe ", "xh ")[i % 4] + key
                val field = editor()
                val start = now()
                edit(field, query)
                text("星河 $key")
                song.put(now() - start)
                // Browser publishes non-song counts together, never for a partial hit.
                text("专辑 · 0")
                complete.put(now() - start)
                if ((i + 1) % 5 == 0) sample((i + 1).toString())
            }
            tap("关闭")
            text("Delta QA09999")
            SystemClock.sleep(1000)
            text("Delta QA09999")
            sample("closed")

            // Ensure both a real album hit and no hit resolve after rapid edits.
            tap("搜索曲库")
            val field = editor()
            listOf("星河", "zzz", "Series 498", "xh QA00018").forEach { edit(field, it) }
            text("星河 QA00018")
            text("专辑 · 0")
            edit(editor(), "Series 499")
            ui.click(text("专辑 · 1"))
            text("Series 499")
            text("20 首")
            ui.click(text("全部"))
            edit(editor(), "xh QA00018")
            text("星河 QA00018")
            text("专辑 · 0")
            edit(editor(), "no-such-track")
            text("没有匹配结果")
            tap("清空")
            text("快速查找")
            tap("关闭")
            text("Delta QA09999")
            report.appendLine("COMPLETION " + JSONObject().put("song_us", song)
                .put("complete_us", complete).put("samples", samples))
        } finally {
            runner.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }
}
