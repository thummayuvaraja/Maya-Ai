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
 * v3.3 Rock-Solid Floating Optical Ring + Color-Synced Tiny PC Cursor:
 * - Direct in-process dispatch (ZERO background startService crashes -> Accessibility NEVER malfunctions!)
 * - Dual-stage Optical Core animation (3-Tomoe Sharingan <-> 3-Blade Mangekyo burst)
 * - Full color support: Red, Black/Obsidian, Multicolor/Rainbow, Purple, Silver, Gold, Cyan, Blue, Emerald, Pink, Orange, White
 * - Fixed-width container so spinning ring NEVER shakes or slides when subtitles update
 * - Tiny 48dp x 48dp color-synced PC arrow cursor (ZERO ColorOS warning)
 */
class MayaOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.maya.optical.OVERLAY_START"
        const val ACTION_STOP = "com.maya.optical.OVERLAY_STOP"

        private const val CH_ID = "maya_overlay_ch"
        private const val AUTO_OFF_MS = 20 * 60 * 1000L

        @Volatile var isRunning: Boolean = false
        @Volatile var isPaused: Boolean = false
        @Volatile var userHidOverlay: Boolean = false
        @Volatile var appInForeground: Boolean = false
        @Volatile var currentAccentHex: String = "#FF1F3D"
        @Volatile var isRainbowMode: Boolean = false
        @Volatile private var activeService: MayaOverlayService? = null

        @Volatile var onTogglePauseFromOverlay: ((Boolean) -> Unit)? = null
        @Volatile var onApprovalDecision: ((String, Boolean) -> Unit)? = null
        @Volatile var onSmartChipAction: ((String, String) -> Unit)? = null

        fun start(ctx: Context) {
            if (!Settings.canDrawOverlays(ctx)) return
            val existing = activeService
            if (existing != null && isRunning) {
                existing.postUi { existing.showFloatingWindow() }
                return
            }
            try {
                val i = Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_START)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Throwable) {}
        }

        fun stop(ctx: Context) {
            val existing = activeService
            if (existing != null) {
                existing.postUi { existing.stopSelf() }
            } else if (isRunning) {
                try { ctx.stopService(Intent(ctx, MayaOverlayService::class.java)) } catch (_: Throwable) {}
            }
        }

        fun setHiddenForAppForeground(ctx: Context, hidden: Boolean) {
            appInForeground = hidden
            activeService?.let { svc ->
                svc.postUi { svc.applyForegroundVisibility() }
            }
        }

        fun setPassThroughTemporarily(durationMs: Long = 380L) {
            activeService?.let { svc ->
                svc.postUi { svc.makeRingPassThrough(durationMs) }
            }
        }

        fun showGuide(ctx: Context, x: Float, y: Float, radius: Float, label: String) {
            activeService?.let { svc ->
                svc.postUi {
                    svc.showFloatingWindow()
                    svc.showReticle(x, y, radius, label, 4500L)
                }
            }
        }

        fun showCursor(ctx: Context, x: Float, y: Float, label: String) {
            activeService?.let { svc ->
                svc.postUi { svc.glideCursorTo(x, y, true) }
            }
        }

        fun showCursorSwipe(ctx: Context, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 320L, label: String = "SWIPE") {
            activeService?.let { svc ->
                svc.postUi { svc.dragCursorPath(x1, y1, x2, y2, durationMs.coerceIn(140L, 900L)) }
            }
        }

        fun updateShield(ctx: Context, blocked: Boolean) {
            activeService?.let { svc ->
                svc.postUi {
                    svc.shieldOn = blocked
                    svc.refreshOrbVisuals()
                }
            }
        }

        fun updateSubtitle(ctx: Context, text: String) {
            activeService?.let { svc ->
                svc.postUi {
                    val txt = text.trim()
                    svc.subtitleBox?.text = txt
                    svc.subtitleBox?.visibility = if (svc.subtitlesEnabled && txt.isNotEmpty() && !appInForeground) View.VISIBLE else View.GONE
                }
            }
        }

        fun setCursorVisible(ctx: Context, visible: Boolean) {
            activeService?.let { svc ->
                svc.postUi {
                    svc.cursorEnabled = visible
                    svc.applyForegroundVisibility()
                }
            }
        }

        fun setSubtitlesVisible(ctx: Context, visible: Boolean) {
            activeService?.let { svc ->
                svc.postUi {
                    svc.subtitlesEnabled = visible
                    svc.subtitleBox?.visibility = if (visible && !svc.subtitleBox?.text.isNullOrBlank() && !appInForeground) View.VISIBLE else View.GONE
                }
            }
        }

        fun setAccentColor(ctx: Context, hexOrMode: String) {
            val clean = hexOrMode.trim()
            val rainbow = clean.equals("rainbow", true) || clean.equals("multicolor", true)
            isRainbowMode = rainbow
            if (!rainbow) currentAccentHex = clean
            try {
                ctx.getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("accent_hex", if (rainbow) "rainbow" else clean)
                    .apply()
            } catch (_: Throwable) {}
            activeService?.let { svc ->
                svc.postUi {
                    svc.rainbowMode = rainbow
                    if (!rainbow) {
                        try { svc.accentColor = Color.parseColor(clean) } catch (_: Throwable) {}
                    }
                    svc.refreshOrbVisuals()
                }
            }
        }

        fun showBoxes(ctx: Context, boxesJson: String) {
            activeService?.let { svc ->
                svc.postUi { svc.showBoundingBoxes(boxesJson) }
            }
        }

        fun showApprovalCard(ctx: Context, reqId: String, title: String, detail: String) {
            activeService?.let { svc ->
                svc.postUi {
                    svc.showFloatingWindow()
                    svc.showApprovalPopup(reqId, title, detail)
                }
            }
        }

        fun setHudState(ctx: Context, stateName: String) {
            activeService?.let { svc ->
                svc.postUi {
                    svc.hudState = stateName.lowercase()
                    svc.refreshOrbVisuals()
                }
            }
        }

        fun showSmartChip(ctx: Context, preview: String, fullText: String) {
            activeService?.let { svc ->
                svc.postUi {
                    svc.showFloatingWindow()
                    svc.showClipboardChip(preview, fullText)
                }
            }
        }

        fun setPausedState(ctx: Context, paused: Boolean) {
            isPaused = paused
            activeService?.let { svc ->
                svc.postUi { svc.refreshOrbVisuals() }
            }
        }
    }

    private lateinit var wm: WindowManager
    private var rootWrap: LinearLayout? = null
    private var rootParams: WindowManager.LayoutParams? = null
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
    private var rainbowMode: Boolean = false
    private var subtitlesEnabled: Boolean = true
    private var shieldOn: Boolean = false
    private var hudState: String = "listen"
    private val handler = Handler(Looper.getMainLooper())
    private val autoOffRunnable = Runnable {
        if (!MayaLiveService.isRunning) stopSelf()
    }

    private fun postUi(block: () -> Unit) {
        handler.post {
            try { block() } catch (_: Throwable) {}
            handler.removeCallbacks(autoOffRunnable)
            handler.postDelayed(autoOffRunnable, AUTO_OFF_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeService = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val savedHex = getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
            .getString("accent_hex", currentAccentHex) ?: "#FF1F3D"
        if (savedHex.equals("rainbow", true) || savedHex.equals("multicolor", true)) {
            rainbowMode = true
            isRainbowMode = true
        } else {
            rainbowMode = false
            isRainbowMode = false
            currentAccentHex = savedHex
            try { accentColor = Color.parseColor(savedHex) } catch (_: Throwable) {}
        }
        val dm = resources.displayMetrics
        cursorX = dm.widthPixels * 0.52f
        cursorY = dm.heightPixels * 0.48f
        ensureChannel()
        startForeground(101, buildNotif())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            userHidOverlay = true
            MayaLiveService.stop(this)
            stopSelf()
            return START_NOT_STICKY
        }
        showFloatingWindow()
        handler.removeCallbacks(autoOffRunnable)
        handler.postDelayed(autoOffRunnable, AUTO_OFF_MS)
        return START_STICKY
    }

    private fun makeRingPassThrough(durationMs: Long) {
        val rw = rootWrap ?: return
        val rp = rootParams ?: return
        rp.flags = rp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm.updateViewLayout(rw, rp) } catch (_: Throwable) {}
        handler.postDelayed({
            val rw2 = rootWrap ?: return@postDelayed
            val rp2 = rootParams ?: return@postDelayed
            rp2.flags = rp2.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { wm.updateViewLayout(rw2, rp2) } catch (_: Throwable) {}
        }, durationMs)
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
        ringView?.setVisualState(c, isPaused, hudState, rainbowMode && !shieldOn && !isPaused)
        if (!rainbowMode) {
            cursorView?.setCursorColor(c)
        }
        val borderColor = if (isObsidianBlack(c)) Color.parseColor("#94A3B8") else c
        (subtitleBox?.background as? GradientDrawable)?.setStroke(
            2,
            Color.argb(105, Color.red(borderColor), Color.green(borderColor), Color.blue(borderColor))
        )
    }

    private fun isObsidianBlack(c: Int): Boolean =
        Color.red(c) < 35 && Color.green(c) < 35 && Color.blue(c) < 40

    private fun showFloatingWindow() {
        if (rootWrap != null || !Settings.canDrawOverlays(this)) {
            applyForegroundVisibility()
            return
        }

        val density = resources.displayMetrics.density
        val ringSizePx = (108 * density).toInt()
        val fixedContainerW = (resources.displayMetrics.widthPixels * 0.80f).toInt()

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.TRANSPARENT)
        }

        val orb = OpticalRingOverlayView(this, effectiveColor()) { liveColor ->
            if (rainbowMode && !shieldOn && !isPaused) {
                cursorView?.setCursorColor(liveColor)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ringSizePx, ringSizePx).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        ringView = orb

        val sub = TextView(this).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            textSize = 11.5f
            gravity = Gravity.CENTER
            setLineSpacing(2f, 1.05f)
            setTextColor(Color.parseColor("#F5F7FA"))
            setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
            maxWidth = (fixedContainerW - (12 * density).toInt())
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = (2 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18 * density
                setColor(Color.parseColor("#D40A0B10"))
                setStroke(2, Color.argb(105, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
            }
        }
        subtitleBox = sub

        outer.addView(orb)
        outer.addView(sub)

        val params = WindowManager.LayoutParams(
            fixedContainerW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (34 * density).toInt()
        }

        var initX = 0; var initY = 0
        var downX = 0f; var downY = 0f
        var moved = false
        var lastTapMs = 0L
        var longPressed = false
        val longPressTask = Runnable {
            if (!moved) {
                longPressed = true
                userHidOverlay = true
                MayaLiveService.stop(this@MayaOverlayService)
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
                                    // Never pause Maya on stray taps — only wake if idle! Say 'Close Maya' or 'Pause' to stop.
                                    if (!MayaLiveService.isRunning && !appInForeground) {
                                        isPaused = false
                                        refreshOrbVisuals()
                                        MayaLiveService.start(this@MayaOverlayService, autoGreet = false)
                                    }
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
            rootParams = params
            ensurePcCursor()
            refreshOrbVisuals()
            applyForegroundVisibility()
        } catch (_: Throwable) {}
    }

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
            duration = 230L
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
        val total = 140L + dragDurationMs
        val split = 140f / total.toFloat()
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
                text = label; textSize = 10.5f; setTextColor(Color.WHITE); setPadding(16, 8, 16, 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = 8 }
                background = GradientDrawable().apply { cornerRadius = 999f; setColor(Color.parseColor("#2AFFFFFF")) }
                setOnClickListener { removeApproval(); onSmartChipAction?.invoke(act, fullText) }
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
        activeService = null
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
        val openPi = android.app.PendingIntent.getActivity(
            this, 1011,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val closePi = android.app.PendingIntent.getService(
            this, 1012,
            Intent(this, MayaOverlayService::class.java).setAction(ACTION_STOP),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CH_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("Maya Optical Ring Active")
            .setContentText("Tap to open Maya, or Close to hide.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Close", closePi).build())
            .setOngoing(true)
            .build()
    }

    /**
     * Dual-stage Optical Core Ring:
     * - Idle/Listening: Iconic 3-Tomoe Sharingan rotating smoothly
     * - Thinking/Acting/Speaking: Evolves into glowing 3-Blade Mangekyo burst!
     * - Supports Obsidian Black (silver-white luminous rim) + Multicolor Rainbow spectrum!
     */
    private class OpticalRingOverlayView(
        ctx: Context,
        initialColor: Int,
        private val onLiveColorTick: (Int) -> Unit
    ) : View(ctx) {
        private var ringColor = initialColor
        private var paused = false
        private var state = "listen"
        private var rainbow = false
        private var angle = 0f
        private var pulse = 0f
        private val hsv = floatArrayOf(0f, 0.90f, 1.0f)

        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF050508"); style = Paint.Style.FILL
        }
        private val irisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val outerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        }
        private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val bladePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF060609"); style = Paint.Style.FILL
        }
        private val connectRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF060609"); style = Paint.Style.STROKE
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
                if (rainbow) {
                    hsv[0] = angle
                    onLiveColorTick(Color.HSVToColor(hsv))
                }
                invalidate()
            }
            start()
        }

        fun setVisualState(color: Int, isPaused: Boolean, hudState: String, isRainbow: Boolean) {
            ringColor = color
            paused = isPaused
            state = hudState
            rainbow = isRainbow
            alpha = if (paused) 0.55f else 1.0f
            invalidate()
        }

        fun stopAnim() { animator.cancel() }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val maxR = minOf(cx, cy)
            val coreR = maxR * 0.50f

            val activeCol = if (rainbow) {
                hsv[0] = angle
                Color.HSVToColor(hsv)
            } else ringColor

            val isStealthBlack = !rainbow && Color.red(activeCol) < 35 && Color.green(activeCol) < 35 && Color.blue(activeCol) < 40
            val rimCol = if (isStealthBlack) Color.parseColor("#E2E8F0") else activeCol
            val r = Color.red(rimCol)
            val g = Color.green(rimCol)
            val b = Color.blue(rimCol)

            // 1. Soft radial background glow
            val glowAlpha = if (paused) 40 else (110 + (pulse * 45).toInt())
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

            // 2. Counter-rotating orbital rings
            val isMangekyo = (state == "act" || state == "think" || state == "speak")
            val speedMult = if (isMangekyo) 2.2f else 1.0f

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

            // 3. Iris disc (Stealth Obsidian Black uses silver-lit charcoal core)
            canvas.drawCircle(cx, cy, coreR, blackPaint)
            val ir = if (isStealthBlack) 38 else Color.red(activeCol)
            val ig = if (isStealthBlack) 42 else Color.green(activeCol)
            val ib = if (isStealthBlack) 52 else Color.blue(activeCol)
            irisPaint.shader = RadialGradient(
                cx, cy, coreR * 0.88f,
                intArrayOf(
                    Color.argb(255, minOf(255, ir + 38), minOf(255, ig + 32), minOf(255, ib + 38)),
                    Color.argb(245, ir, ig, ib),
                    Color.argb(255, (ir * 0.30f).toInt(), (ig * 0.30f).toInt(), (ib * 0.30f).toInt())
                ),
                floatArrayOf(0.15f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, coreR * 0.86f, irisPaint)

            innerRingPaint.color = Color.argb(235, r, g, b)
            innerRingPaint.strokeWidth = coreR * 0.09f
            canvas.drawCircle(cx, cy, coreR * 0.96f, innerRingPaint)

            // 4. Dual-Stage Optical Core: 3-Tomoe Sharingan (calm) <-> 3-Blade Mangekyo (active burst)
            canvas.save()
            canvas.rotate(angle * (if (isMangekyo) 1.35f else 0.55f), cx, cy)
            if (isMangekyo) {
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
                connectRing.strokeWidth = coreR * 0.13f
                canvas.drawCircle(cx, cy, coreR * 0.38f, connectRing)
            } else {
                // Classic 3-Tomoe Sharingan
                connectRing.strokeWidth = coreR * 0.065f
                val tomoeR = coreR * 0.54f
                canvas.drawCircle(cx, cy, tomoeR, connectRing)
                for (k in 0 until 3) {
                    canvas.save()
                    canvas.rotate(k * 120f, cx, cy)
                    val tx = cx
                    val ty = cy - tomoeR
                    canvas.drawCircle(tx, ty, coreR * 0.12f, bladePaint)
                    bladePath.reset()
                    bladePath.moveTo(tx + coreR * 0.09f, ty - coreR * 0.04f)
                    bladePath.quadTo(tx + coreR * 0.24f, ty + coreR * 0.04f, tx + coreR * 0.14f, ty + coreR * 0.19f)
                    bladePath.quadTo(tx + coreR * 0.10f, ty + coreR * 0.08f, tx + coreR * 0.02f, ty + coreR * 0.06f)
                    bladePath.close()
                    canvas.drawPath(bladePath, bladePaint)
                    canvas.restore()
                }
            }
            // Center pupil
            canvas.drawCircle(cx, cy, coreR * 0.19f, blackPaint)
            pupilStroke.color = Color.argb(255, minOf(255, r + 55), minOf(255, g + 45), minOf(255, b + 45))
            pupilStroke.strokeWidth = coreR * 0.07f
            canvas.drawCircle(cx, cy, coreR * 0.11f, pupilStroke)
            canvas.restore()
        }
    }

    /**
     * Tiny 48dp x 48dp PC arrow cursor dynamically colored to match Maya's ring color (including Black & Rainbow!).
     */
    private class PcArrowCursorView(ctx: Context, initialColor: Int) : View(ctx) {
        private var clickProgress = 0f

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = initialColor; style = Paint.Style.FILL
        }
        private val outerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EE000000"); style = Paint.Style.STROKE; strokeWidth = 4.2f; strokeJoin = Paint.Join.ROUND
        }
        private val innerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EEFFFFFF"); style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeJoin = Paint.Join.ROUND
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = initialColor; style = Paint.Style.STROKE; strokeWidth = 3.6f
        }
        private val arrowPath = Path()

        fun setCursorColor(color: Int) {
            fillPaint.color = color
            val isBlack = Color.red(color) < 35 && Color.green(color) < 35 && Color.blue(color) < 40
            ripplePaint.color = if (isBlack) Color.parseColor("#E2E8F0") else color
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
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorInt; style = Paint.Style.STROKE; strokeWidth = 6f }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(60, Color.red(colorInt), Color.green(colorInt), Color.blue(colorInt)); style = Paint.Style.FILL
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