package com.puhalanthi.locateguard.data

import android.content.Context
import android.os.Build
import java.security.MessageDigest
import java.util.UUID

class PrefsManager(context: Context) {
    private val prefs = context.getSharedPreferences("locateguard_prefs", Context.MODE_PRIVATE)

    fun getDeviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "lg-${UUID.randomUUID().toString().take(12)}"
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SERVER_URL, normalizeServerUrl(value)).apply()

    var authToken: String
        get() = prefs.getString(KEY_AUTH_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AUTH_TOKEN, value).apply()

    var adminUsername: String
        get() = prefs.getString(KEY_ADMIN_USER, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ADMIN_USER, value.trim()).apply()

    var isLoggedIn: Boolean
        get() = prefs.getBoolean(KEY_LOGGED_IN, false)
        set(value) = prefs.edit().putBoolean(KEY_LOGGED_IN, value).apply()

    var isOfflineMode: Boolean
        get() = prefs.getBoolean(KEY_OFFLINE_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_OFFLINE_MODE, value).apply()

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, "${Build.MANUFACTURER} ${Build.MODEL}")
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"
        set(value) = prefs.edit().putString(KEY_DEVICE_NAME, value.trim()).apply()

    var devicePhone: String
        get() = prefs.getString(KEY_DEVICE_PHONE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_PHONE, value.trim()).apply()

    var smsPin: String
        get() = prefs.getString(KEY_SMS_PIN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SMS_PIN, value.trim()).apply()

    var protectionEnabled: Boolean
        get() = prefs.getBoolean(KEY_PROTECTION_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_PROTECTION_ENABLED, value).apply()

    fun hasSavedLocalCredentials(): Boolean {
        return !prefs.getString(KEY_ADMIN_PASS_HASH, null).isNullOrBlank()
    }

    fun saveVerifiedAdminCredentials(username: String, password: String) {
        prefs.edit()
            .putString(KEY_ADMIN_USER, username.trim())
            .putString(KEY_ADMIN_PASS_HASH, sha256(password))
            .apply()
    }

    fun verifyOfflineAdmin(username: String, password: String): Boolean {
        val savedUser = prefs.getString(KEY_ADMIN_USER, null) ?: return false
        val savedHash = prefs.getString(KEY_ADMIN_PASS_HASH, null) ?: return false
        return username.trim() == savedUser && sha256(password) == savedHash
    }

    fun logout() {
        prefs.edit()
            .remove(KEY_AUTH_TOKEN)
            .putBoolean(KEY_LOGGED_IN, false)
            .putBoolean(KEY_OFFLINE_MODE, false)
            .apply()
    }

    companion object {
        fun normalizeServerUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isBlank()) return ""
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return trimmed
            }
            val isLocal = trimmed.startsWith("192.168.") ||
                trimmed.startsWith("10.") ||
                trimmed.startsWith("127.") ||
                trimmed.startsWith("localhost", ignoreCase = true)
            return if (isLocal) "http://$trimmed" else "https://$trimmed"
        }

        private fun sha256(input: String): String {
            return MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_AUTH_TOKEN = "auth_token"
        private const val KEY_ADMIN_USER = "admin_user"
        private const val KEY_ADMIN_PASS_HASH = "admin_pass_hash"
        private const val KEY_LOGGED_IN = "logged_in"
        private const val KEY_OFFLINE_MODE = "offline_mode"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_DEVICE_PHONE = "device_phone"
        private const val KEY_SMS_PIN = "sms_pin"
        private const val KEY_PROTECTION_ENABLED = "protection_enabled"
    }
}
