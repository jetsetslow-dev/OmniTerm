package com.jetsetslow.omniterm

import android.app.Instrumentation
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/** Tiny dependency-free accessibility driver for physical tests and classic/Compose views alike. */
internal class E2eAccessibility(private val instrumentation: Instrumentation) {
    fun hasText(text: String, contains: Boolean = false): Boolean =
        find { node ->
            val actual = node.text?.toString().orEmpty()
            if (contains) actual.contains(text, ignoreCase = true) else actual.equals(text, ignoreCase = true)
        } != null

    fun hasDescription(description: String): Boolean =
        find { it.contentDescription?.toString() == description } != null

    fun clickText(text: String) = click(
        find { it.text?.toString()?.equals(text, ignoreCase = true) == true },
        "text '$text'",
    )
    fun clickDescription(description: String) =
        click(find { it.contentDescription?.toString() == description }, "description '$description'")

    /** Runs an action the view offers under its own name, such as a Recents card's "Close". */
    fun performAction(description: String, action: String) {
        val node = requireNotNull(find { it.contentDescription?.toString() == description }) {
            "No accessibility node with description '$description'"
        }
        val offered = node.actionList.filter { it.label != null }
        val id = offered.find { it.label.toString() == action }?.id
        check(id != null && node.performAction(id)) { "Could not $action '$description', which offers ${offered.map { it.label }}" }
    }

    /** Touches the middle of the text, for system screens whose hints only close on a real tap. */
    fun tapTextStartingWith(start: String): Boolean {
        val node = find { it.text?.startsWith(start) == true } ?: return false
        val bounds = Rect().also(node::getBoundsInScreen)
        DeviceShell.run("input tap ${bounds.centerX()} ${bounds.centerY()}")
        return true
    }

    fun scrollToText(text: String, attempts: Int = 30): Boolean {
        repeat(attempts) {
            if (hasText(text)) return true
            val scrollable = find { node ->
                node.isScrollable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
            } ?: return false
            if (!scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return false
            instrumentation.waitForIdleSync()
        }
        return hasText(text)
    }

    private fun click(node: AccessibilityNodeInfo?, label: String) {
        var target = requireNotNull(node) { "No accessibility node with $label" }
        while (!target.isClickable && target.parent != null) target = target.parent
        check(target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not click $label" }
        instrumentation.waitForIdleSync()
    }

    private fun find(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (predicate(node)) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
        }
        return null
    }
}
