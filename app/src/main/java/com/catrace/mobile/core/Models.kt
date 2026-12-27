package com.catrace.mobile.core

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@OptIn(ExperimentalSerializationApi::class)
val CatraceJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    explicitNulls = false
    isLenient = true
}

object EventType {
    const val NOTIFICATION = "notification"
    const val PRESENCE = "presence"
    const val REPLY_RESULT = "reply-result"
}

@Serializable
data class MobileEvent(
    val type: String,
    val deviceId: String,
    val deviceName: String,
    val id: String? = null,
    val packageName: String? = null,
    val appName: String? = null,
    val title: String? = null,
    val body: String? = null,
    val postedAt: Long? = null,
    val canReply: Boolean? = null,
    val replyKey: String? = null,
    val screenOn: Boolean? = null,
    val at: Long? = null,
    val commandId: String? = null,
    val ok: Boolean? = null,
    val error: String? = null,
)

@Serializable
data class RemoteCommand(
    val id: String,
    val kind: String,
    val channel: String? = null,
    val replyKey: String? = null,
    val to: String? = null,
    val text: String = "",
)

@Serializable
data class CommandEnvelope(
    val commands: List<RemoteCommand> = emptyList(),
)

@Serializable
data class PingResponse(
    val ok: Boolean = false,
    val service: String = "",
    val version: Int? = null,
    val name: String? = null,
)
