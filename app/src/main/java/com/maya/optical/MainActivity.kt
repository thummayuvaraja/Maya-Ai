package com.maya.optical

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.media.projection.MediaProjectionManager
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.json.JSONArray
import android.provider.Settings
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    companion object {
        @Volatile var webLiveRunning: Boolean = false
    }

    private lateinit var webView: WebView
    private lateinit var executor: MayaActionExecutor
    private lateinit var actionBrain: MayaActionBrain
    private var screenVision: MayaScreenVision? = null
    private var wakeWord: MayaWakeWord? = null
    private var callGuard: MayaCallAudioGuard? = null
    private var wakeWordWantedAfterCall: Boolean = false
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var vaultMacros: MayaVaultAndMacros
    private lateinit var updater: MayaAutoUpdater
    private lateinit var nativeAudio: MayaAudioPlayer
    private var smartSensors: MayaSmartSensors? = null
    private val taskHandler = Handler(Looper.getMainLooper())
    @Volatile private var planGeneration: Int = 0
    @Volatile private var agentStepWaitMs: Long = 1050L
    @Volatile private var webLiveActive: Boolean = false

    private val screenCastLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            MayaOverlayService.start(this)
            screenVision?.start(res.resultCode, res.data!!)
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (tryInstantFloatingAssistWake(intent)) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        executor = MayaActionExecutor(this)
        actionBrain = MayaActionBrain(this)
        callGuard = MayaCallAudioGuard(
            this,
            onPauseNow = { reason ->
                runOnUiThread {
                    planGeneration++
                    taskHandler.removeCallbacksAndMessages(null)
                    if (wakeWord?.enabled == true) {
                        wakeWordWantedAfterCall = true
                        wakeWord?.setEnabled(false)
                    }
                    MayaOverlayService.setPausedState(this, true)
                    webView.evaluateJavascript("window.onNativeCallPause && window.onNativeCallPause('$reason');", null)
                }
            },
            onCallEndedRearm = {
                runOnUiThread {
                    if (wakeWordWantedAfterCall) {
                        wakeWordWantedAfterCall = false
                        wakeWord?.setEnabled(true)
                    }
                }
            }
        ).also { it.start() }
        MayaBlocklist.loadCustom(this)
        vaultMacros = MayaVaultAndMacros(this)
        // Physical Touch Override: auto-cancel queued agent taps the millisecond user touches screen!
        MayaAccessibilityService.onUserPhysicalTouch = {
            if (planGeneration > 0) {
                planGeneration++
                taskHandler.removeCallbacksAndMessages(null)
            }
        }
        // Clipboard Smart-Chip action handler
        MayaOverlayService.onSmartChipAction = { act, txt ->
            val safeAct = JSONObject.quote(act)
            val safeTxt = JSONObject.quote(txt.take(300))
            runOnUiThread {
                webView.evaluateJavascript("window.onNativeSmartChip && window.onNativeSmartChip($safeAct, $safeTxt);", null)
            }
        }
        // Quiet Clipboard Watcher for Smart-Chips (links / long notes, skips OTPs)
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.addPrimaryClipChangedListener {
                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
                if (clip.length >= 24 && !MayaBlocklist.isOtpOrSensitiveText(clip) && MayaOverlayService.isRunning) {
                    MayaOverlayService.showSmartChip(this, clip.take(40), clip)
                }
            }
        } catch (_: Throwable) {}
        updater = MayaAutoUpdater(this)
        nativeAudio = MayaAudioPlayer.shared.also { it.requestFocus(this) }
        smartSensors = MayaSmartSensors(
            this,
            onLowBattery = { pct ->
                runOnUiThread {
                    screenVision?.stop()
                    MayaOverlayService.stop(this)
                    webView.evaluateJavascript("window.onNativeLowBattery && window.onNativeLowBattery($pct);", null)
                }
            },
            onDoubleShake = {
                runOnUiThread {
                    planGeneration++
                    taskHandler.removeCallbacksAndMessages(null)
                    MayaSfx.playChime()
                    webView.evaluateJavascript("window.onNativeDoubleShake && window.onNativeDoubleShake();", null)
                }
            }
        ).also { it.start() }
        MayaOverlayService.onApprovalDecision = { reqId, approved ->
            runOnUiThread {
                webView.evaluateJavascript("window.onNativeApproval && window.onNativeApproval('$reqId', $approved);", null)
            }
        }
        wakeWord = MayaWakeWord(this) {
            runOnUiThread {
                MayaOverlayService.start(this)
                MayaOverlayService.setPausedState(this, false)
                webView.evaluateJavascript("window.onNativeWakeMaya && window.onNativeWakeMaya();", null)
            }
        }
        MayaOverlayService.onTogglePauseFromOverlay = { paused ->
            runOnUiThread {
                webView.evaluateJavascript("window.onNativePauseToggle && window.onNativePauseToggle($paused);", null)
            }
        }
        screenVision = MayaScreenVision(this) { b64 ->
            runOnUiThread {
                webView.evaluateJavascript("window.onNativeScreenFrame && window.onNativeScreenFrame('$b64');", null)
            }
        }

        requestRuntimePermissions()

        webView = WebView(this).apply {
            setBackgroundColor(0xFF000000.toInt())
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            addJavascriptInterface(MayaNativeBridge(), "MayaNative")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                    val u = request?.url?.toString().orEmpty()
                    // Lock WebView to local Maya assets so untrusted external webpages can NEVER access MayaNative bridge!
                    return !u.startsWith("file:///android_asset/maya/")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }
            }
        }
        setContentView(webView)
        webView.loadUrl("file:///android_asset/maya/index.html")
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Maya::LiveAudioLock")
        } catch (_: Throwable) {}
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        listOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE
        ).forEach {
            if (ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED) {
                needed.add(it)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) permLauncher.launch(needed.toTypedArray())
    }

    private fun tryInstantFloatingAssistWake(intent: Intent?): Boolean {
        if (intent?.action != Intent.ACTION_ASSIST) return false
        val hasKey = !getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
            .getString("api_key", "")?.trim().isNullOrBlank()
        if (hasKey && Settings.canDrawOverlays(this)) {
            MayaSfx.playChime()
            MayaOverlayService.userHidOverlay = false
            MayaOverlayService.setHiddenForAppForeground(this, false)
            MayaOverlayService.start(this)
            MayaOverlayService.setCursorVisible(this, true)
            MayaOverlayService.setPausedState(this, false)
            MayaLiveService.start(this, autoGreet = true)
            moveTaskToBack(true)
            return true
        }
        return false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (tryInstantFloatingAssistWake(intent)) return
        if (intent.action == Intent.ACTION_ASSIST || intent.getBooleanExtra("auto_listen", false)) {
            webView.evaluateJavascript("window.onNativeWakeMaya && window.onNativeWakeMaya();", null)
        }
    }

    override fun onResume() {
        super.onResume()
        // Never show double floating ring/cursor inside Maya app itself
        MayaOverlayService.setHiddenForAppForeground(this, true)
        val wasBgLive = MayaLiveService.isRunning
        if (wasBgLive) {
            MayaLiveService.stop(this)
        }
        // Auto-arm persistent silent "Hey Maya" Wake Word from foreground (default ON once mic granted)
        val prefs = getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
        val wakeWanted = prefs.getBoolean("wake_enabled", false)
        if (wakeWanted && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && !MayaWakeService.running) {
            MayaWakeService.start(this)
        }
        val savedHex = getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
            .getString("accent_hex", MayaOverlayService.currentAccentHex) ?: "#FF1F3D"
        if (this::webView.isInitialized) {
            webView.postDelayed({
                webView.evaluateJavascript("window.onNativeAccentSync && window.onNativeAccentSync('$savedHex');", null)
                if (wasBgLive) {
                    webView.evaluateJavascript("window.onNativeResumeFromBg && window.onNativeResumeFromBg();", null)
                }
            }, 250L)
        }
    }

    override fun onPause() {
        super.onPause()
        MayaOverlayService.setHiddenForAppForeground(this, false)
        val wasLive = webLiveActive || webLiveRunning
        // Immediately kill WebView live socket + flush WebView AudioTrack BEFORE background service starts!
        webLiveActive = false
        webLiveRunning = false
        if (this::nativeAudio.isInitialized) nativeAudio.stopAndFlush()
        if (this::webView.isInitialized) {
            try {
                webView.evaluateJavascript("window.onNativeHandoffToBg && window.onNativeHandoffToBg();", null)
            } catch (_: Throwable) {}
        }
        val hasKey = !getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
            .getString("api_key", "")?.trim().isNullOrBlank()
        if (wasLive && hasKey) {
            if (!MayaOverlayService.userHidOverlay && Settings.canDrawOverlays(this)) {
                MayaOverlayService.start(this)
            }
            // CRITICAL Android 14-17 fix: start microphone FGS IMMEDIATELY inside onPause() (0ms delay!)
            // so Android never blocks it with ForegroundServiceStartNotAllowedException!
            MayaLiveService.start(this, autoGreet = false)
        }
    }

    override fun onDestroy() {
        callGuard?.stop()
        smartSensors?.stop()
        if (this::nativeAudio.isInitialized) nativeAudio.release()
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    inner class MayaNativeBridge {

        @JavascriptInterface
        fun isAndroidApk(): Boolean = true

        @JavascriptInterface
        fun getCapabilitiesStatus(): String {
            return JSONObject()
                .put("accessibility", MayaAccessibilityService.instance != null)
                .put("overlay", Settings.canDrawOverlays(this@MainActivity))
                .put("blockedApp", MayaAccessibilityService.blockedActive)
                .put("activePkg", MayaAccessibilityService.activePackage)
                .toString()
        }

        @JavascriptInterface
        fun openApp(name: String): String {
            MayaSfx.playChime()
            return executor.openApp(name).toString()
        }

        @JavascriptInterface
        fun mediaControl(action: String): String {
            MayaSfx.playLock()
            return executor.mediaControl(action).toString()
        }

        @JavascriptInterface
        fun searchInApp(app: String, query: String): String {
            MayaSfx.playChime()
            return executor.searchInApp(app, query).toString()
        }

        @JavascriptInterface
        fun readScreen(): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            return svc.readScreenTree().toString()
        }

        @JavascriptInterface
        fun screenAction(type: String, textOrDir: String, x: Float, y: Float): String {
            if (type.equals("home", true)) {
                return try {
                    val home = Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(home)
                    JSONObject().put("ok", true).put("type", "home").toString()
                } catch (_: Throwable) {
                    val ok = MayaAccessibilityService.instance?.globalNav("home") ?: false
                    JSONObject().put("ok", ok).put("type", "home").toString()
                }
            }
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            if (!svc.ensureSafe()) {
                MayaSfx.playShieldAlert()
                return JSONObject().put("ok", false).put("blocked", true).put("error", "Paused on banking/UPI/password app.").toString()
            }
            val ok = when (type.lowercase()) {
                "tap" -> svc.tap(x, y)
                "double_tap" -> svc.doubleTap(x, y)
                "long_press" -> svc.longPress(x, y)
                "tap_text" -> svc.tapByText(textOrDir)
                "scroll" -> svc.scroll(textOrDir)
                "type" -> svc.typeText(textOrDir)
                "back", "home", "recents", "notifications", "quick_settings" -> svc.globalNav(type)
                else -> false
            }
            return JSONObject().put("ok", ok).put("type", type).toString()
        }

        @JavascriptInterface
        fun guideHighlight(x: Float, y: Float, radius: Float, label: String): String {
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                return JSONObject().put("ok", false).put("error", "Enable Display Over Other Apps permission.").toString()
            }
            MayaSfx.playChime()
            MayaOverlayService.showGuide(this@MainActivity, x, y, radius, label)
            return JSONObject().put("ok", true).toString()
        }

        @JavascriptInterface
        fun setDeviceControl(kind: String, value: String): String {
            return executor.setDeviceControl(kind, value).toString()
        }

        @JavascriptInterface
        fun runRoutine(name: String): String {
            return executor.runRoutine(name).toString()
        }

        @JavascriptInterface
        fun getRecentNotifications(): String {
            return MayaNotificationListener.getRecent(8).toString()
        }

        @JavascriptInterface
        fun setOverlayPill(show: Boolean): String {
            if (show) {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(i)
                    return JSONObject().put("ok", false).put("error", "Grant Display Over Other Apps permission.").toString()
                }
                MayaOverlayService.userHidOverlay = false
                MayaOverlayService.start(this@MainActivity)
                // Automatically go to Home Screen so "open floating window" works in 1 step!
                try {
                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Throwable) {}
            } else {
                MayaOverlayService.userHidOverlay = true
                MayaOverlayService.stop(this@MainActivity)
            }
            return JSONObject().put("ok", true).put("showing", show).toString()
        }

        @JavascriptInterface
        fun toggleScreenVision(enabled: Boolean): String {
            return if (enabled) {
                runOnUiThread {
                    val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    screenCastLauncher.launch(mgr.createScreenCaptureIntent())
                }
                JSONObject().put("ok", true).put("status", "Requesting live screen vision permission.").toString()
            } else {
                screenVision?.stop()
                JSONObject().put("ok", true).put("status", "Screen vision stopped.").toString()
            }
        }

        @JavascriptInterface
        fun socialAction(action: String, text: String): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            if (!svc.ensureSafe()) {
                return JSONObject().put("ok", false).put("blocked", true).put("error", "Paused on banking/UPI/password app.").toString()
            }
            val act = action.lowercase().trim()
            val ok = when (act) {
                "like" -> svc.tapByText("Like")
                "open_comments", "comments" -> svc.tapByText("Comment") || svc.tapByText("Comments")
                "comment" -> {
                    val opened = svc.tapByText("Add a comment") || svc.tapByText("Comment")
                    val typed = if (text.isNotBlank()) svc.typeText(text) else false
                    if (typed) svc.tapByText("Post") || svc.tapByText("Send") else opened
                }
                "share" -> svc.tapByText("Share") || svc.tapByText("Send")
                "subscribe", "follow" -> svc.tapByText("Subscribe") || svc.tapByText("Follow")
                "next_reel", "next" -> svc.scroll("down")
                else -> svc.tapByText(act)
            }
            return JSONObject().put("ok", ok).put("action", act).toString()
        }

        @JavascriptInterface
        fun getClipboard(): String {
            return try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
                if (MayaBlocklist.isOtpOrSensitiveText(clip)) {
                    JSONObject().put("ok", false).put("blocked", true).put("error", "OTP/sensitive clipboard blocked.").toString()
                } else {
                    JSONObject().put("ok", true).put("text", clip.take(800)).toString()
                }
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "Clipboard unavailable").toString()
            }
        }

        @JavascriptInterface
        fun updateFloatingSubtitle(text: String) {
            MayaOverlayService.updateSubtitle(this@MainActivity, text)
        }

        @JavascriptInterface
        fun setFloatingSubtitlesVisible(visible: Boolean): String {
            MayaOverlayService.setSubtitlesVisible(this@MainActivity, visible)
            return JSONObject().put("ok", true).put("visible", visible).toString()
        }

        @JavascriptInterface
        fun setOverlayColor(hex: String) {
            MayaOverlayService.setAccentColor(this@MainActivity, hex)
        }

        @JavascriptInterface
        fun setOverlayPaused(paused: Boolean) {
            MayaOverlayService.setPausedState(this@MainActivity, paused)
        }

        @JavascriptInterface
        fun clearNotifications(): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            return JSONObject().put("ok", svc.openAndClearNotificationsNow()).toString()
        }

        @JavascriptInterface
        fun closePanel(): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            return JSONObject().put("ok", svc.closeSystemPanel()).toString()
        }

        @JavascriptInterface
        fun copyScreenText(fromHint: String, toHint: String): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            return svc.copyVisibleText(fromHint, toHint).toString()
        }

        @JavascriptInterface
        fun toggleWakeWord(enabled: Boolean): String {
            getSharedPreferences("maya_prefs", Context.MODE_PRIVATE).edit().putBoolean("wake_enabled", enabled).apply()
            if (enabled) MayaWakeService.start(this@MainActivity) else MayaWakeService.stop(this@MainActivity)
            return JSONObject().put("ok", true).put("wakeWord", enabled).toString()
        }

        @JavascriptInterface
        fun setCursorVisible(visible: Boolean): String {
            MayaOverlayService.setCursorVisible(this@MainActivity, visible)
            return JSONObject().put("ok", true).put("cursorVisible", visible).toString()
        }

        @JavascriptInterface
        fun closeRecentApps(): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls.").toString()
            return JSONObject().put("ok", svc.closeRecentAppsNow()).toString()
        }

        @JavascriptInterface
        fun playYoutubeDirect(query: String): String {
            val res = executor.searchInApp("youtube", query)
            taskHandler.postDelayed({
                val svc = MayaAccessibilityService.instance ?: return@postDelayed
                // Smart ad-free picker: skips Sponsored / Amazon Music / Install ads and taps real video!
                svc.tapFirstRealYoutubeVideo(query)
            }, 2300L)
            return res.toString()
        }

        @JavascriptInterface
        fun tapPlayOrTrack(query: String): String {
            val ok = MayaAccessibilityService.instance?.tapPlayOrTrackOnScreen(query) ?: false
            return JSONObject().put("ok", ok).put("query", query).toString()
        }

        @JavascriptInterface
        fun syncLiveConfig(apiKey: String, voiceName: String, accentHex: String) {
            val ed = getSharedPreferences("maya_prefs", Context.MODE_PRIVATE).edit()
            if (apiKey.isNotBlank()) ed.putString("api_key", apiKey.trim())
            if (voiceName.isNotBlank()) ed.putString("voice_name", voiceName.trim())
            val c = accentHex.trim()
            if (c.startsWith("#") || c.equals("rainbow", true) || c.equals("multicolor", true)) {
                ed.putString("accent_hex", c)
                MayaOverlayService.setAccentColor(this@MainActivity, c)
            }
            ed.apply()
        }

        @JavascriptInterface
        fun syncWorkingLiveModel(modelName: String) {
            if (modelName.isNotBlank()) {
                getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
                    .edit().putString("live_model", modelName.trim()).apply()
            }
        }

        @JavascriptInterface
        fun setWebLiveActive(active: Boolean) {
            webLiveActive = active
            webLiveRunning = active
            MayaWakeService.setPausedForLive(active || MayaLiveService.isRunning)
        }

        @JavascriptInterface
        fun runSmartTask(goal: String): String = actionBrain.executeGoal(goal, 8).toString()

        @JavascriptInterface
        fun generateLiveStrokes(subject: String): String {
            val res = actionBrain.generateStrokePaths(subject)
                ?: return JSONObject().put("ok", false).put("error", "Could not generate strokes").toString()
            return JSONObject().put("ok", true).put("subject", subject).put("strokes", res.second).toString()
        }

        @JavascriptInterface
        fun drawLiveOnScreen(subject: String): String = actionBrain.drawLiveOnScreen(subject).toString()

        @JavascriptInterface
        fun sleepMaya(): String {
            webLiveActive = false
            webLiveRunning = false
            if (this@MainActivity::nativeAudio.isInitialized) nativeAudio.stopAndFlush()
            MayaOverlayService.userHidOverlay = true
            MayaOverlayService.stop(this@MainActivity)
            MayaLiveService.stop(this@MainActivity)
            MayaWakeService.setPausedForLive(false)
            return JSONObject().put("ok", true).put("sleeping", true).toString()
        }

        @JavascriptInterface
        fun editFieldAction(op: String, newText: String): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            return svc.editFieldAction(op, newText).toString()
        }

        @JavascriptInterface
        fun captureDocumentText(): String {
            val svc = MayaAccessibilityService.instance
                ?: return JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility settings.").toString()
            return svc.captureVisibleDocumentText().toString()
        }

        @JavascriptInterface
        fun lookupContact(query: String): String {
            return executor.lookupContact(query).toString()
        }

        @JavascriptInterface
        fun setBrightness(percent: Int): String {
            return executor.setBrightness(percent).toString()
        }

        @JavascriptInterface
        fun openIrRemote(): String {
            return executor.openIrRemote().toString()
        }

        @JavascriptInterface
        fun setReminder(title: String, hour: Int, minute: Int): String {
            return executor.setReminder(title, hour, minute).toString()
        }

        /**
         * Autonomous Multi-Step Command Queue:
         * Accepts a JSON array of steps (e.g. open_app -> wait -> tap_text -> type -> scroll -> read_screen)
         * and executes them sequentially with realistic 950ms UI settle pauses — zero user hand-holding!
         */
        @JavascriptInterface
        fun cancelTaskPlan(): String {
            planGeneration++
            taskHandler.removeCallbacksAndMessages(null)
            return JSONObject().put("ok", true).put("cancelled", true).toString()
        }

        @JavascriptInterface
        fun runTaskPlan(stepsJson: String): String {
            return try {
                val arr = JSONArray(stepsJson)
                val myGen = ++planGeneration
                taskHandler.removeCallbacksAndMessages(null)
                val maxSteps = minOf(arr.length(), 25)
                var delay = 0L
                var lastSig = ""
                var unchanged = 0
                for (i in 0 until maxSteps) {
                    val step = arr.getJSONObject(i)
                    val act = step.optString("action", "").lowercase()
                    val arg = step.optString("arg", "")
                    val waitMs = step.optLong("wait_ms", agentStepWaitMs).coerceIn(300L, 4000L)
                    taskHandler.postDelayed({
                        if (planGeneration != myGen) return@postDelayed
                        val svc = MayaAccessibilityService.instance
                        val sig = svc?.getScreenSignature() ?: ""
                        if (i > 1 && sig.isNotEmpty() && sig == lastSig) {
                            unchanged++
                            if (unchanged >= 4) {
                                planGeneration++
                                taskHandler.removeCallbacksAndMessages(null)
                                return@postDelayed
                            }
                        } else {
                            unchanged = 0
                        }
                        lastSig = sig
                        when (act) {
                            "open_app" -> executor.openApp(arg)
                            "search_in_app" -> executor.searchInApp(step.optString("app", "current"), arg)
                            "tap_text" -> svc?.tapByText(arg)
                            "type" -> svc?.typeText(arg, step.optBoolean("submit", true))
                            "scroll" -> svc?.scroll(arg.ifBlank { "down" })
                            "home" -> {
                                try {
                                    startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                } catch (_: Throwable) { svc?.globalNav("home") }
                            }
                            "back", "recents", "notifications", "quick_settings", "close_panel", "split_screen" -> svc?.globalNav(act)
                            "clear_notifications" -> svc?.openAndClearNotificationsNow()
                            "close_recent_apps" -> svc?.closeRecentAppsNow()
                            "scroll_to_text" -> svc?.scrollToText(arg, 18, false)
                            "media" -> executor.mediaControl(arg)
                            "open_ir" -> executor.openIrRemote()
                            "settings" -> executor.setDeviceControl("settings", arg)
                            "paste", "cut", "select_all", "rewrite" -> svc?.editFieldAction(act, arg)
                            "screenshot" -> svc?.takeScreenshotNow()
                            "vault_inject" -> {
                                val v = vaultMacros.getVaultValue(arg)
                                if (v != null) svc?.typeText(v, false)
                            }
                        }
                    }, delay)
                    delay += waitMs
                }
                JSONObject().put("ok", true).put("scheduledSteps", maxSteps).toString()
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "Invalid plan").toString()
            }
        }

        @JavascriptInterface fun showNumberedBoxes(): String =
            MayaAccessibilityService.instance?.showNumberedBoxes()?.toString()
                ?: JSONObject().put("ok", false).put("error", "Enable Maya Controls.").toString()

        @JavascriptInterface fun scrollToText(query: String): String =
            MayaAccessibilityService.instance?.scrollToText(query)?.toString()
                ?: JSONObject().put("ok", false).put("error", "Enable Maya Controls.").toString()

        @JavascriptInterface fun dragAndDrop(x1: Float, y1: Float, x2: Float, y2: Float): String =
            JSONObject().put("ok", MayaAccessibilityService.instance?.dragAndDrop(x1, y1, x2, y2) ?: false).toString()

        @JavascriptInterface fun pinchZoom(zoomIn: Boolean): String =
            JSONObject().put("ok", MayaAccessibilityService.instance?.pinchZoom(zoomIn) ?: false).toString()

        @JavascriptInterface fun takeScreenshot(): String =
            JSONObject().put("ok", MayaAccessibilityService.instance?.takeScreenshotNow() ?: false).toString()

        @JavascriptInterface fun appendOrClearField(op: String, text: String): String =
            JSONObject().put("ok", MayaAccessibilityService.instance?.appendOrClearField(op, text) ?: false).toString()

        @JavascriptInterface fun getDeviceInfo(): String = executor.getDeviceInfo().toString()
        @JavascriptInterface fun listInstalledApps(): String = executor.listInstalledApps().toString()
        @JavascriptInterface fun openAppInfo(name: String): String = executor.openAppInfo(name).toString()
        @JavascriptInterface fun exportMarkdown(filename: String, content: String): String = executor.exportMarkdown(filename, content).toString()

        @JavascriptInterface fun vaultSave(key: String, value: String): String = vaultMacros.saveVaultItem(key, value).toString()
        @JavascriptInterface fun vaultListKeys(): String = JSONObject().put("ok", true).put("keys", vaultMacros.listVaultKeys()).toString()
        @JavascriptInterface fun vaultInject(key: String): String {
            val v = vaultMacros.getVaultValue(key) ?: return JSONObject().put("ok", false).put("error", "Key not found in local vault.").toString()
            val ok = MayaAccessibilityService.instance?.typeText(v, false) ?: false
            return JSONObject().put("ok", ok).put("injectedKey", key).toString()
        }

        @JavascriptInterface fun macroSave(name: String, stepsJson: String): String = vaultMacros.saveMacro(name, stepsJson).toString()
        @JavascriptInterface fun macroList(): String = JSONObject().put("ok", true).put("macros", vaultMacros.listMacros()).toString()
        @JavascriptInterface fun macroReplay(name: String): String {
            val steps = vaultMacros.getMacro(name) ?: return JSONObject().put("ok", false).put("error", "Macro not found.").toString()
            return runTaskPlan(steps)
        }

        @JavascriptInterface fun requestApprovalCard(reqId: String, title: String, detail: String): String {
            MayaOverlayService.showApprovalCard(this@MainActivity, reqId, title, detail)
            return JSONObject().put("ok", true).put("reqId", reqId).toString()
        }

        @JavascriptInterface fun manageBlocklist(action: String, appHint: String): String {
            return when (action.lowercase()) {
                "add" -> JSONObject().put("ok", MayaBlocklist.addCustom(this@MainActivity, appHint)).put("blocked", MayaBlocklist.listCustom()).toString()
                "remove" -> JSONObject().put("ok", MayaBlocklist.removeCustom(this@MainActivity, appHint)).put("blocked", MayaBlocklist.listCustom()).toString()
                else -> JSONObject().put("ok", true).put("blocked", MayaBlocklist.listCustom()).toString()
            }
        }

        @JavascriptInterface fun callTermuxBridge(command: String): String = vaultMacros.callTermuxBridge(command).toString()

        @JavascriptInterface
        fun checkAppUpdate() {
            updater.checkForUpdate { res ->
                val safeJson = res.toString().replace("\\", "\\\\").replace("'", "\\'")
                runOnUiThread {
                    webView.evaluateJavascript("window.onNativeUpdateCheck && window.onNativeUpdateCheck('$safeJson');", null)
                }
            }
        }

        @JavascriptInterface
        fun downloadAndInstallUpdate(apkUrl: String) {
            updater.downloadAndInstall(
                apkUrl,
                onProgress = { pct ->
                    runOnUiThread {
                        webView.evaluateJavascript("window.onNativeUpdateProgress && window.onNativeUpdateProgress($pct);", null)
                    }
                },
                onError = { err ->
                    val safe = JSONObject.quote(err)
                    runOnUiThread {
                        webView.evaluateJavascript("window.onNativeUpdateError && window.onNativeUpdateError($safe);", null)
                    }
                }
            )
        }

        @JavascriptInterface
        fun setAgentSpeed(mode: String): String {
            agentStepWaitMs = when (mode.lowercase().trim()) {
                "turbo", "fast" -> 450L
                "deliberate", "slow", "safe" -> 2000L
                else -> 1050L
            }
            return JSONObject().put("ok", true).put("speed", mode).put("stepMs", agentStepWaitMs).toString()
        }

        @JavascriptInterface
        fun setHudState(stateName: String) {
            MayaOverlayService.setHudState(this@MainActivity, stateName)
        }

        @JavascriptInterface
        fun getPhoneHealth(): String = executor.getPhoneHealth().toString()

        @JavascriptInterface
        fun loadSkillPlaybook(name: String): String {
            val clean = name.lowercase().replace(Regex("[^a-z0-9_]"), "")
            val file = if (clean.endsWith(".md")) clean else "$clean.md"
            return try {
                val txt = assets.open("maya/skills/$file").bufferedReader().use { it.readText() }
                JSONObject().put("ok", true).put("skill", clean).put("playbook", txt).toString()
            } catch (_: Exception) {
                JSONObject().put("ok", false).put("available", JSONArray(listOf("coloros_settings", "youtube_best_pick", "study_exam", "creator_post"))).toString()
            }
        }

        @JavascriptInterface
        fun rememberUiLesson(appKey: String, lesson: String): String = vaultMacros.saveUiLesson(appKey, lesson).toString()

        @JavascriptInterface
        fun getUiLessons(appKey: String): String = vaultMacros.getUiLessons(appKey).toString()

        @JavascriptInterface
        fun setBridgeUrl(url: String): String = vaultMacros.setBridgeUrl(url).toString()

        @JavascriptInterface
        fun recordDemo(action: String, macroName: String): String {
            return when (action.lowercase().trim()) {
                "start" -> {
                    MayaAccessibilityService.demoSteps.clear()
                    MayaAccessibilityService.recordingDemo = true
                    JSONObject().put("ok", true).put("recording", true).toString()
                }
                "stop" -> {
                    MayaAccessibilityService.recordingDemo = false
                    val arr = JSONArray()
                    MayaAccessibilityService.demoSteps.forEach { arr.put(it) }
                    val saved = if (macroName.isNotBlank() && arr.length() > 0) {
                        vaultMacros.saveMacro(macroName, arr.toString()).optBoolean("ok")
                    } else false
                    JSONObject().put("ok", true).put("stepsRecorded", arr.length()).put("savedAs", macroName).put("saved", saved).toString()
                }
                else -> JSONObject().put("ok", false).toString()
            }
        }

        @JavascriptInterface
        fun exportAllNativeData(): String = vaultMacros.exportAllJson().toString()

        @JavascriptInterface
        fun importAllNativeData(json: String): String = vaultMacros.importAllJson(json).toString()

        @JavascriptInterface
        fun playPcm24k(b64: String) {
            if (MayaLiveService.isRunning) return
            nativeAudio.enqueueBase64Pcm(b64)
        }

        @JavascriptInterface
        fun stopPcmAudio() {
            nativeAudio.stopAndFlush()
        }
    }
}