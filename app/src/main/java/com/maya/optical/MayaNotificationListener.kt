package com.maya.optical

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

class MayaNotificationListener : NotificationListenerService() {

    companion object {
        private val buffer = CopyOnWriteArrayList<JSONObject>()

        fun getRecent(limit: Int = 8): JSONArray {
            val arr = JSONArray()
            for (item in buffer.take(limit)) arr.put(item)
            return arr
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val pkg = n.packageName ?: return
        if (pkg == packageName || MayaBlocklist.isBlocked(pkg)) return
        val extras = n.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        if (MayaBlocklist.isOtpOrSensitiveText(text) || MayaBlocklist.isOtpOrSensitiveText(title)) return
        val o = JSONObject()
            .put("app", pkg)
            .put("title", title.take(60))
            .put("text", text.take(120))
            .put("time", n.postTime)
        buffer.add(0, o)
        while (buffer.size > 20) buffer.removeAt(buffer.lastIndex)
    }
}
