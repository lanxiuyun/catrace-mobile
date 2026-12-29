package com.catrace.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.catrace.mobile.core.ActivityStats
import com.catrace.mobile.core.PairingConfig
import com.catrace.mobile.service.CompanionRuntime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    runtime: CompanionRuntime.State,
    pairings: List<PairingConfig>,
    activityStats: ActivityStats,
    deviceName: String,
    defaultDeviceName: String,
    onDeviceNameChange: (String) -> Unit,
    listenerGranted: Boolean,
    smsGranted: Boolean,
    serviceEnabled: Boolean,
    onToggleService: (Boolean) -> Unit,
    onRepair: () -> Unit,
    onRemoveComputer: (PairingConfig) -> Unit,
    onOpenListenerSettings: () -> Unit,
    onRequestSms: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Catrace Link",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ConnectionCard(runtime, pairings, serviceEnabled, onToggleService, onRepair, onRemoveComputer)
            TodayActivityCard(activityStats)
            DeviceNameCard(deviceName, defaultDeviceName, onDeviceNameChange)
            PhoneStatusCard(runtime)
            PermissionsCard(listenerGranted, smsGranted, onOpenListenerSettings, onRequestSms)
            ActivityCard(runtime.activity)
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.weight(1f))
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun ConnectionCard(
    runtime: CompanionRuntime.State,
    pairings: List<PairingConfig>,
    serviceEnabled: Boolean,
    onToggleService: (Boolean) -> Unit,
    onRepair: () -> Unit,
    onRemoveComputer: (PairingConfig) -> Unit,
) {
    val connectedGreen = Color(0xFF16A34A)
    val connectingAmber = Color(0xFFF59E0B)
    val statusLabel = when {
        runtime.connected -> "已连接"
        runtime.serviceRunning -> "连接中"
        serviceEnabled -> "连接中"
        else -> "已暂停"
    }
    val statusColor = when {
        runtime.connected -> connectedGreen
        !serviceEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> connectingAmber
    }

    SectionCard(
        title = "电脑连接",
        trailing = {
            Switch(checked = serviceEnabled, onCheckedChange = onToggleService)
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(statusColor),
            )
            Text(
                statusLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = statusColor,
            )
        }
        pairings.forEach { pairing ->
            val connection = runtime.connections.firstOrNull { it.baseUrl == pairing.baseUrl }
            val connected = connection?.connected == true
            val dotColor = when {
                connected -> connectedGreen
                connection?.lastError != null -> MaterialTheme.colorScheme.error
                serviceEnabled -> connectingAmber
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        pairing.desktopName.ifBlank { pairing.baseUrl },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        pairing.baseUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    connection?.lastSyncAt?.let { syncedAt ->
                        Text(
                            "上次同步 ${formatClock(syncedAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val connectionError = connection?.lastError
                    if (!connected && connectionError != null) {
                        Text(
                            connectionError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                TextButton(onClick = { onRemoveComputer(pairing) }) {
                    Text("移除")
                }
            }
        }
        OutlinedButton(
            onClick = onRepair,
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            modifier = Modifier.height(36.dp),
        ) {
            Text("添加电脑", fontSize = 13.sp)
        }
    }
}

@Composable
private fun TodayActivityCard(stats: ActivityStats) {
    val activeBlue = Color(0xFF1D8BFF)
    val restGreen = Color(0xFF22C55E)
    val trackColor = Color(0xFFE5E7EB)
    val recorded = stats.recordedMinutes
    SectionCard(title = "今日活跃") {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                formatMinutes(stats.activeMinutes),
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ActivityMetric("活跃占比", "${stats.activeRatio}%")
                ActivityMetric("休息", formatMinutes(stats.restMinutes))
                ActivityMetric("活跃时段", "${stats.activeBlocks}个")
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(trackColor),
        ) {
            if (recorded > 0) {
                Row(Modifier.fillMaxSize()) {
                    if (stats.activeMinutes > 0) {
                        Box(
                            Modifier
                                .weight(stats.activeMinutes.toFloat())
                                .fillMaxHeight()
                                .background(activeBlue),
                        )
                    }
                    if (stats.restMinutes > 0) {
                        Box(
                            Modifier
                                .weight(stats.restMinutes.toFloat())
                                .fillMaxHeight()
                                .background(restGreen),
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            LegendDot(activeBlue, "活跃")
            Spacer(Modifier.weight(1f))
            Text(
                "已记录 ${formatMinutes(recorded)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(10.dp))
            LegendDot(restGreen, "休息")
        }
    }
}

@Composable
private fun ActivityMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.End) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun formatMinutes(minutes: Int): String {
    if (minutes < 60) return "${minutes}m"
    val hours = minutes / 60
    val rest = minutes % 60
    return if (rest == 0) "${hours}h" else "${hours}h${rest}m"
}

@Composable
private fun DeviceNameCard(
    deviceName: String,
    defaultDeviceName: String,
    onDeviceNameChange: (String) -> Unit,
) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(deviceName) { mutableStateOf(deviceName) }
    SectionCard(
        title = "设备名称",
        trailing = {
            TextButton(
                onClick = {
                    if (editing) {
                        draft = deviceName
                        editing = false
                    } else {
                        draft = deviceName
                        editing = true
                    }
                },
            ) {
                Text(if (editing) "取消" else "修改")
            }
        },
    ) {
        if (editing) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(60) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(defaultDeviceName) },
                shape = RoundedCornerShape(12.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                if (deviceName != defaultDeviceName) {
                    TextButton(
                        onClick = {
                            onDeviceNameChange("")
                            editing = false
                        },
                    ) {
                        Text("恢复默认")
                    }
                }
                Button(
                    onClick = {
                        onDeviceNameChange(draft)
                        editing = false
                    },
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("保存")
                }
            }
        } else {
            Text(
                deviceName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "显示在电脑 Catrace Link 的设备列表和通知卡片上；默认使用手机系统名称（$defaultDeviceName）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PhoneStatusCard(runtime: CompanionRuntime.State) {
    SectionCard(title = "手机状态") {
        InfoRow(
            label = "屏幕",
            value = when (runtime.screenOn) {
                true -> "亮着"
                false -> "熄灭"
                null -> "—"
            },
        )
        InfoRow(
            label = "后台服务",
            value = if (runtime.serviceRunning) "运行中" else "已停止",
        )
        InfoRow(
            label = "上次同步",
            value = runtime.lastSyncAt?.let { formatClock(it) } ?: "—",
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PermissionsCard(
    listenerGranted: Boolean,
    smsGranted: Boolean,
    onOpenListenerSettings: () -> Unit,
    onRequestSms: () -> Unit,
) {
    SectionCard(title = "需要的权限") {
        PermissionRow(
            title = "通知使用权",
            description = "读取新消息并转发到电脑",
            granted = listenerGranted,
            actionLabel = "去开启",
            onClick = onOpenListenerSettings,
        )
        PermissionRow(
            title = "发送短信",
            description = "在电脑上直接回复短信",
            granted = smsGranted,
            actionLabel = "授权",
            onClick = onRequestSms,
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (granted) {
            Text(
                "已开启",
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFF16A34A),
                fontWeight = FontWeight.Medium,
            )
        } else {
            OutlinedButton(
                onClick = onClick,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text(actionLabel, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ActivityCard(activity: List<CompanionRuntime.Activity>) {
    SectionCard(
        title = "最近动态",
        trailing = {
            if (activity.isNotEmpty()) {
                TextButton(
                    onClick = { CompanionRuntime.clearActivity() },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Text("清空", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    ) {
        if (activity.isEmpty()) {
            Text(
                "还没有动态",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            activity.take(15).forEach { item ->
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        formatClock(item.at),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(60.dp),
                    )
                    Text(
                        item.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (item.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun formatClock(epochMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
