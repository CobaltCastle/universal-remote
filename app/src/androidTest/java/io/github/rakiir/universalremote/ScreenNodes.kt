package io.github.rakiir.universalremote

import android.app.UiAutomation
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Everything on the screen, asked from the app itself. Android keeps a cache of
 * these nodes that can go on showing the previous screen, so each one is refreshed.
 */
internal fun UiAutomation.nodes(): List<AccessibilityNodeInfo> {
    val all = mutableListOf<AccessibilityNodeInfo>()
    fun visit(node: AccessibilityNodeInfo?) {
        if (node == null || !node.refresh()) return
        all += node
        for (i in 0 until node.childCount) visit(node.getChild(i))
    }
    visit(rootInActiveWindow)
    return all
}
