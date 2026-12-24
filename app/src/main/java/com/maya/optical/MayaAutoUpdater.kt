package com.maya.optical

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Checks thummayuvaraja/Maya-Ai GitHub Releases for a newer signed APK,
 * downloads it directly inside the app with live progress, and triggers Android's 1-tap Update installer.
 */
class MayaAutoUpdater(private val ctx: Context) {

    companion object {
        private const val REPO_API = "https://api.github.com/repos/thummayuvaraja/Maya-Ai/releases/latest"
    }

    fun checkForUpdate(onResult: (JSONObject) -> Unit) {
        thread(isDaemon = true) {
            try {
                val conn = URL(REPO_API).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 5000
                conn.readTimeout = 6000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "Maya-Android-Updater")
                val code = conn.responseCode
                if (code !in 200..299) {
                    onResult(JSONObject().put("ok", false).put("hasUpdate", false).put("currentCode", BuildConfig.VERSION_CODE))
                    return@thread
                }
                val body = conn.inputStream.bufferedReader().readText()
                val rel = JSONObject(body)
                val tag = rel.optString("tag_name", "")
                val remoteCode = Regex("""\d+""").find(tag)?.value?.toIntOrNull() ?: 0
                val releaseName = rel.optString("name", tag)
                val assets = rel.optJSONArray("assets")
                var apkUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val nm = a.optString("name", "")
                        if (nm.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url", "")
                            break
                        }
                    }
                }
                val hasUpdate = remoteCode > BuildConfig.VERSION_CODE && apkUrl.isNotBlank()
                onResult(
                    JSONObject()
                        .put("ok", true)
                        .put("hasUpdate", hasUpdate)
                        .put("currentCode", BuildConfig.VERSION_CODE)
                        .put("currentName", BuildConfig.VERSION_NAME)
                        .put("remoteCode", remoteCode)
                        .put("remoteName", releaseName)
                        .put("apkUrl", apkUrl)
                )
            } catch (e: Exception) {
                onResult(JSONObject().put("ok", false).put("hasUpdate", false).put("error", e.message ?: "Check failed"))
            }
        }
    }

    fun downloadAndInstall(apkUrl: String, onProgress: (Int) -> Unit, onError: (String) -> Unit) {
        thread(isDaemon = true) {
            try {
                val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
                val outFile = File(dir, "maya-update.apk")
                val conn = URL(apkUrl).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 8000
                conn.readTimeout = 20000
                val total = conn.contentLengthLong.coerceAtLeast(1L)
                var downloaded = 0L
                conn.inputStream.use { inp ->
                    FileOutputStream(outFile).use { out ->
                        val buf = ByteArray(16384)
                        var n: Int
                        var lastPct = -1
                        while (inp.read(buf).also { n = it } != -1) {
                            out.write(buf, 0, n)
                            downloaded += n
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                ctx.startActivity(intent)
            } catch (e: Exception) {
                onError(e.message ?: "Download failed")
            }
        }
    }
}
