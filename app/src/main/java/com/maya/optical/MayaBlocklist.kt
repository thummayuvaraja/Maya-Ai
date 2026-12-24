package com.maya.optical

import android.content.Context
import org.json.JSONArray

/**
 * Hard banking, UPI, wallet, and password-manager blocklist + user-editable custom app denylist.
 */
object MayaBlocklist {
    private const val PREFS = "maya_blocklist_prefs"
    private const val KEY_CUSTOM = "custom_blocked"

    private val defaultBlocked = listOf(
        "phonepe",
        "com.google.android.apps.nbu.paisa.user",
        "paytm",
        "bhim",
        "in.org.npci.upiapp",
        "cred",
        "mobikwik",
        "freecharge",
        "sbi",
        "yonosbi",
        "hdfc",
        "icici",
        "axisbank",
        "kotak",
        "bank",
        "upi",
        "bitwarden",
        "1password",
        "lastpass",
        "dashlane",
        "keepass",
        "authenticator"
    )

    @Volatile
    private var customBlocked: MutableSet<String> = mutableSetOf()

    fun loadCustom(ctx: Context) {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CUSTOM, "[]") ?: "[]"
        val set = mutableSetOf<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim().lowercase()
                if (s.isNotEmpty()) set.add(s)
            }
        } catch (_: Throwable) {}
        customBlocked = set
    }

    fun addCustom(ctx: Context, appHint: String): Boolean {
        val clean = appHint.trim().lowercase()
        if (clean.isEmpty()) return false
        val next = customBlocked.toMutableSet().apply { add(clean) }
        customBlocked = next
        save(ctx, next)
        return true
    }

    fun removeCustom(ctx: Context, appHint: String): Boolean {
        val clean = appHint.trim().lowercase()
        val next = customBlocked.toMutableSet().apply { remove(clean) }
        customBlocked = next
        save(ctx, next)
        return true
    }

    fun listCustom(): JSONArray {
        val arr = JSONArray()
        customBlocked.forEach { arr.put(it) }
        return arr
    }

    private fun save(ctx: Context, set: Set<String>) {
        val arr = JSONArray()
        set.forEach { arr.put(it) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CUSTOM, arr.toString()).apply()
    }

    fun isBlocked(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val low = packageName.lowercase()
        return defaultBlocked.any { low.contains(it) } || customBlocked.any { low.contains(it) }
    }

    fun isOtpOrSensitiveText(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val low = text.lowercase()
        return listOf("otp", "one time password", "cvv", "mpin", "upi pin", "verification code", "2fa")
            .any { low.contains(it) }
    }
}
