package dev.localaudio.player

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo

/** Only registered from the QA test APK. Never act on an unrelated app's window. */
internal class ProbeUi(val runner: Instrumentation) {
    val context = runner.targetContext
    val automation: UiAutomation = runner.uiAutomation.apply {
        val service = serviceInfo
        service.flags = service.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
            AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        serviceInfo = service
    }

    fun start(): Activity = runner.startActivitySync(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    private fun find(node: Node, match: (Node) -> Boolean): Node? {
        if (node.isVisibleToUser && match(node)) return node
        for (i in 0 until node.childCount) {
            find(node.getChild(i) ?: continue, match)?.let { return it }
        }
        return null
    }

    fun await(label: String, pkg: String = context.packageName, match: (Node) -> Boolean): Node {
        val end = SystemClock.uptimeMillis() + 20000
        do {
            automation.clearCache()
            for (window in automation.windows) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = window.root ?: continue
                if (root.packageName?.toString() == pkg) find(root, match)?.let { return it }
            }
            SystemClock.sleep(12)
        } while (SystemClock.uptimeMillis() < end)
        error("No visible $label in $pkg")
    }

    fun click(node: Node) {
        var button: Node = node
        while (!button.isClickable) button = checkNotNull(button.parent)
        check(button.isEnabled && button.performAction(Node.ACTION_CLICK))
    }
}
