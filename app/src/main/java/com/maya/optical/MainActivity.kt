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

    private lateinit var webView: WebView
    private lateinit var executor: MayaActionExecutor
    private var screenVision: MayaScreenVision? = null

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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        executor = MayaActionExecutor(this)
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
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            addJavascriptInterface(MayaNativeBridge(), "MayaNative")
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }
            }
        }
        setContentView(webView)
        webView.loadUrl("file:///android_asset/maya/index.html")
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        listOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.READ_CONTACTS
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
                MayaOverlayService.start(this@MainActivity)
            } else {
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
    }
}