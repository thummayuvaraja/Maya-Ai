package com.maya.optical

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Persistent ForegroundService for "Hey Maya" / "Hi Maya" / "Hello Maya" wake word.
 * Survives swiping Maya away from Recents on Android 13-17.
 * On wake: immediately opens the pure Optical Ring + color-synced PC cursor right on the Home Screen
 * and starts MayaLiveService natively (no jarring app launch needed when API key is saved!).
 */
class MayaWakeService : Service() {

    companion object {
        private const val CH_ID = "maya_wake_ch"
        @Volatile var running: Boolean = false

        fun start(ctx: Context) {
            val i = Intent(ctx, MayaWakeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, MayaWakeService::class.java))
        }
    }

    private var wake: MayaWakeWord? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_ID, "Maya Wake Word", NotificationManager.IMPORTANCE_MIN))
        }
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CH_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        startForeground(109, b
            .setContentTitle("Listening for 'Hey Maya'")
            .setContentText("Say 'Hey Maya' anytime to wake.")
            .setSmallIcon(R.drawable.ic_tile_maya)
            .setOngoing(true)
            .build()
        )
        wake = MayaWakeWord(this) {
            MayaSfx.playChime()
            MayaOverlayService.userHidOverlay = false
            MayaOverlayService.setHiddenForAppForeground(this, false)
            MayaOverlayService.start(this)
            MayaOverlayService.setCursorVisible(this, true)
            MayaOverlayService.setPausedState(this, false)

            val hasKey = !getSharedPreferences("maya_prefs", Context.MODE_PRIVATE)
                .getString("api_key", "")?.trim().isNullOrBlank()
            if (hasKey && !MayaOverlayService.appInForeground) {
                // Stay right on the Home Screen / current app with Optical Ring + live voice + cursor!
                MayaLiveService.start(this, autoGreet = true)
            } else {
                val i = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("auto_listen", true)
                }
                startActivity(i)
            }
        }.also { it.setEnabled(true) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        wake?.setEnabled(false)
        wake = null
        super.onDestroy()
    }
}
