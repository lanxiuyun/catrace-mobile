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

    suspend fun createPairRequest(deviceId: String, deviceName: String): PairRequestCreated = withContext(Dispatchers.IO) {
        val payload = CatraceJson.encodeToString(
            PairRequestBody.serializer(),
            PairRequestBody(deviceId = deviceId, deviceName = deviceName),
        )
        val request = Request.Builder()
            .url("$baseUrl/v1/pair/request")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw apiError(response.code)
            runCatching { CatraceJson.decodeFromString(PairRequestCreated.serializer(), body) }
                .getOrElse { throw CatraceApiException("电脑返回的数据无法识别") }
                .also { if (!it.ok || it.requestId.isBlank()) throw CatraceApiException("电脑没有接受配对请求") }
        }
    }

    suspend fun pairRequestStatus(requestId: String): PairRequestStatus = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$baseUrl/v1/pair/request/${encode(requestId)}")
            .header("Accept", "application/json")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (response.code == 404) throw CatraceApiException("配对请求已过期")
            if (!response.isSuccessful) throw apiError(response.code)
            runCatching { CatraceJson.decodeFromString(PairRequestStatus.serializer(), body) }
                .getOrElse { throw CatraceApiException("电脑返回的数据无法识别") }
        }
    }

    suspend fun pollPairInvite(deviceId: String): PairInvite? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("$baseUrl/v1/pair/invite?deviceId=${encode(deviceId)}")
            .header("Accept", "application/json")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body?.string().orEmpty()
            runCatching { CatraceJson.decodeFromString(PairInviteEnvelope.serializer(), body).invite }.getOrNull()
        }
    }

    suspend fun confirmPairInvite(inviteId: String, deviceId: String, deviceName: String): PairResponse = withContext(Dispatchers.IO) {
        val payload = CatraceJson.encodeToString(
            PairInviteConfirm.serializer(),
            PairInviteConfirm(inviteId = inviteId, deviceId = deviceId, deviceName = deviceName),
        )
        val request = Request.Builder()
            .url("$baseUrl/v1/pair/invite/confirm")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (response.code == 401) throw CatraceApiException("配对请求已过期", 401)
            if (!response.isSuccessful) throw apiError(response.code)
            val parsed = runCatching { CatraceJson.decodeFromString(PairResponse.serializer(), body) }
                .getOrElse { throw CatraceApiException("电脑返回的数据无法识别") }
            if (!parsed.ok || parsed.token.isBlank()) throw CatraceApiException("配对失败，请重试")
            parsed
        }
    }

    suspend fun rejectPairInvite(inviteId: String, deviceId: String) = withContext(Dispatchers.IO) {
        val payload = CatraceJson.encodeToString(
            PairInviteReject.serializer(),
            PairInviteReject(inviteId = inviteId, deviceId = deviceId),
        )
        val request = Request.Builder()
            .url("$baseUrl/v1/pair/invite/reject")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        http.newCall(request).execute().use { response ->
            response.body?.string()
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

    suspend fun syncActivity(request: ActivitySyncRequest): ActivitySyncResponse = withContext(Dispatchers.IO) {
        val payload = CatraceJson.encodeToString(ActivitySyncRequest.serializer(), request)
        val httpRequest = requestBuilder("/v1/activity/sync")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        http.newCall(httpRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw apiError(response.code)
            runCatching { CatraceJson.decodeFromString(ActivitySyncResponse.serializer(), body) }
                .getOrElse { throw CatraceApiException("电脑返回的活跃记录无法识别") }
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
