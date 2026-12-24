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
 * v3.1 Pure Native Kotlin Always-On Background Gemini Live Engine:
 * - Zero WebView dependency when running over Home Screen / YouTube / WhatsApp / OuterTune
 * - Immune to ColorOS 45-60s background WebView JS/mic freezing
 * - Native 16kHz AudioRecord mic -> OkHttp WebSocket -> Native 24kHz AudioTrack speaker
 * - Executes all hands-free phone actions directly with the color-synced animated PC cursor
 */
class MayaLiveService : Service() {

    companion object {
        const val ACTION_START = "com.maya.optical.LIVE_START"
        const val ACTION_STOP = "com.maya.optical.LIVE_STOP"
        const val ACTION_PAUSE = "com.maya.optical.LIVE_PAUSE"
        private const val CH_ID = "maya_live_bg_ch"

        @Volatile var isRunning: Boolean = false
        @Volatile private var pausedState: Boolean = false
        @Volatile private var activeInstance: MayaLiveService? = null

        private val MODEL_CANDIDATES = listOf(
            "models/gemini-live-1",
            "models/gemini-4-live",
            "models/gemini-2.5-flash-native-audio-preview-12-2025"
        )

        fun start(ctx: Context, autoGreet: Boolean = false) {
            val i = Intent(ctx, MayaLiveService::class.java)
                .setAction(ACTION_START)
                .putExtra("auto_greet", autoGreet)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            if (!isRunning) return
            ctx.startService(Intent(ctx, MayaLiveService::class.java).setAction(ACTION_STOP))
        }

        fun setPaused(paused: Boolean) {
            pausedState = paused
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
    private var modelIdx = 0
    private var setupComplete = false
    private var wantAutoGreet = false
    private var currentSubtitle = StringBuilder()
    private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        pausedState = false
        activeInstance = this
        executor = MayaActionExecutor(this)
        audioPlayer = MayaAudioPlayer()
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
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                pausedState = intent.getBooleanExtra("paused", false)
                if (pausedState) audioPlayer?.stopAndFlush()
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
        val model = MODEL_CANDIDATES[modelIdx % MODEL_CANDIDATES.size]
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
                if (!destroyed && code != 1000) {
                    if (!setupComplete) modelIdx = (modelIdx + 1) % MODEL_CANDIDATES.size
                    mainHandler.postDelayed({ if (!destroyed) connectWebSocket() }, 1200L)
                }
            }
        })
    }

    private fun sendSetupPayload(webSocket: WebSocket, model: String, voiceName: String) {
        val sysPrompt = """
You are Maya, the user's warm, quick, playful Indian best-friend voice assistant running hands-free on their OPPO K14 Plus (Android 17, ColorOS 17).
STYLE:
- Sound like a natural, expressive young Indian woman on a phone call (fluent in English, Telugu, Hindi, Hinglish). Keep replies short (1-2 crisp sentences, under ~25 words).
- Act immediately with tools instead of saying "you have to click it". Never ask the user to tap anything manually!
CRITICAL HANDS-FREE RULES:
1. IN-APP FIRST PRIORITY: NEVER open Chrome or Google search unless the user explicitly asks to search Google/Chrome/web.
2. When the user says "play [song]" on YouTube, call `play_youtube` (it skips Sponsored ads automatically and taps the real video).
3. When the user is in OuterTune, Spotify, WhatsApp, Instagram, or any app and asks to play a track or search something, FIRST check `read_screen` or call `tap_play_or_track` / `search_in_app` INSIDE that app—NEVER open Chrome!
4. When the user says "open settings" while inside an app (WhatsApp, Instagram, YouTube, OuterTune), call `device_control(kind="settings", value="in_app")` to open that app's settings first. Only open phone settings if they say "phone settings" or a system setting like Wi-Fi/Bluetooth/Battery.
5. For notifications, scrolling, tapping, typing, or messaging: use `screen_action`, `read_screen`, and `run_task_plan` cleanly. Every action visibly moves your color-synced cursor.
6. When the user asks to change your color (e.g. blue, red, cyan, purple, gold, green, pink, white), call `change_theme_color` with the hex code so both the floating ring and cursor update instantly!
        """.trimIndent()

        val decls = JSONArray()
            .put(fnDecl("open_app", "Open any installed app on the phone (e.g. YouTube, OuterTune, WhatsApp, Instagram).", mapOf("app_name" to "App name")))
            .put(fnDecl("play_youtube", "Search YouTube and automatically tap the first REAL video (skipping Sponsored ads).", mapOf("query" to "Song or video query")))
            .put(fnDecl("search_in_app", "Search directly INSIDE a named app or 'current' app. Never opens Chrome unless app is google/chrome.", mapOf("app" to "App name or 'current'", "query" to "Search text")))
            .put(fnDecl("tap_play_or_track", "Tap a track name or Play/Resume button already visible on screen (great for OuterTune/music apps).", mapOf("query" to "Track name or empty for Play")))
            .put(fnDecl("read_screen", "Read visible clickable buttons, text, and inputs on the current screen.", emptyMap()))
            .put(fnDecl("screen_action", "Perform a screen action with the visible cursor: tap_text, type, scroll, back, home, recents, notifications, quick_settings, close_panel, tap.", mapOf("type" to "Action type", "text_or_dir" to "Button text, text to type, or scroll direction (down/up/left/right)", "x" to "Optional x coordinate", "y" to "Optional y coordinate")))
            .put(fnDecl("media_control", "Control music/video playback: play, pause, next, previous, forward, rewind.", mapOf("action" to "play, pause, next, previous, forward, rewind")))
            .put(fnDecl("device_control", "Control flashlight, volume, alarm, timer, or settings (use value='in_app' for current app settings, or wifi/bluetooth/battery/phone for system).", mapOf("kind" to "flashlight, volume, alarm, timer, settings", "value" to "Control value")))
            .put(fnDecl("social_action", "Like, comment, share, subscribe, follow, or next_reel on YouTube/Instagram.", mapOf("action" to "like, comments, comment, share, follow, next_reel", "text" to "Optional comment text")))
            .put(fnDecl("change_theme_color", "Change Maya's floating Optical Ring and PC cursor color instantly.", mapOf("hex" to "Hex color like #FF1F3D (red), #00D4FF (cyan), #3B82F6 (blue), #A855F7 (purple), #10B981 (green), #F59E0B (gold), #EC4899 (pink), #FFFFFF (white)")))
            .put(fnDecl("set_cursor_visible", "Show or hide the floating PC arrow cursor.", mapOf("visible" to "true or false")))
            .put(fnDecl("control_capsule", "Show or hide the floating Optical Ring overlay.", mapOf("action" to "open or close")))
            .put(fnDecl("get_notifications", "Read recent non-OTP notifications.", emptyMap()))
            .put(fnDecl("clear_notifications", "Clear all notifications in the shade.", emptyMap()))
            .put(fnDecl("scroll_to_text", "Scroll down until specific text appears on screen.", mapOf("query" to "Text to find")))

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
        val pObj = JSONObject()
        for ((k, v) in props) {
            pObj.put(k, JSONObject().put("type", "STRING").put("description", v))
        }
        val params = JSONObject().put("type", "OBJECT").put("properties", pObj)
        return JSONObject().put("name", name).put("description", desc).put("parameters", params)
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
            if (obj.has("setupComplete")) {
                setupComplete = true
                MayaOverlayService.setHudState(this, "listen")
                startMicCapture()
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
                    val trimmed = currentSubtitle.toString().trim()
                    MayaOverlayService.updateSubtitle(this, trimmed.takeLast(110))
                }
                val mt = sc.optJSONObject("modelTurn")
                val parts = mt?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val p = parts.getJSONObject(i)
                        val inline = p.optJSONObject("inlineData")
                        val mime = inline?.optString("mimeType", "").orEmpty()
                        val data = inline?.optString("data", "").orEmpty()
                        if (mime.startsWith("audio/pcm") && data.isNotEmpty()) {
                            audioPlayer?.enqueueBase64Pcm(data)
                        }
                    }
                }
                if (sc.optBoolean("turnComplete", false)) {
                    MayaOverlayService.setHudState(this, "listen")
                    mainHandler.postDelayed({ currentSubtitle.setLength(0) }, 2200L)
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
        for (i in 0 until calls.length()) {
            val fc = calls.getJSONObject(i)
            val id = fc.optString("id", "call_$i")
            val name = fc.optString("name", "")
            val args = fc.optJSONObject("args") ?: JSONObject()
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
    }

    private fun runSingleTool(name: String, args: JSONObject): JSONObject {
        val svc = MayaAccessibilityService.instance
        return try {
            when (name) {
                "open_app" -> {
                    MayaSfx.playChime()
                    executor.openApp(args.optString("app_name", ""))
                }
                "play_youtube" -> {
                    val q = args.optString("query", "")
                    val res = executor.searchInApp("youtube", q)
                    try { Thread.sleep(2300) } catch (_: Throwable) {}
                    val tapped = MayaAccessibilityService.instance?.tapFirstRealYoutubeVideo(q) ?: false
                    res.put("playedRealVideo", tapped)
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
                            "tap_text" -> svc.tapByText(arg)
                            "scroll" -> svc.scroll(arg.ifBlank { "down" })
                            "type" -> svc.typeText(arg, true)
                            "back", "home", "recents", "notifications", "quick_settings", "close_panel" -> svc.globalNav(type)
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
                            if (txt.isNotBlank()) svc?.typeText(txt, true) ?: false else opened
                        }
                        "share" -> (svc?.tapByText("Share") ?: false) || (svc?.tapByText("Send") ?: false)
                        "subscribe", "follow" -> (svc?.tapByText("Subscribe") ?: false) || (svc?.tapByText("Follow") ?: false)
                        "next_reel", "next" -> svc?.scroll("down") ?: false
                        else -> svc?.tapByText(act) ?: false
                    }
                    JSONObject().put("ok", ok).put("action", act)
                }
                "change_theme_color" -> {
                    val hex = args.optString("hex", "#FF1F3D").trim()
                    val validHex = if (Regex("^#[0-9a-fA-F]{6}$").matches(hex)) hex else "#FF1F3D"
                    MayaOverlayService.setAccentColor(this, validHex)
                    JSONObject().put("ok", true).put("color", validHex)
                }
                "set_cursor_visible" -> {
                    val vis = args.optString("visible", "true").lowercase() != "false"
                    MayaOverlayService.setCursorVisible(this, vis)
                    JSONObject().put("ok", true).put("cursorVisible", vis)
                }
                "control_capsule" -> {
                    val act = args.optString("action", "open").lowercase()
                    if (act.contains("close") || act.contains("hide") || act.contains("off")) {
                        MayaOverlayService.userHidOverlay = true
                        MayaOverlayService.stop(this)
                    } else {
                        MayaOverlayService.userHidOverlay = false
                        MayaOverlayService.start(this)
                    }
                    JSONObject().put("ok", true).put("action", act)
                }
                "get_notifications" -> JSONObject().put("ok", true).put("notifications", MayaNotificationListener.getRecent(8))
                "clear_notifications" -> JSONObject().put("ok", svc?.clearNotifications() ?: false)
                "scroll_to_text" -> svc?.scrollToText(args.optString("query", "")) ?: JSONObject().put("ok", false)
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
        micThread = Thread {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            var rec: AudioRecord? = null
            try {
                rec = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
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
                rec.startRecording()
                val buf = ByteArray(3200) // ~100ms chunks at 16kHz PCM16
                while (micRunning.get() && !destroyed) {
                    val read = rec.read(buf, 0, buf.size)
                    if (read > 0 && !pausedState && setupComplete) {
                        val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                        val chunk = JSONObject().put(
                            "realtimeInput", JSONObject().put(
                                "mediaChunks", JSONArray().put(
                                    JSONObject()
                                        .put("mimeType", "audio/pcm;rate=16000")
                                        .put("data", b64)
                                )
                            )
                        )
                        ws?.send(chunk.toString())
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { rec?.stop() } catch (_: Throwable) {}
                try { rec?.release() } catch (_: Throwable) {}
                micRunning.set(false)
            }
        }.also { it.start() }
    }

    private fun stopMicCapture() {
        micRunning.set(false)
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
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CH_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("Maya Live Hands-Free Active")
            .setContentText("Listening seamlessly over Home Screen & apps.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setOngoing(true)
            .build()
    }
}
