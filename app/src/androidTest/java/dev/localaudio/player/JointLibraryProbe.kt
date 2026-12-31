package dev.localaudio.player

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.localaudio.player.audio.UsbDirectStore
import dev.localaudio.player.data.EnrichmentStore
import dev.localaudio.player.ui.peekSleeve
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Drive the real library while DirectWorkerProbe owns the simulated sink. Emulator fixtures only. */
internal class JointLibraryProbe(
    private val runner: Instrumentation, private val rows: Int, private val report: StringBuilder
) {
    private val ui = ProbeUi(runner)
    private val context = runner.targetContext
    private lateinit var activity: Activity
    @Volatile private var running = true
    private var queries = 0
    private var active = 0
    private var returns = 0
    private var activeReturns = 0
    private val covers = mutableSetOf<Long>()

    private fun click(label: String) = ui.click(ui.await(label) {
        it.contentDescription?.toString() == label || it.text?.toString() == label
    })
    private fun title(text: String) = ui.await(text) { !it.isEditable && it.text?.toString() == text }
    private fun playing() = UsbDirectStore.snapshot().let { it.active && !it.paused }

    private fun search(album: Int) {
        // The first track on each synthetic album has a distinct, real PNG correction.
        val index = album * 20
        val id = 1_000_000L + index
        val key = "QA" + index.toString().padStart(5, '0')
        val field = ui.await("search field") { it.isEditable }
        val args = Bundle().apply {
            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "xh $key")
        }
        val before = playing()
        check(field.performAction(Node.ACTION_SET_TEXT, args))
        title("星河 $key")
        if (before && playing()) active++
        queries++
        val end = SystemClock.uptimeMillis() + 5000
        // Preview 9 shares explicit covers by file, not by track ID. Check
        // both the ID-to-file binding and the actual decoded fixture. peekSleeve
        // can only read an existing cache entry; never load it from this probe.
        val file = File(context.filesDir, "cy-qa-covers/$album.png")
        val color = 0xff000000.toInt() or ((album * 45671) and 0xffffff) // LibraryBenchmark.seed
        while (true) {
            if (EnrichmentStore.items.value[id]?.coverFile == file.path && file.isFile) {
                val art = peekSleeve(id, null, file.path)
                if (art != null && !art.isRecycled && art.width > 0 && art.height > 0) {
                    check(art.getPixel(art.width / 2, art.height / 2) == color) { "Wrong cover for $key" }
                    break
                }
            }
            check(SystemClock.uptimeMillis() < end) { "No decoded cover for $key" }
            SystemClock.sleep(25)
        }
        covers.add(id)
    }

    private fun roundTrip() {
        val before = playing()
        runner.runOnMainSync { check(activity.moveTaskToBack(true)) }
        val end = SystemClock.uptimeMillis() + 5000
        while (ui.automation.rootInActiveWindow?.packageName?.toString()?.let { it != context.packageName } != true) {
            check(SystemClock.uptimeMillis() < end) { "Library did not leave the foreground" }
            SystemClock.sleep(25)
        }
        SystemClock.sleep(300)
        context.startActivity(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        title("找专辑 · ${rows / 20}")
        check(!activity.isDestroyed && !activity.isFinishing)
        if (before && playing()) activeReturns++
        returns++
    }

    private val driver = FutureTask<Unit> {
        while (running) {
            search((queries * 239 + 7) % (rows / 20))
            if (queries % 5 == 0) {
                click("退出搜索")
                title("全部播放 · $rows")
                click("专辑")
                title("找专辑 · ${rows / 20}")
                roundTrip()
                click("歌曲")
                title("全部播放 · $rows")
                click("搜索")
            }
        }
    }

    fun run(stress: (stopUi: () -> Unit) -> Unit) {
        activity = ui.start()
        try {
            title("全部播放 · $rows")
            // Warm the same UI paths before measuring process resource return.
            click("搜索")
            search(2)
            click("退出搜索")
            click("专辑")
            title("找专辑 · ${rows / 20}")
            roundTrip()
            click("歌曲")
            title("全部播放 · $rows")
            click("搜索")
            queries = 0
            returns = 0
            covers.clear()
            Thread(driver, "qa-library-ui").start()
            stress {
                running = false
                driver.get(60, TimeUnit.SECONDS)
                click("退出搜索")
                title("全部播放 · $rows")
            }
            check(active > 0 && returns > 0 && covers.size >= 5)
            report.appendLine("JOINT_UI rows=$rows queries=$queries active=$active covers=${covers.size} returns=$returns active_returns=$activeReturns")
        } finally {
            running = false
            runner.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }
}
