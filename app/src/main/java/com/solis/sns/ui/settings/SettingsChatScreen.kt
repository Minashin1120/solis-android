package com.solis.sns.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.SettingsChatMessageEntity
import com.solis.sns.domain.settings.SettingDanger
import com.solis.sns.domain.settings.SettingsChangeValidator
import com.solis.sns.domain.settings.SettingsChatActionType
import com.solis.sns.domain.settings.SettingsChatProtocol
import com.solis.sns.domain.settings.ExtendedSettingDescriptor
import com.solis.sns.domain.settings.ExtendedSettings
import com.solis.sns.domain.settings.SettingsRegistry
import com.solis.sns.domain.settings.SettingsSnapshot
import com.solis.sns.domain.settings.ValidatedChange
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.theme.LocalSolisSemanticColors
import com.solis.sns.ui.theme.LocalSolisUiTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsChatScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val models by viewModel.models.collectAsState()
    val messages by viewModel.settingsChatMessages.collectAsState()
    val isSending by viewModel.isSettingsChatSending.collectAsState()
    val assignments by viewModel.roleAssignments.collectAsState()
    val weightVersions by viewModel.weightVersions.collectAsState()
    val mcpTokens by viewModel.mcpTokens.collectAsState()
    val mcpAgentKeys by viewModel.mcpAgentKeys.collectAsState()
    val accounts by viewModel.accounts.collectAsState()

    var input by remember { mutableStateOf("") }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var confirmApplyMessageId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()

    val providerById = remember(providers) { providers.associateBy { it.id } }
    val activeModels = remember(models, providers) {
        val activeProviderIds = providers
            .filter { it.isEnabled && it.circuitBrokenReason == null && it.encryptedApiKey.isNotBlank() }
            .map { it.id }
            .toSet()
        models.filter {
            it.providerId in activeProviderIds &&
                it.isEnabled &&
                it.modelCapability == ModelCapability.TEXT_VISION
        }
    }
    val selectedModel = activeModels.firstOrNull { it.id == settings.settingsChatModelConfigId }
    // Dynamic (database-backed) settings for diff-card validation, built
    // from the same snapshot shape the ViewModel sends to the assistant.
    val extendedDescriptors = remember(
        providers, models, assignments, weightVersions, mcpTokens, mcpAgentKeys, settings,
    ) {
        ExtendedSettings.descriptors(
            SettingsSnapshot(
                providers = providers,
                models = models,
                assignments = assignments,
                weightVersions = weightVersions,
                mcpTokens = mcpTokens,
                mcpKeys = mcpAgentKeys,
                accountHandles = accounts.associate { it.id to it.handle },
            ),
            settings,
        )
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("設定アシスタント", fontWeight = uiTokens.topBarTitleWeight) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    if (messages.isNotEmpty()) {
                        TextButton(onClick = { showClearConfirm = true }) {
                            Text("履歴消去")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Model selector (persisted in SolisSettings.settingsChatModelConfigId)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                OutlinedButton(
                    onClick = { modelMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val label = selectedModel?.let { m ->
                        val prov = providerById[m.providerId]?.displayName ?: m.providerId
                        "${m.displayName} ($prov)"
                    } ?: if (activeModels.isEmpty()) {
                        "利用可能なテキストモデルがありません"
                    } else {
                        "設定アシスタントで使うモデルを選択"
                    }
                    Text(label)
                }
                DropdownMenu(
                    expanded = modelMenuExpanded,
                    onDismissRequest = { modelMenuExpanded = false },
                ) {
                    activeModels.forEach { model ->
                        val prov = providerById[model.providerId]?.displayName ?: model.providerId
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text(model.displayName)
                                    Text(
                                        text = "$prov / ${model.modelId}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            onClick = {
                                viewModel.selectSettingsChatModel(model.id)
                                modelMenuExpanded = false
                            },
                        )
                    }
                }
            }

            if (messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "設定の意味を尋ねる、曖昧な要望から設定案をもらう、設定変更を提案・適用する、「自己改善して」と実行させる、API費用を尋ねる、といった操作ができます。用途別モデル割り当てやプロバイダー予算など詳細画面の設定も変更できます。APIキーなどの秘密情報と違反内容は扱いません。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                ) {
                    items(messages, key = { it.id }) { message ->
                        SettingsChatMessageRow(
                            modifier = solisAnimateItem(),
                            message = message,
                            settings = settings,
                            extendedDescriptors = extendedDescriptors,
                            onApply = { messageId ->
                                val pending = SettingsChatProtocol.decodeProposals(message.pendingChangesJson)
                                val validated = SettingsChangeValidator.validateAll(
                                    proposals = pending,
                                    descriptors = SettingsRegistry.descriptors,
                                    current = settings,
                                    extended = extendedDescriptors,
                                )
                                val needsConfirm = validated
                                    .filterIsInstance<ValidatedChange.Proposed>()
                                    .any { it.requiresExplicitConfirmation }
                                if (needsConfirm) {
                                    confirmApplyMessageId = messageId
                                } else {
                                    viewModel.applySettingsChatPendingChanges(messageId)
                                }
                            },
                            onDiscard = { messageId ->
                                viewModel.discardSettingsChatPendingChanges(messageId)
                            },
                        )
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(color = semantic.cardBorder)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = { input = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("設定について質問・相談する") },
                            maxLines = 4,
                            shape = RoundedCornerShape(24.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                unfocusedBorderColor = Color.Transparent,
                            ),
                        )
                        FilledIconButton(
                            onClick = {
                                val text = input
                                input = ""
                                viewModel.sendSettingsChatMessage(text)
                            },
                            enabled = !isSending && input.isNotBlank(),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "送信")
                        }
                    }
                    if (isSending) {
                        Text(
                            text = "応答を生成中...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                        )
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("設定チャットの履歴を消去しますか？") },
            text = { Text("保存されている設定アシスタントの会話履歴をすべて削除します。SNSの投稿や設定自体は変更されません。") },
            confirmButton = {
                Button(onClick = {
                    viewModel.clearSettingsChatHistory()
                    showClearConfirm = false
                }) { Text("消去") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("キャンセル") }
            },
        )
    }

    val confirmId = confirmApplyMessageId
    if (confirmId != null) {
        AlertDialog(
            onDismissRequest = { confirmApplyMessageId = null },
            title = { Text("注意が必要な設定変更を適用しますか？") },
            text = {
                Text("危険度が「要確認」以上の項目が含まれています。差分カードの内容を確認し、意図した変更である場合のみ適用してください。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.applySettingsChatPendingChanges(confirmId, confirmedDanger = true)
                        confirmApplyMessageId = null
                    },
                ) { Text("内容を確認して適用") }
            },
            dismissButton = {
                TextButton(onClick = { confirmApplyMessageId = null }) { Text("キャンセル") }
            },
        )
    }
}

@Composable
private fun SettingsChatMessageRow(
    modifier: Modifier = Modifier,
    message: SettingsChatMessageEntity,
    settings: com.solis.sns.data.local.prefs.SolisSettings,
    extendedDescriptors: List<ExtendedSettingDescriptor>,
    onApply: (String) -> Unit,
    onDiscard: (String) -> Unit,
) {
    val isUser = message.role == "user"
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 320.dp),
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = if (isUser) 18.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 18.dp,
                ),
                color = if (isUser) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    if (!isUser && !message.modelLabel.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = message.modelLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            val pending = SettingsChatProtocol.decodePending(message.pendingChangesJson)
            if (pending.changes.isNotEmpty() || pending.actions.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                PendingChangesCard(
                    proposals = pending.changes,
                    actions = pending.actions,
                    settings = settings,
                    extendedDescriptors = extendedDescriptors,
                    onApply = { onApply(message.id) },
                    onDiscard = { onDiscard(message.id) },
                )
            }
        }
    }
}

@Composable
private fun PendingChangesCard(
    proposals: List<com.solis.sns.domain.settings.SettingsChangeProposal>,
    actions: List<com.solis.sns.domain.settings.SettingsChatActionProposal> = emptyList(),
    settings: com.solis.sns.data.local.prefs.SolisSettings,
    extendedDescriptors: List<ExtendedSettingDescriptor>,
    onApply: () -> Unit,
    onDiscard: () -> Unit,
) {
    val validated = remember(proposals, settings, extendedDescriptors) {
        SettingsChangeValidator.validateAll(
            proposals = proposals,
            descriptors = SettingsRegistry.descriptors,
            current = settings,
            extended = extendedDescriptors,
        )
    }
    val hasApplicable = validated.any { it is ValidatedChange.Proposed } || actions.isNotEmpty()
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (actions.isNotEmpty() && proposals.isEmpty()) "アクション（まだ実行されていません）" else "変更案・アクション（まだ適用・実行されていません）",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
            validated.forEach { item ->
                when (item) {
                    is ValidatedChange.Proposed -> {
                        val d = item.descriptor
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = d.nameJa,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = when (d.danger) {
                                        SettingDanger.NORMAL -> "通常"
                                        SettingDanger.CONFIRM -> "要確認"
                                        SettingDanger.DANGEROUS -> "危険"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (d.danger == SettingDanger.NORMAL) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                            }
                            Text(
                                text = d.descriptionJa,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${d.formatValue(item.currentValue)} → ${d.formatValue(item.newValue)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    is ValidatedChange.Rejected -> {
                        Text(
                            text = "適用不可 (${item.key}): ${item.reason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
            actions.forEach { action ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = SettingsChatActionType.labelJa(action.type),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = SettingsChatActionType.descriptionJa(action.type),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onDiscard,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("破棄")
                }
                if (hasApplicable) {
                    Button(
                        onClick = onApply,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (actions.isNotEmpty()) "適用して実行" else "この変更を適用")
                    }
                }
            }
        }
    }
}
