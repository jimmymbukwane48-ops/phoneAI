package com.example.phoneai2

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class PhoneAgentService : AccessibilityService() {

    companion object {
        var instance: PhoneAgentService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    data class ScreenElement(
        val id: Int,
        val description: String,
        val node: AccessibilityNodeInfo,
        val cx: Int,
        val cy: Int
    )

    fun readScreen(): Pair<String, Map<Int, ScreenElement>> {
        val root = rootInActiveWindow ?: return Pair("No active window", emptyMap())
        val currentApp = root.packageName?.toString() ?: "unknown"
        val elements = mutableMapOf<Int, ScreenElement>()
        val lines = mutableListOf<String>()
        var idx = 1

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || idx > 120) return

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val resId = node.viewIdResourceName?.substringAfter("/") ?: ""
            val clickable = node.isClickable
            val editable = node.isEditable
            val checkable = node.isCheckable
            val checked = node.isChecked

            if (text.isNotEmpty() || desc.isNotEmpty() || clickable || editable || checkable) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val label = text.ifEmpty { desc.ifEmpty { resId } }

                if (rect.width() > 0 && rect.height() > 0 && label.isNotEmpty()) {
                    val kind = when {
                        editable -> "input"
                        checkable -> "switch"
                        clickable -> "button"
                        else -> "label"
                    }
                    val state = if (checkable) if (checked) " [ON]" else " [OFF]" else ""
                    val line = "[$idx] $kind: $label$state"

                    elements[idx] = ScreenElement(idx, line, node, rect.centerX(), rect.centerY())
                    lines.add(line)
                    idx++
                }
            }

            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }

        walk(root)
        return Pair("Current app: $currentApp\n" + lines.joinToString("\n"), elements)
    }

    fun tapElement(el: ScreenElement) {
        if (el.node.isClickable && el.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return
        }
        tapAt(el.cx.toFloat(), el.cy.toFloat())
    }

    fun typeInto(el: ScreenElement, text: String) {
        el.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        el.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun scroll(direction: String) {
        val metrics = resources.displayMetrics
        val cx = metrics.widthPixels / 2f
        val startY = if (direction == "down") metrics.heightPixels * 0.75f else metrics.heightPixels * 0.25f
        val endY = if (direction == "down") metrics.heightPixels * 0.25f else metrics.heightPixels * 0.75f

        val path = Path().apply {
            moveTo(cx, startY)
            lineTo(cx, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun goBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome() = performGlobalAction(GLOBAL_ACTION_HOME)
}
