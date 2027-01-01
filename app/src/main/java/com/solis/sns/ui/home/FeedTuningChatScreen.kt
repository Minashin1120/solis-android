package com.solis.sns.ui.home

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.domain.algorithm.FeedPromptTuning
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.ChatBubble
import com.solis.sns.ui.components.ChatInputBar
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.theme.LocalSolisUiTokens

/**
 * Chat-style feed tuning, mirroring the settings assistant: shared chat
 * bubble/input components and the same chat table (separate roles).
 * Instructions become tuning proposals with an apply card; questions
 * about the owner's own interests/tuning/weights are answered from
 * personal state. The general algorithm mechanism is out of scope.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedTuningChatScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val models by viewModel.models.collectAsState()
    val messages by viewModel.feedTuningChatMessages.collectAsState()
    val isSending by viewModel.isFeedPromptSending.collectAsState()

    var input by remember { mutableStateOf("") }
    var modelMenuExpanded by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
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
    val selectedModel = activeModels.firstOrNull { it.id == settings.feedPromptModelConfigId }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    val uiTokens = LocalSolisUiTokens.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("おすすめ調整", fontWeight = uiTokens.topBarTitleWeight) },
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
                        "調整で使うモデルを選択"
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
                                viewModel.selectFeedPromptModel(model.id)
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
                        text = "おすすめの調整を言葉で指示できます（例:「コーヒーの投稿をたまーに見せて」「猫だけ見せて」「愚痴は減らして、テックを半分くらい。今日だけ」）。自分の興味や調整、重みの現状についても聞けます。",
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
                        val pending = FeedPromptTuning.decode(message.pendingChangesJson)
                        ChatBubble(
                            isUser = message.role == "tuning_user",
                            text = message.text,
                            modelLabel = message.modelLabel,
                            modifier = solisAnimateItem(),
                        ) {
                            if (pending != null) {
                                Spacer(Modifier.height(6.dp))
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surface,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "調整案（まだ適用されていません）",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            OutlinedButton(
                                                onClick = { viewModel.discardFeedTuningMessage(message.id) },
                                                modifier = Modifier.weight(1f),
                                            ) { Text("破棄") }
                                            Button(
                                                onClick = { viewModel.applyFeedTuningMessage(message.id) },
                                                modifier = Modifier.weight(1f),
                                            ) { Text("この調整を適用") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            ChatInputBar(
                input = input,
                onInputChange = { input = it },
                onSend = {
                    val text = input
                    input = ""
                    viewModel.submitFeedPrompt(text)
                },
                sending = isSending,
                placeholder = "調整を指示する／自分の興味を聞く",
                sendingLabel = "解釈中...",
            )
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("調整チャットの履歴を消去しますか？") },
            text = { Text("保存されている調整チャットの会話履歴をすべて削除します。適用済みの調整自体は変更されません。") },
            confirmButton = {
                Button(onClick = {
                    viewModel.clearFeedTuningChatHistory()
                    showClearConfirm = false
                }) { Text("消去") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("キャンセル") }
            },
        )
    }
}
