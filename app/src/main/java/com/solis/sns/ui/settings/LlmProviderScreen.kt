package com.solis.sns.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.Checkbox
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.solis.sns.domain.analytics.ApiLimitStatusBuilder
import com.solis.sns.data.llm.ProviderPresets
import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.ui.SolisViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LlmProviderScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    val providers by viewModel.providers.collectAsState()
    val models by viewModel.models.collectAsState()
    val usageLogs by viewModel.apiUsageLogs.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val limitStatus = remember(usageLogs, providers, settings) {
        viewModel.currentApiLimitStatus(usageLogs, providers, settings)
    }
    val providerLimitById = remember(limitStatus) {
        limitStatus.providers.associateBy { it.providerId }
    }

    var selectedPresetType by remember { mutableStateOf(ProviderPresets.presets.first().providerType) }
    var apiKeyInput by remember { mutableStateOf("") }
    var customUrlInput by remember { mutableStateOf("") }
    var customNameInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var editingBudgetProvider by remember { mutableStateOf<LlmProviderEntity?>(null) }
    var addingModelProvider by remember { mutableStateOf<LlmProviderEntity?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI プロバイダー・予算") },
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
            Text("プロバイダーを追加 / キー更新", style = MaterialTheme.typography.titleMedium)

            val preset = ProviderPresets.presets.firstOrNull { it.providerType == selectedPresetType }
                ?: ProviderPresets.presets.first()

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ProviderPresets.presets.forEach { p ->
                    FilterChip(
                        selected = p.providerType == selectedPresetType,
                        onClick = {
                            selectedPresetType = p.providerType
                            customUrlInput = p.defaultBaseUrl
                            customNameInput = ""
                            errorMsg = null
                        },
                        label = { Text(p.displayName, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(preset.displayName, style = MaterialTheme.typography.titleSmall)
                    Text(preset.policyNoticeJa, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (preset.providerType == ProviderType.OPENAI_COMPATIBLE) {
                        Text(
                            text = "警告: カスタムエンドポイントを設定すると、APIキーがそのURLのサーバーへ送信されます。信頼できる HTTPS エンドポイントのみ設定してください。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedTextField(
                            value = customNameInput,
                            onValueChange = { customNameInput = it },
                            label = { Text("表示名（例: My Local Proxy）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    OutlinedTextField(
                        value = customUrlInput.ifBlank { preset.defaultBaseUrl },
                        onValueChange = { customUrlInput = it },
                        label = { Text("ベース URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("API キー (AndroidKeyStore 暗号化保存)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        onClick = {
                            viewModel.saveProviderFromPreset(
                                preset = preset,
                                apiKeyPlain = apiKeyInput,
                                customBaseUrl = customUrlInput,
                                customDisplayName = customNameInput.takeIf { it.isNotBlank() },
                            ) { ok, msg ->
                                if (ok) {
                                    apiKeyInput = ""
                                    errorMsg = null
                                } else {
                                    errorMsg = msg
                                }
                            }
                        },
                        enabled = apiKeyInput.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("保存してモデル一覧を登録")
                    }
                }
            }

            HorizontalDivider()

            Text("登録済みプロバイダー (${providers.size})", style = MaterialTheme.typography.titleMedium)
            Text(
                text = ApiLimitStatusBuilder.summaryLines(limitStatus).first(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (limitStatus.settingsChatBudgetSeparated) {
                Text(
                    text = ApiLimitStatusBuilder.summaryLines(limitStatus)[1],
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            providers.forEach { prov ->
                val provModels = models.filter { it.providerId == prov.id }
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
                                Text(prov.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(prov.baseUrl, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = prov.isEnabled,
                                onCheckedChange = { on -> viewModel.updateProvider(prov.copy(isEnabled = on)) },
                            )
                        }

                        if (!prov.circuitBrokenReason.isNullOrBlank()) {
                            Text(
                                text = "1ストライク保護で自動停止中: ${prov.circuitBrokenReason}",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            OutlinedButton(onClick = {
                                viewModel.updateProvider(prov.copy(circuitBrokenReason = null, isEnabled = true))
                            }) {
                                Text("停止を解除して再開")
                            }
                        }

                        val budgetText = buildString {
                            append("予算上限: ")
                            append(prov.tokenLimit?.let { "${it}トークン" } ?: "トークン無制限")
                            append(" / ")
                            append(prov.costLimitUsd?.let { "\$${"%.2f".format(it)}" } ?: "USD無制限")
                            append(" (超過停止 ${prov.budgetPauseDurationMinutes / 60}時間)")
                        }
                        Text(budgetText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        providerLimitById[prov.id]?.let { limit ->
                            Text(
                                text = "使用量: " + ApiLimitStatusBuilder.providerLine(limit)
                                    .substringAfter(": "),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (limit.isBudgetPaused) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(onClick = { viewModel.testProviderConnection(prov) }) { Text("接続テスト") }
                            OutlinedButton(onClick = { editingBudgetProvider = prov }) { Text("予算・停止期間") }
                            OutlinedButton(onClick = { addingModelProvider = prov }) { Text("モデル追加") }
                            TextButton(onClick = { viewModel.deleteProvider(prov.id) }) {
                                Text("削除", color = MaterialTheme.colorScheme.error)
                            }
                        }

                        HorizontalDivider()
                        Text("モデル個別 ON/OFF (${provModels.size})", style = MaterialTheme.typography.labelMedium)
                        provModels.forEach { m ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(m.displayName, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${m.modelId} · ${m.modelCapability}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = m.isEnabled,
                                    onCheckedChange = { on -> viewModel.updateModel(m.copy(isEnabled = on)) },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    editingBudgetProvider?.let { prov ->
        var tokenStr by remember(prov.id) { mutableStateOf(prov.tokenLimit?.toString().orEmpty()) }
        var costStr by remember(prov.id) { mutableStateOf(prov.costLimitUsd?.toString().orEmpty()) }
        var pauseHoursStr by remember(prov.id) { mutableStateOf((prov.budgetPauseDurationMinutes / 60).coerceAtLeast(1).toString()) }
        AlertDialog(
            onDismissRequest = { editingBudgetProvider = null },
            title = { Text("${prov.displayName} 予算・自動停止設定") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = tokenStr,
                        onValueChange = { tokenStr = it },
                        label = { Text("トークン上限（空欄=無制限）") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = costStr,
                        onValueChange = { costStr = it },
                        label = { Text("金額上限 USD（空欄=無制限）") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = pauseHoursStr,
                        onValueChange = { pauseHoursStr = it },
                        label = { Text("上限到達時の停止期間（時間）") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val hours = pauseHoursStr.toIntOrNull()?.coerceIn(1, 720) ?: 24
                    viewModel.updateProvider(
                        prov.copy(
                            tokenLimit = tokenStr.toLongOrNull()?.takeIf { it > 0L },
                            costLimitUsd = costStr.toDoubleOrNull()?.takeIf { it > 0.0 },
                            budgetPauseDurationMinutes = hours * 60,
                            budgetPausedUntilEpochMs = null,
                        ),
                    )
                    editingBudgetProvider = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingBudgetProvider = null }) { Text("キャンセル") }
            },
        )
    }

    addingModelProvider?.let { prov ->
        var modelId by remember(prov.id) { mutableStateOf("") }
        var displayName by remember(prov.id) { mutableStateOf("") }
        var vision by remember(prov.id) { mutableStateOf(true) }
        var imgGen by remember(prov.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { addingModelProvider = null },
            title = { Text("${prov.displayName} にカスタムモデル追加") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = modelId, onValueChange = { modelId = it }, label = { Text("モデルID") }, singleLine = true)
                    OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("表示名") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = vision, onCheckedChange = { vision = it })
                        Text("Vision (画像認識) 対応")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = imgGen, onCheckedChange = { imgGen = it })
                        Text("画像生成モデル")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addCustomModel(prov.id, modelId, displayName, vision, imgGen)
                        addingModelProvider = null
                    },
                    enabled = modelId.isNotBlank(),
                ) { Text("追加") }
            },
            dismissButton = {
                TextButton(onClick = { addingModelProvider = null }) { Text("キャンセル") }
            },
        )
    }
}
