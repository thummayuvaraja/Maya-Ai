package com.maya.optical

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Persistent ForegroundService for silent "Hey Maya" / "Hi Maya" / "Hello Maya" wake word.
 * Notification is clickable (opens Maya) and includes a 1-tap "Turn Off" button so you can dismiss it anytime.
 */
class MayaWakeService : Service() {

    companion object {
        const val ACTION_STOP_WAKE = "com.maya.optical.STOP_WAKE"
        private const val CH_ID = "maya_wake_ch"
        @Volatile var running: Boolean = false
        @Volatile private var activeInstance: MayaWakeService? = null

        fun start(ctx: Context) {
            try {
                val i = Intent(ctx, MayaWakeService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Throwable) {}
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, MayaWakeService::class.java)) } catch (_: Throwable) {}
        }

        fun setPausedForLive(paused: Boolean) {
            activeInstance?.wake?.setPausedForLiveSession(paused)
        }
    }

    private var wake: MayaWakeWord? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        activeInstance = this
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_ID, "Maya Wake Word", NotificationManager.IMPORTANCE_MIN))
        }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPi = PendingIntent.getActivity(
            this, 1091, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, MayaWakeService::class.java).setAction(ACTION_STOP_WAKE)
        val stopPi = PendingIntent.getService(
            this, 1092, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CH_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        startForeground(109, b
            .setContentTitle("Maya Ready — Say 'Hey Maya'")
            .setContentText("Tap to open Maya, or Turn Off to dismiss.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Turn Off", stopPi).build())
            .setOngoing(true)
            .build()
        )
        wake = MayaWakeWord(this) {
            MayaSfx.playChime()
            MayaOverlayService.userHidOverlay = false
            val hasKey = !getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
                .getString("api_key", "")?.trim().isNullOrBlank()
            if (MayaOverlayService.appInForeground) {
                val i = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("auto_listen", true)
                }
                startActivity(i)
            } else if (hasKey) {
                MayaOverlayService.setHiddenForAppForeground(this, false)
                MayaOverlayService.start(this)
                MayaOverlayService.setCursorVisible(this, true)
                MayaOverlayService.setPausedState(this, false)
                val ok = MayaLiveService.start(this, autoGreet = true)
                if (!ok) {
                    val i = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra("auto_listen", true)
                    }
                    startActivity(i)
                }
            } else {
                val i = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("auto_listen", true)
                }
                startActivity(i)
            }
        }.also { it.setEnabled(true) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_WAKE) {
            getSharedPreferences("maya_prefs", Context.MODE_PRIVATE).edit().putBoolean("wake_enabled", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        activeInstance = null
        wake?.setEnabled(false)
        wake = null
        super.onDestroy()
    }
}
