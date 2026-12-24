package com.maya.optical

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import kotlin.math.sqrt

/**
 * - Low-Battery Auto-Saver (< 15% and not charging): automatically shuts off heavy Screen Vision & floating overlay.
 * - Double-Shake to Wake / Stop: crisp shake triggers wake or instant kill-switch hands-free.
 */
class MayaSmartSensors(
    private val ctx: Context,
    private val onLowBattery: (Int) -> Unit,
    private val onDoubleShake: () -> Unit
) : SensorEventListener {

    private val sensorManager = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var accel: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var lastShakeTs = 0L
    private var shakeCount = 0
    private var lowBatTriggered = false
    private var started = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: return
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            val pct = (level * 100) / scale
            if (pct in 1..14 && !charging && !lowBatTriggered) {
                lowBatTriggered = true
                onLowBattery(pct)
            } else if (pct >= 18 || charging) {
                lowBatTriggered = false
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        try { ctx.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Throwable) {}
        try { accel?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) } } catch (_: Throwable) {}
    }

    fun stop() {
        if (!started) return
        started = false
        try { ctx.unregisterReceiver(batteryReceiver) } catch (_: Throwable) {}
        try { sensorManager.unregisterListener(this) } catch (_: Throwable) {}
    }

    override fun onSensorChanged(ev: SensorEvent?) {
        val v = ev?.values ?: return
        val gX = v[0] / SensorManager.GRAVITY_EARTH
        val gY = v[1] / SensorManager.GRAVITY_EARTH
        val gZ = v[2] / SensorManager.GRAVITY_EARTH
        val gForce = sqrt((gX * gX + gY * gY + gZ * gZ).toDouble())
        if (gForce > 2.45) {
            val now = System.currentTimeMillis()
            if (now - lastShakeTs > 260L) {
                if (now - lastShakeTs < 1100L) {
                    shakeCount++
                } else {
                    shakeCount = 1
                }
                lastShakeTs = now
                if (shakeCount >= 2) {
                    shakeCount = 0
                    onDoubleShake()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
