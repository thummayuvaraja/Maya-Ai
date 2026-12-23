package com.maya.optical

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating cinematic Stop Pill + Guide Mode highlight reticle + 10-minute auto-stop safety cap.
 */
class MayaOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.maya.optical.OVERLAY_START"
        const val ACTION_STOP = "com.maya.optical.OVERLAY_STOP"
        const val ACTION_GUIDE = "com.maya.optical.OVERLAY_GUIDE"
        const val ACTION_SHIELD = "com.maya.optical.OVERLAY_SHIELD"
        private const val CH_ID = "maya_overlay_ch"
        private const val AUTO_OFF_MS = 10 * 60 * 1000L // 10-minute safety cap

        fun start(ctx: Context) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, MayaOverlayService::class.java).setAction(ACTION_STOP))
        }

        fun showGuide(ctx: Context, x: Float, y: Float, radius: Float, label: String) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).apply {
                action = ACTION_GUIDE
                putExtra("x", x)
                putExtra("y", y)
                putExtra("r", radius)
                putExtra("label", label)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun updateShield(ctx: Context, blocked: Boolean) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, MayaOverlayService::class.java).apply {
                action = ACTION_SHIELD
                putExtra("blocked", blocked)
            }
            ctx.startService(i)
        }
    }

    private lateinit var wm: WindowManager
    private var pillView: LinearLayout? = null
    private var statusText: TextView? = null
    private var guideView: GuideCanvasView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val autoOffRunnable = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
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
            ACTION_SHIELD -> {
                val blocked = intent.getBooleanExtra("blocked", false)
                statusText?.text = if (blocked) "SHIELD ON" else "MAYA LIVE"
                statusText?.setTextColor(if (blocked) Color.parseColor("#FFB020") else Color.parseColor("#FF2E4D"))
            }
            ACTION_GUIDE -> {
                showPill()
                val x = intent.getFloatExtra("x", 540f)
                val y = intent.getFloatExtra("y", 960f)
                val r = intent.getFloatExtra("r", 92f)
                val label = intent.getStringExtra("label") ?: "Tap here"
                showGuideReticle(x, y, r, label)
            }
            else -> showPill()
        }
        handler.removeCallbacks(autoOffRunnable)
        handler.postDelayed(autoOffRunnable, AUTO_OFF_MS)
        return START_STICKY
    }

    private fun showPill() {
        if (pillView != null || !Settings.canDrawOverlays(this)) return
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(28, 16, 22, 16)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.parseColor("#E60B0B12"))
                setStroke(2, Color.parseColor("#CCFF1F3D"))
            }
        }
        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(16, 16).apply { rightMargin = 14 }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FF1F3D"))
            }
        }
        val tv = TextView(this).apply {
            text = "MAYA LIVE"
            textSize = 11f
            letterSpacing = 0.14f
            setTextColor(Color.parseColor("#FF2E4D"))
        }
        statusText = tv
        val stopBtn = TextView(this).apply {
            text = "STOP"
            textSize = 10f
            setTextColor(Color.WHITE)
            setPadding(22, 8, 22, 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 20 }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.parseColor("#FF1F3D"))
            }
            setOnClickListener { stopSelf() }
        }
        wrap.addView(dot)
        wrap.addView(tv)
        wrap.addView(stopBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 110
        }

        // Allow dragging pill anywhere
        var initX = 0
        var initY = 0
        var downX = 0f
        var downY = 0f
        wrap.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    downX = ev.rawX; downY = ev.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (ev.rawX - downX).toInt()
                    params.y = initY + (ev.rawY - downY).toInt()
                    try { wm.updateViewLayout(wrap, params) } catch (_: Throwable) {}
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(wrap, params)
            pillView = wrap
        } catch (_: Throwable) {}
    }

    private fun showGuideReticle(x: Float, y: Float, r: Float, label: String) {
        removeGuide()
        val view = GuideCanvasView(this, x, y, r, label)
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

    private fun removeGuide() {
        guideView?.let {
            try { wm.removeView(it) } catch (_: Throwable) {}
        }
        guideView = null
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        removeGuide()
        pillView?.let {
            try { wm.removeView(it) } catch (_: Throwable) {}
        }
        pillView = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, "Maya Live Controls", NotificationManager.IMPORTANCE_LOW)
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
            .setContentTitle("Maya is active")
            .setContentText("Tap Stop on the floating pill anytime. Auto-stops after 10 min.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setOngoing(true)
            .build()
    }

    private class GuideCanvasView(
        ctx: Context,
        private val tx: Float,
        private val ty: Float,
        private val radius: Float,
        private val label: String
    ) : View(ctx) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF1F3D")
            style = Paint.Style.STROKE
            strokeWidth = 7f
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#33FF1F3D")
            style = Paint.Style.FILL
        }
        private val textBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60B0B12")
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawCircle(tx, ty, radius, glowPaint)
            canvas.drawCircle(tx, ty, radius, ringPaint)
            canvas.drawCircle(tx, ty, radius + 22f, Paint(ringPaint).apply {
                strokeWidth = 2.5f
                alpha = 150
            })
            val tw = textPaint.measureText(label)
            val bx = (tx - tw / 2f - 24f).coerceIn(24f, (width - tw - 72f).coerceAtLeast(24f))
            val by = (ty - radius - 96f).coerceAtLeast(120f)
            canvas.drawRoundRect(bx, by, bx + tw + 48f, by + 64f, 32f, 32f, textBg)
            canvas.drawText(label, bx + 24f, by + 44f, textPaint)
        }
    }
}
