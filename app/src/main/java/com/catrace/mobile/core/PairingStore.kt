package com.catrace.mobile.core

import android.content.Context
import android.os.Build
import android.provider.Settings
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID

class PairingStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** All paired desktops (office PC, home PCs, tablets...). */
    val pairings: List<PairingConfig>
        get() {
            val raw = prefs.getString(KEY_PAIRINGS, null)
            if (raw == null) return migrateLegacyPairing()
            return runCatching {
                CatraceJson.decodeFromString(ListSerializer(PairingConfig.serializer()), raw)
            }.getOrDefault(emptyList())
        }

    /** Legacy single-desktop accessor kept for callers that only need "any pairing". */
    var config: PairingConfig?
        get() = pairings.firstOrNull()
        set(value) {
            val current = pairings
            val next = if (value == null) {
                emptyList()
            } else {
                val key = value.key
                val replaced = current.map { if (it.key == key) value else it }
                if (replaced.any { it.key == key }) replaced else current + value
            }
            savePairings(next)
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
        addPairing(config)
        serviceEnabled = true
    }

    fun addPairing(config: PairingConfig) {
        val current = pairings
        val index = current.indexOfFirst {
            (config.deviceId.isNotBlank() && it.deviceId == config.deviceId) ||
                it.baseUrl == config.baseUrl
        }
        val next = if (index >= 0) {
            current.toMutableList().apply { set(index, config) }
        } else {
            current + config
        }
        savePairings(next)
    }

    fun updateDeviceId(config: PairingConfig, deviceId: String) {
        if (deviceId.isBlank()) return
        val current = pairings
        val index = current.indexOfFirst { it.key == config.key }
        if (index < 0) return
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(deviceId = deviceId)
        savePairings(updated)
    }

    fun removePairing(config: PairingConfig) {
        savePairings(pairings.filter { it.baseUrl != config.baseUrl })
    }

    fun savePairings(list: List<PairingConfig>) {
        val raw = CatraceJson.encodeToString(ListSerializer(PairingConfig.serializer()), list)
        prefs.edit().putString(KEY_PAIRINGS, raw).apply()
    }

    private fun migrateLegacyPairing(): List<PairingConfig> {
        val url = prefs.getString(KEY_URL, null)
        val token = prefs.getString(KEY_TOKEN, null)
        val legacy = if (!url.isNullOrBlank() && !token.isNullOrBlank()) {
            listOf(PairingConfig(url, token, prefs.getString(KEY_NAME, "").orEmpty()))
        } else {
            emptyList()
        }
        prefs.edit().apply {
            if (legacy.isNotEmpty()) {
                putString(
                    KEY_PAIRINGS,
                    CatraceJson.encodeToString(ListSerializer(PairingConfig.serializer()), legacy),
                )
            }
            remove(KEY_URL)
            remove(KEY_TOKEN)
            remove(KEY_NAME)
        }.apply()
        return legacy
    }

    private companion object {
        const val PREFS = "catrace_mobile"
        const val KEY_PAIRINGS = "pairings"
        const val KEY_URL = "base_url"
        const val KEY_TOKEN = "token"
        const val KEY_NAME = "desktop_name"
        const val KEY_ENABLED = "service_enabled"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_DEVICE_NAME = "device_name"
    }
}
