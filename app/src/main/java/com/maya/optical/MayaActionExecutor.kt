package com.maya.optical

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MayaActionExecutor(private val ctx: Context) {

    private fun editDist(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]; dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }

    fun openApp(name: String): JSONObject {
        val q = name.trim().lowercase()
        val pm = ctx.packageManager
        val wantClone = q.contains("clone") || q.contains("dual")

        // 1) Launch strictly in PRIMARY user profile via LauncherApps (prevents opening ColorOS hidden Instagram Clone!)
        fun launchPrimaryPackage(pkg: String, labelOverride: String? = null): JSONObject? {
            return try {
                val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
                val um = ctx.getSystemService(Context.USER_SERVICE) as android.os.UserManager
                val primaryUser = um.userProfiles.firstOrNull() ?: android.os.Process.myUserHandle()
                val acts = la.getActivityList(pkg, primaryUser)
                val first = acts.firstOrNull() ?: return null
                MayaAccessibilityService.instance?.closeSystemPanel()
                la.startMainActivity(first.componentName, primaryUser, null, null)
                JSONObject()
                    .put("ok", true)
                    .put("opened", labelOverride ?: first.label.toString())
                    .put("package", pkg)
            } catch (_: Throwable) {
                val launch = pm.getLaunchIntentForPackage(pkg) ?: return null
                MayaAccessibilityService.instance?.closeSystemPanel()
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                JSONObject().put("ok", true).put("opened", labelOverride ?: pkg).put("package", pkg)
            }
        }

        if (q == "maya" || q == "maya ai" || q == "maya optical") {
            return launchPrimaryPackage(ctx.packageName, "Maya")
                ?: JSONObject().put("ok", false).put("error", "Could not open Maya")
        }

        // Canonical primary package shortcuts (including OPPO ColorOS Notes/Notepad!)
        if (!wantClone) {
            val canonicalPkgs = when {
                q == "instagram" || q == "insta" -> listOf("com.instagram.android")
                q == "google" -> listOf("com.google.android.googlequicksearchbox")
                q == "whatsapp" -> listOf("com.whatsapp")
                q == "youtube" -> listOf("com.google.android.youtube")
                q.contains("notepad") || q == "notes" || q == "note" -> listOf(
                    "com.coloros.note", "com.oplus.notes", "com.oneplus.note",
                    "com.google.android.keep", "com.socialnmobile.dictapps.notepad.color.note",
                    "com.samsung.android.app.notes"
                )
                q == "uber" -> listOf("com.ubercab")
                q == "rapido" -> listOf("com.rapido.passenger")
                q == "ola" -> listOf("com.olacabs.customer")
                q == "blinkit" -> listOf("com.grofers.customerapp")
                else -> emptyList()
            }
            for (pkg in canonicalPkgs) {
                val res = launchPrimaryPackage(pkg)
                if (res != null) return res
            }
        }

        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val allApps = pm.queryIntentActivities(launcher, 0)
        val apps = if (wantClone) allApps else allApps.filter {
            val lbl = it.loadLabel(pm).toString().lowercase()
            !lbl.contains("clone") && !lbl.contains("dual") && !lbl.contains("parallel")
        }.ifEmpty { allApps }

        val searchTerms = if (q.contains("notepad")) listOf("notepad", "notes", "keep", "memo") else listOf(q)
        var hit: android.content.pm.ResolveInfo? = null
        for (term in searchTerms) {
            hit = apps.firstOrNull { it.loadLabel(pm).toString().trim().lowercase() == term }
                ?: apps.firstOrNull { it.loadLabel(pm).toString().trim().lowercase().startsWith(term) }
                ?: apps.firstOrNull {
                    val lbl = it.loadLabel(pm).toString().lowercase()
                    val pkg = it.activityInfo.packageName.lowercase()
                    lbl.contains(term) || pkg.contains(term)
                }
                ?: apps.minByOrNull { editDist(term, it.loadLabel(pm).toString().trim().lowercase()) }
                    ?.takeIf { editDist(term, it.loadLabel(pm).toString().trim().lowercase()) <= 3 }
            if (hit != null) break
        }
        return if (hit != null) {
            val pkg = hit.activityInfo.packageName
            val lbl = hit.loadLabel(pm).toString()
            if (!wantClone) {
                launchPrimaryPackage(pkg, lbl) ?: JSONObject().put("ok", false).put("error", "Launch intent missing")
            } else {
                val launch = pm.getLaunchIntentForPackage(pkg)
                if (launch != null) {
                    MayaAccessibilityService.instance?.closeSystemPanel()
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(launch)
                    JSONObject().put("ok", true).put("opened", lbl).put("package", pkg)
                } else {
                    JSONObject().put("ok", false).put("error", "Launch intent missing")
                }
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
            "play" -> {
                val tapped = MayaAccessibilityService.instance?.tapByText("Play") ?: false
                if (!tapped) dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
                JSONObject().put("ok", true).put("action", "play").put("tappedUi", tapped)
            }
            "pause" -> {
                val tapped = MayaAccessibilityService.instance?.tapByText("Pause") ?: false
                if (!tapped) dispatchMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
                JSONObject().put("ok", true).put("action", "pause").put("tappedUi", tapped)
            }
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

    /**
     * In-App First Search (ZERO unwanted Chrome/Google fallback!):
     * - Opens Chrome/Google ONLY when app explicitly says google/chrome/web/browser.
     * - For YouTube/Spotify/Maps/Play Store: uses native deep links.
     * - For OuterTune, WhatsApp, Instagram, or ANY other app (or "current"):
     *   opens the app (if not already open) and searches DIRECTLY inside the app via Accessibility!
     */
    fun searchInApp(app: String, query: String): JSONObject {
        val a = app.lowercase().trim()
        val enc = Uri.encode(query)
        return try {
            when {
                a.contains("youtube") -> {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$enc"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    JSONObject().put("ok", true).put("app", "YouTube").put("query", query)
                }
                a.contains("spotify") -> {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$enc"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    JSONObject().put("ok", true).put("app", "Spotify").put("query", query)
                }
                a.contains("map") -> {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$enc"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    JSONObject().put("ok", true).put("app", "Maps").put("query", query)
                }
                a.contains("play store") || a == "play" -> {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=$enc"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    JSONObject().put("ok", true).put("app", "Play Store").put("query", query)
                }
                a == "google" -> {
                    try {
                        val i = Intent(android.app.SearchManager.INTENT_ACTION_WEB_SEARCH)
                            .putExtra(android.app.SearchManager.QUERY, query)
                            .setPackage("com.google.android.googlequicksearchbox")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(i)
                        JSONObject().put("ok", true).put("app", "Google App").put("query", query)
                    } catch (_: Throwable) {
                        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$enc"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(i)
                        JSONObject().put("ok", true).put("app", "Google").put("query", query)
                    }
                }
                a == "chrome" || a == "browser" || a == "web" -> {
                    val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$enc"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    JSONObject().put("ok", true).put("app", "Chrome").put("query", query)
                }
                else -> {
                    // First priority: stay inside current app or open the requested app and search natively inside it!
                    val svc = MayaAccessibilityService.instance
                    if (a.isNotEmpty() && a != "current" && a != "this" && a != "app") {
                        val activePkg = MayaAccessibilityService.activePackage.lowercase()
                        if (!activePkg.contains(a.replace(" ", ""))) {
                            val opened = openApp(app)
                            if (opened.optBoolean("ok")) {
                                try { Thread.sleep(1150) } catch (_: Throwable) {}
                            }
                        }
                    }
                    if (svc != null) {
                        val searched = svc.searchInsideCurrentApp(query)
                        JSONObject()
                            .put("ok", searched)
                            .put("app", app.ifBlank { MayaAccessibilityService.activePackage })
                            .put("query", query)
                            .put("inApp", true)
                    } else {
                        JSONObject().put("ok", false).put("error", "Enable Maya Controls in Accessibility to search inside $app.")
                    }
                }
            }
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
                    val v = value.lowercase().trim()
                    val svc = MayaAccessibilityService.instance
                    // Priority 1: If user is inside an app and asks for generic "settings" (not phone/system settings), open IN-APP settings first!
                    if ((v.isEmpty() || v == "app" || v == "settings" || v == "in_app") && svc != null && !svc.isHomeScreen()) {
                        if (svc.openInAppSettings()) {
                            return JSONObject().put("ok", true).put("settings", "in_app").put("package", MayaAccessibilityService.activePackage)
                        }
                    }
                    svc?.closeSystemPanel()
                    val act = when (v) {
                        "wifi" -> Settings.ACTION_WIFI_SETTINGS
                        "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                        "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                        "overlay" -> Settings.ACTION_MANAGE_OVERLAY_PERMISSION
                        "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                        "hotspot", "tethering" -> Settings.ACTION_WIRELESS_SETTINGS
                        "nfc" -> Settings.ACTION_NFC_SETTINGS
                        "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
                        "wallpaper", "icons", "style" -> Intent.ACTION_SET_WALLPAPER
                        "storage", "cleanup" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                        "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
                        "sound" -> Settings.ACTION_SOUND_SETTINGS
                        "apps" -> Settings.ACTION_APPLICATION_SETTINGS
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
                JSONObject().put("ok", true).put("routine", "drive").put("note", "Floating Maya ring active, volume 85%.")
            }
            n.contains("night") -> {
                setDeviceControl("volume", "15")
                setDeviceControl("flashlight", "off")
                JSONObject().put("ok", true).put("routine", "night").put("note", "Low volume, torch off.")
            }
            else -> JSONObject().put("ok", true).put("routine", name)
        }
    }

    fun lookupContact(nameQuery: String): JSONObject {
        val q = nameQuery.trim()
        if (q.isEmpty()) return JSONObject().put("ok", false).put("error", "Empty contact name")
        return try {
            val arr = JSONArray()
            val cursor = ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$q%"),
                null
            )
            cursor?.use { c ->
                while (c.moveToNext() && arr.length() < 5) {
                    val name = c.getString(0).orEmpty()
                    val num = c.getString(1).orEmpty()
                    arr.put(JSONObject().put("name", name).put("number", num))
                }
            }
            JSONObject().put("ok", arr.length() > 0).put("matches", arr)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Grant Contacts permission.")
        }
    }

    fun setBrightness(percent: Int): JSONObject {
        val pct = percent.coerceIn(5, 100)
        return try {
            if (Settings.System.canWrite(ctx)) {
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (pct * 255) / 100)
                JSONObject().put("ok", true).put("brightness", pct)
            } else {
                // Hands-free fallback: pull down Quick Settings and drag brightness bar visually!
                val svc = MayaAccessibilityService.instance
                if (svc != null) {
                    svc.globalNav("quick_settings")
                    try { Thread.sleep(650) } catch (_: Throwable) {}
                    val dm = ctx.resources.displayMetrics
                    val y = dm.heightPixels * 0.42f
                    val targetX = dm.widthPixels * (0.14f + (pct / 100f) * 0.72f)
                    svc.tap(targetX, y, "BRIGHT $pct%")
                    JSONObject().put("ok", true).put("brightness", pct).put("viaQuickSettings", true)
                } else {
                    val i = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    JSONObject().put("ok", false).put("error", "Grant Modify System Settings permission for direct brightness.")
                }
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Brightness failed")
        }
    }

    fun openIrRemote(): JSONObject {
        for (pkgHint in listOf("ir remote", "o-remote", "remote", "mi remote", "peel", "ir")) {
            val res = openApp(pkgHint)
            if (res.optBoolean("ok")) return res
        }
        return JSONObject().put("ok", false).put("error", "No IR Remote app found—install OPPO IR Remote or Mi Remote first.")
    }

    fun setReminder(title: String, hour: Int, minute: Int): JSONObject {
        return try {
            val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                putExtra(AlarmClock.EXTRA_MESSAGE, title.ifBlank { "Maya Reminder" })
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(i)
            JSONObject().put("ok", true).put("reminder", title).put("time", "$hour:$minute")
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Reminder failed")
        }
    }

    fun getDeviceInfo(): JSONObject {
        return try {
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val charging = bm.isCharging
            JSONObject()
                .put("ok", true)
                .put("batteryPercent", pct)
                .put("charging", charging)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("androidVersion", Build.VERSION.RELEASE)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Info unavailable")
        }
    }

    fun listInstalledApps(): JSONObject {
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val arr = JSONArray()
        apps.map { it.loadLabel(pm).toString() }.distinct().sorted().take(80).forEach { arr.put(it) }
        return JSONObject().put("ok", true).put("count", arr.length()).put("apps", arr)
    }

    fun openAppInfo(appName: String): JSONObject {
        val q = appName.trim().lowercase()
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val hit = pm.queryIntentActivities(launcher, 0).firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(q) || it.activityInfo.packageName.lowercase().contains(q)
        } ?: return JSONObject().put("ok", false).put("error", "App not found: $appName")
        val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${hit.activityInfo.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return JSONObject().put("ok", true).put("openedInfo", hit.loadLabel(pm).toString())
    }

    fun exportMarkdown(filename: String, content: String): JSONObject {
        return try {
            val safe = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "maya_note.md" }
            val finalName = if (safe.endsWith(".md")) safe else "$safe.md"
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "MayaNotes").apply { mkdirs() }
            val f = File(dir, finalName)
            f.writeText(content)
            JSONObject().put("ok", true).put("saved", f.absolutePath)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Export failed")
        }
    }

    fun getPhoneHealth(): JSONObject {
        return try {
            val stat = StatFs(Environment.getDataDirectory().path)
            val totalGb = (stat.totalBytes / (1024.0 * 1024.0 * 1024.0))
            val freeGb = (stat.availableBytes / (1024.0 * 1024.0 * 1024.0))
            val usedGb = totalGb - freeGb

            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val ramTotalGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0)
            val ramAvailGb = mi.availMem / (1024.0 * 1024.0 * 1024.0)

            val batIntent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tempC = (batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
            val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val batPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

            JSONObject()
                .put("ok", true)
                .put("storageTotalGB", String.format("%.1f", totalGb))
                .put("storageUsedGB", String.format("%.1f", usedGb))
                .put("storageFreeGB", String.format("%.1f", freeGb))
                .put("ramTotalGB", String.format("%.1f", ramTotalGb))
                .put("ramFreeGB", String.format("%.1f", ramAvailGb))
                .put("batteryPercent", batPct)
                .put("charging", bm.isCharging)
                .put("batteryTempC", tempC)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("androidVersion", Build.VERSION.RELEASE)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Health check failed")
        }
    }

    fun uninstallApp(appName: String): JSONObject {
        val q = appName.trim().lowercase()
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0).filter { it.activityInfo.packageName != ctx.packageName }
        val hit = apps.firstOrNull {
            val lbl = it.loadLabel(pm).toString().lowercase()
            lbl == q || lbl.contains(q)
        } ?: return JSONObject().put("ok", false).put("error", "App not found: $appName")
        val pkg = hit.activityInfo.packageName
        val i = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return JSONObject().put("ok", true).put("uninstallDialogOpened", hit.loadLabel(pm).toString())
    }
}
