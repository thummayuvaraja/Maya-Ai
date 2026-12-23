package com.maya.optical

/**
 * Hard banking, UPI, wallet, and password-manager blocklist.
 * Automatically pauses Accessibility reading/tapping and Guide overlays when active.
 */
object MayaBlocklist {
    private val blockedSubstrings = listOf(
        "phonepe",
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "paytm",
        "bhim",
        "in.org.npci.upiapp",
        "cred",
        "mobikwik",
        "freecharge",
        "amazon.mShop.android.shopping",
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

    fun isBlocked(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val low = packageName.lowercase()
        return blockedSubstrings.any { low.contains(it) }
    }

    fun isOtpOrSensitiveText(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val low = text.lowercase()
        return listOf("otp", "one time password", "cvv", "mpin", "upi pin", "verification code", "2fa")
            .any { low.contains(it) }
    }
}
