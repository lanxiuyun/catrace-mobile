package com.catrace.mobile.core

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.util.UUID

class PairingStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var config: PairingConfig?
        get() {
            val url = prefs.getString(KEY_URL, null) ?: return null
            val token = prefs.getString(KEY_TOKEN, null) ?: return null
            if (url.isBlank() || token.isBlank()) return null
            return PairingConfig(url, token, prefs.getString(KEY_NAME, "").orEmpty())
        }
        set(value) {
            prefs.edit().apply {
                if (value == null) {
                    remove(KEY_URL)
                    remove(KEY_TOKEN)
                    remove(KEY_NAME)
                } else {
                    putString(KEY_URL, value.baseUrl)
                    putString(KEY_TOKEN, value.token)
                    putString(KEY_NAME, value.desktopName)
                }
            }.apply()
        }

    var serviceEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)
            if (!existing.isNullOrBlank()) return existing
            // ANDROID_ID survives reinstall for the same app signing key and user, so the
            // desktop keeps one device record instead of creating a new UUID after reinstall.
            val stable = runCatching {
                Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull()?.takeIf { it.isNotBlank() && it != "9774d56d682e549c" }
            val id = stable?.let { "android-$it" } ?: UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            return id
        }

    val customDeviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, null)?.trim().orEmpty()

    val defaultDeviceName: String
        get() = systemDeviceName()
            ?: Build.MODEL?.takeIf { it.isNotBlank() }
            ?: "Android"

    val deviceName: String
        get() = customDeviceName.ifBlank { defaultDeviceName }

    fun saveDeviceName(name: String) {
        val cleaned = name.trim().take(60)
        prefs.edit().apply {
            if (cleaned.isBlank()) remove(KEY_DEVICE_NAME) else putString(KEY_DEVICE_NAME, cleaned)
        }.apply()
    }

    private fun systemDeviceName(): String? {
        val resolver = appContext.contentResolver
        val candidates = listOf(
            runCatching { Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME) }.getOrNull(),
            runCatching { Settings.Secure.getString(resolver, "bluetooth_name") }.getOrNull(),
            runCatching { Settings.Global.getString(resolver, "device_name") }.getOrNull(),
        )
        return candidates.firstOrNull { !it.isNullOrBlank() }?.trim()?.take(60)
    }

    fun savePairing(config: PairingConfig) {
        this.config = config
        serviceEnabled = true
    }

    private companion object {
        const val PREFS = "catrace_mobile"
        const val KEY_URL = "base_url"
        const val KEY_TOKEN = "token"
        const val KEY_NAME = "desktop_name"
        const val KEY_ENABLED = "service_enabled"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_DEVICE_NAME = "device_name"
    }
}
