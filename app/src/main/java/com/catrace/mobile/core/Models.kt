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

/** Notifications older than this are dropped instead of replayed on reconnect. */
const val STALE_NOTIFICATION_MAX_AGE_MS = 5 * 60_000L

fun MobileEvent.isStaleNotification(
    nowMs: Long,
    maxAgeMs: Long = STALE_NOTIFICATION_MAX_AGE_MS,
): Boolean {
    if (type != EventType.NOTIFICATION) return false
    val createdAt = at ?: postedAt ?: return false
    return nowMs - createdAt > maxAgeMs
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
    val iconDataUrl: String? = null,
    val appIconDataUrl: String? = null,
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
    val deviceId: String? = null,
)

@Serializable
data class PairRequest(
    val deviceId: String,
    val deviceName: String,
    val code: String,
)

@Serializable
data class PairResponse(
    val ok: Boolean = false,
    val token: String = "",
    val desktopName: String? = null,
    val deviceId: String? = null,
    val port: Int? = null,
)

@Serializable
data class PairRequestBody(
    val deviceId: String,
    val deviceName: String,
)

@Serializable
data class PairRequestCreated(
    val ok: Boolean = false,
    val requestId: String = "",
    val desktopName: String? = null,
)

@Serializable
data class PairRequestStatus(
    val ok: Boolean = true,
    val state: String = "",
    val token: String = "",
    val desktopName: String? = null,
    val deviceId: String? = null,
    val port: Int? = null,
    val error: String? = null,
)

@Serializable
data class PairInvite(
    val id: String,
    val desktopName: String? = null,
)

@Serializable
data class PairInviteEnvelope(
    val ok: Boolean = true,
    val invite: PairInvite? = null,
)

@Serializable
data class PairInviteConfirm(
    val inviteId: String,
    val deviceId: String,
    val deviceName: String,
)

@Serializable
data class PairInviteReject(
    val inviteId: String,
    val deviceId: String,
)

@Serializable
data class ActivityDayBitmap(
    val known: String = "",
    val active: String = "",
)

@Serializable
data class ActivityDeviceRecords(
    val deviceId: String = "",
    val days: Map<String, ActivityDayBitmap> = emptyMap(),
)

@Serializable
data class ActivitySyncRequest(
    val deviceId: String,
    val deviceName: String,
    val records: List<ActivityDeviceRecords> = emptyList(),
)

@Serializable
data class ActivitySyncResponse(
    val ok: Boolean = false,
    val deviceId: String = "",
    val records: List<ActivityDeviceRecords> = emptyList(),
)

data class MinuteRecord(
    val deviceId: String,
    val timestamp: Long,
    val active: Boolean,
)

data class ActivityStats(
    val activeMinutes: Int = 0,
    val restMinutes: Int = 0,
    val activeBlocks: Int = 0,
) {
    val recordedMinutes: Int get() = activeMinutes + restMinutes
    val activeRatio: Int
        get() = if (recordedMinutes <= 0) 0 else (activeMinutes * 100 / recordedMinutes)
}
