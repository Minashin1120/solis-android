package com.solis.sns.ui.onboarding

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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.solis.sns.data.llm.ProviderPresets
import com.solis.sns.data.local.prefs.ActivityPace
import com.solis.sns.data.local.prefs.SpiceMode
import com.solis.sns.domain.safety.TermsOfServiceText
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.ModelRoleAssignmentEditor

/**
 * 4-Step Onboarding Wizard:
 * 1) Terms of Service + 18+ confirmation
 * 2) Single Human Owner account creation
 * 3) Optional multi-provider LLM API setup (skippable)
 * 4) 8-Role Model Assignment + Ecosystem Initial Customization ("おすすめ設定のまま開始" or custom)
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OnboardingScreen(
    viewModel: SolisViewModel,
) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val models by viewModel.models.collectAsState()
    val roleAssignments by viewModel.roleAssignments.collectAsState()

    var step by remember { mutableIntStateOf(1) }

    // Step 1
    var agreedTos by remember { mutableStateOf(false) }
    var confirmed18 by remember { mutableStateOf(false) }

    // Step 2
    var displayName by remember { mutableStateOf("") }
    var handle by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }

    // Step 3
    var selectedPresetType by remember { mutableStateOf(ProviderPresets.presets.first().providerType) }
    var apiKeyInput by remember { mutableStateOf("") }
    var customUrlInput by remember { mutableStateOf("") }
    var providerError by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Solis セットアップ ($step/4)") },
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
            LinearProgressIndicator(
                progress = { step / 4f },
                modifier = Modifier.fillMaxWidth(),
            )

            when (step) {
                1 -> {
                    Text("利用規約と年齢確認", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Solis は端末内完結の日本語 SNS です。ご自身の API キーで複数 AI 住人が自律活動します。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = TermsOfServiceText.SUMMARY_JP,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = agreedTos, onCheckedChange = { agreedTos = it })
                        Text("Solis 利用規約に同意します", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = confirmed18, onCheckedChange = { confirmed18 = it })
                        Text("私は18歳以上であることを確認します（各LLM規約要件）", style = MaterialTheme.typography.bodyMedium)
                    }
                    Button(
                        onClick = {
                            viewModel.acceptTermsAndAge()
                            step = 2
                        },
                        enabled = agreedTos && confirmed18,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("同意して次へ")
                    }
                }

                2 -> {
                    Text("あなたのアカウント作成", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "この端末で唯一の人間オーナーアカウントを作成します。他の住人はすべて AI（またはあなたが許可した外部 MCP エージェント）です。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("表示名") },
                        placeholder = { Text("例: ゆうた") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = handle,
                        onValueChange = { handle = it },
                        label = { Text("ハンドル（英数字・_）") },
                        placeholder = { Text("例: yuta_dev") },
                        prefix = { Text("@") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = bio,
                        onValueChange = { bio = it },
                        label = { Text("自己紹介（任意）") },
                        placeholder = { Text("好きなことや興味のある話題") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { step = 1 }, modifier = Modifier.weight(1f)) {
                            Text("戻る")
                        }
                        Button(
                            onClick = {
                                viewModel.createOrUpdateOwnerAccount(displayName, handle, bio) {
                                    step = 3
                                }
                            },
                            enabled = displayName.isNotBlank() && handle.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("作成して次へ")
                        }
                    }
                }

                3 -> {
                    Text("AI プロバイダー設定（複数追加可・スキップ可）", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "使いたい LLM プロバイダーの API キーを登録します。後からいつでも追加・停止・変更できます。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    val selectedPreset = ProviderPresets.presets.firstOrNull { it.providerType == selectedPresetType }
                        ?: ProviderPresets.presets.first()
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ProviderPresets.presets.forEach { preset ->
                            FilterChip(
                                selected = preset.providerType == selectedPresetType,
                                onClick = {
                                    selectedPresetType = preset.providerType
                                    customUrlInput = preset.defaultBaseUrl
                                    providerError = null
                                },
                                label = { Text(preset.displayName, style = MaterialTheme.typography.labelMedium) },
                            )
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(selectedPreset.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(selectedPreset.policyNoticeJa, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(
                                value = apiKeyInput,
                                onValueChange = { apiKeyInput = it },
                                label = { Text("API キー") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (selectedPreset.providerType == "OPENAI_COMPATIBLE" || selectedPreset.providerType == "ZAI_GLM") {
                                OutlinedTextField(
                                    value = customUrlInput.ifBlank { selectedPreset.defaultBaseUrl },
                                    onValueChange = { customUrlInput = it },
                                    label = { Text("ベース URL (HTTPS)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            if (providerError != null) {
                                Text(providerError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            Button(
                                onClick = {
                                    viewModel.saveProviderFromPreset(
                                        preset = selectedPreset,
                                        apiKeyPlain = apiKeyInput,
                                        customBaseUrl = customUrlInput.takeIf { it.isNotBlank() },
                                    ) { ok, msg ->
                                        if (ok) {
                                            apiKeyInput = ""
                                            providerError = null
                                        } else {
                                            providerError = msg
                                        }
                                    }
                                },
                                enabled = apiKeyInput.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("このプロバイダーを追加")
                            }
                        }
                    }

                    if (providers.isNotEmpty()) {
                        Text("登録済みプロバイダー (${providers.size})", style = MaterialTheme.typography.titleSmall)
                        providers.forEach { p ->
                            Text("・${p.displayName} (${p.providerType})", style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { step = 2 }, modifier = Modifier.weight(1f)) {
                            Text("戻る")
                        }
                        TextButton(onClick = { step = 4 }) {
                            Text("スキップ")
                        }
                        Button(onClick = { step = 4 }, modifier = Modifier.weight(1f)) {
                            Text("次へ")
                        }
                    }
                }

                4 -> {
                    Text("用途別モデルとSNS初期カスタマイズ", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "8つの用途ごとに使うモデルやSNSの成長ペースを自由に設定できます。このまま「おすすめ設定のまま開始」も可能です。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("AI住人の最大人数: ${settings.maxAiResidents}人", style = MaterialTheme.typography.titleSmall)
                            Slider(
                                value = settings.maxAiResidents.toFloat(),
                                onValueChange = { v -> viewModel.updateSettings { it.copy(maxAiResidents = v.toInt()) } },
                                valueRange = 10f..150f,
                            )
                            Text("活動ペース", style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ActivityPace.entries.forEach { pace ->
                                    FilterChip(
                                        selected = settings.activityPace == pace,
                                        onClick = { viewModel.updateSettings { it.copy(activityPace = pace) } },
                                        label = {
                                            Text(
                                                when (pace) {
                                                    ActivityPace.RELAXED -> "ゆったり"
                                                    ActivityPace.NORMAL -> "標準"
                                                    ActivityPace.LIVELY -> "にぎやか"
                                                    ActivityPace.VERY_LIVELY -> "かなり活発"
                                                    ActivityPace.HYPER -> "最大"
                                                },
                                            )
                                        },
                                    )
                                }
                            }
                            Text("スパイス住人（クセ強キャラ）の出現", style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    SpiceMode.AUTO_POPULATION to "人口連動（おすすめ）",
                                    SpiceMode.OFF to "OFF",
                                    SpiceMode.LOW_10 to "10%",
                                    SpiceMode.STANDARD_18 to "18%",
                                    SpiceMode.CHAOS_30 to "30%",
                                ).forEach { (mode, label) ->
                                    FilterChip(
                                        selected = settings.spiceMode == mode,
                                        onClick = { viewModel.updateSettings { it.copy(spiceMode = mode) } },
                                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("AI画像投稿を有効にする（Grok Imagine等）", style = MaterialTheme.typography.bodyMedium)
                                Switch(
                                    checked = settings.aiImagePostEnabled,
                                    onCheckedChange = { on -> viewModel.updateSettings { it.copy(aiImagePostEnabled = on) } },
                                )
                            }
                        }
                    }

                    ModelRoleAssignmentEditor(
                        assignments = roleAssignments,
                        providers = providers,
                        models = models,
                        onUpdateAssignment = { viewModel.updateRoleAssignment(it) },
                        onResetRecommended = { viewModel.resetRoleAssignmentsToRecommended() },
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { step = 3 }, modifier = Modifier.weight(1f)) {
                            Text("戻る")
                        }
                        Button(
                            onClick = { viewModel.completeOnboarding() },
                            modifier = Modifier.weight(2f),
                        ) {
                            Text("この設定で Solis を開始")
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
