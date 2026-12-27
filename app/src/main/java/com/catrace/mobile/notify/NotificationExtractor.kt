package com.catrace.mobile.notify

import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification

data class ExtractedNotification(
    val packageName: String,
    val appName: String,
    val title: String,
    val body: String,
    val postedAt: Long,
    val replyKey: String,
    val canReply: Boolean,
) {
    fun contentKey(): String = "$packageName\u0001$title\u0001$body"
}

/** Turns a StatusBarNotification into the small payload Catrace needs. */
object NotificationExtractor {
    private val IGNORED_PACKAGES = setOf("android", "com.android.systemui")

    fun extract(context: Context, sbn: StatusBarNotification): ExtractedNotification? {
        val notification = sbn.notification ?: return null
        val pkg = sbn.packageName ?: return null
        if (pkg == context.packageName || pkg in IGNORED_PACKAGES) return null
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        if (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) return null

        val extras = notification.extras ?: return null
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()

        @Suppress("DEPRECATION")
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (messages != null && messages.isNotEmpty()) {
            val last = messages.lastOrNull() as? Bundle
            if (last != null) {
                val sender = lastSender(last)
                val text = last.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    body = if (sender.isNotEmpty() && title.isNotEmpty() && sender != title) "$sender：$text" else text
                }
                if (title.isEmpty() && sender.isNotEmpty()) title = sender
            }
        }

        if (title.isEmpty() && body.isEmpty()) return null
        val appName = appLabel(context, pkg)
        if (title.isEmpty()) title = appName

        return ExtractedNotification(
            packageName = pkg,
            appName = appName,
            title = title.take(200),
            body = body.take(4000),
            postedAt = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
            replyKey = sbn.key ?: "$pkg:${notification.hashCode()}",
            canReply = findReplyAction(notification) != null,
        )
    }

    private fun lastSender(bundle: Bundle): String {
        val legacy = bundle.getCharSequence("sender")?.toString()?.trim()
        if (!legacy.isNullOrEmpty()) return legacy
        if (Build.VERSION.SDK_INT < 28) return ""
        val person: Person? = if (Build.VERSION.SDK_INT >= 33) {
            bundle.getParcelable("sender_person", Person::class.java)
        } else {
            @Suppress("DEPRECATION")
            bundle.getParcelable("sender_person")
        }
        return person?.name?.toString()?.trim().orEmpty()
    }

    private fun appLabel(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            if (inputs.any { it.allowFreeFormInput }) return action
        }
        return null
    }
}
