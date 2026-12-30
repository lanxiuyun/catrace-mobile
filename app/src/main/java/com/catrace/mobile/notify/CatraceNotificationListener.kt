package com.catrace.mobile.notify

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.catrace.mobile.CatraceApp
import com.catrace.mobile.core.EventType
import com.catrace.mobile.core.MobileEvent
import com.catrace.mobile.service.CompanionRuntime
import com.catrace.mobile.service.CompanionService
import java.util.UUID

class CatraceNotificationListener : NotificationListenerService() {
    private val deduper = NotificationDeduper()

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        CompanionRuntime.update { it.copy(listenerConnected = true) }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) instance = null
        CompanionRuntime.update { it.copy(listenerConnected = false) }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        CompanionRuntime.update { it.copy(listenerConnected = false) }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val app = application as? CatraceApp ?: return
        val store = app.store
        if (store.config == null || !store.serviceEnabled) return

        val extracted = NotificationExtractor.extract(this, sbn) ?: return
        if (!deduper.shouldForward(extracted.replyKey, extracted.contentKey())) return

        val event = MobileEvent(
            type = EventType.NOTIFICATION,
            deviceId = store.deviceId,
            deviceName = store.deviceName,
            id = UUID.randomUUID().toString(),
            packageName = extracted.packageName,
            appName = extracted.appName,
            title = extracted.title,
            body = extracted.body,
            postedAt = extracted.postedAt,
            canReply = extracted.canReply,
            replyKey = extracted.replyKey,
            at = System.currentTimeMillis(),
            iconDataUrl = extracted.iconDataUrl.takeIf { it.isNotEmpty() },
            appIconDataUrl = extracted.appIconDataUrl.takeIf { it.isNotEmpty() },
        )
        CompanionService.submit(event)
    }

    companion object {
        @Volatile
        private var instance: CatraceNotificationListener? = null

        fun activeNotificationsSnapshot(): List<StatusBarNotification> =
            runCatching { instance?.activeNotifications?.toList() }.getOrNull().orEmpty()
    }
}
