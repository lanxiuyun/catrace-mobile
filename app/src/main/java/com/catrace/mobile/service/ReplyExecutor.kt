package com.catrace.mobile.service

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.catrace.mobile.core.RemoteCommand
import com.catrace.mobile.notify.CatraceNotificationListener
import com.catrace.mobile.notify.NotificationExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Executes a reply command coming from the paired Catrace desktop. */
class ReplyExecutor(private val context: Context) {
    data class Outcome(val ok: Boolean, val error: String? = null)

    suspend fun execute(command: RemoteCommand): Outcome {
        if (command.kind != "reply") return Outcome(false, "不支持的指令：${command.kind}")
        val text = command.text.trim()
        if (text.isEmpty()) return Outcome(false, "回复内容为空")

        if (!command.replyKey.isNullOrBlank()) {
            val viaNotification = replyToNotification(command.replyKey, text)
            if (viaNotification.ok) return viaNotification
            if (command.channel != "sms" || command.to.isNullOrBlank()) return viaNotification
        }
        if (command.channel == "sms") {
            val to = command.to?.trim().orEmpty()
            if (to.isEmpty()) return Outcome(false, "缺少短信收件人")
            return sendSms(to, text)
        }
        return Outcome(false, "找不到可回复的通知")
    }

    private fun replyToNotification(replyKey: String, text: String): Outcome {
        val sbn = CatraceNotificationListener.activeNotificationsSnapshot().firstOrNull { it.key == replyKey }
            ?: return Outcome(false, "原通知已消失")
        val action = NotificationExtractor.findReplyAction(sbn.notification)
            ?: return Outcome(false, "这条通知不支持直接回复")
        val remoteInput = action.remoteInputs?.firstOrNull { it.allowFreeFormInput }
            ?: return Outcome(false, "这条通知不支持输入回复")
        return try {
            val intent = Intent()
            val results = Bundle().apply {
                putCharSequence(remoteInput.resultKey, text)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, results)
            action.actionIntent.send(context, 0, intent)
            Outcome(true)
        } catch (e: Exception) {
            Outcome(false, "通知回复失败：${e.message ?: "未知错误"}")
        }
    }

    private suspend fun sendSms(to: String, text: String): Outcome = withContext(Dispatchers.Main) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return@withContext Outcome(false, "没有发送短信权限")
        }
        try {
            val smsManager = smsManager()
            val parts = smsManager.divideMessage(text)
            val action = "${context.packageName}.SMS_SENT"
            val results = Channel<Int>(Channel.UNLIMITED)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    results.trySend(resultCode)
                }
            }
            // SmsManager delivers the sent status from the telephony process, so the receiver must be exported.
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_EXPORTED)
            try {
                val sentIntents = ArrayList<PendingIntent>()
                for (index in parts.indices) {
                    val intent = Intent(action).setPackage(context.packageName)
                    val pending = PendingIntent.getBroadcast(
                        context,
                        1000 + index,
                        intent,
                        PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                    )
                    sentIntents.add(pending)
                }
                if (parts.size == 1) {
                    smsManager.sendTextMessage(to, null, text, sentIntents[0], null)
                } else {
                    smsManager.sendMultipartTextMessage(to, null, parts, sentIntents, null)
                }
                var received = 0
                var failedCode: Int? = null
                while (received < parts.size) {
                    val code = withTimeoutOrNull(20_000) { results.receive() }
                        ?: return@withContext Outcome(false, "短信发送超时")
                    if (code != Activity.RESULT_OK) failedCode = code
                    received++
                }
                if (failedCode != null) {
                    Outcome(false, "短信发送失败（代码 $failedCode）")
                } else {
                    Outcome(true)
                }
            } finally {
                runCatching { context.unregisterReceiver(receiver) }
            }
        } catch (e: Exception) {
            Outcome(false, "短信发送失败：${e.message ?: "未知错误"}")
        }
    }

    private fun smsManager(): SmsManager =
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
}
