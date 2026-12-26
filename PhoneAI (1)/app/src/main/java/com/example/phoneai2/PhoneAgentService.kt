package com.example.phoneai2

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PhoneAgentService : AccessibilityService() {

    companion object {
        var instance: PhoneAgentService? = null
    }

    private data class CachedElement(
        val rect: Rect,
        val editable: Boolean,
        val clickable: Boolean,
        val label: String
    )

    private val elements = HashMap<Int, CachedElement>()
    private val nodeMap = HashMap<Int, AccessibilityNodeInfo>()
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Driven on demand by AriesOverlayService
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        clearElementCache()
        shotExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun clearElementCache() {
        elements.clear()
        nodeMap.clear()
    }

    fun readScreen(): String {
        val root = rootInActiveWindow ?: return "(no active window)"
        clearElementCache()

        val lines = ArrayList<String>()
        var nextId = 1

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28 || nextId > 90) return
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val onScreen = rect.width() > 0 && rect.height() > 0

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = node.hintText?.toString()?.trim().orEmpty()
            val label = when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> "hint:$hint"
                else -> ""
            }

            val interactive = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
            if (onScreen && (interactive || label.isNotEmpty())) {
                val id = nextId++
                elements[id] = CachedElement(
                    rect = Rect(rect),
                    editable = node.isEditable,
                    clickable = node.isClickable,
                    label = label.take(60)
                )
                nodeMap[id] = node

                val flags = ArrayList<String>()
                if (node.isEditable) flags.add("input")
                if (node.isClickable) flags.add("tap")
                if (node.isLongClickable) flags.add("hold")
                if (node.isChecked) flags.add("checked")
                val tag = if (flags.isEmpty()) "" else " (${flags.joinToString(",")})"
                val shown = if (label.isEmpty()) node.className?.toString()?.substringAfterLast('.') ?: "view" else label
                lines.add("[$id] ${shown.take(60)}$tag")
            }

            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        return if (lines.isEmpty()) "(screen has no readable elements)" else lines.joinToString("\n")
    }

    fun tapElement(id: Int): Boolean {
        val cached = elements[id] ?: return false
        val node = nodeMap[id]
        if (node != null && cached.clickable) {
            try {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            } catch (_: Exception) {}
        }
        return tapPoint(cached.rect.exactCenterX(), cached.rect.exactCenterY())
    }

    fun longPressElement(id: Int): Boolean {
        val cached = elements[id] ?: return false
        val node = nodeMap[id]
        if (node != null) {
            try {
                if (node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true
            } catch (_: Exception) {}
        }
        return longPressPoint(cached.rect.exactCenterX(), cached.rect.exactCenterY())
    }

    fun tapPercent(xPct: Float, yPct: Float): Boolean {
        val dm = resources.displayMetrics
        val x = (xPct.coerceIn(0f, 100f) / 100f) * dm.widthPixels
        val y = (yPct.coerceIn(0f, 100f) / 100f) * dm.heightPixels
        return tapPoint(x, y)
    }

    fun longPressAt(xPct: Float, yPct: Float): Boolean {
        val dm = resources.displayMetrics
        val x = (xPct.coerceIn(0f, 100f) / 100f) * dm.widthPixels
        val y = (yPct.coerceIn(0f, 100f) / 100f) * dm.heightPixels
        return longPressPoint(x, y)
    }

    private fun tapPoint(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 55)
        return dispatchAndWait(GestureDescription.Builder().addStroke(stroke).build())
    }

    private fun longPressPoint(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 650)
        return dispatchAndWait(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun typeInto(id: Int, text: String): Boolean {
        var target = nodeMap[id]
        if (target == null || !target.isEditable) {
            target = findFocusedEditable(rootInActiveWindow) ?: return false
        }

        try {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val rect = Rect()
            target.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) {
                tapPoint(rect.exactCenterX(), rect.exactCenterY())
                Thread.sleep(150)
            }
        } catch (_: Exception) {}

        // Ghost typing effect (character by character)
        return try {
            var current = ""
            for (ch in text) {
                current += ch
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current)
                }
                target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                Thread.sleep(30)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun findFocusedEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && (node.isFocused || node.isAccessibilityFocused)) return node
        for (i in 0 until node.childCount) {
            val found = findFocusedEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    fun pressEnter(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = findFocusedEditable(root)
        if (focused != null) {
            try {
                return focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {}
        }
        return false
    }

    fun scroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val path = Path()

        when (direction.lowercase()) {
            "down" -> {
                path.moveTo(w * 0.5f, h * 0.78f)
                path.lineTo(w * 0.5f, h * 0.24f)
            }
            "up" -> {
                path.moveTo(w * 0.5f, h * 0.24f)
                path.lineTo(w * 0.5f, h * 0.78f)
            }
            "left" -> {
                path.moveTo(w * 0.85f, h * 0.5f)
                path.lineTo(w * 0.15f, h * 0.5f)
            }
            "right" -> {
                path.moveTo(w * 0.15f, h * 0.5f)
                path.lineTo(w * 0.85f, h * 0.5f)
            }
            else -> return false
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 320)
        return dispatchAndWait(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun openNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    private fun dispatchAndWait(gesture: GestureDescription): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        main.post {
            val started = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        ok = true
                        latch.countDown()
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        ok = false
                        latch.countDown()
                    }
                },
                null
            )
            if (!started) latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    fun captureScreenshotBase64(): String? {
        val latch = CountDownLatch(1)
        var encoded: String? = null

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            shotExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                        screenshot.hardwareBuffer.close()
                        if (hw != null) {
                            val soft = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()
                            val maxW = 720
                            val scaled = if (soft.width > maxW) {
                                val h = (soft.height * (maxW.toFloat() / soft.width)).toInt()
                                Bitmap.createScaledBitmap(soft, maxW, h, true).also { soft.recycle() }
                            } else {
                                soft
                            }
                            val baos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 60, baos)
                            scaled.recycle()
                            encoded = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                        }
                    } catch (_: Exception) {
                        encoded = null
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    latch.countDown()
                }
            }
        )

        latch.await(4, TimeUnit.SECONDS)
        return encoded
    }
}
