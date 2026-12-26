package com.example.phoneai2

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
            if (node == null || idx > 140) return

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

    fun captureScreenshotBase64(): String? {
        var resultBase64: String? = null
        val latch = CountDownLatch(1)

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hwBuffer = screenshot.hardwareBuffer
                            val colorSpace = screenshot.colorSpace
                            val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                            if (hwBitmap != null) {
                                val softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                val maxW = 720
                                val scaled = if (softBitmap.width > maxW) {
                                    val ratio = maxW.toFloat() / softBitmap.width
                                    Bitmap.createScaledBitmap(
                                        softBitmap,
                                        maxW,
                                        (softBitmap.height * ratio).toInt(),
                                        true
                                    )
                                } else {
                                    softBitmap
                                }
                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 60, out)
                                resultBase64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                if (scaled != softBitmap) scaled.recycle()
                                softBitmap.recycle()
                                hwBitmap.recycle()
                            }
                            hwBuffer.close()
                        } catch (_: Exception) {
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(2500L, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            return null
        }

        return resultBase64
    }

    fun tapElement(el: ScreenElement) {
        if (el.node.isClickable && el.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return
        }
        tapAt(el.cx.toFloat(), el.cy.toFloat())
    }

    fun longPressElement(el: ScreenElement) {
        if (el.node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return
        longPressAt(el.cx.toFloat(), el.cy.toFloat())
    }

    fun tapPercent(xPct: Double, yPct: Double) {
        val m = resources.displayMetrics
        val x = (xPct.coerceIn(0.0, 100.0) / 100.0 * m.widthPixels).toFloat()
        val y = (yPct.coerceIn(0.0, 100.0) / 100.0 * m.heightPixels).toFloat()
        tapAt(x, y)
    }

    fun typeInto(el: ScreenElement, text: String) {
        el.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val built = StringBuilder()
        for (ch in text) {
            built.append(ch)
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    built.toString()
                )
            }
            el.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            Thread.sleep(30)
        }
    }

    fun pressEnter(el: ScreenElement? = null) {
        val target = el?.node ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        target?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    fun tapAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 90))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun longPressAt(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 700))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun scroll(direction: String) {
        val m = resources.displayMetrics
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()

        val (sx, sy, ex, ey) = when (direction.lowercase()) {
            "up" -> listOf(w * 0.5f, h * 0.25f, w * 0.5f, h * 0.75f)
            "left" -> listOf(w * 0.85f, h * 0.5f, w * 0.15f, h * 0.5f)
            "right" -> listOf(w * 0.15f, h * 0.5f, w * 0.85f, h * 0.5f)
            else -> listOf(w * 0.5f, h * 0.75f, w * 0.5f, h * 0.25f) // down
        }

        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 320))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun goBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun goHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun openRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun openNotifications() = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun openQuickSettings() = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
}
