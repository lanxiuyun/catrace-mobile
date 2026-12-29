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
import com.catrace.mobile.core.PermissionChecks
import com.catrace.mobile.service.CompanionRuntime
import com.catrace.mobile.service.CompanionService
import com.catrace.mobile.ui.CatraceTheme
import com.catrace.mobile.ui.HomeScreen
import com.catrace.mobile.ui.PairScreen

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
                var config by remember { mutableStateOf(app.store.config) }
                var deviceName by remember { mutableStateOf(app.store.deviceName) }
                var showPair by rememberSaveable { mutableStateOf(app.store.config == null) }
                var listenerGranted by remember { mutableStateOf(false) }
                var smsGranted by remember { mutableStateOf(false) }
                var serviceEnabled by remember { mutableStateOf(app.store.serviceEnabled) }
                val link = pendingLink.value

                LaunchedEffect(link) {
                    if (link != null) showPair = true
                }

                LifecycleResumeEffect(Unit) {
                    listenerGranted = PermissionChecks.isNotificationListenerEnabled(context)
                    smsGranted = PermissionChecks.hasSmsPermission(context)
                    serviceEnabled = app.store.serviceEnabled
                    config = app.store.config
                    deviceName = app.store.deviceName
                    if (app.store.config != null && app.store.serviceEnabled && !CompanionService.isRunning()) {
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

                val currentConfig = config
                if (showPair || currentConfig == null) {
                    PairScreen(
                        initialLink = link,
                        canGoBack = currentConfig != null,
                        onBack = {
                            showPair = false
                            pendingLink.value = null
                        },
                        onPaired = { newConfig ->
                            app.store.savePairing(newConfig)
                            config = newConfig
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
                        config = currentConfig,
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
