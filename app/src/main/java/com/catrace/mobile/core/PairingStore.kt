package com.catrace.mobile.core

import android.content.Context
import android.os.Build
import java.util.UUID

class PairingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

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
            val id = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            return id
        }

    val deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() }
            ?: Build.MODEL?.takeIf { it.isNotBlank() }
            ?: "Android"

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
