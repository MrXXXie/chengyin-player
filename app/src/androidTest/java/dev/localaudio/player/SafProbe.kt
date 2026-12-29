package dev.localaudio.player

import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract as Docs
import android.provider.MediaStore
import dev.localaudio.player.audio.WavPackNative
import java.io.File
import java.io.FileNotFoundException

/** Grant only an isolated synthetic directory through the real AOSP picker, never a volume. */
internal class SafProbe(
    private val runner: Instrumentation, private val dir: File, private val report: StringBuilder
) {
    private val context = runner.targetContext
    private val resolver = context.contentResolver
    private val authority = "com.android.externalstorage.documents"
    private val parent = "primary:Documents/${dir.name}"
    private val tree = Docs.buildTreeDocumentUri(authority, parent)
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private fun file(name: String) = Docs.buildDocumentUriUsingTree(tree, "$parent/$name/pair.wv")
    private fun granted(uri: Uri) =
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), read) == PackageManager.PERMISSION_GRANTED

    private fun expect(label: String, uri: Uri, frames: Int) {
        val info = LongArray(5)
        val handle = try {
            WavPackNative.openFile(context, uri, info)
        } catch (e: IllegalStateException) {
            val required = if (frames == -1) "缺少唯一可读" else "不匹配或校验失败"
            check(frames <= 0 && e.message.orEmpty().contains(required)) { "$label: unexpected refusal: $e" }
            report.appendLine("PASS $label refused before decoding")
            return
        }
        verifyHybrid(dir, label, info, handle, frames)
        report.appendLine("PASS $label goodFrames=$frames")
    }

    // Insert only our own temporary audio row. No broad MediaStore search or deletion.
    private fun mediaStore() {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "media.wv")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/${dir.name}/indexed/")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val table = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = checkNotNull(resolver.insert(table, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(File(dir, "pair.wv").readBytes()) }
            expect("media-store-with-tree", uri, 44100)
            release()
            // The .wv is still readable by its owner. The sibling must no longer be found.
            expect("media-store-after-release", uri, -1)
        } finally {
            check(resolver.delete(uri, null, null) == 1)
        }
    }

    private fun release() {
        if (resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }) {
            resolver.releasePersistableUriPermission(tree, read)
        }
    }

    private fun grant() {
        check(resolver.persistedUriPermissions.isEmpty()) { "Use an empty dedicated emulator" }
        val ui = ProbeUi(runner)
        val activity = ui.start()
        val picker = "com.android.documentsui"
        fun select(folder: Boolean) {
            val action = if (folder) Intent.ACTION_OPEN_DOCUMENT_TREE else Intent.ACTION_OPEN_DOCUMENT
            val request = Intent(action).setPackage(picker)
                .putExtra(Docs.EXTRA_INITIAL_URI, Docs.buildDocumentUri(authority, parent))
            if (!folder) request.type = "*/*"
            @Suppress("DEPRECATION")
            runner.runOnMainSync { activity.startActivityForResult(request, 701) }
            ui.await("synthetic folder", picker) { it.text?.toString() == dir.name }
            if (folder) {
                val select = ui.await("select tree", picker) {
                    it.text?.toString()?.equals("Use this folder", true) == true && it.isEnabled
                }
                ui.click(select)
                val button = ui.await("grant synthetic tree", picker) { it.viewIdResourceName == "android:id/button1" }
                check(button.window.root.findAccessibilityNodeInfosByText(dir.name).any {
                    it.text?.contains(dir.name) == true
                }) { "Dialog not for synthetic folder" }
                ui.click(button)
            } else {
                ui.click(ui.await("pair.wv", picker) { it.text?.toString() == "pair.wv" })
            }
        }
        fun waitGrant(uri: Uri) {
            val until = SystemClock.elapsedRealtime() + 5000
            while (!granted(uri)) {
                check(SystemClock.elapsedRealtime() < until) { "Picker did not grant selected URI" }
                SystemClock.sleep(30)
            }
        }
        try {
            select(false)
            val single = Docs.buildDocumentUri(authority, "$parent/pair.wv")
            waitGrant(single)
            expect("single-file-grant", single, -1)
            select(true)
            waitGrant(tree)
            resolver.takePersistableUriPermission(tree, read)
            check(resolver.persistedUriPermissions.single().uri == tree)
            expect("before-replacement", file("changed"), 44100)
            expect("before-move", file("moved"), 44100)
        } finally {
            runner.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }

    fun run(test: String) {
        when (test) {
            "grant" -> grant()
            "saf" -> {
                check(resolver.persistedUriPermissions.single().let { it.uri == tree && it.isReadPermission })
                try {
                    expect("grant-after-restart", Docs.buildDocumentUriUsingTree(tree, "$parent/pair.wv"), 44100)
                    expect("nested-uppercase", file("正确 配对"), 44100)
                    expect("replaced-correction", file("changed"), 0)
                    expect("moved-correction", file("moved"), -1)
                    expect("correction-only-in-neighbor", file("missing"), -1)
                    expect("different-recording", file("wrong"), 0)
                    expect("damaged-first-block", file("broken"), 0)
                    expect("truncated-next-block", file("short"), 4096)
                    expect("damaged-next-block", file("second"), 4096)
                    checkSparseView(dir)
                    report.appendLine("PASS >4GiB base offset and unknown length refusal (descriptor only)")
                    mediaStore()
                } finally {
                    release()
                }
            }
            "release" -> release()
            "released" -> {
                check(!granted(tree) && resolver.persistedUriPermissions.none { it.uri == tree })
                val failed = runCatching { WavPackNative.openFile(context, file("正确 配对"), LongArray(5)) }
                failed.getOrNull()?.let { WavPackNative.close(it) }
                val reason = failed.exceptionOrNull()
                check(reason is SecurityException || reason is FileNotFoundException) { "Revoked URI still accessible" }
                report.appendLine("PASS revoked-tree-after-restart")
            }
        }
    }
}
