package com.catrace.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.catrace.mobile.CatraceApp
import com.catrace.mobile.core.CatraceClient
import com.catrace.mobile.core.DiscoveredDesktop
import com.catrace.mobile.core.Discovery
import com.catrace.mobile.core.PairInvite
import com.catrace.mobile.core.PairingConfig
import com.catrace.mobile.core.PairingUri
import com.catrace.mobile.core.PhoneAnnouncer
import com.catrace.mobile.core.describeError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PairRequestUi(
    val desktop: DiscoveredDesktop,
    val requestId: String? = null,
    val error: String? = null,
)

private data class IncomingInvite(
    val desktop: DiscoveredDesktop,
    val invite: PairInvite,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairScreen(
    initialLink: String?,
    canGoBack: Boolean,
    onBack: () -> Unit,
    onPaired: (PairingConfig) -> Unit,
) {
    val context = LocalContext.current
    val store = (context.applicationContext as CatraceApp).store
    val scope = rememberCoroutineScope()

    var discovered by remember { mutableStateOf<List<DiscoveredDesktop>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var scanDone by remember { mutableStateOf(false) }
    var pairRequest by remember { mutableStateOf<PairRequestUi?>(null) }
    var requestGeneration by remember { mutableStateOf(0) }
    var incomingInvite by remember { mutableStateOf<IncomingInvite?>(null) }
    var inviteBusy by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }

    var showManual by rememberSaveable { mutableStateOf(false) }
    var url by rememberSaveable { mutableStateOf("") }
    var token by rememberSaveable { mutableStateOf("") }
    var desktopName by rememberSaveable { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }
    var manualBusy by remember { mutableStateOf(false) }
    var autoTriedLink by rememberSaveable { mutableStateOf<String?>(null) }

    val announcer = remember(store.deviceId, store.deviceName) {
        PhoneAnnouncer(store.deviceId, store.deviceName)
    }
    DisposableEffect(Unit) {
        announcer.start()
        onDispose { announcer.stop() }
    }

    suspend fun runScan() {
        if (scanning) return
        requestGeneration++
        pairRequest = null
        actionError = null
        scanning = true
        scanDone = false
        val found = withContext(Dispatchers.IO) { Discovery.discoverWithContext(context, 2500) }
        discovered = found
        scanning = false
        scanDone = true
    }

    fun scan() {
        if (scanning) return
        scope.launch { runScan() }
    }

    fun cancelPairRequest() {
        requestGeneration++
        pairRequest = null
    }

    fun requestPair(desktop: DiscoveredDesktop) {
        val generation = ++requestGeneration
        actionError = null
        pairRequest = PairRequestUi(desktop)
        scope.launch {
            val client = CatraceClient(desktop.url, "")
            try {
                val created = runCatching { client.createPairRequest(store.deviceId, store.deviceName) }
                created.onFailure { throwable ->
                    if (generation == requestGeneration) {
                        pairRequest = PairRequestUi(desktop, error = describeError(throwable))
                    }
                    return@launch
                }
                val requestId = created.getOrThrow().requestId
                if (generation != requestGeneration) return@launch
                pairRequest = PairRequestUi(desktop, requestId = requestId)
                val deadline = System.currentTimeMillis() + 120_000
                while (generation == requestGeneration && System.currentTimeMillis() < deadline) {
                    delay(1000)
                    if (generation != requestGeneration) return@launch
                    val status = runCatching { client.pairRequestStatus(requestId) }.getOrNull() ?: continue
                    when (status.state) {
                        "approved" -> {
                            requestGeneration++
                            pairRequest = null
                            onPaired(
                                PairingConfig(
                                    baseUrl = desktop.url,
                                    token = status.token,
                                    desktopName = status.desktopName?.trim()?.takeIf { it.isNotEmpty() } ?: desktop.name,
                                    deviceId = status.deviceId.orEmpty(),
                                ),
                            )
                            return@launch
                        }
                        "rejected" -> {
                            pairRequest = PairRequestUi(desktop, requestId, "电脑拒绝了配对请求")
                            return@launch
                        }
                        "expired" -> {
                            pairRequest = PairRequestUi(desktop, requestId, "配对请求已超时，请重新发起")
                            return@launch
                        }
                    }
                }
                if (generation == requestGeneration) {
                    pairRequest = PairRequestUi(desktop, requestId, "等待超时，请重新发起")
                }
            } finally {
                client.close()
            }
        }
    }

    fun answerInvite(pending: IncomingInvite, allow: Boolean) {
        if (inviteBusy) return
        inviteBusy = true
        scope.launch {
            val client = CatraceClient(pending.desktop.url, "")
            try {
                if (allow) {
                    val result = runCatching {
                        client.confirmPairInvite(pending.invite.id, store.deviceId, store.deviceName)
                    }
                    result.onSuccess { response ->
                        incomingInvite = null
                        requestGeneration++
                        pairRequest = null
                        onPaired(
                            PairingConfig(
                                baseUrl = pending.desktop.url,
                                token = response.token,
                                desktopName = response.desktopName?.trim()?.takeIf { it.isNotEmpty() } ?: pending.desktop.name,
                                deviceId = response.deviceId.orEmpty(),
                            ),
                        )
                    }.onFailure { throwable ->
                        incomingInvite = null
                        actionError = describeError(throwable)
                    }
                } else {
                    runCatching { client.rejectPairInvite(pending.invite.id, store.deviceId) }
                    incomingInvite = null
                }
            } finally {
                client.close()
                inviteBusy = false
            }
        }
    }

    fun pairWith(config: PairingConfig) {
        if (manualBusy) return
        manualBusy = true
        manualError = null
        scope.launch {
            val result = runCatching {
                val client = CatraceClient(config.baseUrl, config.token)
                try {
                    client.ping()
                } finally {
                    client.close()
                }
            }
            manualBusy = false
            result.onSuccess { pong ->
                val named = config.copy(
                    desktopName = config.desktopName.ifBlank { pong.name.orEmpty() },
                    deviceId = config.deviceId.ifBlank { pong.deviceId.orEmpty() },
                )
                onPaired(named)
            }.onFailure { throwable ->
                manualError = describeError(throwable)
            }
        }
    }

    fun fillFromLink(raw: String) {
        val parsed = PairingUri.parse(raw)
        parsed.onSuccess { config ->
            url = config.baseUrl
            token = config.token
            desktopName = config.desktopName
            showManual = true
            manualError = null
        }.onFailure { throwable ->
            manualError = throwable.message
            showManual = true
            return
        }
        val config = parsed.getOrNull() ?: return
        if (autoTriedLink != raw) {
            autoTriedLink = raw
            pairWith(config)
        }
    }

    LaunchedEffect(initialLink) {
        if (!initialLink.isNullOrBlank() && autoTriedLink != initialLink) {
            fillFromLink(initialLink)
        }
    }
    LaunchedEffect(Unit) {
        if (initialLink.isNullOrBlank()) runScan()
    }
    LaunchedEffect(discovered) {
        if (discovered.isEmpty()) return@LaunchedEffect
        coroutineScope {
            for (desktop in discovered) {
                launch {
                    val client = CatraceClient(desktop.url, "")
                    try {
                        while (isActive) {
                            if (pairRequest == null && incomingInvite == null) {
                                val invite = runCatching { client.pollPairInvite(store.deviceId) }.getOrNull()
                                if (invite != null && incomingInvite == null && pairRequest == null) {
                                    incomingInvite = IncomingInvite(desktop, invite)
                                }
                            }
                            delay(1200)
                        }
                    } finally {
                        client.close()
                    }
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "配对 Catrace",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    if (canGoBack) {
                        TextButton(onClick = onBack) {
                            Text("取消")
                        }
                    }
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
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "怎么配对",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "确保手机和电脑连接同一个 Wi-Fi，并在电脑 Catrace 的「功能插件 → Catrace Link」里启用插件。\n在下面点一下发现的电脑，电脑会弹出配对请求，点「允许」即可；也可以由电脑发起，在手机上点「允许」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 20.sp,
                    )
                }
            }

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
                            "局域网内的电脑",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { scan() }, enabled = !scanning && pairRequest == null) {
                            Text(if (scanning) "搜索中…" else "重新搜索")
                        }
                    }

                    val activeRequest = pairRequest
                    when {
                        activeRequest != null -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        activeRequest.desktop.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        activeRequest.desktop.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { cancelPairRequest() }) {
                                    Text("取消")
                                }
                            }
                            when {
                                activeRequest.error != null -> {
                                    Text(
                                        activeRequest.error,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    Button(
                                        onClick = { requestPair(activeRequest.desktop) },
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        Text("重试")
                                    }
                                }
                                activeRequest.requestId == null -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Text(
                                        "正在向电脑发送配对请求…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                else -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    Text(
                                        "等待电脑确认…请在电脑弹出的窗口里点「允许」",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        scanning && discovered.isEmpty() -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                "正在查找电脑…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        discovered.isEmpty() && scanDone -> Text(
                            "没有发现电脑。确认电脑端已启用「Catrace Link」、手机和电脑在同一个 Wi-Fi；部分路由器会隔离设备。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 20.sp,
                        )

                        else -> {
                            discovered.forEach { desktop ->
                                OutlinedButton(
                                    onClick = { requestPair(desktop) },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        horizontalAlignment = Alignment.Start,
                                    ) {
                                        Text(
                                            desktop.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Text(
                                            "${desktop.host}:${desktop.port}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text("配对", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }

                    actionError?.let { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            TextButton(
                onClick = { showManual = !showManual },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (showManual) "收起手动配对" else "手动输入地址和令牌 / 粘贴配对链接")
            }

            if (showManual) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { value ->
                        if (value.trim().startsWith("${PairingUri.SCHEME}://", ignoreCase = true)) {
                            fillFromLink(value.trim())
                        } else {
                            url = value
                        }
                    },
                    label = { Text("电脑地址 / 配对链接") },
                    placeholder = { Text("http://192.168.1.10:26527") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("配对令牌") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = desktopName,
                    onValueChange = { desktopName = it },
                    label = { Text("电脑名称（可选）") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                manualError?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = {
                        val parsed = PairingUri.validate(url, token, desktopName)
                        parsed.onSuccess { pairWith(it) }
                        parsed.onFailure { manualError = it.message }
                    },
                    enabled = !manualBusy,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (manualBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = LocalContentColor.current,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在连接…")
                    } else {
                        Text("连接并配对")
                    }
                }
            }
        }
    }

    incomingInvite?.let { pending ->
        AlertDialog(
            onDismissRequest = { if (!inviteBusy) answerInvite(pending, false) },
            title = {
                Text(
                    "配对请求",
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = { Text("「${pending.desktop.name}」请求与这台手机配对") },
            confirmButton = {
                Button(
                    onClick = { answerInvite(pending, true) },
                    enabled = !inviteBusy,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("允许")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { answerInvite(pending, false) },
                    enabled = !inviteBusy,
                ) {
                    Text("拒绝")
                }
            },
        )
    }
}
