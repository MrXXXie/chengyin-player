package dev.localaudio.player

import android.app.Instrumentation
import android.content.SharedPreferences
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo as Node
import dev.localaudio.player.ui.LibraryTab
import java.io.File

/** Drive real navigation, never play or touch the user's library. OfflineTraceProbe guards the emulator/token. */
internal class AlbumWallProbe(private val runner: Instrumentation, private val report: StringBuilder) {
    fun run(rows: Int) {
        require(rows in setOf(10000, 30000, 50000))
        val ctx = runner.targetContext
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish") &&
            File(ctx.filesDir, "cy-synthetic-${rows / 1000}k-v1").isFile)
        val views = ctx.getSharedPreferences("library_view", 0)
        val appearance = ctx.getSharedPreferences("appearance", 0)
        val nav = ctx.getSharedPreferences("ui_prefs", 0)
        fun restoreString(p: SharedPreferences, key: String, value: String?) {
            check(p.edit().putString(key, value).commit())
        }
        val savedOrder = views.getString(LibraryTab.PREFS_KEY, null)
        val savedStyle = views.getString("style_3", null)
        val savedBottom = nav.getString("bottom_tabs", null)
        val appearanceKey = "preview162Style"
        val savedLook = if (appearance.contains(appearanceKey)) appearance.getInt(appearanceKey, 4) else null
        val ui = ProbeUi(runner)
        fun visible(label: String) = ui.await(label) {
            it.text?.toString() == label || it.contentDescription?.toString() == label
        }
        fun click(label: String) = ui.click(visible(label))
        try {
            // The prior session saved Albums as first, with no explicit old layout choice.
            check(views.edit().putString(LibraryTab.PREFS_KEY, "albums,folders,songs,artists,playlists,recent")
                .remove("style_3").commit())
            check(appearance.edit().putInt(appearanceKey, 4).commit())
            check(nav.edit().remove("bottom_tabs").commit())
            val activity = ui.start()
            try {
                // Close the front page into the actual library route.
                click("返回曲库")
                visible("找专辑 · ${rows / 20}")
                report.appendLine("PASS first open: saved Albums first, not Songs")
                click("曲库显示")
                click("封面墙")
                click("完成")
                check(views.getString("style_3", null)?.substringBefore(',') == "4")
                click("搜索")
                val edit = ui.await("album search editor") { it.isEditable }
                val args = Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Series 247") }
                check(edit.performAction(Node.ACTION_SET_TEXT, args))
                fun albumCard() = ui.await("specific album from active search") {
                    !it.isEditable && it.contentDescription?.toString()?.startsWith("专辑：Series 247；") == true
                }
                val target = albumCard()
                // A full name search may recall other titles via track metadata, but the exact
                // album must be in the first visible row, not the editable query field.
                val firstAlbum = ui.await("first distinct album card") {
                    !it.isEditable && it.contentDescription?.toString()?.startsWith("专辑：") == true
                }
                check(firstAlbum.contentDescription == target.contentDescription)
                ui.click(target)
                visible("专辑内定位")
                click("返回")
                albumCard()
                check(ui.await("retained album query") { it.isEditable }.text?.toString() == "Series 247")
                click("退出搜索")
                visible("找专辑 · ${rows / 20}")
                report.appendLine("PASS choose wall, search Series 247, open detail, back: same query and result")
                click("歌曲")
                visible("全部播放 · $rows")
                click("曲库分类")
                click("返回曲库")
                visible("全部播放 · $rows")
                report.appendLine("PASS returning from home preserves deliberate Songs selection")
            } finally {
                runner.runOnMainSync { activity.finishAndRemoveTask() }
            }
        } finally {
            restoreString(views, LibraryTab.PREFS_KEY, savedOrder)
            restoreString(views, "style_3", savedStyle)
            restoreString(nav, "bottom_tabs", savedBottom)
            check(appearance.edit().apply {
                if (savedLook == null) remove(appearanceKey) else putInt(appearanceKey, savedLook)
            }.commit())
        }
    }
}
