package com.maya.optical

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONObject

class MayaActionExecutor(private val ctx: Context) {

    fun openApp(name: String): JSONObject {
        val q = name.trim().lowercase()
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val hit = apps.firstOrNull {
            val label = it.loadLabel(pm).toString().lowercase()
            val pkg = it.activityInfo.packageName.lowercase()
            label == q || pkg == q || label.contains(q) || pkg.contains(q)
        }
        return if (hit != null) {
            val launch = pm.getLaunchIntentForPackage(hit.activityInfo.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                JSONObject().put("ok", true).put("opened", hit.loadLabel(pm).toString())
            } else {
                JSONObject().put("ok", false).put("error", "Launch intent missing")
            }
        } else {
            JSONObject().put("ok", false).put("error", "App not found: $name")
        }
    }

    fun mediaControl(action: String): JSONObject {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val act = action.lowercase().trim()
        return when (act) {
            "seek_forward_10s", "forward", "skip_forward", "ahead_10s" -> {
                val ok = MayaAccessibilityService.instance?.doubleTapSeek("right") ?: false
                if (!ok) dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                JSONObject().put("ok", true).put("action", "forward_10s").put("usedAccessibility", ok)
            }
            "seek_back_10s", "rewind", "back_10s" -> {
                val ok = MayaAccessibilityService.instance?.doubleTapSeek("left") ?: false
                if (!ok) dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_REWIND)
                JSONObject().put("ok", true).put("action", "back_10s").put("usedAccessibility", ok)
            }
            "play" -> { dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY); JSONObject().put("ok", true).put("action", "play") }
            "pause" -> { dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE); JSONObject().put("ok", true).put("action", "pause") }
            "stop" -> { dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_STOP); JSONObject().put("ok", true).put("action", "stop") }
            "next" -> { dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT); JSONObject().put("ok", true).put("action", "next") }
            "previous", "prev" -> { dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS); JSONObject().put("ok", true).put("action", "previous") }
            else -> { dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); JSONObject().put("ok", true).put("action", "toggle") }
        }
    }

    private fun dispatchMediaKey(am: AudioManager, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    fun searchInApp(app: String, query: String): JSONObject {
        val a = app.lowercase().trim()
        val enc = Uri.encode(query)
        return try {
            val intent = when {
                a.contains("youtube") -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$enc"))
                a.contains("spotify") -> Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$enc"))
                a.contains("map") -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$enc"))
                a.contains("play") -> Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$enc"))
                else -> Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query)
            }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            JSONObject().put("ok", true).put("app", app).put("query", query)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Search failed")
        }
    }

    fun setDeviceControl(kind: String, value: String): JSONObject {
        return try {
            when (kind.lowercase()) {
                "flashlight", "torch" -> {
                    val on = value.lowercase() in listOf("on", "true", "1", "enable")
                    val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val id = cm.cameraIdList.firstOrNull() ?: return JSONObject().put("ok", false).put("error", "No camera")
                    cm.setTorchMode(id, on)
                    JSONObject().put("ok", true).put("torch", on)
                }
                "volume" -> {
                    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val target = when (value.lowercase()) {
                        "up" -> (am.getStreamVolume(AudioManager.STREAM_MUSIC) + 2).coerceAtMost(max)
                        "down" -> (am.getStreamVolume(AudioManager.STREAM_MUSIC) - 2).coerceAtLeast(0)
                        "mute" -> 0
                        else -> ((value.toIntOrNull() ?: 50).coerceIn(0, 100) * max) / 100
                    }
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    JSONObject().put("ok", true).put("volume", target)
                }
                "alarm" -> {
                    val parts = value.split(":")
                    val h = parts.getOrNull(0)?.toIntOrNull() ?: 7
                    val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, h)
                        putExtra(AlarmClock.EXTRA_MINUTES, m)
                        putExtra(AlarmClock.EXTRA_MESSAGE, "Maya Alarm")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(i)
                    JSONObject().put("ok", true).put("alarm", "$h:$m")
                }
                "timer" -> {
                    val sec = value.toIntOrNull() ?: 60
                    val i = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, sec)
                        putExtra(AlarmClock.EXTRA_MESSAGE, "Maya Timer")
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(i)
                    JSONObject().put("ok", true).put("timerSeconds", sec)
                }
                "settings" -> {
                    val act = when (value.lowercase()) {
                        "wifi" -> Settings.ACTION_WIFI_SETTINGS
                        "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                        "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                        "overlay" -> Settings.ACTION_MANAGE_OVERLAY_PERMISSION
                        "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                        else -> Settings.ACTION_SETTINGS
                    }
                    ctx.startActivity(Intent(act).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    JSONObject().put("ok", true).put("settings", value)
                }
                else -> JSONObject().put("ok", false).put("error", "Unknown control: $kind")
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Control failed")
        }
    }

    fun runRoutine(name: String): JSONObject {
        val n = name.lowercase().trim()
        return when {
            n.contains("study") -> {
                setDeviceControl("volume", "25")
                JSONObject().put("ok", true).put("routine", "study").put("note", "Volume lowered to 25% for focus.")
            }
            n.contains("drive") -> {
                setDeviceControl("volume", "85")
                MayaOverlayService.start(ctx)
                JSONObject().put("ok", true).put("routine", "drive").put("note", "Floating Maya pill active, volume 85%.")
            }
            n.contains("night") -> {
                setDeviceControl("volume", "15")
                setDeviceControl("flashlight", "off")
                JSONObject().put("ok", true).put("routine", "night").put("note", "Low volume, torch off.")
            }
            else -> JSONObject().put("ok", true).put("routine", name)
        }
    }
}
