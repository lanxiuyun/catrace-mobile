package com.catrace.mobile.service

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.catrace.mobile.CatraceApp
import com.catrace.mobile.core.CatraceClient
import com.catrace.mobile.core.EventType
import com.catrace.mobile.core.MobileEvent
import com.catrace.mobile.core.OutboxStore
import com.catrace.mobile.core.PairingConfig
import com.catrace.mobile.core.PairingStore
import com.catrace.mobile.core.RemoteCommand
import com.catrace.mobile.core.describeError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

class CompanionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val clientLock = Any()

    private lateinit var store: PairingStore
    private lateinit var outbox: OutboxStore
    private lateinit var replyExecutor: ReplyExecutor

    private var client: CatraceClient? = null
    private var clientKey: String? = null
    private var lastNotificationText: String? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reportScreenState(isScreenOn())
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = (application as CatraceApp).store
        outbox = OutboxStore(File(filesDir, "outbox.json"))
        replyExecutor = ReplyExecutor(applicationContext)
        instance = this

        Notifications.ensureChannels(this)
        val config = store.config
        startForegroundCompat(statusText(connected = false, config = config))
        CompanionRuntime.update {
            it.copy(
                serviceRunning = true,
                connected = false,
                desktopName = config?.desktopName.orEmpty(),
                baseUrl = config?.baseUrl.orEmpty(),
                lastError = null,
            )
        }
        registerScreenReceiver()
        reportScreenState(isScreenOn())
        scope.launch { drainLoop() }
        scope.launch { pollLoop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            store.serviceEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        runCatching { unregisterReceiver(screenReceiver) }
        synchronized(clientLock) {
            client?.close()
            client = null
            clientKey = null
        }
        if (instance === this) instance = null
        CompanionRuntime.update { it.copy(serviceRunning = false, connected = false) }
        super.onDestroy()
    }

    private fun startForegroundCompat(text: String) {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, Notifications.buildCompanion(this, text), type)
        lastNotificationText = text
    }

    private fun updateNotification(text: String) {
        if (text == lastNotificationText) return
        lastNotificationText = text
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, Notifications.buildCompanion(this, text))
    }

    private fun statusText(connected: Boolean, config: PairingConfig?): String {
        if (config == null) return "尚未配对"
        val name = config.desktopName.ifBlank { config.baseUrl }
        return if (connected) "已连接 $name" else "正在连接 $name"
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun isScreenOn(): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        return power.isInteractive
    }

    private fun reportScreenState(on: Boolean) {
        CompanionRuntime.update { it.copy(screenOn = on) }
        enqueue(
            MobileEvent(
                type = EventType.PRESENCE,
                deviceId = store.deviceId,
                deviceName = store.deviceName,
                id = UUID.randomUUID().toString(),
                screenOn = on,
                at = System.currentTimeMillis(),
            ),
        )
    }

    private fun enqueue(event: MobileEvent) {
        val stored = outbox.enqueue(event)
        when (stored.type) {
            EventType.PRESENCE -> CompanionRuntime.addActivity(
                if (stored.screenOn == true) "屏幕已点亮" else "屏幕已熄灭",
            )
            EventType.NOTIFICATION -> CompanionRuntime.addActivity(
                "转发通知：${stored.appName.orEmpty()} · ${stored.title.orEmpty()}",
            )
        }
        wake.trySend(Unit)
    }

    private fun apiFor(config: PairingConfig): CatraceClient = synchronized(clientLock) {
        val key = config.baseUrl + "\n" + config.token
        val existing = client
        if (existing != null && clientKey == key) return existing
        existing?.close()
        val created = CatraceClient(config.baseUrl, config.token)
        client = created
        clientKey = key
        created
    }

    private suspend fun drainLoop() {
        var backoff = 1_000L
        while (true) {
            val event = outbox.peek()
            if (event == null) {
                withTimeoutOrNull(2_000) { wake.receive() }
                continue
            }
            val config = store.config
            if (config == null) {
                withTimeoutOrNull(1_000) { wake.receive() }
                continue
            }
            try {
                apiFor(config).postEvent(event)
                outbox.removeById(event.id)
                backoff = 1_000L
                markConnected(config)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                markDisconnected(e)
                withTimeoutOrNull(backoff) { wake.receive() }
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun pollLoop() {
        var backoff = 1_000L
        while (true) {
            val config = store.config
            if (config == null) {
                withTimeoutOrNull(2_000) { wake.receive() }
                continue
            }
            try {
                val commands = apiFor(config).pollCommands(store.deviceId, POLL_WAIT_SECONDS)
                backoff = 1_000L
                markConnected(config)
                for (command in commands) {
                    scope.launch { executeCommand(command) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                markDisconnected(e)
                withTimeoutOrNull(backoff) { wake.receive() }
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun executeCommand(command: RemoteCommand) {
        val outcome = replyExecutor.execute(command)
        val target = command.to?.takeIf { it.isNotBlank() }
            ?: command.replyKey?.take(16)
            ?: "通知"
        CompanionRuntime.addActivity(
            if (outcome.ok) "已回复 $target" else "回复失败：${outcome.error ?: "未知错误"}",
            isError = !outcome.ok,
        )
        outbox.enqueue(
            MobileEvent(
                type = EventType.REPLY_RESULT,
                deviceId = store.deviceId,
                deviceName = store.deviceName,
                id = UUID.randomUUID().toString(),
                commandId = command.id,
                ok = outcome.ok,
                error = outcome.error,
                at = System.currentTimeMillis(),
            ),
        )
        wake.trySend(Unit)
    }

    private fun markConnected(config: PairingConfig) {
        updateNotification(statusText(connected = true, config = config))
        CompanionRuntime.update {
            it.copy(
                serviceRunning = true,
                connected = true,
                desktopName = config.desktopName,
                baseUrl = config.baseUrl,
                lastSyncAt = System.currentTimeMillis(),
                lastError = null,
            )
        }
    }

    private fun markDisconnected(error: Throwable) {
        updateNotification(statusText(connected = false, config = store.config))
        CompanionRuntime.update {
            it.copy(
                serviceRunning = true,
                connected = false,
                lastError = describeError(error),
            )
        }
    }

    companion object {
        const val ACTION_START = "com.catrace.mobile.action.START"
        const val ACTION_STOP = "com.catrace.mobile.action.STOP"
        private const val NOTIFICATION_ID = 1001
        private const val POLL_WAIT_SECONDS = 25

        @Volatile
        private var instance: CompanionService? = null

        fun start(context: Context) {
            val intent = Intent(context, CompanionService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val store = (context.applicationContext as CatraceApp).store
            store.serviceEnabled = false
            context.stopService(Intent(context, CompanionService::class.java))
        }

        fun restart(context: Context) {
            val store = (context.applicationContext as CatraceApp).store
            store.serviceEnabled = true
            context.stopService(Intent(context, CompanionService::class.java))
            start(context)
        }

        /** Called by the notification listener; returns false when the companion service is not running. */
        fun submit(event: MobileEvent): Boolean {
            val service = instance ?: return false
            service.enqueue(event)
            return true
        }

        fun isRunning(): Boolean = instance != null

        /** Re-send presence so the desktop picks up a changed device name right away. */
        fun reportDeviceNameChanged() {
            val service = instance ?: return
            service.reportScreenState(service.isScreenOn())
        }
    }
}
