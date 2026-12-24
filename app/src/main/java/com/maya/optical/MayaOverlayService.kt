package com.maya.optical

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.animation.ValueAnimator
import android.graphics.Paint
import android.graphics.Path
import android.widget.ImageView
import android.graphics.PixelFormat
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
import android.widget.LinearLayout
import android.widget.TextView

/**
 * v2.1 Home-Screen Floating Window:
 * - Draggable Optical Mini-Orb synced to Maya's color (Glowing = LIVE, Hollow/Dim = PAUSED)
 * - Compact 2-line Subtitle Box (toggleable by voice: show/hide subtitles)
 * - Live Animated Glowing Cursor + Tap Ripple showing every Accessibility tap/scroll
 * - 10-minute safety auto-stop + instant STOP button
 */
class MayaOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.maya.optical.OVERLAY_START"
        const val ACTION_STOP = "com.maya.optical.OVERLAY_STOP"
        const val ACTION_GUIDE = "com.maya.optical.OVERLAY_GUIDE"
        const val ACTION_CURSOR = "com.maya.optical.OVERLAY_CURSOR"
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

        private const val CH_ID = "maya_overlay_ch"
        private const val AUTO_OFF_MS = 10 * 60 * 1000L

        @Volatile var isRunning: Boolean = false
        @Volatile var isPaused: Boolean = false
        @Volatile var userHidOverlay: Boolean = false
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
    private var orbDot: View? = null
    private var statusText: TextView? = null
    private var subtitleBox: TextView? = null
    private var guideView: View? = null
    private var cursorView: PcArrowCursorView? = null
    private var cursorEnabled: Boolean = true
    private var approvalView: View? = null
    private var accentColor: Int = Color.parseColor("#FF1F3D")
    private var subtitlesEnabled: Boolean = true
    private var shieldOn: Boolean = false
    private var hudState: String = "listen"
    private val handler = Handler(Looper.getMainLooper())
    private val autoOffRunnable = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        ensureChannel()
        startForeground(101, buildNotif())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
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
                subtitleBox?.visibility = if (subtitlesEnabled && txt.isNotEmpty()) View.VISIBLE else View.GONE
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
                cursorView?.visibility = if (cursorEnabled) View.VISIBLE else View.GONE
            }
            ACTION_CURSOR -> {
                ensurePcCursor()
                cursorView?.glideTo(
                    intent.getFloatExtra("x", 540f),
                    intent.getFloatExtra("y", 960f),
                    intent.getStringExtra("label") ?: ""
                )
            }
            "NOOP_OLD_CURSOR" -> {
                showReticle(
                    intent.getFloatExtra("x", 540f),
                    intent.getFloatExtra("y", 960f),
                    42f,
                    intent.getStringExtra("label") ?: "TAP",
                    950L
                )
            }
            else -> showFloatingWindow()
        }
        handler.removeCallbacks(autoOffRunnable)
        handler.postDelayed(autoOffRunnable, AUTO_OFF_MS)
        return START_STICKY
    }

    private fun refreshOrbVisuals() {
        val color = when {
            shieldOn -> Color.parseColor("#FFB020")
            isPaused -> Color.parseColor("#6B7280")
            hudState == "think" -> Color.parseColor("#818CF8")
            hudState == "act" -> Color.parseColor("#10B981")
            else -> accentColor
        }
        statusText?.text = when {
            shieldOn -> "SHIELD"
            isPaused -> "PAUSED"
            hudState == "think" -> "THINKING"
            hudState == "act" -> "ACTING"
            else -> "MAYA"
        }
        statusText?.setTextColor(color)
        orbDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.BLACK)
            setStroke(if (isPaused) 2 else 5, color)
        }
        orbDot?.alpha = if (isPaused) 0.55f else 1.0f
        (rootWrap?.getChildAt(0)?.background as? GradientDrawable)?.setStroke(2, color)
    }

    private fun showFloatingWindow() {
        if (rootWrap != null || !Settings.canDrawOverlays(this)) return

        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(22, 14, 18, 14)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.parseColor("#EA090A0F"))
                setStroke(2, accentColor)
            }
        }

        val dot = ImageView(this).apply {
            setImageResource(R.drawable.ic_widget_maya)
            layoutParams = LinearLayout.LayoutParams(92, 92).apply { rightMargin = 12 }
            setPadding(4, 4, 4, 4)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.BLACK)
                setStroke(4, accentColor)
            }
        }
        orbDot = dot

        val tv = TextView(this).apply {
            text = "MAYA"
            textSize = 11f
            letterSpacing = 0.16f
            setTextColor(accentColor)
        }
        statusText = tv

        val openBtn = TextView(this).apply {
            text = "OPEN"
            textSize = 9.5f
            setTextColor(Color.parseColor("#E5E7EB"))
            setPadding(16, 6, 16, 6)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 14 }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.parseColor("#26FFFFFF"))
            }
            setOnClickListener {
                val i = Intent(this@MayaOverlayService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(i)
            }
        }

        val stopBtn = TextView(this).apply {
            text = "✕"
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(16, 6, 16, 6)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 10 }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.parseColor("#B80C21"))
            }
            setOnClickListener { stopSelf() }
        }

        bar.addView(dot)
        bar.addView(tv)
        bar.addView(openBtn)
        bar.addView(stopBtn)

        // Compact 2-line floating subtitle card (hidden until Maya speaks, toggleable by voice!)
        val sub = TextView(this).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            textSize = 11.5f
            setTextColor(Color.parseColor("#F3F4F6"))
            setPadding(20, 10, 20, 10)
            maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8 }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f
                setColor(Color.parseColor("#DC0B0C12"))
                setStroke(1, Color.parseColor("#33FFFFFF"))
            }
        }
        subtitleBox = sub

        outer.addView(bar)
        outer.addView(sub)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 104
        }

        // Drag anywhere OR quick tap orb/label to Pause/Resume live listening
        var initX = 0; var initY = 0
        var downX = 0f; var downY = 0f
        var moved = false
        bar.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    downX = ev.rawX; downY = ev.rawY
                    moved = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - downX).toInt()
                    val dy = (ev.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    params.x = initX + dx
                    params.y = initY + dy
                    try { wm.updateViewLayout(outer, params) } catch (_: Throwable) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        isPaused = !isPaused
                        refreshOrbVisuals()
                        onTogglePauseFromOverlay?.invoke(isPaused)
                    }
                    false
                }
                else -> false
            }
        }

        try {
            wm.addView(outer, params)
            rootWrap = outer
            refreshOrbVisuals()
            ensurePcCursor()
        } catch (_: Throwable) {}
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
            handler.postDelayed({ removeGuide() }, 6000L)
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
        val tView = TextView(this).apply {
            text = title
            textSize = 14f
            setTextColor(Color.WHITE)
        }
        val dView = TextView(this).apply {
            text = detail
            textSize = 12f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 8, 0, 18)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnOk = TextView(this).apply {
            text = "APPROVE"
            textSize = 11.5f
            setTextColor(Color.WHITE)
            setPadding(28, 12, 28, 12)
            background = GradientDrawable().apply { cornerRadius = 999f; setColor(Color.parseColor("#16A34A")) }
            setOnClickListener {
                removeApproval()
                onApprovalDecision?.invoke(reqId, true)
            }
        }
        val btnNo = TextView(this).apply {
            text = "CANCEL"
            textSize = 11.5f
            setTextColor(Color.WHITE)
            setPadding(28, 12, 28, 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 16 }
            background = GradientDrawable().apply { cornerRadius = 999f; setColor(Color.parseColor("#DC2626")) }
            setOnClickListener {
                removeApproval()
                onApprovalDecision?.invoke(reqId, false)
            }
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
                NotificationChannel(CH_ID, "Maya Floating Controls", NotificationManager.IMPORTANCE_LOW)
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
            .setContentTitle("Maya Floating Core Active")
            .setContentText("Tap orb to pause/resume, or ✕ to close.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setOngoing(true)
            .build()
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
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.FILL
        }
        private val textBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60B0B12"); style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 30f
        }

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
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt; style = Paint.Style.STROKE; strokeWidth = 3.5f
        }
        private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt; style = Paint.Style.FILL
        }
        private val tagTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 24f
        }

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

    private fun ensurePcCursor() {
        if (cursorView != null || !Settings.canDrawOverlays(this)) return
        val cv = PcArrowCursorView(this, accentColor)
        cv.visibility = if (cursorEnabled) View.VISIBLE else View.GONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        try {
            wm.addView(cv, params)
            cursorView = cv
        } catch (_: Throwable) {}
    }

    private class PcArrowCursorView(ctx: Context, private val ringColor: Int) : View(ctx) {
        private var cx = ctx.resources.displayMetrics.widthPixels * 0.52f
        private var cy = ctx.resources.displayMetrics.heightPixels * 0.48f
        private var rippleR = 0f
        private var rippleAlpha = 0

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 3.2f; strokeJoin = Paint.Join.ROUND
        }
        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ringColor; style = Paint.Style.STROKE; strokeWidth = 4.5f
        }

        fun glideTo(nx: Float, ny: Float, label: String) {
            val sx = cx; val sy = cy
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 260L
                addUpdateListener { a ->
                    val f = a.animatedValue as Float
                    cx = sx + (nx - sx) * f
                    cy = sy + (ny - sy) * f
                    if (f > 0.72f) {
                        val rf = (f - 0.72f) / 0.28f
                        rippleR = 14f + rf * 34f
                        rippleAlpha = ((1f - rf) * 220).toInt()
                    } else {
                        rippleAlpha = 0
                    }
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (rippleAlpha > 5) {
                ripplePaint.alpha = rippleAlpha
                canvas.drawCircle(cx, cy, rippleR, ripplePaint)
            }
            // Crisp laptop/PC arrow pointer scaled cleanly to phone density
            val s = resources.displayMetrics.density * 0.95f
            val path = Path().apply {
                moveTo(cx, cy)
                lineTo(cx, cy + 22f * s)
                lineTo(cx + 5.5f * s, cy + 16.5f * s)
                lineTo(cx + 9.5f * s, cy + 25f * s)
                lineTo(cx + 12.8f * s, cy + 23.5f * s)
                lineTo(cx + 8.8f * s, cy + 15f * s)
                lineTo(cx + 15.5f * s, cy + 15f * s)
                close()
            }
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, borderPaint)
        }
    }
}