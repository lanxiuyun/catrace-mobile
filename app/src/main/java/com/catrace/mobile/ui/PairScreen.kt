package com.catrace.mobile.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.catrace.mobile.core.CatraceClient
import com.catrace.mobile.core.PairingConfig
import com.catrace.mobile.core.PairingUri
import com.catrace.mobile.core.describeError
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairScreen(
    initialLink: String?,
    canGoBack: Boolean,
    onBack: () -> Unit,
    onPaired: (PairingConfig) -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var token by rememberSaveable { mutableStateOf("") }
    var desktopName by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var autoTriedLink by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun pairWith(config: PairingConfig) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val result = runCatching {
                val client = CatraceClient(config.baseUrl, config.token)
                try {
                    client.ping()
                } finally {
                    client.close()
                }
            }
            busy = false
            result.onSuccess { pong ->
                val named = if (config.desktopName.isBlank()) config.copy(desktopName = pong.name.orEmpty()) else config
                onPaired(named)
            }.onFailure { throwable ->
                error = describeError(throwable)
            }
        }
    }

    fun fillFromLink(raw: String) {
        val parsed = PairingUri.parse(raw)
        parsed.onSuccess { config ->
            url = config.baseUrl
            token = config.token
            desktopName = config.desktopName
            error = null
        }.onFailure { throwable ->
            error = throwable.message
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
                        "在电脑的 Catrace 里打开手机配对页面，复制配对链接，或把地址和令牌填到下面。手机和电脑需要连接同一个 Wi-Fi。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 20.sp,
                    )
                }
            }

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

            error?.let { message ->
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
                    parsed.onFailure { error = it.message }
                },
                enabled = !busy,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (busy) {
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

            Text(
                "配对后，手机上的新通知和屏幕亮灭状态会自动同步到电脑；电脑发来的回复会通过手机直接发出去。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp,
            )
        }
    }
}
