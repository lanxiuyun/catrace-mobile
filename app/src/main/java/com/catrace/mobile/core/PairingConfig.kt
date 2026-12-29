package com.catrace.mobile.core

import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@Serializable
data class PairingConfig(
    val baseUrl: String,
    val token: String,
    val desktopName: String = "",
    val deviceId: String = "",
) {
    val key: String get() = deviceId.ifBlank { baseUrl }
}

object PairingUri {
    const val SCHEME = "catrace"
    const val HOST = "pair"

    fun parse(raw: String): Result<PairingConfig> {
        val text = raw.trim()
        if (text.isEmpty()) return fail("配对链接为空")
        val uri = try {
            URI(text)
        } catch (_: Exception) {
            return fail("配对链接格式不正确")
        }
        if (!uri.scheme.equals(SCHEME, ignoreCase = true) || !uri.host.equals(HOST, ignoreCase = true)) {
            return fail("这不是 Catrace 配对链接")
        }
        val params = parseQuery(uri.rawQuery)
        val url = params["url"] ?: return fail("配对链接缺少电脑地址")
        val token = params["token"] ?: return fail("配对链接缺少配对令牌")
        return validate(url, token, params["name"].orEmpty())
    }

    fun validate(rawUrl: String, rawToken: String, rawName: String = ""): Result<PairingConfig> {
        val url = rawUrl.trim().trimEnd('/')
        val token = rawToken.trim()
        if (url.isEmpty()) return fail("请填写电脑地址")
        if (token.isEmpty()) return fail("请填写配对令牌")
        val parsed = try {
            URI(url)
        } catch (_: Exception) {
            return fail("电脑地址格式不正确")
        }
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return fail("地址要以 http:// 开头")
        if (parsed.host.isNullOrBlank()) return fail("地址格式不正确，例如 http://192.168.1.10:26527")
        return Result.success(PairingConfig(baseUrl = url, token = token, desktopName = rawName.trim()))
    }

    fun toUri(config: PairingConfig): String {
        val parts = buildList {
            add("url=${encode(config.baseUrl)}")
            add("token=${encode(config.token)}")
            if (config.desktopName.isNotBlank()) add("name=${encode(config.desktopName)}")
        }
        return "$SCHEME://$HOST?${parts.joinToString("&")}"
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            out[decode(key)] = decode(value)
        }
        return out
    }

    private fun decode(value: String): String =
        try {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            value
        }

    private fun fail(message: String): Result<PairingConfig> = Result.failure(IllegalArgumentException(message))
}
