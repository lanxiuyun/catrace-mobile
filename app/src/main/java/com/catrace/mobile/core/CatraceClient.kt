package com.catrace.mobile.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class CatraceApiException(message: String, val status: Int? = null) : Exception(message)

fun describeError(error: Throwable): String = when (error) {
    is CatraceApiException -> error.message ?: "请求失败"
    is IOException -> "连不上这台电脑，请检查地址和局域网"
    else -> error.message ?: "请求失败"
}

class CatraceClient(
    baseUrl: String,
    private val token: String,
    private val http: OkHttpClient = defaultHttpClient(),
) {
    val baseUrl: String = baseUrl.trimEnd('/')
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun ping(): PingResponse = withContext(Dispatchers.IO) {
        val request = requestBuilder("/v1/ping").get().build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw apiError(response.code)
            runCatching { CatraceJson.decodeFromString(PingResponse.serializer(), body) }
                .getOrElse { throw CatraceApiException("电脑返回的数据无法识别") }
        }
    }

    suspend fun postEvent(event: MobileEvent) = withContext(Dispatchers.IO) {
        val payload = CatraceJson.encodeToString(MobileEvent.serializer(), event)
        val request = requestBuilder("/v1/mobile/events")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        http.newCall(request).execute().use { response ->
            response.body?.string()
            if (!response.isSuccessful) throw apiError(response.code)
        }
    }

    suspend fun pollCommands(deviceId: String, waitSeconds: Int = 25): List<RemoteCommand> = withContext(Dispatchers.IO) {
        val wait = waitSeconds.coerceIn(0, 25)
        val query = "deviceId=${encode(deviceId)}&wait=$wait"
        val request = requestBuilder("/v1/mobile/commands?$query").get().build()
        http.newCall(request).execute().use { response ->
            if (response.code == 204) return@use emptyList()
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw apiError(response.code)
            if (body.isBlank()) return@use emptyList()
            runCatching { CatraceJson.decodeFromString(CommandEnvelope.serializer(), body).commands }
                .getOrElse { throw CatraceApiException("电脑返回的指令无法识别") }
        }
    }

    fun close() {
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun requestBuilder(path: String): Request.Builder =
        Request.Builder()
            .url("$baseUrl$path")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")

    private fun apiError(status: Int): CatraceApiException {
        val message = when (status) {
            401 -> "配对令牌不正确"
            404 -> "这台电脑没有开启手机配对服务"
            429 -> "请求过于频繁，请稍后再试"
            in 500..599 -> "电脑端出错（HTTP $status）"
            else -> "电脑返回错误（HTTP $status）"
        }
        return CatraceApiException(message, status)
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
