package com.maya.optical

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

class MayaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: MayaAccessibilityService? = null

        @Volatile
        var activePackage: String = ""

        @Volatile
        var blockedActive: Boolean = false
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == packageName) return
        activePackage = pkg
        val nowBlocked = MayaBlocklist.isBlocked(pkg)
        if (nowBlocked != blockedActive) {
            blockedActive = nowBlocked
            if (nowBlocked) {
                MayaOverlayService.updateShield(this, true)
                MayaSfx.playShieldAlert()
            } else {
                MayaOverlayService.updateShield(this, false)
            }
        }
    }

    override fun onInterrupt() {}

    fun ensureSafe(): Boolean {
        return !MayaBlocklist.isBlocked(activePackage) && !blockedActive
    }

    fun readScreenTree(maxNodes: Int = 60): JSONObject {
        val out = JSONObject()
        out.put("package", activePackage)
        if (!ensureSafe()) {
            out.put("blocked", true)
            out.put("reason", "Privacy Shield paused on banking/UPI/password app.")
            return out
        }
        val root = rootInActiveWindow ?: return out.put("error", "No active window")
        val nodes = JSONArray()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || nodes.length() >= maxNodes) return
            val label = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val isInteresting = node.isClickable || node.isEditable || node.isScrollable || label.isNotEmpty() || desc.isNotEmpty()
            if (isInteresting && node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 8 && rect.height() > 8) {
                    val o = JSONObject()
                    if (label.isNotEmpty()) o.put("text", label.take(60))
                    if (desc.isNotEmpty()) o.put("desc", desc.take(60))
                    o.put("cx", rect.centerX())
                    o.put("cy", rect.centerY())
                    o.put("w", rect.width())
                    o.put("h", rect.height())
                    if (node.isClickable) o.put("click", true)
                    if (node.isEditable) o.put("edit", true)
                    if (node.isScrollable) o.put("scroll", true)
                    nodes.put(o)
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i))
            }
        }
        walk(root)
        out.put("blocked", false)
        out.put("nodes", nodes)
        return out
    }

    fun tap(x: Float, y: Float): Boolean {
        if (!ensureSafe()) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun longPress(x: Float, y: Float): Boolean {
        if (!ensureSafe()) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 650)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun doubleTap(x: Float, y: Float): Boolean {
        if (!ensureSafe()) return false
        val p1 = Path().apply { moveTo(x, y) }
        val p2 = Path().apply { moveTo(x, y) }
        val s1 = GestureDescription.StrokeDescription(p1, 0, 50)
        val s2 = GestureDescription.StrokeDescription(p2, 110, 50)
        return dispatchGesture(
            GestureDescription.Builder().addStroke(s1).addStroke(s2).build(),
            null,
            null
        )
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280): Boolean {
        if (!ensureSafe()) return false
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun scroll(direction: String): Boolean {
        if (!ensureSafe()) return false
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.55f
        val dy = dm.heightPixels * 0.28f
        val dx = dm.widthPixels * 0.30f
        return when (direction.lowercase()) {
            "down", "up_finger" -> swipe(cx, cy + dy * 0.6f, cx, cy - dy * 0.8f)
            "up", "down_finger" -> swipe(cx, cy - dy * 0.6f, cx, cy + dy * 0.8f)
            "left" -> swipe(cx + dx, cy, cx - dx, cy)
            "right" -> swipe(cx - dx, cy, cx + dx, cy)
            else -> swipe(cx, cy + dy * 0.6f, cx, cy - dy * 0.8f)
        }
    }

    fun doubleTapSeek(side: String): Boolean {
        val dm = resources.displayMetrics
        val x = if (side.lowercase().startsWith("b") || side.lowercase().startsWith("l")) {
            dm.widthPixels * 0.22f
        } else {
            dm.widthPixels * 0.78f
        }
        val y = dm.heightPixels * 0.28f
        return doubleTap(x, y)
    }

    fun tapByText(query: String): Boolean {
        if (!ensureSafe() || query.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(query)
        for (node in matches) {
            if (!node.isVisibleToUser) continue
            var curr: AccessibilityNodeInfo? = node
            while (curr != null) {
                if (curr.isClickable) {
                    return curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                curr = curr.parent
            }
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 4 && rect.height() > 4) {
                return tap(rect.centerX().toFloat(), rect.centerY().toFloat())
            }
        }
        return false
    }

    fun typeText(text: String): Boolean {
        if (!ensureSafe()) return false
        val root = rootInActiveWindow ?: return false
        val target = findEditableNode(root) ?: return false
        if (target.isPassword) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        fun walk(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isEditable && n.isVisibleToUser && !n.isPassword) return n
            for (i in 0 until n.childCount) {
                val res = walk(n.getChild(i))
                if (res != null) return res
            }
            return null
        }
        return walk(root)
    }

    fun globalNav(action: String): Boolean {
        return when (action.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "power_dialog" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            else -> false
        }
    }
}
