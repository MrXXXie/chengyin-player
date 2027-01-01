package dev.localaudio.player

import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.localaudio.player.ui.Look
import java.io.File
import org.json.JSONObject

/** Separate from latency runs. In-process checkpoints, without forcing collection. */
internal class SearchMemoryProbe(private val runner: Instrumentation) {
    fun measure(surface: String, report: StringBuilder) {
        val ctx = runner.targetContext
        val home = surface == "home"
        check(home || surface == "library")
        check(File(ctx.filesDir, "cy-synthetic-10k-v1").isFile)
        check(Look.load(ctx).style == if (home) 4 else 3)
        val ui = ProbeUi(runner)
        fun tap(label: String) = ui.click(ui.await(label) { it.contentDescription?.toString() == label })
        fun ready() = ui.await("10k surface") {
            it.text?.toString() == if (home) "Delta QA09999" else "全部播放 · 10000"
        }
        val samples = JSONObject()
        var observer: EditorObserver? = null
        fun sample(stage: String) {
            val info = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            val rt = Runtime.getRuntime()
            samples.put(stage, JSONObject().put("pss_kib", info.totalPss)
                .put("allocated", Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull())
                .put("freed", Debug.getRuntimeStat("art.gc.bytes-freed")?.toLongOrNull())
                .put("gc_ms", Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull())
                .put("blocking_gc_ms", Debug.getRuntimeStat("art.gc.blocking-gc-time")?.toLongOrNull())
                .put("java_used_kib", (rt.totalMemory() - rt.freeMemory()) / 1024)
                .put("native_used_kib", Debug.getNativeHeapAllocatedSize() / 1024)
                .put("gc_count", Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull()))
            observer?.sample(samples.getJSONObject(stage))
        }
        val activity = ui.start()
        try {
            ready()
            observer = EditorObserver()
            sample("loaded")
            tap(if (home) "搜索曲库" else "搜索")
            repeat(100) { j ->
                val key = "QA" + (102 + j * 374).rem(10000).toString().padStart(5, '0')
                val prefix = listOf("", "星河 ", "xinghe ", "xh ")[j % 4]
                val field = ui.await("editor") { it.isEditable }
                val args = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, prefix + key) }
                check(field.performAction(Node.ACTION_SET_TEXT, args))
                ui.await("result $j") { !it.isEditable && it.text?.toString() == "星河 $key" }
                if ((j + 1) % 25 == 0) sample("search${j + 1}")
            }
            tap(if (home) "关闭" else "退出搜索")
            ready()
            SystemClock.sleep(1000)
            ready()
            sample("closed")
            report.appendLine("MEMORY $samples")
        } finally {
            runner.runOnMainSync {
                observer?.stop()
                activity.finishAndRemoveTask()
            }
        }
    }
}
