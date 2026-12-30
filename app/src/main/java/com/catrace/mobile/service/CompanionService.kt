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
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.catrace.mobile.CatraceApp
import com.catrace.mobile.core.ActivityStore
import com.catrace.mobile.core.ActivitySyncCodec
import com.catrace.mobile.core.ActivitySyncRequest
import com.catrace.mobile.core.CatraceApiException
import com.catrace.mobile.core.CatraceClient
import com.catrace.mobile.core.EventType
import com.catrace.mobile.core.MinuteRecord
import com.catrace.mobile.core.MobileEvent
import com.catrace.mobile.core.OutboxStore
import com.catrace.mobile.core.PairingConfig
import com.catrace.mobile.core.PairingStore
import com.catrace.mobile.core.RemoteCommand
import com.catrace.mobile.core.ScreenMinuteTracker
import com.catrace.mobile.core.describeError
import com.catrace.mobile.core.isStaleNotification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

class CompanionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val clientLock = Any()
    private val connectionsLock = Any()
    private val syncWakes = HashMap<String, Channel<Unit>>()

    private lateinit var store: PairingStore
    private lateinit var activityStore: ActivityStore
    private lateinit var outbox: OutboxStore
    private lateinit var replyExecutor: ReplyExecutor

    private val clients = HashMap<String, CatraceClient>()
    private val connections = LinkedHashMap<String, CompanionRuntime.DesktopConnection>()
    private var lastNotificationText: String? = null
    private var tracker: ScreenMinuteTracker? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reportScreenState(isScreenOn())
            wakeAllSync()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as CatraceApp
        store = app.store
        activityStore = app.activityStore
        outbox = OutboxStore(File(filesDir, "outbox.json"))
        outbox.dropStaleNotifications(System.currentTimeMillis())
        replyExecutor = ReplyExecutor(applicationContext)
        instance = this

        Notifications.ensureChannels(this)
        val pairings = store.pairings
        synchronized(connectionsLock) {
            connections.clear()
            for (pairing in pairings) {
                connections[pairing.baseUrl] = CompanionRuntime.DesktopConnection(
                    key = pairing.baseUrl,
                    name = pairing.desktopName.ifBlank { pairing.baseUrl },
                    baseUrl = pairing.baseUrl,
                )
            }
        }
        startForegroundCompat(statusTextFrom(connections.values.toList()))
        publishState(connected = false, lastSyncAt = null, lastError = null)
        registerScreenReceiver()
        reportScreenState(isScreenOn())
        scope.launch { trackerLoop() }
        scope.launch { drainLoop() }
        for (pairing in pairings) {
            scope.launch { syncLoop(pairing) }
            scope.launch { pollLoop(pairing) }
        }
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
        tracker?.flush()?.let { settled ->
            activityStore.upsertLocalMinute(settled.timestamp, settled.active)
        }
        tracker = null
        scope.cancel()
        runCatching { unregisterReceiver(screenReceiver) }
        synchronized(clientLock) {
            clients.values.forEach { it.close() }
            clients.clear()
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

    private fun statusTextFrom(connections: List<CompanionRuntime.DesktopConnection>): String {
        if (connections.isEmpty()) return "尚未配对"
        val connected = connections.filter { it.connected }
        if (connected.isNotEmpty()) {
            return "已连接 " + connected.joinToString("、") { it.name }
        }
        return "正在连接 " + connections.first().name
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
        clients[key]?.let { return it }
        CatraceClient(config.baseUrl, config.token).also { clients[key] = it }
    }

    private fun publishState(connected: Boolean, lastSyncAt: Long?, lastError: String?) {
        val snapshot = synchronized(connectionsLock) { connections.values.toList() }
        CompanionRuntime.update { current ->
            val connectedNames = snapshot.filter { it.connected }.map { it.name }
            current.copy(
                serviceRunning = true,
                connections = snapshot,
                connected = connected || connectedNames.isNotEmpty(),
                desktopName = connectedNames.firstOrNull() ?: snapshot.firstOrNull()?.name.orEmpty(),
                baseUrl = snapshot.firstOrNull()?.baseUrl.orEmpty(),
                lastSyncAt = lastSyncAt ?: snapshot.mapNotNull { it.lastSyncAt }.maxOrNull() ?: current.lastSyncAt,
                lastError = lastError,
            )
        }
    }

    private fun updateConnection(
        pairing: PairingConfig,
        connected: Boolean,
        syncedAt: Long? = null,
        error: String? = null,
    ) {
        val key = pairing.baseUrl
        val snapshot: List<CompanionRuntime.DesktopConnection>
        val newlyConnected: Boolean
        synchronized(connectionsLock) {
            val existing = connections[key]
            newlyConnected = connected && existing?.connected != true
            val name = pairing.desktopName.ifBlank { pairing.baseUrl }
            connections[key] = CompanionRuntime.DesktopConnection(
                key = key,
                name = name,
                baseUrl = pairing.baseUrl,
                connected = connected,
                lastSyncAt = syncedAt ?: existing?.lastSyncAt,
                lastError = if (connected) null else error,
            )
            snapshot = connections.values.toList()
        }
        updateNotification(statusTextFrom(snapshot))
        if (newlyConnected) wake.trySend(Unit)
        val anyConnected = snapshot.any { it.connected }
        CompanionRuntime.update { current ->
            val connectedNames = snapshot.filter { it.connected }.map { it.name }
            current.copy(
                serviceRunning = true,
                connections = snapshot,
                connected = anyConnected,
                desktopName = connectedNames.firstOrNull() ?: snapshot.firstOrNull()?.name.orEmpty(),
                baseUrl = snapshot.firstOrNull()?.baseUrl.orEmpty(),
                lastSyncAt = snapshot.mapNotNull { it.lastSyncAt }.maxOrNull() ?: current.lastSyncAt,
                lastError = if (anyConnected) null else snapshot.firstNotNullOfOrNull { it.lastError },
            )
        }
    }

    private fun removeConnection(key: String) {
        val snapshot: List<CompanionRuntime.DesktopConnection>
        synchronized(connectionsLock) {
            connections.remove(key)
            syncWakes.remove(key)
            snapshot = connections.values.toList()
        }
        updateNotification(statusTextFrom(snapshot))
        publishState(
            connected = snapshot.any { it.connected },
            lastSyncAt = snapshot.mapNotNull { it.lastSyncAt }.maxOrNull(),
            lastError = snapshot.firstNotNullOfOrNull { it.lastError },
        )
    }

    private suspend fun trackerLoop() {
        val tracker = ScreenMinuteTracker().also { this.tracker = it }
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime()
            val settled = tracker.onSample(now, elapsed, isScreenOn())
            if (settled != null) {
                activityStore.upsertLocalMinute(settled.timestamp, settled.active)
                wakeAllSync()
            }
            delay(1_000L)
        }
    }

    private fun syncChannel(baseUrl: String): Channel<Unit> = synchronized(connectionsLock) {
        syncWakes.getOrPut(baseUrl) { Channel(Channel.CONFLATED) }
    }

    /** Only reachable desktops receive events; unreachable pairings are skipped instead of blocking the queue. */
    private fun connectedPairings(): List<PairingConfig> {
        val connectedKeys = synchronized(connectionsLock) {
            connections.values.filter { it.connected }.map { it.key }.toSet()
        }
        if (connectedKeys.isEmpty()) return emptyList()
        return store.pairings.filter { it.baseUrl in connectedKeys }
    }

    private fun wakeAllSync() {
        val channels = synchronized(connectionsLock) { syncWakes.values.toList() }
        channels.forEach { it.trySend(Unit) }
    }

    private suspend fun drainLoop() {
        var backoff = 1_000L
        while (true) {
            val event = outbox.peek()
            if (event == null) {
                withTimeoutOrNull(2_000) { wake.receive() }
                continue
            }
            if (event.isStaleNotification(System.currentTimeMillis())) {
                outbox.removeById(event.id)
                continue
            }
            val targets = connectedPairings()
            if (targets.isEmpty()) {
                // Wait for a desktop to connect; each pairing loop marks connected and wakes us.
                withTimeoutOrNull(1_000) { wake.receive() }
                continue
            }
            var delivered = false
            var lastError: Throwable? = null
            for (pairing in targets) {
                try {
                    apiFor(pairing).postEvent(event)
                    delivered = true
                    updateConnection(pairing, connected = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    updateConnection(pairing, connected = false, error = describeError(e))
                }
            }
            if (delivered) {
                outbox.removeById(event.id)
                backoff = 1_000L
            } else {
                if (lastError != null) {
                    CompanionRuntime.update { it.copy(lastError = describeError(lastError)) }
                }
                withTimeoutOrNull(backoff) { wake.receive() }
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun syncLoop(initial: PairingConfig) {
        val baseUrl = initial.baseUrl
        val channel = syncChannel(baseUrl)
        var backoff = 1_000L
        while (currentCoroutineContext().isActive) {
            val pairing = store.pairings.firstOrNull { it.baseUrl == baseUrl }
            if (pairing == null) {
                removeConnection(baseUrl)
                break
            }
            try {
                runActivitySync(pairing)
                updateConnection(pairing, connected = true, syncedAt = System.currentTimeMillis())
                backoff = 1_000L
                withTimeoutOrNull(SYNC_INTERVAL_MS) { channel.receive() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Older desktops without the sync endpoint keep working for notifications.
                val unsupported = e is CatraceApiException && (e.status == 404 || e.status == 405)
                if (!unsupported) {
                    updateConnection(pairing, connected = false, error = describeError(e))
                }
                val waitMs = if (unsupported) 300_000L else backoff
                withTimeoutOrNull(waitMs) { channel.receive() }
                if (!unsupported) backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun pollLoop(initial: PairingConfig) {
        val baseUrl = initial.baseUrl
        var backoff = 1_000L
        var announcedConnected = false
        while (currentCoroutineContext().isActive) {
            val pairing = store.pairings.firstOrNull { it.baseUrl == baseUrl }
            if (pairing == null) {
                removeConnection(baseUrl)
                break
            }
            try {
                val commands = apiFor(pairing).pollCommands(store.deviceId, POLL_WAIT_SECONDS)
                backoff = 1_000L
                updateConnection(pairing, connected = true)
                if (!announcedConnected) {
                    announcedConnected = true
                    reportScreenState(isScreenOn())
                }
                for (command in commands) {
                    scope.launch { executeCommand(command) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                announcedConnected = false
                updateConnection(pairing, connected = false, error = describeError(e))
                withTimeoutOrNull(backoff) { wake.receive() }
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
    }

    private suspend fun runActivitySync(pairing: PairingConfig) {
        val nowSec = System.currentTimeMillis() / 1000
        val (start, end) = ActivitySyncCodec.window(nowSec)
        activityStore.pruneBefore(start)
        val request = ActivitySyncRequest(
            deviceId = store.deviceId,
            deviceName = store.deviceName,
            records = activityStore.encodeWindow(start, end),
        )
        val response = apiFor(pairing).syncActivity(request)
        val imported = ArrayList<MinuteRecord>()
        for (records in response.records) {
            if (records.deviceId == store.deviceId) continue
            imported.addAll(ActivitySyncCodec.decode(records, start, end))
        }
        if (imported.isNotEmpty()) {
            activityStore.importRecords(imported)
        }
        if (pairing.deviceId.isBlank() && response.deviceId.isNotBlank()) {
            store.updateDeviceId(pairing, response.deviceId)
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

    companion object {
        const val ACTION_START = "com.catrace.mobile.action.START"
        const val ACTION_STOP = "com.catrace.mobile.action.STOP"
        private const val NOTIFICATION_ID = 1001
        private const val POLL_WAIT_SECONDS = 25
        private const val SYNC_INTERVAL_MS = 60_000L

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
