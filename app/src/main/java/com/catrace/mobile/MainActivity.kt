package com.catrace.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.catrace.mobile.core.PairingConfig
import com.catrace.mobile.core.PermissionChecks
import com.catrace.mobile.service.CompanionRuntime
import com.catrace.mobile.service.CompanionService
import com.catrace.mobile.ui.CatraceTheme
import com.catrace.mobile.ui.HomeScreen
import com.catrace.mobile.ui.PairScreen
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val pendingLink = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            CatraceTheme {
                val context = LocalContext.current
                val app = application as CatraceApp
                val runtime by CompanionRuntime.state.collectAsStateWithLifecycle()
                var pairings by remember { mutableStateOf(app.store.pairings) }
                var deviceName by remember { mutableStateOf(app.store.deviceName) }
                var showPair by rememberSaveable { mutableStateOf(app.store.pairings.isEmpty()) }
                var listenerGranted by remember { mutableStateOf(false) }
                var smsGranted by remember { mutableStateOf(false) }
                var serviceEnabled by remember { mutableStateOf(app.store.serviceEnabled) }
                var activityStats by remember { mutableStateOf(app.activityStore.todayStats()) }
                val link = pendingLink.value

                LaunchedEffect(link) {
                    if (link != null) showPair = true
                }

                LaunchedEffect(Unit) {
                    while (true) {
                        activityStats = app.activityStore.todayStats()
                        delay(5_000L)
                    }
                }

                LifecycleResumeEffect(Unit) {
                    listenerGranted = PermissionChecks.isNotificationListenerEnabled(context)
                    smsGranted = PermissionChecks.hasSmsPermission(context)
                    serviceEnabled = app.store.serviceEnabled
                    pairings = app.store.pairings
                    deviceName = app.store.deviceName
                    activityStats = app.activityStore.todayStats()
                    if (pairings.isNotEmpty() && app.store.serviceEnabled && !CompanionService.isRunning()) {
                        runCatching { CompanionService.start(context) }
                    }
                    onPauseOrDispose { }
                }

                val notificationPermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { }
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }

                val smsPermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted -> smsGranted = granted }

                if (showPair || pairings.isEmpty()) {
                    PairScreen(
                        initialLink = link,
                        canGoBack = pairings.isNotEmpty(),
                        onBack = {
                            showPair = false
                            pendingLink.value = null
                        },
                        onPaired = { newConfig ->
                            app.store.addPairing(newConfig)
                            pairings = app.store.pairings
                            serviceEnabled = true
                            showPair = false
                            pendingLink.value = null
                            CompanionRuntime.addActivity(
                                "已配对 ${newConfig.desktopName.ifBlank { newConfig.baseUrl }}",
                            )
                            CompanionService.restart(context)
                        },
                    )
                } else {
                    HomeScreen(
                        runtime = runtime,
                        pairings = pairings,
                        activityStats = activityStats,
                        deviceName = deviceName,
                        defaultDeviceName = app.store.defaultDeviceName,
                        onDeviceNameChange = { name ->
                            app.store.saveDeviceName(name)
                            deviceName = app.store.deviceName
                            CompanionService.reportDeviceNameChanged()
                        },
                        listenerGranted = listenerGranted,
                        smsGranted = smsGranted,
                        serviceEnabled = serviceEnabled,
                        onToggleService = { enabled ->
                            serviceEnabled = enabled
                            if (enabled) {
                                app.store.serviceEnabled = true
                                CompanionService.start(context)
                            } else {
                                CompanionService.stop(context)
                            }
                        },
                        onRepair = { showPair = true },
                        onRemoveComputer = { target: PairingConfig ->
                            app.store.removePairing(target)
                            pairings = app.store.pairings
                            if (pairings.isEmpty()) {
                                serviceEnabled = false
                                CompanionService.stop(context)
                            } else if (serviceEnabled) {
                                CompanionService.restart(context)
                            }
                        },
                        onOpenListenerSettings = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        },
                        onRequestSms = { smsPermissionLauncher.launch(Manifest.permission.SEND_SMS) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme.equals("catrace", ignoreCase = true) && data.host.equals("pair", ignoreCase = true)) {
            pendingLink.value = data.toString()
            intent.data = null
        }
    }
}
