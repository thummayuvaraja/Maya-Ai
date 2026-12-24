package com.maya.optical

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * v3.1 Home-Screen Floating Optical Ring + Color-Synced Tiny PC Cursor:
 * - Pure rotating glowing Itachi Optical Core Ring (ZERO box/pill chrome, matches in-app ring 1:1)
 * - Compact 2-line subtitle pill directly below the ring
 * - Tiny 48dp x 48dp PC arrow cursor synced to ring color (ZERO ColorOS full-screen overlay warning!)
 * - Visibly glides, taps, and drags for EVERY action (notifications, scrolls, taps, search bars)
 * - Auto-hides inside MainActivity so there is NEVER a double floating window
 */
class MayaOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.maya.optical.OVERLAY_START"
        const val ACTION_STOP = "com.maya.optical.OVERLAY_STOP"
        const val ACTION_GUIDE = "com.maya.optical.OVERLAY_GUIDE"
        const val ACTION_CURSOR = "com.maya.optical.OVERLAY_CURSOR"
        const val ACTION_CURSOR_SWIPE = "com.maya.optical.OVERLAY_CURSOR_SWIPE"
        const val ACTION_SHIELD = "com.maya.optical.OVERLAY_SHIELD"
        const val ACTION_SUBTITLE = "com.maya.optical.OVERLAY_SUBTITLE"
        const val ACTION_SUB_VISIBLE = "com.maya.optical.OVERLAY_SUB_VISIBLE"
        const val ACTION_COLOR = "com.maya.optical.OVERLAY_COLOR"
        const val ACTION_PAUSED = "com.maya.optical.OVERLAY_PAUSED"
        const val ACTION_BOXES = "com.maya.optical.OVERLAY_BOXES"
        const val ACTION_APPROVE = "com.maya.optical.OVERLAY_APPROVE"
        const val ACTION_HUD_STATE = "com.maya.optical.OVERLAY_HUD_STATE"
        const val ACTION_SMART_CHIP = "com.maya.optical.OVERLAY_SMART_CHIP"
        const val ACTION_CURSOR_VISIBLE = "com.maya.optical.OVERLAY_CURSOR_VISIBLE"
        const val ACTION_FG_HIDDEN = "com.maya.optical.OVERLAY_FG_HIDDEN"

        private const val CH_ID = "maya_overlay_ch"
        private const val AUTO_OFF_MS = 20 * 60 * 1000L

        @Volatile var isRunning: Boolean = false
        @Volatile var isPaused: Boolean = false
        @Volatile var userHidOverlay: Boolean = false
        @Volatile var appInForeground: Boolean = false
        @Volatile var currentAccentHex: String = "#FF1F3D"
        @Volatile var onTogglePauseFromOverlay: ((Boolean) -> Unit)? = null
        @Volatile var onApprovalDecision: ((String, Boolean) -> Unit)? = null
        @Volatile var onSmartChipAction: ((String, String) -> Unit)? = null

        fun start(ctx: Context) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            if (!isRunning) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_STOP))
        }

        fun setHiddenForAppForeground(ctx: Context, hidden: Boolean) {
            appInForeground = hidden
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(
                Intent(ctx, MayaOverlayService::class.java)
                    .setAction(ACTION_FG_HIDDEN)
                    .putExtra("hidden", hidden)
            )
        }

        fun showGuide(ctx: Context, x: Float, y: Float, radius: Float, label: String) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).apply {
                action = ACTION_GUIDE
                putExtra("x", x); putExtra("y", y); putExtra("r", radius); putExtra("label", label)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun showCursor(ctx: Context, x: Float, y: Float, label: String) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).apply {
                action = ACTION_CURSOR
                putExtra("x", x); putExtra("y", y); putExtra("label", label)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun showCursorSwipe(ctx: Context, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 320L, label: String = "SWIPE") {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).apply {
                action = ACTION_CURSOR_SWIPE
                putExtra("x1", x1); putExtra("y1", y1)
                putExtra("x2", x2); putExtra("y2", y2)
                putExtra("dur", durationMs); putExtra("label", label)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun updateShield(ctx: Context, blocked: Boolean) {
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_SHIELD).putExtra("blocked", blocked))
        }

        fun updateSubtitle(ctx: Context, text: String) {
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_SUBTITLE).putExtra("text", text))
        }

        fun setCursorVisible(ctx: Context, visible: Boolean) {
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_CURSOR_VISIBLE).putExtra("visible", visible))
        }

        fun setSubtitlesVisible(ctx: Context, visible: Boolean) {
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_SUB_VISIBLE).putExtra("visible", visible))
        }

        fun setAccentColor(ctx: Context, hex: String) {
            currentAccentHex = hex
            try {
                ctx.getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
                    .edit().putString("accent_hex", hex).apply()
            } catch (_: Throwable) {}
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_COLOR).putExtra("hex", hex))
        }

        fun showBoxes(ctx: Context, boxesJson: String) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_BOXES).putExtra("boxes", boxesJson)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun showApprovalCard(ctx: Context, reqId: String, title: String, detail: String) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).apply {
                action = ACTION_APPROVE
                putExtra("reqId", reqId); putExtra("title", title); putExtra("detail", detail)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun setHudState(ctx: Context, stateName: String) {
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_HUD_STATE).putExtra("state", stateName))
        }

        fun showSmartChip(ctx: Context, preview: String, fullText: String) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).apply {
                action = ACTION_SMART_CHIP
                putExtra("preview", preview); putExtra("full", fullText)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun setPausedState(ctx: Context, paused: Boolean) {
            isPaused = paused
            if (!isRunning || !Settings.canDrawOverlays(ctx)) return
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_PAUSED).putExtra("paused", paused))
        }
    }

    private lateinit var wm: WindowManager
    private var rootWrap: LinearLayout? = null
    private var ringView: OpticalRingOverlayView? = null
    private var subtitleBox: TextView? = null
    private var guideView: View? = null
    private var cursorView: PcArrowCursorView? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    private var cursorAnim: ValueAnimator? = null
    private var cursorX: Float = 0f
    private var cursorY: Float = 0f
    private var cursorEnabled: Boolean = true
    private var approvalView: View? = null
    private var accentColor: Int = Color.parseColor("#FF1F3D")
    private var subtitlesEnabled: Boolean = true
    private var shieldOn: Boolean = false
    private var hudState: String = "listen"
    private val handler = Handler(Looper.getMainLooper())
    private val autoOffRunnable = Runnable {
        if (!MayaLiveService.isRunning) stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val savedHex = getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
            .getString("accent_hex", currentAccentHex) ?: "#FF1F3D"
        currentAccentHex = savedHex
        try { accentColor = Color.parseColor(savedHex) } catch (_: Throwable) {}
        val dm = resources.displayMetrics
        cursorX = dm.widthPixels * 0.52f
        cursorY = dm.heightPixels * 0.48f
        ensureChannel()
        startForeground(101, buildNotif())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_FG_HIDDEN -> {
                appInForeground = intent.getBooleanExtra("hidden", false)
                applyForegroundVisibility()
            }
            ACTION_HUD_STATE -> {
                hudState = intent.getStringExtra("state")?.lowercase() ?: "listen"
                refreshOrbVisuals()
            }
            ACTION_SMART_CHIP -> {
                showFloatingWindow()
                showClipboardChip(intent.getStringExtra("preview") ?: "Copied", intent.getStringExtra("full") ?: "")
            }
            ACTION_SHIELD -> {
                shieldOn = intent.getBooleanExtra("blocked", false)
                refreshOrbVisuals()
            }
            ACTION_COLOR -> {
                val hex = intent.getStringExtra("hex") ?: "#FF1F3D"
                currentAccentHex = hex
                try { accentColor = Color.parseColor(hex) } catch (_: Throwable) {}
                refreshOrbVisuals()
            }
            ACTION_PAUSED -> {
                isPaused = intent.getBooleanExtra("paused", false)
                refreshOrbVisuals()
            }
            ACTION_SUB_VISIBLE -> {
                subtitlesEnabled = intent.getBooleanExtra("visible", true)
                subtitleBox?.visibility = if (subtitlesEnabled && !subtitleBox?.text.isNullOrBlank()) View.VISIBLE else View.GONE
            }
            ACTION_SUBTITLE -> {
                val txt = intent.getStringExtra("text")?.trim().orEmpty()
                subtitleBox?.text = txt
                subtitleBox?.visibility = if (subtitlesEnabled && txt.isNotEmpty() && !appInForeground) View.VISIBLE else View.GONE
            }
            ACTION_GUIDE -> {
                showFloatingWindow()
                showReticle(
                    intent.getFloatExtra("x", 540f),
                    intent.getFloatExtra("y", 960f),
                    intent.getFloatExtra("r", 86f),
                    intent.getStringExtra("label") ?: "Tap here",
                    4500L
                )
            }
            ACTION_BOXES -> {
                showBoundingBoxes(intent.getStringExtra("boxes") ?: "[]")
            }
            ACTION_APPROVE -> {
                showFloatingWindow()
                showApprovalPopup(
                    intent.getStringExtra("reqId") ?: "req",
                    intent.getStringExtra("title") ?: "Confirm Action",
                    intent.getStringExtra("detail") ?: ""
                )
            }
            ACTION_CURSOR_VISIBLE -> {
                cursorEnabled = intent.getBooleanExtra("visible", true)
                applyForegroundVisibility()
            }
            ACTION_CURSOR -> {
                ensurePcCursor()
                glideCursorTo(
                    intent.getFloatExtra("x", cursorX),
                    intent.getFloatExtra("y", cursorY),
                    true
                )
            }
            ACTION_CURSOR_SWIPE -> {
                ensurePcCursor()
                val x1 = intent.getFloatExtra("x1", cursorX)
                val y1 = intent.getFloatExtra("y1", cursorY)
                val x2 = intent.getFloatExtra("x2", cursorX)
                val y2 = intent.getFloatExtra("y2", cursorY)
                val dur = intent.getLongExtra("dur", 320L).coerceIn(140L, 900L)
                dragCursorPath(x1, y1, x2, y2, dur)
            }
            else -> showFloatingWindow()
        }
        handler.removeCallbacks(autoOffRunnable)
        handler.postDelayed(autoOffRunnable, AUTO_OFF_MS)
        return START_STICKY
    }

    private fun applyForegroundVisibility() {
        val hide = appInForeground
        rootWrap?.visibility = if (hide) View.GONE else View.VISIBLE
        cursorView?.visibility = if (!hide && cursorEnabled) View.VISIBLE else View.GONE
    }

    private fun effectiveColor(): Int = when {
        shieldOn -> Color.parseColor("#FFB020")
        isPaused -> Color.parseColor("#6B7280")
        else -> accentColor
    }

    private fun refreshOrbVisuals() {
        val c = effectiveColor()
        ringView?.setVisualState(c, isPaused, hudState)
        cursorView?.setCursorColor(c)
        (subtitleBox?.background as? GradientDrawable)?.setStroke(
            2,
            Color.argb(95, Color.red(c), Color.green(c), Color.blue(c))
        )
    }

    private fun showFloatingWindow() {
        if (rootWrap != null || !Settings.canDrawOverlays(this)) {
            applyForegroundVisibility()
            return
        }

        val density = resources.displayMetrics.density
        val ringSizePx = (108 * density).toInt()

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.TRANSPARENT)
        }

        val orb = OpticalRingOverlayView(this, effectiveColor()).apply {
            layoutParams = LinearLayout.LayoutParams(ringSizePx, ringSizePx)
        }
        ringView = orb

        // Compact 2-line floating subtitle card directly below the optical ring
        val sub = TextView(this).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#F5F7FA"))
            setPadding((14 * density).toInt(), (7 * density).toInt(), (14 * density).toInt(), (7 * density).toInt())
            maxWidth = (resources.displayMetrics.widthPixels * 0.70f).toInt()
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (2 * density).toInt() }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18 * density
                setColor(Color.parseColor("#CC0A0B10"))
                setStroke(2, Color.argb(95, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
            }
        }
        subtitleBox = sub

        outer.addView(orb)
        outer.addView(sub)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (34 * density).toInt()
        }

        // Drag anywhere, single-tap = pause/resume, double-tap = open Maya app, long-press = close
        var initX = 0; var initY = 0
        var downX = 0f; var downY = 0f
        var moved = false
        var lastTapMs = 0L
        var longPressed = false
        val longPressTask = Runnable {
            if (!moved) {
                longPressed = true
                userHidOverlay = true
                stopSelf()
            }
        }

        orb.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    downX = ev.rawX; downY = ev.rawY
                    moved = false
                    longPressed = false
                    handler.postDelayed(longPressTask, 750L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        moved = true
                        handler.removeCallbacks(longPressTask)
                    }
                    params.x = initX + dx
                    params.y = initY + dy
                    try { wm.updateViewLayout(outer, params) } catch (_: Throwable) {}
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressTask)
                    if (!moved && !longPressed) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapMs < 320L) {
                            lastTapMs = 0L
                            val i = Intent(this@MayaOverlayService, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                            startActivity(i)
                        } else {
                            lastTapMs = now
                            handler.postDelayed({
                                if (lastTapMs == now) {
                                    isPaused = !isPaused
                                    refreshOrbVisuals()
                                    onTogglePauseFromOverlay?.invoke(isPaused)
                                    MayaLiveService.setPaused(isPaused)
                                }
                            }, 330L)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(outer, params)
            rootWrap = outer
            refreshOrbVisuals()
            ensurePcCursor()
            applyForegroundVisibility()
        } catch (_: Throwable) {}
    }

    // --- Tiny 48dp x 48dp Color-Synced PC Arrow Cursor (ZERO ColorOS full-screen warning!) ---

    private fun ensurePcCursor() {
        if (cursorView != null || !Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        val sizePx = (48 * density).toInt()
        val cv = PcArrowCursorView(this, effectiveColor())
        cv.visibility = if (!appInForeground && cursorEnabled) View.VISIBLE else View.GONE
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = cursorX.toInt()
            y = cursorY.toInt()
        }
        try {
            wm.addView(cv, params)
            cursorView = cv
            cursorParams = params
        } catch (_: Throwable) {}
    }

    private fun updateCursorWindowPos(nx: Float, ny: Float) {
        cursorX = nx
        cursorY = ny
        val cv = cursorView ?: return
        val cp = cursorParams ?: return
        val tipOffset = (6 * resources.displayMetrics.density).toInt()
        cp.x = (nx - tipOffset).toInt()
        cp.y = (ny - tipOffset).toInt()
        try { wm.updateViewLayout(cv, cp) } catch (_: Throwable) {}
    }

    private fun glideCursorTo(nx: Float, ny: Float, clickPulse: Boolean) {
        if (appInForeground || !cursorEnabled) {
            cursorX = nx; cursorY = ny
            return
        }
        ensurePcCursor()
        cursorAnim?.cancel()
        val sx = cursorX
        val sy = cursorY
        cursorAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                updateCursorWindowPos(sx + (nx - sx) * f, sy + (ny - sy) * f)
                if (clickPulse && f > 0.72f) {
                    cursorView?.setClickProgress((f - 0.72f) / 0.28f)
                } else {
                    cursorView?.setClickProgress(0f)
                }
            }
            start()
        }
    }

    private fun dragCursorPath(x1: Float, y1: Float, x2: Float, y2: Float, dragDurationMs: Long) {
        if (appInForeground || !cursorEnabled) {
            cursorX = x2; cursorY = y2
            return
        }
        ensurePcCursor()
        cursorAnim?.cancel()
        val sx = cursorX
        val sy = cursorY
        val total = 150L + dragDurationMs
        val split = 150f / total.toFloat()
        cursorAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = total
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                if (f <= split) {
                    val p = (f / split).coerceIn(0f, 1f)
                    updateCursorWindowPos(sx + (x1 - sx) * p, sy + (y1 - sy) * p)
                    cursorView?.setClickProgress(0f)
                } else {
                    val p = ((f - split) / (1f - split)).coerceIn(0f, 1f)
                    updateCursorWindowPos(x1 + (x2 - x1) * p, y1 + (y2 - y1) * p)
                    cursorView?.setClickProgress(0.45f)
                }
            }
            start()
        }
        handler.postDelayed({ cursorView?.setClickProgress(0f) }, total + 40L)
    }

    private fun showReticle(x: Float, y: Float, r: Float, label: String, durationMs: Long) {
        removeGuide()
        val view = OverlayReticleView(this, x, y, r, label, accentColor)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        try {
            wm.addView(view, params)
            guideView = view
            handler.postDelayed({ removeGuide() }, durationMs)
        } catch (_: Throwable) {}
    }

    private fun removeApproval() {
        approvalView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        approvalView = null
    }

    private fun showBoundingBoxes(boxesJson: String) {
        removeGuide()
        val view = BoundingBoxOverlayView(this, boxesJson, accentColor)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        try {
            wm.addView(view, params)
            guideView = view
            handler.postDelayed({ removeGuide() }, 5000L)
        } catch (_: Throwable) {}
    }

    private fun showClipboardChip(preview: String, fullText: String) {
        removeApproval()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20, 12, 20, 12)
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(Color.parseColor("#EE0B0C12"))
                setStroke(1, accentColor)
            }
        }
        val mkBtn: (String, String) -> TextView = { label, act ->
            TextView(this).apply {
                text = label
                textSize = 10.5f
                setTextColor(Color.WHITE)
                setPadding(16, 8, 16, 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = 8 }
                background = GradientDrawable().apply { cornerRadius = 999f; setColor(Color.parseColor("#2AFFFFFF")) }
                setOnClickListener {
                    removeApproval()
                    onSmartChipAction?.invoke(act, fullText)
                }
            }
        }
        row.addView(mkBtn("Summarize", "summarize"))
        row.addView(mkBtn("Fact-Check", "factcheck"))
        row.addView(mkBtn("Save", "save"))
        val xBtn = TextView(this).apply {
            text = "✕"; textSize = 11f; setTextColor(Color.parseColor("#9CA3AF")); setPadding(10, 6, 10, 6)
            setOnClickListener { removeApproval() }
        }
        row.addView(xBtn)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = 160 }
        try {
            wm.addView(row, params)
            approvalView = row
            handler.postDelayed({ removeApproval() }, 6500L)
        } catch (_: Throwable) {}
    }

    private fun showApprovalPopup(reqId: String, title: String, detail: String) {
        removeApproval()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 24, 30, 24)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28f
                setColor(Color.parseColor("#F20B0C12"))
                setStroke(2, accentColor)
            }
        }
        val tView = TextView(this).apply { text = title; textSize = 14f; setTextColor(Color.WHITE) }
        val dView = TextView(this).apply {
            text = detail; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, 8, 0, 18)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnOk = TextView(this).apply {
            text = "APPROVE"; textSize = 11.5f; setTextColor(Color.WHITE); setPadding(28, 12, 28, 12)
            background = GradientDrawable().apply { cornerRadius = 999f; setColor(Color.parseColor("#16A34A")) }
            setOnClickListener { removeApproval(); onApprovalDecision?.invoke(reqId, true) }
        }
        val btnNo = TextView(this).apply {
            text = "CANCEL"; textSize = 11.5f; setTextColor(Color.WHITE); setPadding(28, 12, 28, 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 16 }
            background = GradientDrawable().apply { cornerRadius = 999f; setColor(Color.parseColor("#DC2626")) }
            setOnClickListener { removeApproval(); onApprovalDecision?.invoke(reqId, false) }
        }
        row.addView(btnOk); row.addView(btnNo)
        card.addView(tView); card.addView(dView); card.addView(row)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        try {
            wm.addView(card, params)
            approvalView = card
        } catch (_: Throwable) {}
    }

    private fun removeGuide() {
        guideView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        guideView = null
    }

    override fun onDestroy() {
        isRunning = false
        cursorAnim?.cancel()
        ringView?.stopAnim()
        handler.removeCallbacksAndMessages(null)
        removeGuide()
        removeApproval()
        cursorView?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        cursorView = null
        rootWrap?.let { try { wm.removeView(it) } catch (_: Throwable) {} }
        rootWrap = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "Maya Floating Ring", NotificationManager.IMPORTANCE_LOW)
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
            .setContentTitle("Maya Optical Ring Active")
            .setContentText("Tap ring to pause/resume, double-tap to open, long-press to hide.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setOngoing(true)
            .build()
    }

    /**
     * Pure circular glowing Itachi Optical Core Ring matching the in-app floating core 1:1.
     * Supports any dynamic accent color (red, blue, cyan, purple, gold, green, pink, white).
     */
    private class OpticalRingOverlayView(ctx: Context, initialColor: Int) : View(ctx) {
        private var ringColor = initialColor
        private var paused = false
        private var state = "listen"
        private var angle = 0f
        private var pulse = 0f

        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF050508")
            style = Paint.Style.FILL
        }
        private val irisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val outerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val bladePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF060609")
            style = Paint.Style.FILL
        }
        private val pupilStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val arcRect = RectF()
        private val bladePath = Path()

        private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 6000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                angle = it.animatedValue as Float
                pulse = (sin(Math.toRadians((angle * 3.0))) * 0.5 + 0.5).toFloat()
                invalidate()
            }
            start()
        }

        fun setVisualState(color: Int, isPaused: Boolean, hudState: String) {
            ringColor = color
            paused = isPaused
            state = hudState
            alpha = if (paused) 0.55f else 1.0f
            invalidate()
        }

        fun stopAnim() {
            animator.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val maxR = minOf(cx, cy)
            val coreR = maxR * 0.50f
            val r = Color.red(ringColor)
            val g = Color.green(ringColor)
            val b = Color.blue(ringColor)

            // 1. Soft radial background glow matching in-app red/color aura
            val glowAlpha = if (paused) 40 else (115 + (pulse * 45).toInt())
            auraPaint.shader = RadialGradient(
                cx, cy, maxR,
                intArrayOf(
                    Color.argb(glowAlpha, r, g, b),
                    Color.argb(glowAlpha / 3, r, g, b),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0.32f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, maxR, auraPaint)

            // 2. Rotating thin segmented outer orbital rings
            val speedMult = when (state) {
                "act" -> 2.4f
                "think" -> 1.8f
                else -> 1.0f
            }
            outerArcPaint.color = Color.argb(215, r, g, b)
            outerArcPaint.strokeWidth = maxR * 0.032f
            outerArcPaint.pathEffect = DashPathEffect(floatArrayOf(maxR * 0.55f, maxR * 0.25f), 0f)
            val orbit1 = coreR * 1.24f
            arcRect.set(cx - orbit1, cy - orbit1, cx + orbit1, cy + orbit1)
            canvas.save()
            canvas.rotate(angle * speedMult, cx, cy)
            canvas.drawOval(arcRect, outerArcPaint)
            canvas.restore()

            outerArcPaint.color = Color.argb(135, r, g, b)
            outerArcPaint.strokeWidth = maxR * 0.022f
            outerArcPaint.pathEffect = DashPathEffect(floatArrayOf(maxR * 0.32f, maxR * 0.38f), 0f)
            val orbit2 = coreR * 1.40f
            arcRect.set(cx - orbit2, cy - orbit2, cx + orbit2, cy + orbit2)
            canvas.save()
            canvas.rotate(-angle * speedMult * 0.7f, cx, cy)
            canvas.drawOval(arcRect, outerArcPaint)
            canvas.restore()

            // 3. Pure obsidian core disc + glowing colored iris
            canvas.drawCircle(cx, cy, coreR, blackPaint)
            irisPaint.shader = RadialGradient(
                cx, cy, coreR * 0.88f,
                intArrayOf(
                    Color.argb(255, minOf(255, r + 35), minOf(255, g + 25), minOf(255, b + 25)),
                    Color.argb(245, r, g, b),
                    Color.argb(255, (r * 0.35f).toInt(), (g * 0.35f).toInt(), (b * 0.35f).toInt())
                ),
                floatArrayOf(0.15f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, coreR * 0.86f, irisPaint)

            // Crisp outer border ring
            innerRingPaint.color = Color.argb(235, r, g, b)
            innerRingPaint.strokeWidth = coreR * 0.09f
            canvas.drawCircle(cx, cy, coreR * 0.96f, innerRingPaint)

            // 4. Rotating 3-blade Itachi Mangekyo optical core
            canvas.save()
            canvas.rotate(angle * 0.65f * speedMult, cx, cy)
            for (k in 0 until 3) {
                canvas.save()
                canvas.rotate(k * 120f, cx, cy)
                bladePath.reset()
                val br = coreR * 0.84f
                bladePath.moveTo(cx, cy - coreR * 0.20f)
                bladePath.cubicTo(
                    cx + br * 0.42f, cy - br * 0.42f,
                    cx + br * 0.28f, cy - br * 0.92f,
                    cx - br * 0.04f, cy - br * 0.98f
                )
                bladePath.cubicTo(
                    cx - br * 0.16f, cy - br * 0.66f,
                    cx - br * 0.12f, cy - br * 0.30f,
                    cx, cy - coreR * 0.20f
                )
                bladePath.close()
                canvas.drawPath(bladePath, bladePaint)
                canvas.restore()
            }
            // Inner black ring connecting the 3 blades
            val connectRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF060609")
                style = Paint.Style.STROKE
                strokeWidth = coreR * 0.13f
            }
            canvas.drawCircle(cx, cy, coreR * 0.38f, connectRing)

            // Center glowing pupil
            canvas.drawCircle(cx, cy, coreR * 0.19f, blackPaint)
            pupilStroke.color = Color.argb(255, minOf(255, r + 55), minOf(255, g + 45), minOf(255, b + 45))
            pupilStroke.strokeWidth = coreR * 0.07f
            canvas.drawCircle(cx, cy, coreR * 0.11f, pupilStroke)
            canvas.restore()
        }
    }

    /**
     * Tiny 48dp x 48dp laptop/PC arrow cursor dynamically colored to match Maya's ring color!
     */
    private class PcArrowCursorView(ctx: Context, initialColor: Int) : View(ctx) {
        private var cursorColor = initialColor
        private var clickProgress = 0f

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = initialColor
            style = Paint.Style.FILL
        }
        private val outerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EE000000")
            style = Paint.Style.STROKE
            strokeWidth = 4.2f
            strokeJoin = Paint.Join.ROUND
        }
        private val innerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DDFFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            strokeJoin = Paint.Join.ROUND
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = initialColor
            style = Paint.Style.STROKE
            strokeWidth = 3.6f
        }
        private val arrowPath = Path()

        fun setCursorColor(color: Int) {
            cursorColor = color
            fillPaint.color = color
            ripplePaint.color = color
            invalidate()
        }

        fun setClickProgress(p: Float) {
            clickProgress = p.coerceIn(0f, 1f)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val d = resources.displayMetrics.density
            val tipX = 6f * d
            val tipY = 6f * d

            if (clickProgress > 0.02f) {
                val r = (5f + clickProgress * 16f) * d
                ripplePaint.alpha = ((1f - clickProgress) * 230).toInt()
                canvas.drawCircle(tipX, tipY, r, ripplePaint)
            }

            // Slight crisp press scale when clicking
            val scale = if (clickProgress > 0.02f && clickProgress < 0.65f) 0.88f else 1.0f
            val s = d * 0.88f * scale
            arrowPath.reset()
            arrowPath.moveTo(tipX, tipY)
            arrowPath.lineTo(tipX, tipY + 21f * s)
            arrowPath.lineTo(tipX + 5.2f * s, tipY + 15.8f * s)
            arrowPath.lineTo(tipX + 9.0f * s, tipY + 23.8f * s)
            arrowPath.lineTo(tipX + 12.2f * s, tipY + 22.4f * s)
            arrowPath.lineTo(tipX + 8.4f * s, tipY + 14.4f * s)
            arrowPath.lineTo(tipX + 15.0f * s, tipY + 14.4f * s)
            arrowPath.close()

            canvas.drawPath(arrowPath, outerOutlinePaint)
            canvas.drawPath(arrowPath, fillPaint)
            canvas.drawPath(arrowPath, innerOutlinePaint)
        }
    }

    private class OverlayReticleView(
        ctx: Context,
        private val tx: Float,
        private val ty: Float,
        private val radius: Float,
        private val label: String,
        private val colorInt: Int
    ) : View(ctx) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt; style = Paint.Style.STROKE; strokeWidth = 6f
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(60, Color.red(colorInt), Color.green(colorInt), Color.blue(colorInt))
            style = Paint.Style.FILL
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
        private val textBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E60B0B12"); style = Paint.Style.FILL }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 30f }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawCircle(tx, ty, radius, fillPaint)
            canvas.drawCircle(tx, ty, radius, ringPaint)
            canvas.drawCircle(tx, ty, 9f, dotPaint)
            canvas.drawLine(tx - radius - 52f, ty - radius - 52f, tx - radius * 0.72f, ty - radius * 0.72f, ringPaint)
            if (label.isNotBlank()) {
                val tw = textPaint.measureText(label)
                val bx = (tx - tw / 2f - 18f).coerceIn(20f, (width - tw - 56f).coerceAtLeast(20f))
                val by = (ty - radius - 72f).coerceAtLeast(100f)
                canvas.drawRoundRect(bx, by, bx + tw + 36f, by + 50f, 25f, 25f, textBg)
                canvas.drawText(label, bx + 18f, by + 35f, textPaint)
            }
        }
    }

    private class BoundingBoxOverlayView(
        ctx: Context,
        boxesJson: String,
        private val colorInt: Int
    ) : View(ctx) {
        private val rects = mutableListOf<Triple<Int, android.graphics.Rect, String>>()
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorInt; style = Paint.Style.STROKE; strokeWidth = 3.5f }
        private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorInt; style = Paint.Style.FILL }
        private val tagTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f }

        init {
            try {
                val arr = org.json.JSONArray(boxesJson)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    rects.add(Triple(
                        o.optInt("n", i + 1),
                        android.graphics.Rect(o.optInt("l"), o.optInt("t"), o.optInt("r"), o.optInt("b")),
                        o.optString("label", "")
                    ))
                }
            } catch (_: Throwable) {}
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            for ((num, r, _) in rects) {
                canvas.drawRect(r, boxPaint)
                val s = num.toString()
                val w = tagTxt.measureText(s) + 16f
                canvas.drawRoundRect(r.left.toFloat(), r.top.toFloat(), r.left + w, r.top + 32f, 8f, 8f, tagBg)
                canvas.drawText(s, r.left + 8f, r.top + 24f, tagTxt)
            }
        }
    }
}