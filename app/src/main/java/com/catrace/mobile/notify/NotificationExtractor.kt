package com.catrace.mobile.notify

import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import java.io.ByteArrayOutputStream
import java.util.Base64

data class ExtractedNotification(
    val packageName: String,
    val appName: String,
    val title: String,
    val body: String,
    val postedAt: Long,
    val replyKey: String,
    val canReply: Boolean,
    val iconDataUrl: String = "",
    val appIconDataUrl: String = "",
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

        val (iconDataUrl, appIconDataUrl) = extractIcons(context, notification, pkg)

        return ExtractedNotification(
            packageName = pkg,
            appName = appName,
            title = title.take(200),
            body = body.take(4000),
            postedAt = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis(),
            replyKey = sbn.key ?: "$pkg:${notification.hashCode()}",
            canReply = findReplyAction(notification) != null,
            iconDataUrl = iconDataUrl,
            appIconDataUrl = appIconDataUrl,
        )
    }

    /** Returns (avatar/body icon, app icon for the header). */
    private fun extractIcons(
        context: Context,
        notification: Notification,
        pkg: String,
    ): Pair<String, String> {
        val large = runCatching { notification.getLargeIcon()?.loadDrawable(context) }.getOrNull()
        val appIcon = loadAppIcon(context, notification, pkg)
        val small = runCatching { notification.smallIcon?.loadDrawable(context) }.getOrNull()
        if (small != null) {
            // Small icons are usually monochrome alpha masks; tint so they stay visible.
            runCatching { small.setTint(Color.parseColor("#5B6472")) }
        }
        val appDrawable = appIcon ?: small
        val appEncoded = encodeDrawable(appDrawable)
        val largeEncoded = encodeDrawable(large)
        // iconDataUrl 只表示通知自带的 largeIcon；没有或与应用图标重复时留空，
        // 宿主只显示顶栏应用图标，不再重复画一个大头像。
        val avatarEncoded = when {
            largeEncoded.isEmpty() -> ""
            appEncoded.isEmpty() -> largeEncoded
            largeEncoded == appEncoded || visuallySame(large, appDrawable) -> ""
            else -> largeEncoded
        }
        return avatarEncoded to appEncoded
    }

    /** 8x8 average hash so re-encoded copies of the same icon compare equal. */
    private fun iconHash(drawable: Drawable?): Long? {
        if (drawable == null) return null
        return runCatching {
            val size = 8
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            val pixels = IntArray(size * size)
            bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
            bitmap.recycle()
            val luminance = IntArray(pixels.size) { index ->
                val pixel = pixels[index]
                val alpha = (pixel ushr 24) and 0xff
                if (alpha < 32) {
                    255
                } else {
                    val r = (pixel ushr 16) and 0xff
                    val g = (pixel ushr 8) and 0xff
                    val b = pixel and 0xff
                    (r * 299 + g * 587 + b * 114) / 1000
                }
            }
            val average = luminance.average()
            var hash = 0L
            for (i in luminance.indices) {
                if (luminance[i] >= average) hash = hash or (1L shl i)
            }
            hash
        }.getOrNull()
    }

    private fun visuallySame(a: Drawable?, b: Drawable?): Boolean {
        val hashA = iconHash(a) ?: return false
        val hashB = iconHash(b) ?: return false
        return java.lang.Long.bitCount(hashA xor hashB) <= 6
    }

    /**
     * Resolves the app icon. Dual/parallel apps (e.g. XSpace user 999) may fail
     * `getApplicationIcon`, so fall back to the `android.appInfo` included in the
     * notification extras and read the resource through its own ApplicationInfo.
     */
    private fun loadAppIcon(context: Context, notification: Notification, pkg: String): Drawable? {
        runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()?.let { return it }
        val extras = notification.extras ?: return null
        val appInfo = if (Build.VERSION.SDK_INT >= 33) {
            extras.getParcelable("android.appInfo", ApplicationInfo::class.java)
        } else {
            @Suppress("DEPRECATION")
            extras.getParcelable("android.appInfo") as? ApplicationInfo
        } ?: return null
        if (appInfo.icon != 0) {
            runCatching {
                context.packageManager.getResourcesForApplication(appInfo).getDrawable(appInfo.icon, null)
            }.getOrNull()?.let { return it }
        }
        return runCatching { appInfo.loadIcon(context.packageManager) }.getOrNull()
    }

    private fun encodeDrawable(drawable: Drawable?): String {
        if (drawable == null) return ""
        return runCatching { drawableToDataUrl(drawable) }.getOrNull().orEmpty()
    }

    private fun drawableToDataUrl(drawable: Drawable): String {
        val size = 64
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val width = drawable.intrinsicWidth.coerceAtLeast(1)
        val height = drawable.intrinsicHeight.coerceAtLeast(1)
        val scale = minOf(size.toFloat() / width, size.toFloat() / height)
        val drawWidth = (width * scale).toInt().coerceAtLeast(1)
        val drawHeight = (height * scale).toInt().coerceAtLeast(1)
        val left = (size - drawWidth) / 2
        val top = (size - drawHeight) / 2
        drawable.setBounds(left, top, left + drawWidth, top + drawHeight)
        drawable.draw(canvas)
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        bitmap.recycle()
        val base64 = Base64.getEncoder().encodeToString(stream.toByteArray())
        return "data:image/png;base64,$base64"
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
