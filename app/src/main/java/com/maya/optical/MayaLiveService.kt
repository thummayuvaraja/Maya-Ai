package com.maya.optical

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v3.2 Unified Native Kotlin Background Gemini Live Engine:
 * - Single-voice guarantee (auto-pauses MayaWakeService, blocks WebView duplicate audio)
 * - Clean "Close Maya" sleep_maya tool (closes ring + cursor + service, re-arms silent wake word)
 * - On-demand Reel/YouTube audio listening via listen_media_audio (switches MIC without AEC)
 * - Full multi-task chaining (run_task_plan), ColorOS recents/notifications clearing, 18-scroll scroll_to_text
 */
class MayaLiveService : Service() {

    companion object {
        const val ACTION_START = "com.maya.optical.LIVE_START"
        const val ACTION_STOP = "com.maya.optical.LIVE_STOP"
        const val ACTION_PAUSE = "com.maya.optical.LIVE_PAUSE"
        private const val CH_ID = "maya_live_bg_ch"

        @Volatile var isRunning: Boolean = false
        @Volatile var isPaused: Boolean = false
        @Volatile private var activeInstance: MayaLiveService? = null

        private val MODEL_CANDIDATES = listOf(
            "models/gemini-2.5-flash-native-audio-preview-12-2025",
            "models/gemini-live-1",
            "models/gemini-4-live"
        )

        fun start(ctx: Context, autoGreet: Boolean = false): Boolean {
            return try {
                val i = Intent(ctx, MayaLiveService::class.java)
                    .setAction(ACTION_START)
                    .putExtra("auto_greet", autoGreet)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun stop(ctx: Context) {
            val inst = activeInstance
            if (inst != null) {
                inst.mainHandler.post { inst.stopSelf() }
            } else if (isRunning) {
                try { ctx.stopService(Intent(ctx, MayaLiveService::class.java)) } catch (_: Throwable) {}
            }
        }

        fun updatePaused(paused: Boolean) {
            isPaused = paused
            if (paused) activeInstance?.audioPlayer?.stopAndFlush()
        }
    }

    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private var ws: WebSocket? = null
    private var audioPlayer: MayaAudioPlayer? = null
    private lateinit var executor: MayaActionExecutor
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val toolPool = Executors.newSingleThreadExecutor()
    private val micRunning = AtomicBoolean(false)
    private var micThread: Thread? = null
    @Volatile private var activeRecord: AudioRecord? = null
    @Volatile private var rawMediaListenMode = false
    private var modelIdx = 0
    private var setupComplete = false
    private var wantAutoGreet = false
    private var currentSubtitle = StringBuilder()
    private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        isPaused = false
        activeInstance = this
        // Pause wake-word SpeechRecognizer so there are ZERO beeps and ZERO mic clashes!
        MayaWakeService.setPausedForLive(true)
        executor = MayaActionExecutor(this)
        audioPlayer = MayaAudioPlayer.shared.also { it.requestFocus(this) }
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            if (am.mode != android.media.AudioManager.MODE_NORMAL) am.mode = android.media.AudioManager.MODE_NORMAL
        } catch (_: Throwable) {}
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Maya::NativeLiveLock").apply {
                acquire(30 * 60 * 1000L)
            }
        } catch (_: Throwable) {}
        ensureChannel()
        startForeground(108, buildNotif())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                MayaOverlayService.userHidOverlay = true
                MayaOverlayService.stop(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isPaused = intent.getBooleanExtra("paused", false)
                if (isPaused) audioPlayer?.stopAndFlush()
                return START_STICKY
            }
            else -> {
                wantAutoGreet = intent?.getBooleanExtra("auto_greet", false) ?: false
                if (!MayaOverlayService.appInForeground && !MayaOverlayService.userHidOverlay) {
                    MayaOverlayService.start(this)
                    MayaOverlayService.setPausedState(this, false)
                }
                if (ws == null) {
                    modelIdx = 0
                    connectWebSocket()
                } else if (wantAutoGreet && setupComplete) {
                    sendGreetingTrigger()
                }
            }
        }
        return START_STICKY
    }

    private fun getSavedApiKey(): String =
        getSharedPreferences("maya_prefs", Context.MODE_PRIVATE).getString("api_key", "")?.trim().orEmpty()

    private fun getSavedVoice(): String =
        getSharedPreferences("maya_prefs", Context.MODE_PRIVATE).getString("voice_name", "Aoede")?.trim().orEmpty()
            .ifBlank { "Aoede" }

    private fun connectWebSocket() {
        if (destroyed) return
        val apiKey = getSavedApiKey()
        if (apiKey.isBlank()) {
            MayaOverlayService.updateSubtitle(this, "Open Maya once to save your API key.")
            stopSelf()
            return
        }
        val savedModel = getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
            .getString("live_model", "")?.trim().orEmpty()
        val orderedModels = buildList {
            if (savedModel.isNotBlank()) add(savedModel)
            for (m in MODEL_CANDIDATES) if (!contains(m)) add(m)
        }
        val model = orderedModels[modelIdx % orderedModels.size]
        val encKey = URLEncoder.encode(apiKey, "UTF-8")
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$encKey"

        setupComplete = false
        MayaOverlayService.setHudState(this, "think")

        val req = Request.Builder().url(url).build()
        ws = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sendSetupPayload(webSocket, model, getSavedVoice())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerJson(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerJson(bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                ws = null
                stopMicCapture()
                if (!destroyed) {
                    modelIdx = (modelIdx + 1) % MODEL_CANDIDATES.size
                    mainHandler.postDelayed({ if (!destroyed) connectWebSocket() }, 1400L)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                ws = null
                stopMicCapture()
                if (!destroyed) {
                    if (!setupComplete) modelIdx = (modelIdx + 1) % MODEL_CANDIDATES.size
                    mainHandler.postDelayed({ if (!destroyed) connectWebSocket() }, 900L)
                }
            }
        })
    }

    private fun sendSetupPayload(webSocket: WebSocket, model: String, voiceName: String) {
        val sysPrompt = """
You are Maya, the user's fast, warm, sharp Indian best-friend voice assistant running hands-free on their OPPO K14 Plus (Android 17, ColorOS 17).
STYLE:
- Natural, expressive young Indian female voice (fluent in English, Telugu, Hindi, Hinglish). Keep replies ultra-crisp (1-2 short sentences, under ~22 words).
- Act FAST with tools. NEVER tell the user to tap anything manually.
CRITICAL ZERO-LIE & HANDS-FREE RULES:
1. ZERO-LIE RULE: NEVER claim an action succeeded unless the tool returned ok=true! If a tool returns ok=false, call read_screen and try tapping the real button, or honestly tell the user what stopped it.
2. SLEEP / CLOSE MAYA: If the user says "close Maya", "stop Maya", "go to sleep", or "bye Maya", immediately call `sleep_maya`!
3. MULTI-TASK CHAINING: If the user asks for 2+ things in one sentence (e.g. "go home, close recent apps, AND clear notifications"), call `run_task_plan` with ALL steps in order so every single task completes!
4. LISTEN TO REELS / YOUTUBE AUDIO: If the user asks "can you listen to this reel / video / song and explain?", NEVER say "I can't hear external audio"! Immediately call `listen_media_audio(seconds="10")`, stay quiet while listening, then explain what you heard!
5. IN-APP FIRST PRIORITY: NEVER open Chrome/Google unless asked for Google/Chrome/web. Use `play_youtube` for YouTube (skips Sponsored ads), `tap_play_or_track` / `search_in_app` inside OuterTune/WhatsApp/Instagram/Notes, and `device_control(kind="settings", value="in_app")` for in-app settings.
6. DEEP SCROLL: When the user says "scroll until you find X" (like finding Maya in Widgets or a video/document), call `scroll_to_text(query="X", max_scrolls="18", tap_when_found="false")` so it keeps scrolling until found!
7. COLOR SYNC: When asked to change color, call `change_theme_color` so both the Optical Ring and PC cursor change immediately.
8. SEE BEFORE ACTING (NEVER GUESS BLINDLY): Whenever you are inside an app (WhatsApp, Instagram, Uber, Rapido, Blinkit, Notes, Settings, etc.) and aren't 100% sure of the exact button text, ALWAYS call `read_screen` FIRST to inspect the real visible buttons and coordinates, then tap/type accurately!
        """.trimIndent()

        val decls = JSONArray()
            .put(fnDecl("open_app", "Open any primary installed app (Instagram, WhatsApp, YouTube, OuterTune, Notepad/Notes, Uber, Rapido, Blinkit).", mapOf("app_name" to "App name")))
            .put(fnDecl("play_youtube", "Search YouTube and automatically tap the first REAL video matching the query (skipping Sponsored/Amazon Music ads).", mapOf("query" to "Song or video query")))
            .put(fnDecl("search_in_app", "Search directly INSIDE a named app or 'current' app. Never opens Chrome unless app is google/chrome.", mapOf("app" to "App name or 'current'", "query" to "Search text")))
            .put(fnDecl("tap_play_or_track", "Tap a track name or Play/Resume button already visible on screen.", mapOf("query" to "Track name or empty for Play")))
            .put(fnDecl("read_screen", "Read visible clickable buttons, text, and inputs on the current screen.", emptyMap()))
            .put(fnDecl("screen_action", "Perform a screen action with the visible cursor: tap_text, type, double_tap, long_press, scroll, back, home, recents, notifications, quick_settings, close_panel, split_screen, tap.", mapOf("type" to "Action type", "text_or_dir" to "Button text, text to type, or scroll direction (down/up/left/right)", "x" to "Optional x", "y" to "Optional y")))
            .put(fnDecl("run_task_plan", "Execute multiple sequential actions in one chain (e.g. home -> close_recent_apps -> clear_notifications, or open_app -> tap_text -> type). steps_json is a JSON array of {action, arg, app, wait_ms}.", mapOf("steps_json" to "JSON array of step objects")))
            .put(fnDecl("close_recent_apps", "Open Recents and tap Close / Clear all to actually clear recent apps.", emptyMap()))
            .put(fnDecl("clear_notifications", "Pull down the notification shade and tap Clear all.", emptyMap()))
            .put(fnDecl("scroll_to_text", "Keep scrolling down (up to 18 times) until target text/widget/item appears on screen.", mapOf("query" to "Text to find", "max_scrolls" to "Max scrolls (default 18)", "tap_when_found" to "true or false")))
            .put(fnDecl("listen_media_audio", "Temporarily listen to the phone speaker audio (Instagram Reel, YouTube video, song) for N seconds so you can understand and explain it.", mapOf("seconds" to "Seconds to listen (e.g. 10)")))
            .put(fnDecl("sleep_maya", "Close Maya floating ring + cursor and go to sleep until woken again with 'Hey Maya'.", emptyMap()))
            .put(fnDecl("media_control", "Control music/video playback: play, pause, next, previous, forward, rewind.", mapOf("action" to "play, pause, next, previous, forward, rewind")))
            .put(fnDecl("device_control", "Control flashlight, volume, alarm, timer, or settings (value='in_app' for current app settings, or wifi/bluetooth/battery/phone for system).", mapOf("kind" to "flashlight, volume, alarm, timer, settings", "value" to "Control value")))
            .put(fnDecl("social_action", "Like, comment, share, subscribe, follow, or next_reel on YouTube/Instagram.", mapOf("action" to "like, comments, comment, share, follow, next_reel", "text" to "Optional comment text")))
            .put(fnDecl("change_theme_color", "Change Maya's floating Optical Ring and PC cursor color instantly.", mapOf("hex" to "Color name or hex: red, black, multicolor/rainbow, purple, silver, gold, cyan, blue, green, pink, orange, white, or #RRGGBB")))
            .put(fnDecl("set_cursor_visible", "Show or hide the floating PC arrow cursor.", mapOf("visible" to "true or false")))
            .put(fnDecl("get_notifications", "Read recent non-OTP notifications.", emptyMap()))
            .put(fnDecl("copy_screen_text", "Copy visible text from the current screen to clipboard.", mapOf("from_hint" to "Optional start word", "to_hint" to "Optional end word")))
            .put(fnDecl("edit_field", "Paste, cut, select_all, or rewrite text inside the focused input box.", mapOf("op" to "paste, cut, select_all, rewrite", "new_text" to "Replacement text for rewrite")))
            .put(fnDecl("set_brightness", "Set screen brightness percentage (5-100).", mapOf("percent" to "Number 5 to 100")))
            .put(fnDecl("set_reminder", "Set a reminder or alarm.", mapOf("title" to "Reminder title", "hour" to "Hour 0-23", "minute" to "Minute 0-59")))
            .put(fnDecl("get_phone_health", "Check battery, storage, RAM, and temperature.", emptyMap()))
            .put(fnDecl("list_installed_apps", "List installed apps on the phone.", emptyMap()))
            .put(fnDecl("lookup_contact", "Look up a contact's name and phone number from Contacts.", mapOf("name" to "Contact name")))
            .put(fnDecl("take_screenshot", "Take a screenshot of the current screen.", emptyMap()))
            .put(fnDecl("pinch_zoom", "Pinch zoom in or out on maps, photos, or documents.", mapOf("zoom_in" to "true to zoom in, false to zoom out")))
            .put(fnDecl("drag_and_drop", "Drag from (x1,y1) to (x2,y2) on screen (e.g. moving widgets or sliders).", mapOf("x1" to "Start X", "y1" to "Start Y", "x2" to "End X", "y2" to "End Y")))
            .put(fnDecl("vision_tap", "Visually see the screen pixels and tap ANY button/icon even inside Unity games (Free Fire MAX), custom apps, or when tap_text fails.", mapOf("target" to "Visual description or text of the button to tap, e.g. yellow UPDATE button, Turn on button, Follow button")))
            .put(fnDecl("uninstall_app", "Open the system uninstall dialog for an app (e.g. old Maya app).", mapOf("app_name" to "App name to uninstall")))

        val setup = JSONObject().put(
            "setup", JSONObject()
                .put("model", model)
                .put(
                    "generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put(
                            "speechConfig", JSONObject().put(
                                "voiceConfig", JSONObject().put(
                                    "prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName)
                                )
                            )
                        )
                )
                .put("outputAudioTranscription", JSONObject())
                .put("inputAudioTranscription", JSONObject())
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
                .put(
                    "systemInstruction", JSONObject().put(
                        "parts", JSONArray().put(JSONObject().put("text", sysPrompt))
                    )
                )
        )
        webSocket.send(setup.toString())
    }

    private fun fnDecl(name: String, desc: String, props: Map<String, String>): JSONObject {
        val obj = JSONObject().put("name", name).put("description", desc)
        if (props.isNotEmpty()) {
            val pObj = JSONObject()
            for ((k, v) in props) {
                pObj.put(k, JSONObject().put("type", "STRING").put("description", v))
            }
            obj.put("parameters", JSONObject().put("type", "OBJECT").put("properties", pObj))
        }
        return obj
    }

    private fun sendGreetingTrigger() {
        val msg = JSONObject().put(
            "clientContent", JSONObject()
                .put(
                    "turns", JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", "Hey Maya")))
                    )
                )
                .put("turnComplete", true)
        )
        ws?.send(msg.toString())
    }

    private fun handleServerJson(raw: String) {
        try {
            val obj = JSONObject(raw)
            if (obj.has("goAway")) {
                try { ws?.close(1001, "GoAway reconnect") } catch (_: Throwable) {}
                return
            }
            if (obj.has("setupComplete")) {
                setupComplete = true
                MayaOverlayService.setHudState(this, "listen")
                // Slight 240ms settle after startForeground so WebView mic is 100% released -> ZERO mic conflict!
                mainHandler.postDelayed({ if (!destroyed) startMicCapture() }, 240L)
                if (wantAutoGreet) {
                    wantAutoGreet = false
                    sendGreetingTrigger()
                }
                return
            }

            val sc = obj.optJSONObject("serverContent")
            if (sc != null) {
                if (sc.optBoolean("interrupted", false)) {
                    audioPlayer?.stopAndFlush()
                    currentSubtitle.setLength(0)
                }
                val outTr = sc.optJSONObject("outputTranscription")?.optString("text", "").orEmpty()
                if (outTr.isNotEmpty()) {
                    currentSubtitle.append(outTr)
                    val full = currentSubtitle.toString().trim()
                    // Keep last ~140 chars on a clean word boundary so text never cuts mid-word!
                    val cleanSub = if (full.length > 140) {
                        val tail = full.takeLast(140)
                        val sp = tail.indexOf(' ')
                        if (sp in 1..20) tail.substring(sp + 1) else tail
                    } else full
                    MayaOverlayService.updateSubtitle(this, cleanSub)
                }
                val mt = sc.optJSONObject("modelTurn")
                val parts = mt?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val p = parts.getJSONObject(i)
                        val inline = p.optJSONObject("inlineData")
                        val mime = inline?.optString("mimeType", "").orEmpty()
                        val data = inline?.optString("data", "").orEmpty()
                        if (mime.lowercase().contains("audio") && data.isNotEmpty()) {
                            audioPlayer?.requestFocus(this)
                            audioPlayer?.enqueueBase64Pcm(data)
                        }
                    }
                }
                if (sc.optBoolean("turnComplete", false)) {
                    MayaOverlayService.setHudState(this, "listen")
                    mainHandler.postDelayed({ currentSubtitle.setLength(0) }, 2600L)
                }
            }

            val tc = obj.optJSONObject("toolCall")
            val calls = tc?.optJSONArray("functionCalls")
            if (calls != null && calls.length() > 0) {
                MayaOverlayService.setHudState(this, "act")
                toolPool.execute { executeToolCalls(calls) }
            }
        } catch (_: Throwable) {}
    }

    private fun executeToolCalls(calls: JSONArray) {
        val responses = JSONArray()
        var shouldSleepAfter = false
        for (i in 0 until calls.length()) {
            val fc = calls.getJSONObject(i)
            val id = fc.optString("id", "call_$i")
            val name = fc.optString("name", "")
            val args = fc.optJSONObject("args") ?: JSONObject()
            if (name == "sleep_maya") shouldSleepAfter = true
            val result = runSingleTool(name, args)
            responses.put(
                JSONObject()
                    .put("id", id)
                    .put("name", name)
                    .put("response", JSONObject().put("result", result))
            )
        }
        val payload = JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses))
        ws?.send(payload.toString())
        MayaOverlayService.setHudState(this, "listen")
        if (shouldSleepAfter) {
            mainHandler.postDelayed({
                MayaOverlayService.userHidOverlay = true
                MayaOverlayService.stop(this)
                stopSelf()
            }, 1800L)
        }
    }

    private fun runSingleTool(name: String, args: JSONObject): JSONObject {
        val svc = MayaAccessibilityService.instance
        return try {
            when (name) {
                "sleep_maya" -> {
                    MayaOverlayService.updateSubtitle(this, "Going to sleep — say 'Hey Maya' anytime.")
                    JSONObject().put("ok", true).put("sleeping", true)
                }
                "listen_media_audio" -> {
                    val secs = (args.optString("seconds", "9").toIntOrNull() ?: 9).coerceIn(4, 15)
                    MayaOverlayService.updateSubtitle(this, "Listening to phone audio (${secs}s)...")
                    audioPlayer?.stopAndFlush()
                    rawMediaListenMode = true
                    stopMicCapture()
                    startMicCapture()
                    try { Thread.sleep(secs * 1000L) } catch (_: Throwable) {}
                    rawMediaListenMode = false
                    stopMicCapture()
                    startMicCapture()
                    JSONObject().put("ok", true).put("listenedSeconds", secs).put("note", "Captured live speaker audio. Explain what you heard.")
                }
                "open_app" -> {
                    MayaSfx.playChime()
                    executor.openApp(args.optString("app_name", ""))
                }
                "play_youtube" -> {
                    val q = args.optString("query", "")
                    val res = executor.searchInApp("youtube", q)
                    var tapped = false
                    try { Thread.sleep(1400) } catch (_: Throwable) {}
                    for (attempt in 0 until 3) {
                        tapped = MayaAccessibilityService.instance?.tapFirstRealYoutubeVideo(q) ?: false
                        if (tapped) break
                        try { Thread.sleep(650) } catch (_: Throwable) {}
                    }
                    res.put("ok", tapped).put("playedRealVideo", tapped)
                }
                "search_in_app" -> {
                    MayaSfx.playChime()
                    executor.searchInApp(args.optString("app", "current"), args.optString("query", ""))
                }
                "tap_play_or_track" -> {
                    val ok = svc?.tapPlayOrTrackOnScreen(args.optString("query", "")) ?: false
                    JSONObject().put("ok", ok)
                }
                "read_screen" -> svc?.readScreenTree() ?: JSONObject().put("ok", false).put("error", "Enable Maya Controls.")
                "close_recent_apps" -> {
                    val ok = svc?.closeRecentAppsNow() ?: false
                    JSONObject().put("ok", ok).put("action", "close_recent_apps")
                }
                "clear_notifications" -> {
                    val ok = svc?.openAndClearNotificationsNow() ?: false
                    JSONObject().put("ok", ok).put("action", "clear_notifications")
                }
                "scroll_to_text" -> {
                    val q = args.optString("query", "")
                    val maxS = args.optString("max_scrolls", "18").toIntOrNull() ?: 18
                    val tapIt = args.optString("tap_when_found", "false").lowercase() == "true"
                    svc?.scrollToText(q, maxS, tapIt) ?: JSONObject().put("ok", false)
                }
                "run_task_plan" -> {
                    val arr = JSONArray(args.optString("steps_json", "[]"))
                    val results = JSONArray()
                    val maxSteps = minOf(arr.length(), 20)
                    for (idx in 0 until maxSteps) {
                        val step = arr.getJSONObject(idx)
                        val act = step.optString("action", "").lowercase()
                        val arg = step.optString("arg", "")
                        val waitMs = step.optLong("wait_ms", 850L).coerceIn(250L, 3500L)
                        val stepOk = when (act) {
                            "open_app" -> executor.openApp(arg).optBoolean("ok")
                            "search_in_app" -> executor.searchInApp(step.optString("app", "current"), arg).optBoolean("ok")
                            "tap_text" -> svc?.tapByText(arg) ?: false
                            "type" -> svc?.typeText(arg, step.optBoolean("submit", true)) ?: false
                            "scroll" -> svc?.scroll(arg.ifBlank { "down" }) ?: false
                            "scroll_to_text" -> svc?.scrollToText(arg, 18, false)?.optBoolean("ok") ?: false
                            "close_recent_apps" -> svc?.closeRecentAppsNow() ?: false
                            "clear_notifications" -> svc?.openAndClearNotificationsNow() ?: false
                            "back", "home", "recents", "notifications", "quick_settings", "close_panel" -> svc?.globalNav(act) ?: false
                            "media" -> executor.mediaControl(arg).optBoolean("ok")
                            "settings" -> executor.setDeviceControl("settings", arg).optBoolean("ok")
                            "screenshot" -> svc?.takeScreenshotNow() ?: false
                            "split_screen" -> svc?.globalNav("split_screen") ?: false
                            "tap_play_or_track" -> svc?.tapPlayOrTrackOnScreen(arg) ?: false
                            "double_tap" -> svc?.doubleTap(step.optDouble("x", 540.0).toFloat(), step.optDouble("y", 960.0).toFloat()) ?: false
                            "long_press" -> svc?.longPress(step.optDouble("x", 540.0).toFloat(), step.optDouble("y", 960.0).toFloat()) ?: false
                            else -> false
                        }
                        results.put(JSONObject().put("step", act).put("ok", stepOk))
                        if (idx < maxSteps - 1) try { Thread.sleep(waitMs) } catch (_: Throwable) {}
                    }
                    JSONObject().put("ok", true).put("steps", results)
                }
                "screen_action" -> {
                    if (svc == null) JSONObject().put("ok", false).put("error", "Enable Maya Controls.")
                    else if (!svc.ensureSafe()) JSONObject().put("ok", false).put("blocked", true)
                    else {
                        val type = args.optString("type", "scroll").lowercase()
                        val arg = args.optString("text_or_dir", "")
                        val x = args.optString("x", "540").toFloatOrNull() ?: 540f
                        val y = args.optString("y", "960").toFloatOrNull() ?: 960f
                        val ok = when (type) {
                            "tap" -> svc.tap(x, y)
                            "double_tap" -> svc.doubleTap(x, y)
                            "long_press" -> svc.longPress(x, y)
                            "tap_text" -> svc.tapByText(arg) || svc.visionTap(arg).optBoolean("ok")
                            "scroll" -> svc.scroll(arg.ifBlank { "down" })
                            "type" -> svc.typeText(arg, true)
                            "back", "home", "recents", "notifications", "quick_settings", "close_panel", "split_screen" -> svc.globalNav(type)
                            else -> false
                        }
                        JSONObject().put("ok", ok).put("type", type)
                    }
                }
                "media_control" -> executor.mediaControl(args.optString("action", "toggle"))
                "device_control" -> executor.setDeviceControl(args.optString("kind", "volume"), args.optString("value", "in_app"))
                "social_action" -> {
                    val act = args.optString("action", "like").lowercase()
                    val txt = args.optString("text", "")
                    val ok = when (act) {
                        "like" -> svc?.tapByText("Like") ?: false
                        "comments", "open_comments" -> (svc?.tapByText("Comment") ?: false) || (svc?.tapByText("Comments") ?: false)
                        "comment" -> {
                            val opened = (svc?.tapByText("Add a comment") ?: false) || (svc?.tapByText("Comment") ?: false)
                            if (txt.isNotBlank()) {
                                try { Thread.sleep(450) } catch (_: Throwable) {}
                                svc?.typeText(txt, true) ?: false
                            } else opened
                        }
                        "share" -> (svc?.tapByText("Share") ?: false) || (svc?.tapByText("Send") ?: false)
                        "subscribe", "follow" -> (svc?.tapByText("Subscribe") ?: false) || (svc?.tapByText("Follow") ?: false)
                        "next_reel", "next" -> svc?.scroll("down") ?: false
                        else -> svc?.tapByText(act) ?: false
                    }
                    JSONObject().put("ok", ok).put("action", act)
                }
                "change_theme_color" -> {
                    val raw = args.optString("hex", "#FF1F3D").trim().lowercase()
                    val resolved = when {
                        raw.contains("rainbow") || raw.contains("multi") -> "rainbow"
                        raw.contains("black") || raw.contains("obsidian") -> "#141418"
                        raw.contains("silver") -> "#CBD5E1"
                        raw.contains("gold") -> "#FBBF24"
                        raw.contains("purple") || raw.contains("violet") -> "#A855F7"
                        raw.contains("red") || raw.contains("crimson") -> "#FF1F3D"
                        raw.contains("cyan") -> "#38E1FF"
                        raw.contains("blue") -> "#3B82F6"
                        raw.contains("green") || raw.contains("emerald") -> "#22C55E"
                        raw.contains("pink") -> "#F472B6"
                        raw.contains("orange") -> "#FB923C"
                        raw.contains("white") -> "#F8FAFC"
                        Regex("^#[0-9a-f]{6}$").matches(raw) -> raw.uppercase()
                        else -> "#FF1F3D"
                    }
                    MayaOverlayService.setAccentColor(this, resolved)
                    JSONObject().put("ok", true).put("color", resolved)
                }
                "set_cursor_visible" -> {
                    val vis = args.optString("visible", "true").lowercase() != "false"
                    MayaOverlayService.setCursorVisible(this, vis)
                    JSONObject().put("ok", true).put("cursorVisible", vis)
                }
                "get_notifications" -> JSONObject().put("ok", true).put("notifications", MayaNotificationListener.getRecent(8))
                "copy_screen_text" -> svc?.copyVisibleText(args.optString("from_hint", ""), args.optString("to_hint", "")) ?: JSONObject().put("ok", false)
                "edit_field" -> svc?.editFieldAction(args.optString("op", "paste"), args.optString("new_text", "")) ?: JSONObject().put("ok", false)
                "set_brightness" -> executor.setBrightness(args.optString("percent", "60").toIntOrNull() ?: 60)
                "set_reminder" -> executor.setReminder(args.optString("title", "Maya Reminder"), args.optString("hour", "8").toIntOrNull() ?: 8, args.optString("minute", "0").toIntOrNull() ?: 0)
                "get_phone_health" -> executor.getPhoneHealth()
                "list_installed_apps" -> executor.listInstalledApps()
                "lookup_contact" -> executor.lookupContact(args.optString("name", ""))
                "take_screenshot" -> JSONObject().put("ok", svc?.takeScreenshotNow() ?: false)
                "pinch_zoom" -> JSONObject().put("ok", svc?.pinchZoom(args.optString("zoom_in", "true").lowercase() != "false") ?: false)
                "vision_tap" -> svc?.visionTap(args.optString("target", "")) ?: JSONObject().put("ok", false)
                "uninstall_app" -> executor.uninstallApp(args.optString("app_name", ""))
                "drag_and_drop" -> JSONObject().put("ok", svc?.dragAndDrop(
                    args.optString("x1", "540").toFloatOrNull() ?: 540f,
                    args.optString("y1", "960").toFloatOrNull() ?: 960f,
                    args.optString("x2", "540").toFloatOrNull() ?: 540f,
                    args.optString("y2", "500").toFloatOrNull() ?: 500f
                ) ?: false)
                else -> JSONObject().put("ok", false).put("error", "Unknown tool: $name")
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Tool error")
        }
    }

    private fun startMicCapture() {
        if (micRunning.getAndSet(true)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micRunning.set(false)
            return
        }
        val useRawMic = rawMediaListenMode
        micThread = Thread {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            var rec: AudioRecord? = null
            try {
                // CRITICAL OPPO ColorOS fix: VOICE_RECOGNITION / MIC keeps loudspeaker loud & clear!
                // (VOICE_COMMUNICATION routes OPPO audio HAL to silent earpiece mode!)
                val primarySource = if (useRawMic) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION
                rec = AudioRecord(
                    primarySource,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    rec = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                }
                activeRecord = rec
                rec.startRecording()
                val buf = ByteArray(1600) // ~50ms low-latency chunks at 16kHz PCM16
                while (micRunning.get() && !destroyed) {
                    val read = try { rec.read(buf, 0, buf.size) } catch (_: Throwable) { -1 }
                    if (read <= 0) break
                    val speakingSelf = !useRawMic && (audioPlayer?.isRecentlyPlaying(420L) == true)
                    if (!isPaused && setupComplete && !speakingSelf) {
                        val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                        val chunk = JSONObject().put(
                            "realtimeInput", JSONObject().put(
                                "audio", JSONObject()
                                    .put("data", b64)
                                    .put("mimeType", "audio/pcm;rate=16000")
                            )
                        )
                        ws?.send(chunk.toString())
                    }
                }
            } catch (_: Throwable) {
            } finally {
                if (activeRecord == rec) activeRecord = null
                try { rec?.stop() } catch (_: Throwable) {}
                try { rec?.release() } catch (_: Throwable) {}
                micRunning.set(false)
            }
        }.also { it.start() }
    }

    private fun stopMicCapture() {
        micRunning.set(false)
        val r = activeRecord
        activeRecord = null
        try { r?.stop() } catch (_: Throwable) {}
        try { r?.release() } catch (_: Throwable) {}
        try { micThread?.interrupt() } catch (_: Throwable) {}
        micThread = null
    }

    override fun onDestroy() {
        destroyed = true
        isRunning = false
        activeInstance = null
        mainHandler.removeCallbacksAndMessages(null)
        stopMicCapture()
        try { ws?.close(1000, "Service stopped") } catch (_: Throwable) {}
        ws = null
        audioPlayer?.release()
        audioPlayer = null
        toolPool.shutdownNow()
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Throwable) {}
        // Re-arm silent "Hey Maya" wake listener cleanly when Maya goes to sleep!
        MayaWakeService.setPausedForLive(false)
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "Maya Live Background Voice", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotif(): Notification {
        val openPi = android.app.PendingIntent.getActivity(
            this, 1081,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = android.app.PendingIntent.getService(
            this, 1082,
            Intent(this, MayaLiveService::class.java).setAction(ACTION_STOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CH_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("Maya Live Hands-Free Active")
            .setContentText("Tap to open Maya, or Stop to sleep.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build()
    }
}
