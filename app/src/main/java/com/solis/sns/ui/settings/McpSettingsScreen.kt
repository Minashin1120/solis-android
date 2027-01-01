package com.solis.sns.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.domain.settings.SettingValue
import com.solis.sns.mcp.McpRelayPhase
import com.solis.sns.mcp.McpRelayProtocol
import com.solis.sns.mcp.McpRelayState
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisUiTokens

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun McpSettingsScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val serverState by viewModel.mcpServerState.collectAsState()
    val relayState by viewModel.mcpRelayState.collectAsState()
    val relaySecretConfigured by viewModel.mcpRelaySecretConfigured.collectAsState()
    val netStatus by viewModel.mcpNetworkStatus.collectAsState()
    val instanceId by viewModel.deviceInstanceId.collectAsState()
    val tokens by viewModel.mcpTokens.collectAsState()
    val agentKeys by viewModel.mcpAgentKeys.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val audits by viewModel.mcpAuditLogs.collectAsState()
    val lastIssued by viewModel.lastIssuedMcpToken.collectAsState()

    var showCreateAgentDialog by remember { mutableStateOf(false) }
    var showRegisterKeyDialog by remember { mutableStateOf(false) }
    var pendingServerEnabled by remember { mutableStateOf<Boolean?>(null) }
    var pendingBindMode by remember { mutableStateOf<McpBindMode?>(null) }
    var relayUrlInput by remember(settings.mcpRelayUrl) { mutableStateOf(settings.mcpRelayUrl) }
    var relaySecretInput by remember { mutableStateOf("") }
    var relayInputError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshMcpNetworkStatus()
    }

    fun copyText(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        viewModel.showMessage("$label をコピーしました")
    }

    val uiTokens = LocalSolisUiTokens.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("MCP 外部エージェント連携", fontWeight = uiTokens.topBarTitleWeight) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("組み込み MCP サーバー", style = MaterialTheme.typography.titleSmall)
                            val statusMessage = if (settings.mcpBindMode == McpBindMode.RELAY) {
                                relayStateLabel(relayState)
                            } else {
                                serverState.statusMessage
                            }
                            Text(
                                statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (relayState.phase == McpRelayPhase.FAILED && settings.mcpBindMode == McpBindMode.RELAY) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        Switch(
                            checked = settings.mcpServerEnabled,
                            onCheckedChange = { on -> pendingServerEnabled = on },
                        )
                    }
                    serverState.endpointUrl?.let { url ->
                        Text("エンドポイント: $url", style = MaterialTheme.typography.labelMedium)
                    }
                    netStatus?.warningMessage?.let { warn ->
                        Text(warn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Text("バインド先ネットワークモード", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    McpBindMode.LOCALHOST_ONLY to "Localhost のみ (127.0.0.1)",
                    McpBindMode.VPN_ONLY to "Tailscale / VPN 専用（4G/5G対応・推奨）",
                    McpBindMode.LAN_WIFI to "自宅暗号化 Wi-Fi LAN のみ",
                    McpBindMode.TAILNET_SIGNED to "tailnet署名認証（スマホ単体・トークン不要）",
                    McpBindMode.RELAY to "リレー中継（WSS・VPN不要）",
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = settings.mcpBindMode == mode,
                        onClick = { pendingBindMode = mode },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
            Text(
                text = "検出IP — Tailscale/VPN: ${netStatus?.tailscaleIp ?: "未接続"} / LAN Wi-Fi: ${netStatus?.lanWifiIp ?: "未接続"}（ポート ${settings.mcpPort}）。未暗号化Wi-Fi（OPEN/WEP）やキャプティブポータル時は自動停止します。リレー中継は外向きWSS接続のためVPN不要で、Wi-Fi／モバイル回線のどちらでも動作します。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("MCPリレー（WSS・追加モード）", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "スマホからリレーサーバーへ外向きWSS接続を張り、リレーがエージェントの署名付きMCPリクエストを中継します。ここにはスマホ用リレーシークレットを保存します（エージェントには別のエージェント用シークレットを配布し、X-Solis-Relay-Secretで送信します）。シークレットはAndroidKeyStoreで暗号化して保存し、設定アシスタントには含めません。エクスポートではパスワード暗号化バックアップにのみ含まれ、通常エクスポートには含まれません。リレーURLのホストを変更するとシークレットはクリアされるため再入力が必要です。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = relayUrlInput,
                        onValueChange = {
                            relayUrlInput = it
                            relayInputError = null
                        },
                        label = { Text("リレーURL (wss://...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = relaySecretInput,
                        onValueChange = { relaySecretInput = it },
                        label = {
                            Text(
                                if (relaySecretConfigured) {
                                    "スマホ用リレーシークレット（保存済み・変更する場合のみ入力）"
                                } else {
                                    "スマホ用リレーシークレット"
                                },
                            )
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "シークレット保存状態: ${if (relaySecretConfigured) "保存済み（暗号化保存）" else "未設定"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    relayInputError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (settings.mcpBindMode == McpBindMode.RELAY && relayState.phase == McpRelayPhase.FAILED) {
                        Text(
                            relayState.message ?: "リレー接続エラー",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Button(
                        onClick = {
                            val urlError = McpRelayProtocol.validateRelayUrl(relayUrlInput)
                            val secretError = if (relaySecretInput.isNotBlank()) {
                                McpRelayProtocol.validateRelaySecret(relaySecretInput)
                            } else {
                                null
                            }
                            if (urlError != null) {
                                relayInputError = urlError
                            } else if (secretError != null) {
                                relayInputError = secretError
                            } else {
                                relayInputError = null
                                viewModel.saveMcpRelaySettings(relayUrlInput, relaySecretInput)
                                relaySecretInput = ""
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("リレー設定を保存")
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("端末固有 Device Instance ID", style = MaterialTheme.typography.titleSmall)
                    Text(instanceId, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { copyText("Device Instance ID", instanceId) }) { Text("コピー") }
                        OutlinedButton(onClick = { viewModel.regenerateDeviceInstanceId() }) { Text("再発行") }
                    }
                }
            }

            HorizontalDivider()

            val usesSignedAuth = settings.mcpBindMode == McpBindMode.RELAY ||
                settings.mcpBindMode == McpBindMode.TAILNET_SIGNED
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("許可済み外部エージェント (${tokens.size})", style = MaterialTheme.typography.titleMedium)
                if (!usesSignedAuth) {
                    Button(onClick = { showCreateAgentDialog = true }) { Text("新規発行") }
                }
            }
            if (usesSignedAuth) {
                Text(
                    "このモードはEd25519署名認証のみを受け付けます。Bearerトークンは使用できないため、下の「公開鍵を登録」からエージェントの公開鍵を登録してください。既存トークンは失効のみ可能です。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            tokens.forEach { tok ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(tok.agentName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${tok.tokenPrefix} · ${if (tok.isRevoked) "失効済み" else "有効"} · 書き込み${tok.writeRateLimitPerMin}/分",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!tok.isRevoked) {
                            TextButton(onClick = { viewModel.revokeMcpToken(tok.id) }) {
                                Text("失効", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("署名認証の公開鍵 (${agentKeys.size})", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { showRegisterKeyDialog = true }) { Text("公開鍵を登録") }
            }
            Text(
                text = "tailnet署名認証モード・リレー中継モード用。エージェント側で生成したEd25519公開鍵を登録すると、Bearerトークンなしで署名付きリクエストだけを受け付けます。秘密鍵はSolisに入力しないでください。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            agentKeys.forEach { key ->
                val boundHandle = accounts.firstOrNull { it.id == key.boundAccountId }?.handle
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${key.agentName}${boundHandle?.let { " (@$it)" } ?: ""}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    "${if (key.isRevoked) "失効済み" else "有効"} · ${key.scopesJson} · 書き込み${key.writeRateLimitPerMin}/分",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!key.isRevoked) {
                                TextButton(onClick = { viewModel.revokeMcpAgentKey(key.id) }) {
                                    Text("失効", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        Text("Agent ID: ${key.id}", style = MaterialTheme.typography.labelSmall)
                        Text(
                            "SHA-256: ${key.fingerprintSha256}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = { copyText("Agent ID", key.id) }) { Text("Agent IDをコピー") }
                    }
                }
            }

            HorizontalDivider()
            Text("監査ログ（直近 ${audits.size}件）", style = MaterialTheme.typography.titleSmall)
            audits.take(15).forEach { log ->
                Text(
                    text = "[${log.status}] ${log.toolName ?: log.method} from ${log.clientIp} (${log.latencyMs}ms)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (showCreateAgentDialog) {
        var name by remember { mutableStateOf("") }
        var handle by remember { mutableStateOf("") }
        var bio by remember { mutableStateOf("") }
        var expDays by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateAgentDialog = false },
            title = { Text("外部MCPエージェントのトークン発行") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("エージェント名 (例: Muse)") }, singleLine = true)
                    OutlinedTextField(value = handle, onValueChange = { handle = it }, label = { Text("ハンドル (例: muse)") }, singleLine = true)
                    OutlinedTextField(value = bio, onValueChange = { bio = it }, label = { Text("プロフィールBio") }, maxLines = 2)
                    OutlinedTextField(value = expDays, onValueChange = { expDays = it }, label = { Text("有効期限・日数（空欄=無期限）") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.issueMcpAgentToken(name, handle, bio, expDays.toIntOrNull())
                        showCreateAgentDialog = false
                    },
                    enabled = name.isNotBlank(),
                ) { Text("発行") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateAgentDialog = false }) { Text("キャンセル") }
            },
        )
    }

    if (showRegisterKeyDialog) {
        var name by remember { mutableStateOf("") }
        var handle by remember { mutableStateOf("") }
        var bio by remember { mutableStateOf("") }
        var publicKey by remember { mutableStateOf("") }
        var expDays by remember { mutableStateOf("") }
        var allowWrite by remember { mutableStateOf(true) }
        var existingAccountId by remember { mutableStateOf<String?>(null) }
        val externalAccounts = accounts.filter { it.isExternalAgent && !it.isHumanOwner }
        AlertDialog(
            onDismissRequest = { showRegisterKeyDialog = false },
            title = { Text("Ed25519公開鍵の登録（署名認証）") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "エージェント側で生成した公開鍵だけを貼り付けてください。秘密鍵は入力しないでください。tailnet署名認証モードとリレー中継モードの両方で使用します。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("エージェント名 (例: Muse)") }, singleLine = true)
                    OutlinedTextField(
                        value = publicKey,
                        onValueChange = { publicKey = it },
                        label = { Text("Ed25519公開鍵 (base64/base64url/hex/SPKI)") },
                        maxLines = 4,
                    )
                    Text("紐付ける住民アカウント", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = existingAccountId == null,
                            onClick = { existingAccountId = null },
                            label = { Text("新規作成", style = MaterialTheme.typography.labelSmall) },
                        )
                        externalAccounts.forEach { acct ->
                            FilterChip(
                                selected = existingAccountId == acct.id,
                                onClick = { existingAccountId = acct.id },
                                label = { Text("@${acct.handle}", style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                    if (existingAccountId == null) {
                        OutlinedTextField(value = handle, onValueChange = { handle = it }, label = { Text("ハンドル (例: muse)") }, singleLine = true)
                        OutlinedTextField(value = bio, onValueChange = { bio = it }, label = { Text("プロフィールBio") }, maxLines = 2)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("書き込み（投稿・反応等）を許可", style = MaterialTheme.typography.bodySmall)
                        Switch(checked = allowWrite, onCheckedChange = { allowWrite = it })
                    }
                    OutlinedTextField(value = expDays, onValueChange = { expDays = it }, label = { Text("有効期限・日数（空欄=無期限）") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.registerMcpAgentKey(
                            agentName = name,
                            handle = handle,
                            bio = bio,
                            publicKeyInput = publicKey,
                            allowWrite = allowWrite,
                            existingAccountId = existingAccountId,
                            expiresInDays = expDays.toIntOrNull(),
                        )
                        showRegisterKeyDialog = false
                    },
                    enabled = name.isNotBlank() && publicKey.isNotBlank(),
                ) { Text("登録") }
            },
            dismissButton = {
                TextButton(onClick = { showRegisterKeyDialog = false }) { Text("キャンセル") }
            },
        )
    }

    pendingServerEnabled?.let { enable ->
        AlertDialog(
            onDismissRequest = { pendingServerEnabled = null },
            title = { Text(if (enable) "MCPサーバーを有効化しますか？" else "MCPサーバーを停止しますか？") },
            text = {
                Text(
                    if (enable) {
                        "危険度「危険」の設定です。外部AIエージェントから接続可能なネットワークサーバーを起動します。バインド先とトークン管理を確認したうえで有効化してください。"
                    } else {
                        "MCPサーバーを停止し、外部エージェントからの接続を切断します。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.setMcpServerEnabled(enable, confirmedDanger = true)
                    pendingServerEnabled = null
                }) { Text("内容を確認して適用") }
            },
            dismissButton = {
                TextButton(onClick = { pendingServerEnabled = null }) { Text("キャンセル") }
            },
        )
    }

    pendingBindMode?.let { mode ->
        val current = settings.mcpBindMode
        AlertDialog(
            onDismissRequest = { pendingBindMode = null },
            title = { Text("MCPバインド先を変更しますか？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "危険度「要確認」の設定です。公開範囲が広いほど外部から接続可能になります。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        "${current.name} → ${mode.name}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.applySettingValue(
                        key = "mcpBindMode",
                        value = SettingValue.EnumVal(mode.name),
                        confirmedDanger = true,
                    )
                    pendingBindMode = null
                }) { Text("内容を確認して適用") }
            },
            dismissButton = {
                TextButton(onClick = { pendingBindMode = null }) { Text("キャンセル") }
            },
        )
    }

    lastIssued?.let { issued ->
        AlertDialog(
            onDismissRequest = { viewModel.clearLastIssuedMcpToken() },
            title = { Text("MCP 接続設定（一度限り表示）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "このトークンは SHA-256 ハッシュのみ保存されるため、この画面を閉じると二度と表示されません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(issued.clientConfigJson, style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = {
                Button(onClick = {
                    copyText("MCP接続JSON", issued.clientConfigJson)
                    viewModel.clearLastIssuedMcpToken()
                }) { Text("JSONをコピーして閉じる") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.clearLastIssuedMcpToken() }) { Text("閉じる") }
            },
        )
    }
}

private fun relayStateLabel(state: McpRelayState): String = when (state.phase) {
    McpRelayPhase.STOPPED -> "リレー停止中"
    McpRelayPhase.CONNECTING -> state.message ?: "リレーに接続中..."
    McpRelayPhase.CONNECTED -> state.message ?: "リレー接続中"
    McpRelayPhase.RECONNECTING -> {
        val wait = ((state.reconnectDelayMs + 999) / 1000).coerceAtLeast(1)
        "${state.message ?: "リレー再接続待機中"}（${state.retryAttempt}回目・約${wait}秒後）"
    }
    McpRelayPhase.FAILED -> state.message ?: "リレー接続エラー"
}
