package com.maya.optical

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class MayaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: MayaAccessibilityService? = null
        @Volatile var activePackage: String = ""
        @Volatile var blockedActive: Boolean = false
        @Volatile var onUserPhysicalTouch: (() -> Unit)? = null
        @Volatile var recordingDemo: Boolean = false
        val demoSteps = mutableListOf<JSONObject>()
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
        try {
            val evType = event?.eventType ?: 0
            if (evType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
                onUserPhysicalTouch?.invoke()
            }
            if (recordingDemo && evType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                val src = event?.source
                val lbl = (src?.text?.toString() ?: src?.contentDescription?.toString() ?: "").trim()
                if (lbl.isNotEmpty() && !MayaBlocklist.isBlocked(event?.packageName?.toString())) {
                    demoSteps.add(JSONObject().put("action", "tap_text").put("arg", lbl.take(40)).put("wait_ms", 1000))
                }
            }
            val pkg = event?.packageName?.toString() ?: return
            if (pkg == packageName) return
            activePackage = pkg
            val nowBlocked = MayaBlocklist.isBlocked(pkg)
            if (nowBlocked != blockedActive) {
                blockedActive = nowBlocked
                MayaOverlayService.updateShield(this, nowBlocked)
                if (nowBlocked) MayaSfx.playShieldAlert()
            }
        } catch (_: Throwable) {}
    }

    override fun onInterrupt() {}

    fun ensureSafe(): Boolean = !MayaBlocklist.isBlocked(activePackage) && !blockedActive

    fun isHomeScreen(): Boolean {
        val p = activePackage.lowercase()
        return p.isEmpty() || p.contains("launcher") || p.contains("trebuchet") || p.contains("systemui")
    }

    /**
     * Returns all visible interactive window roots (multi-window, split-screen, popups, notification shade),
     * excluding Maya's own overlay so Maya sees every open window cleanly.
     */
    private fun getAllInteractiveRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val active = rootInActiveWindow
            if (active != null && active.packageName?.toString() != packageName) {
                roots.add(active)
            }
            for (w in windows.orEmpty()) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString().orEmpty()
                if (pkg == packageName || MayaBlocklist.isBlocked(pkg)) continue
                if (roots.none { it == r }) roots.add(r)
            }
        } catch (_: Throwable) {
            rootInActiveWindow?.let { if (roots.isEmpty()) roots.add(it) }
        }
        return roots
    }

    fun readScreenTree(maxNodes: Int = 95): JSONObject {
        val out = JSONObject()
        out.put("package", activePackage)
        if (!ensureSafe()) {
            out.put("blocked", true)
            out.put("reason", "Privacy Shield paused on banking/UPI/password app.")
            return out
        }
        val roots = getAllInteractiveRoots()
        if (roots.isEmpty()) return out.put("error", "No active window")
        val nodes = JSONArray()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || nodes.length() >= maxNodes) return
            val label = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val vid = node.viewIdResourceName?.substringAfterLast("/")?.trim().orEmpty()
            val interesting = node.isClickable || node.isEditable || node.isScrollable || label.isNotEmpty() || desc.isNotEmpty()
            if (interesting && node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 6 && rect.height() > 6) {
                    val o = JSONObject()
                    if (label.isNotEmpty()) o.put("text", label.take(70))
                    if (desc.isNotEmpty()) o.put("desc", desc.take(70))
                    if (vid.isNotEmpty()) o.put("id", vid.take(40))
                    o.put("cx", rect.centerX())
                    o.put("cy", rect.centerY())
                    if (node.isClickable) o.put("click", true)
                    if (node.isEditable) o.put("edit", true)
                    if (node.isScrollable) o.put("scroll", true)
                    nodes.put(o)
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        for (r in roots) walk(r)
        out.put("blocked", false)
        out.put("nodes", nodes)
        return out
    }

    fun tap(x: Float, y: Float, label: String = "TAP"): Boolean {
        if (!ensureSafe()) return false
        MayaOverlayService.setPassThroughTemporarily(420L)
        MayaOverlayService.showCursor(this, x, y, label)
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 55)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun longPress(x: Float, y: Float): Boolean {
        if (!ensureSafe()) return false
        MayaOverlayService.showCursor(this, x, y, "HOLD")
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 650)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun doubleTap(x: Float, y: Float, label: String = "2x TAP"): Boolean {
        if (!ensureSafe()) return false
        MayaOverlayService.setPassThroughTemporarily(480L)
        MayaOverlayService.showCursor(this, x, y, label)
        val p1 = Path().apply { moveTo(x, y) }
        val p2 = Path().apply { moveTo(x, y) }
        val s1 = GestureDescription.StrokeDescription(p1, 0, 50)
        val s2 = GestureDescription.StrokeDescription(p2, 110, 50)
        return dispatchGesture(GestureDescription.Builder().addStroke(s1).addStroke(s2).build(), null, null)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280, label: String = "SCROLL"): Boolean {
        if (!ensureSafe()) return false
        MayaOverlayService.setPassThroughTemporarily(durationMs + 240L)
        MayaOverlayService.showCursorSwipe(this, x1, y1, x2, y2, durationMs, label)
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun scroll(direction: String): Boolean {
        if (!ensureSafe()) return false
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.55f
        val dy = dm.heightPixels * 0.30f
        val dx = dm.widthPixels * 0.32f
        return when (direction.lowercase()) {
            "down", "next" -> swipe(cx, cy + dy * 0.6f, cx, cy - dy * 0.85f, 280, "SCROLL ↓")
            "up", "prev" -> swipe(cx, cy - dy * 0.6f, cx, cy + dy * 0.85f, 280, "SCROLL ↑")
            "left" -> swipe(cx + dx, cy, cx - dx, cy, 260, "SWIPE ←")
            "right" -> swipe(cx - dx, cy, cx + dx, cy, 260, "SWIPE →")
            else -> swipe(cx, cy + dy * 0.6f, cx, cy - dy * 0.85f, 280, "SCROLL ↓")
        }
    }

    fun doubleTapSeek(side: String): Boolean {
        val dm = resources.displayMetrics
        val isBack = side.lowercase().startsWith("b") || side.lowercase().startsWith("l")
        val x = if (isBack) dm.widthPixels * 0.22f else dm.widthPixels * 0.78f
        val y = dm.heightPixels * 0.28f
        return doubleTap(x, y, if (isBack) "-10s" else "+10s")
    }

    /**
     * Universal matcher: searches visible text, contentDescription (icon labels on IG/YT/OuterTune/WhatsApp/ColorOS),
     * AND viewIdResourceName — glides the color-synced PC cursor to the target and clicks it!
     */
    fun tapByText(query: String): Boolean {
        if (!ensureSafe() || query.isBlank()) return false
        val q = query.trim().lowercase()
        val roots = getAllInteractiveRoots()
        if (roots.isEmpty()) return false
        var clickableExact: AccessibilityNodeInfo? = null
        var exactNode: AccessibilityNodeInfo? = null
        var bestPartial: AccessibilityNodeInfo? = null
        var bestPartialLen = Int.MAX_VALUE

        fun search(n: AccessibilityNodeInfo?) {
            if (n == null || clickableExact != null) return
            if (n.isVisibleToUser) {
                val txt = n.text?.toString()?.trim()?.lowercase().orEmpty()
                val desc = n.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val vid = n.viewIdResourceName?.substringAfterLast("/")?.lowercase().orEmpty()
                if (txt == q || desc == q) {
                    if (n.isClickable) {
                        clickableExact = n
                        return
                    }
                    if (exactNode == null) exactNode = n
                } else if (
                    (txt.isNotEmpty() && txt.contains(q)) ||
                    (desc.isNotEmpty() && desc.contains(q)) ||
                    (vid.isNotEmpty() && vid.contains(q))
                ) {
                    val len = minOf(
                        if (txt.contains(q)) txt.length else 999,
                        if (desc.contains(q)) desc.length else 999,
                        if (vid.contains(q)) vid.length + 20 else 999
                    )
                    if (len < bestPartialLen) {
                        bestPartialLen = len
                        bestPartial = n
                    }
                }
            }
            for (i in 0 until n.childCount) search(n.getChild(i))
        }
        for (r in roots) { search(r); if (clickableExact != null) break }
        val hit = clickableExact ?: exactNode ?: bestPartial ?: return false
        return clickNodeWithCursor(hit, query.uppercase().take(12))
    }

    private fun clickNodeWithCursor(hit: AccessibilityNodeInfo, label: String): Boolean {
        val rect = Rect()
        hit.getBoundsInScreen(rect)
        if (rect.width() > 4 && rect.height() > 4) {
            MayaOverlayService.showCursor(this, rect.centerX().toFloat(), rect.centerY().toFloat(), label)
        }
        var curr: AccessibilityNodeInfo? = hit
        while (curr != null) {
            if (curr.isClickable) {
                if (curr.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            curr = curr.parent
        }
        return if (rect.width() > 4 && rect.height() > 4) {
            tap(rect.centerX().toFloat(), rect.centerY().toFloat(), label)
        } else false
    }

    /**
     * In-App First Search: Finds an active search input OR taps the in-app Search icon/bar,
     * waits for the input box, glides the cursor onto it, types query, and submits!
     * Never opens Chrome/Google.
     */
    fun searchInsideCurrentApp(query: String): Boolean {
        if (!ensureSafe() || query.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        var editable = findEditableNode(root)
        if (editable == null) {
            val searchHints = listOf(
                "search", "action_search", "menu_search", "search_button",
                "search_bar", "search_icon", "search_src_text", "find", "explore"
            )
            var tappedSearch = false
            for (hint in searchHints) {
                if (tapByText(hint)) {
                    tappedSearch = true
                    break
                }
            }
            if (!tappedSearch) return false
            // Poll briefly for the search EditText to appear
            for (attempt in 0 until 6) {
                try { Thread.sleep(220) } catch (_: Throwable) {}
                val freshRoot = rootInActiveWindow ?: continue
                editable = findEditableNode(freshRoot)
                if (editable != null) break
            }
        }
        if (editable == null) return false
        return typeIntoNode(editable, query, submit = true)
    }

    /**
     * Smart Ad-Free YouTube Video Picker:
     * Inspects Accessibility nodes, skips Sponsored / Ad / Install / Amazon Music cards,
     * and taps the first real video result matching the query (with gliding PC cursor!).
     */
    fun tapFirstRealYoutubeVideo(query: String): Boolean {
        if (!ensureSafe()) return false
        val root = rootInActiveWindow ?: return false
        val dm = resources.displayMetrics
        val minY = (dm.heightPixels * 0.16f).toInt()
        val maxY = (dm.heightPixels * 0.88f).toInt()
        val queryWords = query.lowercase().split(Regex("\\s+")).filter { it.length >= 3 }

        val adWords = listOf(
            "sponsored", "ad ·", "install", "visit advertiser", "download now",
            "shop now", "amazon music", "get it on google play", "open app", "sign up"
        )

        fun collectSubtreeText(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int = 0) {
            if (node == null || depth > 6 || sb.length > 700) return
            node.text?.toString()?.let { if (it.isNotBlank()) sb.append(it).append(" ") }
            node.contentDescription?.toString()?.let { if (it.isNotBlank()) sb.append(it).append(" ") }
            for (i in 0 until node.childCount) collectSubtreeText(node.getChild(i), sb, depth + 1)
        }

        fun hasAdAncestor(node: AccessibilityNodeInfo?): Boolean {
            var cur = node?.parent
            var hops = 0
            while (cur != null && hops < 3) {
                val psb = StringBuilder()
                collectSubtreeText(cur, psb, 3)
                val pblob = psb.toString().lowercase()
                if (adWords.any { pblob.contains(it) }) return true
                cur = cur.parent
                hops++
            }
            return false
        }

        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Int>>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isVisibleToUser && n.isClickable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.top >= minY && r.bottom <= maxY && r.width() > dm.widthPixels * 0.45f && r.height() > 110) {
                    val sb = StringBuilder()
                    collectSubtreeText(n, sb)
                    val blob = sb.toString().lowercase()
                    val isAd = adWords.any { blob.contains(it) } || hasAdAncestor(n)
                    if (!isAd && blob.length > 8) {
                        var score = 10
                        for (w in queryWords) {
                            if (blob.contains(w)) score += 45
                        }
                        if (blob.contains("minute") || blob.contains("second") || blob.contains("views") || blob.contains("crore") || blob.contains("lakh") || blob.contains("ago") || blob.contains("lyrics") || blob.contains("official")) {
                            score += 20
                        }
                        // Slight preference for real video cards lower than top banner slot
                        if (r.top > dm.heightPixels * 0.36f) score += 5
                        candidates.add(Pair(n, score))
                    }
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)

        val best = candidates.maxByOrNull { it.second }?.first
        return if (best != null) {
            clickNodeWithCursor(best, "PLAY")
        } else {
            // Safe lower fallback below typical top Sponsored ad slot
            tap(dm.widthPixels * 0.5f, dm.heightPixels * 0.56f, "PLAY")
        }
    }

    /**
     * In-App Settings First: Looks for Settings / More options / Menu inside the current app
     * before falling back to Android Phone Settings.
     */
    fun openInAppSettings(): Boolean {
        if (!ensureSafe() || isHomeScreen()) return false
        if (tapByText("Settings") || tapByText("Preferences")) return true
        val openedMenu = tapByText("More options") || tapByText("Menu") ||
            tapByText("Navigation drawer") || tapByText("Account") || tapByText("Profile")
        if (openedMenu) {
            try { Thread.sleep(550) } catch (_: Throwable) {}
            if (tapByText("Settings") || tapByText("Settings and privacy") || tapByText("Preferences")) {
                return true
            }
        }
        return false
    }

    /**
     * Play track/item directly if already visible on screen (e.g. paused "Safar" in OuterTune)
     * without launching Chrome or re-searching!
     */
    fun tapPlayOrTrackOnScreen(query: String): Boolean {
        if (!ensureSafe()) return false
        val q = query.trim()
        if (q.isNotEmpty() && tapByText(q)) {
            try { Thread.sleep(380) } catch (_: Throwable) {}
            tapByText("Play")
            return true
        }
        return tapByText("Play") || tapByText("Resume")
    }

    fun typeText(text: String, submit: Boolean = true): Boolean {
        if (!ensureSafe()) return false
        val root = rootInActiveWindow ?: return false
        val target = findEditableNode(root) ?: return false
        return typeIntoNode(target, text, submit)
    }

    private fun typeIntoNode(target: AccessibilityNodeInfo, text: String, submit: Boolean): Boolean {
        if (target.isPassword) return false
        val rect = Rect()
        target.getBoundsInScreen(rect)
        if (rect.width() > 4 && rect.height() > 4) {
            MayaOverlayService.showCursor(this, rect.centerX().toFloat(), rect.centerY().toFloat(), "TYPE")
        }
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var typed = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        try { Thread.sleep(140) } catch (_: Throwable) {}
        val curTxt = target.text?.toString().orEmpty()
        if (!typed || (text.length >= 2 && !curTxt.lowercase().contains(text.take(3).lowercase()))) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("MayaInput", text))
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val sel = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, curTxt.length)
                }
                if (curTxt.isNotEmpty()) target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
                typed = target.performAction(AccessibilityNodeInfo.ACTION_PASTE) || typed
            } catch (_: Throwable) {}
        }
        if (typed && submit) {
            try { Thread.sleep(200) } catch (_: Throwable) {}
            var sent = false
            // First try explicit Post/Send/Search button right next to EditText (Instagram blue arrow, WhatsApp Send!)
            val rootNow = rootInActiveWindow
            if (rootNow != null && rect.width() > 4) {
                var adjacentBtn: AccessibilityNodeInfo? = null
                fun findRightBtn(n: AccessibilityNodeInfo?) {
                    if (n == null || adjacentBtn != null) return
                    if (n.isVisibleToUser && n.isClickable && !n.isEditable) {
                        val nr = Rect()
                        n.getBoundsInScreen(nr)
                        val sameRow = kotlin.math.abs(nr.centerY() - rect.centerY()) < 110
                        val toRight = nr.centerX() > rect.right - 30
                        if (sameRow && toRight && nr.width() in 36..260 && nr.height() in 36..220) {
                            adjacentBtn = n
                            return
                        }
                    }
                    for (i in 0 until n.childCount) findRightBtn(n.getChild(i))
                }
                findRightBtn(rootNow)
                if (adjacentBtn != null) {
                    sent = clickNodeWithCursor(adjacentBtn!!, "POST")
                }
            }
            if (!sent) {
                sent = tapByText("Post comment") || tapByText("Post") || tapByText("Send") || tapByText("Search") || tapByText("Go")
            }
            if (!sent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }
        return typed
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable && !focused.isPassword) return focused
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

    fun clearNotifications(): Boolean {
        val keys = listOf(
            "Clear all", "Clear notifications", "Dismiss all", "Close all",
            "clear_all", "dismiss_view", "delete_all", "Clear"
        )
        for (k in keys) {
            if (tapByText(k)) return true
        }
        return false
    }

    fun openAndClearNotificationsNow(): Boolean {
        globalNav("notifications")
        try { Thread.sleep(780) } catch (_: Throwable) {}
        val cleared = clearNotifications()
        if (!cleared) {
            // ColorOS sometimes puts Clear all at the bottom of the notification list
            scroll("down")
            try { Thread.sleep(450) } catch (_: Throwable) {}
            return clearNotifications()
        }
        return true
    }

    fun closeRecentAppsNow(): Boolean {
        globalNav("recents")
        try { Thread.sleep(950) } catch (_: Throwable) {}
        val keys = listOf("Close all", "Clear all", "Close", "Dismiss all", "clear_all", "btn_clear", "delete_all")
        for (k in keys) {
            if (tapByText(k)) return true
        }
        return false
    }

    fun closeSystemPanel(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    fun copyVisibleText(fromHint: String = "", toHint: String = ""): JSONObject {
        if (!ensureSafe()) {
            return JSONObject().put("ok", false).put("blocked", true).put("error", "Blocked on banking/UPI/password app.")
        }
        val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "No active screen")
        val sb = StringBuilder()
        fun collect(n: AccessibilityNodeInfo?) {
            if (n == null || sb.length > 2500) return
            if (n.isVisibleToUser && !n.isPassword) {
                val t = n.text?.toString()?.trim().orEmpty()
                if (t.isNotEmpty() && !MayaBlocklist.isOtpOrSensitiveText(t)) {
                    sb.append(t).append("\n")
                }
            }
            for (i in 0 until n.childCount) collect(n.getChild(i))
        }
        collect(root)
        var full = sb.toString().trim()
        if (fromHint.isNotBlank()) {
            val sIdx = full.lowercase().indexOf(fromHint.lowercase())
            if (sIdx >= 0) full = full.substring(sIdx)
        }
        if (toHint.isNotBlank()) {
            val eIdx = full.lowercase().indexOf(toHint.lowercase())
            if (eIdx >= 0) full = full.substring(0, eIdx + toHint.length)
        }
        if (full.isBlank()) return JSONObject().put("ok", false).put("error", "No matching text found on screen.")
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Maya Copy", full))
        return JSONObject().put("ok", true).put("copied", full.take(500))
    }

    fun globalNav(action: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        return when (action.lowercase()) {
            "back" -> {
                MayaOverlayService.showCursorSwipe(this, w * 0.96f, h * 0.55f, w * 0.72f, h * 0.55f, 200L, "BACK")
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
            "home" -> {
                MayaOverlayService.showCursorSwipe(this, w * 0.50f, h * 0.96f, w * 0.50f, h * 0.76f, 220L, "HOME")
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            "recents" -> {
                MayaOverlayService.showCursorSwipe(this, w * 0.50f, h * 0.96f, w * 0.50f, h * 0.65f, 280L, "RECENTS")
                performGlobalAction(GLOBAL_ACTION_RECENTS)
            }
            "notifications" -> {
                // Visibly glide cursor to top edge and pull notification shade down!
                MayaOverlayService.showCursorSwipe(this, w * 0.50f, 24f, w * 0.50f, h * 0.48f, 340L, "NOTIFICATIONS")
                performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            }
            "quick_settings" -> {
                MayaOverlayService.showCursorSwipe(this, w * 0.80f, 24f, w * 0.80f, h * 0.52f, 340L, "QUICK")
                performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            }
            "close_panel" -> {
                MayaOverlayService.showCursorSwipe(this, w * 0.50f, h * 0.70f, w * 0.50f, h * 0.20f, 240L, "CLOSE")
                closeSystemPanel()
            }
            "split_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    @Suppress("DEPRECATION")
                    performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                } else false
            }
            "power_dialog" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            else -> false
        }
    }

    fun editFieldAction(op: String, newText: String = ""): JSONObject {
        if (!ensureSafe()) {
            return JSONObject().put("ok", false).put("blocked", true).put("error", "Paused on banking/UPI/password app.")
        }
        val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "No active screen")
        val target = findEditableNode(root) ?: return JSONObject().put("ok", false).put("error", "No editable text field focused.")
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val ok = when (op.lowercase().trim()) {
            "paste" -> target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            "cut" -> {
                val len = target.text?.length ?: 0
                if (len > 0) {
                    val sel = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                    }
                    target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
                }
                target.performAction(AccessibilityNodeInfo.ACTION_CUT)
            }
            "select_all" -> {
                val len = target.text?.length ?: 0
                val sel = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                }
                target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
            }
            "rewrite", "replace" -> {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
                }
                target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
            else -> false
        }
        return JSONObject().put("ok", ok).put("op", op)
    }

    fun captureVisibleDocumentText(): JSONObject {
        if (!ensureSafe()) {
            return JSONObject().put("ok", false).put("blocked", true).put("error", "Blocked on sensitive app.")
        }
        val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "No active window")
        val lines = LinkedHashSet<String>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || lines.size > 120) return
            if (n.isVisibleToUser && !n.isPassword) {
                val t = n.text?.toString()?.trim().orEmpty()
                if (t.length >= 2 && !MayaBlocklist.isOtpOrSensitiveText(t)) lines.add(t)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return JSONObject()
            .put("ok", true)
            .put("package", activePackage)
            .put("text", lines.joinToString("\n").take(4500))
    }

    fun getPasswordRects(): List<Rect> {
        val out = mutableListOf<Rect>()
        val root = rootInActiveWindow ?: return out
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isVisibleToUser && n.isPassword) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 6 && r.height() > 6) out.add(r)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return out
    }

    fun getScreenSignature(): String {
        val root = rootInActiveWindow ?: return "empty"
        val sb = StringBuilder(activePackage).append("|")
        var cnt = 0
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || cnt > 30) return
            val t = n.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty() && n.isVisibleToUser) {
                sb.append(t.take(18)).append(";")
                cnt++
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return sb.toString().hashCode().toString()
    }

    fun showNumberedBoxes(): JSONObject {
        if (!ensureSafe()) return JSONObject().put("ok", false).put("blocked", true)
        val root = rootInActiveWindow ?: return JSONObject().put("ok", false).put("error", "No active screen")
        val arr = JSONArray()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || arr.length() >= 25) return
            if (n.isVisibleToUser && (n.isClickable || n.isEditable)) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 16 && r.height() > 16) {
                    val idx = arr.length() + 1
                    val lbl = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim().take(30)
                    arr.put(JSONObject().put("n", idx).put("l", r.left).put("t", r.top).put("r", r.right).put("b", r.bottom).put("cx", r.centerX()).put("cy", r.centerY()).put("label", lbl))
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        MayaOverlayService.showBoxes(this, arr.toString())
        return JSONObject().put("ok", true).put("count", arr.length()).put("boxes", arr)
    }

    fun scrollToText(query: String, maxScrolls: Int = 18, tapWhenFound: Boolean = false): JSONObject {
        if (!ensureSafe()) return JSONObject().put("ok", false).put("blocked", true)
        val q = query.trim().lowercase()
        var lastSig = ""
        var stuck = 0
        for (attempt in 0 until maxScrolls.coerceIn(1, 22)) {
            val root = rootInActiveWindow
            var foundMatch = false
            fun checkNode(n: AccessibilityNodeInfo?) {
                if (n == null || foundMatch) return
                if (n.isVisibleToUser) {
                    val t = n.text?.toString()?.lowercase().orEmpty()
                    val d = n.contentDescription?.toString()?.lowercase().orEmpty()
                    if (t.contains(q) || d.contains(q)) {
                        foundMatch = true
                        return
                    }
                }
                for (i in 0 until n.childCount) checkNode(n.getChild(i))
            }
            checkNode(root)
            if (foundMatch) {
                val tapped = if (tapWhenFound) tapByText(query) else false
                return JSONObject().put("ok", true).put("found", true).put("scrolls", attempt).put("tapped", tapped)
            }
            val sig = getScreenSignature()
            if (sig.isNotEmpty() && sig == lastSig) {
                stuck++
                if (stuck >= 2) break
            } else {
                stuck = 0
            }
            lastSig = sig
            scroll("down")
            try { Thread.sleep(380) } catch (_: Throwable) {}
        }
        return JSONObject().put("ok", false).put("found", false)
    }

    fun dragAndDrop(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        if (!ensureSafe()) return false
        MayaOverlayService.showCursorSwipe(this, x1, y1, x2, y2, 520L, "DRAG")
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 520)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    fun pinchZoom(zoomIn: Boolean): Boolean {
        if (!ensureSafe()) return false
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.5f
        val near = dm.widthPixels * 0.12f
        val far = dm.widthPixels * 0.34f
        val p1 = Path().apply {
            if (zoomIn) { moveTo(cx - near, cy); lineTo(cx - far, cy) }
            else { moveTo(cx - far, cy); lineTo(cx - near, cy) }
        }
        val p2 = Path().apply {
            if (zoomIn) { moveTo(cx + near, cy); lineTo(cx + far, cy) }
            else { moveTo(cx + far, cy); lineTo(cx + near, cy) }
        }
        val s1 = GestureDescription.StrokeDescription(p1, 0, 320)
        val s2 = GestureDescription.StrokeDescription(p2, 0, 320)
        return dispatchGesture(GestureDescription.Builder().addStroke(s1).addStroke(s2).build(), null, null)
    }

    fun takeScreenshotNow(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else false
    }

    fun appendOrClearField(op: String, extra: String = ""): Boolean {
        if (!ensureSafe()) return false
        val root = rootInActiveWindow ?: return false
        val target = findEditableNode(root) ?: return false
        val existing = target.text?.toString().orEmpty()
        val nextText = if (op == "clear") "" else (existing + (if (existing.isNotEmpty() && !existing.endsWith(" ")) " " else "") + extra)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nextText) }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /**
     * Android 11+ Visual Vision Tap (Zero MediaProjection popup!):
     * Captures live screen pixels via AccessibilityService.takeScreenshot(), asks Gemini 2.5 Flash
     * (thinkingBudget=0) for the exact 0-1000 normalized center of targetDesc, glides cursor & taps it!
     * Solves Unity games (Free Fire MAX UPDATE button), Phone Manager, Uber, Rapido, and Instagram!
     */
    fun visionTap(targetDesc: String): JSONObject {
        if (!ensureSafe()) return JSONObject().put("ok", false).put("blocked", true)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return JSONObject().put("ok", false).put("error", "Vision tap requires Android 11+")
        }
        val apiKey = getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
            .getString("api_key", "")?.trim().orEmpty()
        if (apiKey.isBlank()) return JSONObject().put("ok", false).put("error", "Missing API key")

        val latch = java.util.concurrent.CountDownLatch(1)
        var capturedBmp: android.graphics.Bitmap? = null
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hw = android.graphics.Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer, screenshot.colorSpace
                            )
                            if (hw != null) {
                                capturedBmp = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                            }
                            screenshot.hardwareBuffer.close()
                        } catch (_: Throwable) {}
                        latch.countDown()
                    }
                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: Throwable) {}

        val bmp = capturedBmp ?: return JSONObject().put("ok", false).put("error", "Screen capture unavailable")
        return try {
            val scale = 540f / maxOf(bmp.width, bmp.height).coerceAtLeast(1)
            val sw = (bmp.width * scale).toInt().coerceAtLeast(120)
            val sh = (bmp.height * scale).toInt().coerceAtLeast(120)
            val small = android.graphics.Bitmap.createScaledBitmap(bmp, sw, sh, true)
            bmp.recycle()
            val baos = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, baos)
            small.recycle()
            val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)

            val prompt = "Find the exact center of the UI button or element matching: '" + targetDesc + "'. " +
                "Return ONLY compact JSON with 0-1000 normalized coordinates (x=0 left to 1000 right, y=0 top to 1000 bottom): " +
                "{\"found\":true,\"x\":500,\"y\":500} or {\"found\":false}."
            val body = JSONObject()
                .put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray()
                        .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", b64)))
                        .put(JSONObject().put("text", prompt))
                    )
                ))
                .put("generationConfig", JSONObject()
                    .put("maxOutputTokens", 48)
                    .put("temperature", 0.0)
                    .put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                )

            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=" +
                java.net.URLEncoder.encode(apiKey, "UTF-8")
            val reqBody = body.toString().toRequestBody("application/json".toMediaType())
            val req = okhttp3.Request.Builder().url(url).post(reqBody).build()
            val raw = client.newCall(req).execute().use { it.body?.string().orEmpty() }
            val m = Regex("\\{[^{}]*\"found\"[^{}]*\\}").find(raw)?.value
                ?: return JSONObject().put("ok", false).put("error", "Element not visually found")
            val parsed = JSONObject(m)
            if (!parsed.optBoolean("found", false)) {
                return JSONObject().put("ok", false).put("found", false)
            }
            val nx = parsed.optDouble("x", -1.0).coerceIn(0.0, 1000.0)
            val ny = parsed.optDouble("y", -1.0).coerceIn(0.0, 1000.0)
            val dm = resources.displayMetrics
            val px = ((nx / 1000.0) * dm.widthPixels).toFloat()
            val py = ((ny / 1000.0) * dm.heightPixels).toFloat()
            val tapped = tap(px, py, targetDesc.uppercase().take(12))
            JSONObject().put("ok", tapped).put("x", px.toInt()).put("y", py.toInt()).put("vision", true)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Vision tap failed")
        }
    }

    /**
     * Silent Android 11-17 Live Screen Frame Capture (Zero MediaProjection popup!).
     * Captures a 480px JPEG frame for continuous 1fps Skydive-style live vision streaming.
     * Automatically skips banking/UPI/password apps via ensureSafe().
     */
    fun captureLiveFrameBase64(): String? {
        if (!ensureSafe()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = java.util.concurrent.CountDownLatch(1)
        var capturedBmp: android.graphics.Bitmap? = null
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hw = android.graphics.Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer, screenshot.colorSpace
                            )
                            if (hw != null) {
                                capturedBmp = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                            }
                            screenshot.hardwareBuffer.close()
                        } catch (_: Throwable) {}
                        latch.countDown()
                    }
                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                }
            )
            latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {}

        val bmp = capturedBmp ?: return null
        return try {
            val scale = 480f / maxOf(bmp.width, bmp.height).coerceAtLeast(1)
            val sw = (bmp.width * scale).toInt().coerceAtLeast(120)
            val sh = (bmp.height * scale).toInt().coerceAtLeast(120)
            val small = android.graphics.Bitmap.createScaledBitmap(bmp, sw, sh, true)
            bmp.recycle()
            val baos = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 64, baos)
            small.recycle()
            android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
        } catch (_: Throwable) {
            try { bmp.recycle() } catch (_: Throwable) {}
            null
        }
    }

    /** Direct Skydive-style 0-1000 normalized visual coordinate actions */
    fun tapNormalized(nx: Float, ny: Float, label: String = "TAP"): Boolean {
        val dm = resources.displayMetrics
        val px = (nx.coerceIn(0f, 1000f) / 1000f) * dm.widthPixels
        val py = (ny.coerceIn(0f, 1000f) / 1000f) * dm.heightPixels
        return tap(px, py, label)
    }

    fun doubleTapNormalized(nx: Float, ny: Float, label: String = "2x TAP"): Boolean {
        val dm = resources.displayMetrics
        val px = (nx.coerceIn(0f, 1000f) / 1000f) * dm.widthPixels
        val py = (ny.coerceIn(0f, 1000f) / 1000f) * dm.heightPixels
        return doubleTap(px, py, label)
    }

    fun longPressNormalized(nx: Float, ny: Float): Boolean {
        val dm = resources.displayMetrics
        val px = (nx.coerceIn(0f, 1000f) / 1000f) * dm.widthPixels
        val py = (ny.coerceIn(0f, 1000f) / 1000f) * dm.heightPixels
        return longPress(px, py)
    }

    fun swipeNormalized(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300L): Boolean {
        val dm = resources.displayMetrics
        val px1 = (x1.coerceIn(0f, 1000f) / 1000f) * dm.widthPixels
        val py1 = (y1.coerceIn(0f, 1000f) / 1000f) * dm.heightPixels
        val px2 = (x2.coerceIn(0f, 1000f) / 1000f) * dm.widthPixels
        val py2 = (y2.coerceIn(0f, 1000f) / 1000f) * dm.heightPixels
        return swipe(px1, py1, px2, py2, durationMs, "SWIPE")
    }

    data class SoMBox(val id: Int, val cx: Float, val cy: Float, val label: String, val editable: Boolean)
    data class TaggedCapture(val jpegBase64: String, val legend: String, val boxes: Map<Int, SoMBox>)

    @Volatile var lastSoMBoxes: Map<Int, SoMBox> = emptyMap()

    /**
     * Invisible Set-of-Mark (SoM) Capture:
     * Captures live screen pixels and draws crisp numbered tags [1], [2], [3]... ONLY on the hidden JPEG
     * sent to Gemini 4 Hydrogen / 3.8 Flash (your actual phone screen stays 100% clean!).
     * Gives 0-pixel click error on YouTube Comments, Like, Uber, WhatsApp, Instagram, and Settings!
     */
    fun captureTaggedFrame(): TaggedCapture? {
        if (!ensureSafe()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        val dm = resources.displayMetrics
        val boxesList = mutableListOf<Pair<Rect, SoMBox>>()
        val roots = getAllInteractiveRoots()
        fun collectBoxes(n: AccessibilityNodeInfo?) {
            if (n == null || boxesList.size >= 45) return
            if (n.isVisibleToUser && (n.isClickable || n.isEditable)) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() in 22..(dm.widthPixels - 8) && r.height() in 22..(dm.heightPixels * 0.65f).toInt()) {
                    val lbl = (n.text?.toString()?.trim().orEmpty().ifEmpty {
                        n.contentDescription?.toString()?.trim().orEmpty()
                    }.ifEmpty {
                        n.viewIdResourceName?.substringAfterLast("/")?.trim().orEmpty()
                    }).take(32)
                    // Deduplicate overlapping centers
                    val dup = boxesList.any { (er, _) ->
                        kotlin.math.abs(er.centerX() - r.centerX()) < 26 && kotlin.math.abs(er.centerY() - r.centerY()) < 26
                    }
                    if (!dup) {
                        val id = boxesList.size + 1
                        boxesList.add(Pair(r, SoMBox(id, r.centerX().toFloat(), r.centerY().toFloat(), lbl, n.isEditable)))
                    }
                }
            }
            for (i in 0 until n.childCount) collectBoxes(n.getChild(i))
        }
        for (rt in roots) collectBoxes(rt)

        val latch = java.util.concurrent.CountDownLatch(1)
        var capturedBmp: android.graphics.Bitmap? = null
        try {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hw = android.graphics.Bitmap.wrapHardwareBuffer(
                                screenshot.hardwareBuffer, screenshot.colorSpace
                            )
                            if (hw != null) {
                                capturedBmp = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
                                hw.recycle()
                            }
                            screenshot.hardwareBuffer.close()
                        } catch (_: Throwable) {}
                        latch.countDown()
                    }
                    override fun onFailure(errorCode: Int) { latch.countDown() }
                }
            )
            latch.await(1800, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {}

        val bmp = capturedBmp ?: return null
        return try {
            val scale = 540f / maxOf(bmp.width, bmp.height).coerceAtLeast(1)
            val sw = (bmp.width * scale).toInt().coerceAtLeast(160)
            val sh = (bmp.height * scale).toInt().coerceAtLeast(160)
            val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, sw, sh, true)
            bmp.recycle()

            val canvas = android.graphics.Canvas(scaled)
            val sx = sw.toFloat() / dm.widthPixels.coerceAtLeast(1)
            val sy = sh.toFloat() / dm.heightPixels.coerceAtLeast(1)
            val boxPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(190, 255, 31, 61)
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 2f
            }
            val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(230, 220, 20, 50)
                style = android.graphics.Paint.Style.FILL
            }
            val txtPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = 15f
                isFakeBoldText = true
            }

            val boxMap = LinkedHashMap<Int, SoMBox>()
            val legendSb = StringBuilder()
            for ((r, box) in boxesList) {
                boxMap[box.id] = box
                val l = r.left * sx; val t = r.top * sy; val ri = r.right * sx; val b = r.bottom * sy
                canvas.drawRect(l, t, ri, b, boxPaint)
                val tag = box.id.toString()
                val tw = txtPaint.measureText(tag) + 8f
                val tl = l.coerceIn(0f, (sw - tw).coerceAtLeast(0f))
                val tt = t.coerceIn(0f, (sh - 20f).coerceAtLeast(0f))
                canvas.drawRoundRect(tl, tt, tl + tw, tt + 19f, 4f, 4f, bgPaint)
                canvas.drawText(tag, tl + 4f, tt + 14.5f, txtPaint)
                if (box.label.isNotEmpty() || box.editable) {
                    legendSb.append("[").append(box.id).append("]")
                    if (box.editable) legendSb.append("(input)")
                    legendSb.append(" ").append(box.label.ifEmpty { "field" }).append("; ")
                }
            }
            lastSoMBoxes = boxMap

            val baos = java.io.ByteArrayOutputStream()
            scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, baos)
            scaled.recycle()
            val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
            TaggedCapture(b64, legendSb.toString().take(1200), boxMap)
        } catch (_: Throwable) {
            try { bmp.recycle() } catch (_: Throwable) {}
            null
        }
    }

    /** Exact 0-pixel-error tap by Set-of-Mark box ID! */
    fun tapBoxId(id: Int): Boolean {
        val box = lastSoMBoxes[id] ?: return false
        return tap(box.cx, box.cy, box.label.uppercase().take(10).ifEmpty { "#$id" })
    }

    /**
     * Live Stroke-by-Stroke Drawing (Skydive "Draw elephant" style!):
     * Draws multi-point polyline strokes directly onto ANY open drawing canvas (Notes, Sketchbook, IbisPaint, Paint, Instagram)
     * using real Accessibility GestureDescription paths while the PC cursor traces every stroke live!
     */
    fun drawStrokePaths(strokes: List<List<Pair<Float, Float>>>): Boolean {
        if (!ensureSafe() || strokes.isEmpty()) return false
        val dm = resources.displayMetrics
        // Draw cleanly inside the central 72% portrait canvas area (avoiding top/bottom app toolbars!)
        val padX = dm.widthPixels * 0.14f
        val drawW = dm.widthPixels * 0.72f
        val padY = dm.heightPixels * 0.22f
        val drawH = dm.heightPixels * 0.52f

        for (pts in strokes) {
            if (pts.size < 2) continue
            val path = Path()
            val p0x = padX + (pts[0].first.coerceIn(0f, 1000f) / 1000f) * drawW
            val p0y = padY + (pts[0].second.coerceIn(0f, 1000f) / 1000f) * drawH
            path.moveTo(p0x, p0y)
            var lastX = p0x; var lastY = p0y
            for (k in 1 until pts.size) {
                val px = padX + (pts[k].first.coerceIn(0f, 1000f) / 1000f) * drawW
                val py = padY + (pts[k].second.coerceIn(0f, 1000f) / 1000f) * drawH
                path.lineTo(px, py)
                lastX = px; lastY = py
            }
            val dur = (pts.size * 55L).coerceIn(180L, 950L)
            MayaOverlayService.setPassThroughTemporarily(dur + 200L)
            MayaOverlayService.showCursorSwipe(this, p0x, p0y, lastX, lastY, dur, "DRAW")
            val stroke = GestureDescription.StrokeDescription(path, 0, dur)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
            try { Thread.sleep(dur + 110L) } catch (_: Throwable) {}
        }
        return true
    }
}
