package com.solvelab.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * The "hands and eyes" of Jarvis. Once you switch it on in
 * Settings > Accessibility, Jarvis can read the screen and tap, type,
 * scroll, go back, go home, open notifications, etc.
 */
class JarvisAccessibility : AccessibilityService() {

    companion object {
        @Volatile var instance: JarvisAccessibility? = null
        fun isOn() = instance != null
    }

    /** Elements from the last screen read, so Gemini can say "tap #5". */
    private val lastNodes = mutableListOf<AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString() ?: "unknown"

    /** Returns a compact, numbered text description of what is on screen. */
    @Synchronized
    fun readScreen(maxItems: Int = 90): String {
        lastNodes.clear()
        val root = rootInActiveWindow ?: return "(screen not readable right now)"
        val sb = StringBuilder()
        sb.append("App on screen: ").append(root.packageName).append('\n')
        walk(root, sb, maxItems, 0)
        if (lastNodes.isEmpty()) sb.append("(no readable elements)")
        return sb.toString()
    }

    private fun walk(node: AccessibilityNodeInfo?, sb: StringBuilder, max: Int, depth: Int) {
        if (node == null || lastNodes.size >= max || depth > 40) return
        if (!node.isVisibleToUser) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.trim().orEmpty() else ""
        val useful = text.isNotEmpty() || desc.isNotEmpty() || node.isEditable ||
            (node.isClickable && (text.isNotEmpty() || desc.isNotEmpty()))
        if (useful) {
            val idx = lastNodes.size
            lastNodes.add(node)
            val flags = buildList {
                if (node.isClickable) add("button")
                if (node.isEditable) add("input")
                if (node.isScrollable) add("scroll")
                if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
                if (node.isFocused) add("focused")
            }.joinToString(",")
            sb.append('#').append(idx).append(' ')
            if (text.isNotEmpty()) sb.append('"').append(text.take(80)).append("\" ")
            if (desc.isNotEmpty() && desc != text) sb.append("desc=\"").append(desc.take(60)).append("\" ")
            if (hint.isNotEmpty() && node.isEditable) sb.append("hint=\"").append(hint.take(40)).append("\" ")
            if (flags.isNotEmpty()) sb.append('[').append(flags).append(']')
            sb.append('\n')
        }
        for (i in 0 until node.childCount) walk(node.getChild(i), sb, max, depth + 1)
    }

    @Synchronized
    fun tapIndex(index: Int): Boolean {
        val node = lastNodes.getOrNull(index) ?: return false
        return clickNode(node)
    }

    /** Tap the first element whose text or description matches. */
    fun tapText(target: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val t = target.trim().lowercase()
        val found = findNode(root) { n ->
            val text = n.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            text == t || desc == t
        } ?: findNode(root) { n ->
            val text = n.text?.toString()?.lowercase().orEmpty()
            val desc = n.contentDescription?.toString()?.lowercase().orEmpty()
            (text.isNotEmpty() && text.contains(t)) || (desc.isNotEmpty() && desc.contains(t))
        } ?: return false
        return clickNode(found)
    }

    private fun findNode(node: AccessibilityNodeInfo?, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && pred(node)) return node
        for (i in 0 until node.childCount) {
            val r = findNode(node.getChild(i), pred)
            if (r != null) return r
        }
        return null
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
        }
        // Fall back to a real finger tap at the element's centre
        val r = Rect()
        node.getBoundsInScreen(r)
        return tapAt(r.exactCenterX(), r.exactCenterY())
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(g, null, null)
    }

    /** Types into the given element, the focused box, or the first text box. */
    @Synchronized
    fun typeText(text: String, index: Int? = null): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = index?.let { lastNodes.getOrNull(it) }
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: findNode(root) { it.isEditable }
            ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scroll(down: Boolean): Boolean {
        val root = rootInActiveWindow
        val scrollable = root?.let { findNode(it) { n -> n.isScrollable } }
        if (scrollable != null) {
            val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (scrollable.performAction(action)) return true
        }
        // Swipe gesture fallback
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val (y1, y2) = if (down) dm.heightPixels * 0.75f to dm.heightPixels * 0.3f
        else dm.heightPixels * 0.3f to dm.heightPixels * 0.75f
        val path = Path().apply { moveTo(x, y1); lineTo(x, y2) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        return dispatchGesture(g, null, null)
    }

    fun global(name: String): Boolean {
        val action = when (name.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "recent_apps" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_menu" -> GLOBAL_ACTION_POWER_DIALOG
            "lock" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_LOCK_SCREEN else return false
            "screenshot" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            else -> return false
        }
        return performGlobalAction(action)
    }
}
