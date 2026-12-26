package com.maya.optical

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * On-device Personal Text Vault (never exposed to cloud LLM) + LLM-Free Macro Storage + Optional Termux Bridge.
 */
class MayaVaultAndMacros(private val ctx: Context) {
    private val vaultPrefs = ctx.getSharedPreferences("maya_local_vault", Context.MODE_PRIVATE)
    private val macroPrefs = ctx.getSharedPreferences("maya_local_macros", Context.MODE_PRIVATE)
    private val lessonPrefs = ctx.getSharedPreferences("maya_ui_lessons", Context.MODE_PRIVATE)
    private val cfgPrefs = ctx.getSharedPreferences("maya_bridge_cfg", Context.MODE_PRIVATE)

    fun saveVaultItem(key: String, value: String): JSONObject {
        val k = key.trim().lowercase()
        if (k.isEmpty()) return JSONObject().put("ok", false).put("error", "Key required")
        vaultPrefs.edit().putString(k, value).apply()
        return JSONObject().put("ok", true).put("savedKey", k)
    }

    fun getVaultValue(key: String): String? = vaultPrefs.getString(key.trim().lowercase(), null)

    fun listVaultKeys(): JSONArray {
        val arr = JSONArray()
        vaultPrefs.all.keys.sorted().forEach { arr.put(it) }
        return arr
    }

    fun saveMacro(name: String, stepsJson: String): JSONObject {
        val n = name.trim().lowercase()
        if (n.isEmpty()) return JSONObject().put("ok", false).put("error", "Macro name required")
        macroPrefs.edit().putString(n, stepsJson).apply()
        return JSONObject().put("ok", true).put("savedMacro", n)
    }

    fun getMacro(name: String): String? = macroPrefs.getString(name.trim().lowercase(), null)

    fun listMacros(): JSONArray {
        val arr = JSONArray()
        macroPrefs.all.keys.sorted().forEach { arr.put(it) }
        return arr
    }

    fun callTermuxBridge(command: String): JSONObject {
        return try {
            val conn = URL(getBridgeUrl()).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 2000
            conn.readTimeout = 4000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use { it.write(JSONObject().put("cmd", command).toString().toByteArray()) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            JSONObject().put("ok", code in 200..299).put("code", code).put("output", body.take(800))
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "Termux bridge not running on 127.0.0.1:8765")
        }
    }

    fun saveUiLesson(appKey: String, lesson: String): JSONObject {
        val k = appKey.trim().lowercase().ifEmpty { "general" }
        val existing = lessonPrefs.getString(k, "") ?: ""
        val updated = (existing + "\n- " + lesson.trim()).trim().takeLast(1200)
        lessonPrefs.edit().putString(k, updated).apply()
        return JSONObject().put("ok", true).put("app", k)
    }

    fun getUiLessons(appKey: String): JSONObject {
        val k = appKey.trim().lowercase().ifEmpty { "general" }
        return JSONObject().put("ok", true).put("app", k).put("lessons", lessonPrefs.getString(k, "") ?: "")
    }

    fun setBridgeUrl(url: String): JSONObject {
        val clean = url.trim().ifEmpty { "http://127.0.0.1:8765/run" }
        val allowed = clean.startsWith("http://127.0.0.1:") ||
            clean.startsWith("http://localhost:") ||
            clean.startsWith("https://")
        if (!allowed) {
            return JSONObject().put("ok", false).put("error", "Blocked insecure bridge URL (only localhost or HTTPS allowed).")
        }
        cfgPrefs.edit().putString("bridge_url", clean).apply()
        return JSONObject().put("ok", true).put("url", clean)
    }

    fun getBridgeUrl(): String = cfgPrefs.getString("bridge_url", "http://127.0.0.1:8765/run") ?: "http://127.0.0.1:8765/run"

    fun exportAllJson(): JSONObject {
        val vObj = JSONObject()
        vaultPrefs.all.forEach { (k, v) -> if (v is String) vObj.put(k, v) }
        val mObj = JSONObject()
        macroPrefs.all.forEach { (k, v) -> if (v is String) mObj.put(k, v) }
        val lObj = JSONObject()
        lessonPrefs.all.forEach { (k, v) -> if (v is String) lObj.put(k, v) }
        return JSONObject()
            .put("vault", vObj)
            .put("macros", mObj)
            .put("uiLessons", lObj)
            .put("bridgeUrl", getBridgeUrl())
            .put("customBlocklist", MayaBlocklist.listCustom())
    }

    fun importAllJson(raw: String): JSONObject {
        return try {
            val root = JSONObject(raw)
            root.optJSONObject("vault")?.let { vObj ->
                val ed = vaultPrefs.edit()
                vObj.keys().forEach { k -> ed.putString(k, vObj.optString(k)) }
                ed.apply()
            }
            root.optJSONObject("macros")?.let { mObj ->
                val ed = macroPrefs.edit()
                mObj.keys().forEach { k -> ed.putString(k, mObj.optString(k)) }
                ed.apply()
            }
            root.optJSONObject("uiLessons")?.let { lObj ->
                val ed = lessonPrefs.edit()
                lObj.keys().forEach { k -> ed.putString(k, lObj.optString(k)) }
                ed.apply()
            }
            root.optString("bridgeUrl", "").takeIf { it.isNotBlank() }?.let { setBridgeUrl(it) }
            root.optJSONArray("customBlocklist")?.let { arr ->
                for (i in 0 until arr.length()) MayaBlocklist.addCustom(ctx, arr.optString(i))
            }
            JSONObject().put("ok", true)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Import failed")
        }
    }
}