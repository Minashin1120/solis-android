package com.solis.sns.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.domain.algorithm.FeedPromptTuning
import com.solis.sns.domain.algorithm.PersonalizationProfile
import com.solis.sns.domain.algorithm.RankingWeights
import com.solis.sns.domain.safety.SafetyBlockHistory
import com.solis.sns.ui.SolisViewModel
import kotlinx.serialization.json.Json

private val insightJson = Json { ignoreUnknownKeys = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlgorithmInsightScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
    onOpenModeration: () -> Unit = {},
) {
    val versions by viewModel.weightVersions.collectAsState()
    val topics by viewModel.topicAffinities.collectAsState()
    val notInterested by viewModel.notInterestedPosts.collectAsState()
    val usageLogs by viewModel.apiUsageLogs.collectAsState()
    val safetyFlags by viewModel.safetyFlags.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val models by viewModel.models.collectAsState()
    var feedModelMenuExpanded by remember { mutableStateOf(false) }
    val providerById = remember(providers) { providers.associateBy { it.id } }
    val feedPromptModels = remember(models, providers) {
        val activeProviderIds = providers
            .filter { it.isEnabled && it.circuitBrokenReason == null && it.encryptedApiKey.isNotBlank() }
            .map { it.id }
            .toSet()
        models.filter {
            it.providerId in activeProviderIds && it.isEnabled &&
                it.modelCapability == ModelCapability.TEXT_VISION
        }
    }
    val selectedFeedPromptModel =
        feedPromptModels.firstOrNull { it.id == settings.feedPromptModelConfigId }
    val activeFeedTuning = remember(settings.feedTuningJson) {
        FeedPromptTuning.decode(settings.feedTuningJson)
            ?.takeIf { it.isActive(System.currentTimeMillis()) }
    }

    val activeVersion = remember(versions) { versions.firstOrNull { it.isActive } }
    val activeWeights = remember(activeVersion) {
        activeVersion?.let { runCatching { insightJson.decodeFromString<RankingWeights>(it.weightsJson) }.getOrNull() }
            ?: RankingWeights()
    }
    val totalTokens = remember(usageLogs) { usageLogs.sumOf { it.promptTokens + it.completionTokens } }
    val totalCost = remember(usageLogs) { usageLogs.sumOf { it.costUsd } }
    // Same records as flag notifications/appeals and the settings
    // moderation history, plus legacy/API-refusal usage logs that have no
    // flag row (see SafetyBlockHistory for the no-double-count rule).
    val safetySummary = remember(safetyFlags, usageLogs) {
        SafetyBlockHistory.summarize(safetyFlags, usageLogs)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("アルゴリズム解析・統計") },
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
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("API 使用・安全保護サマリー (直近 ${usageLogs.size}件)", style = MaterialTheme.typography.titleSmall)
                    Text("累計トークン: $totalTokens / 推定コスト: \$${"%.4f".format(totalCost)}", style = MaterialTheme.typography.bodySmall)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenModeration() }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "安全フィルタ・規約ブロック件数: ${safetySummary.totalCount}件",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                "フラグ記録 ${safetySummary.flagCount}件 / " +
                                    "旧記録・API安全拒否 ${safetySummary.unlinkedUsageLogCount}件" +
                                    "（タップで一覧・詳細）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "モデレーション履歴を開く",
                        )
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("現在のランキング重み (v${activeVersion?.version ?: 1})", style = MaterialTheme.typography.titleSmall)
                    Text("品質: ${"%.2f".format(activeWeights.qualityScore)} / 情報量: ${"%.2f".format(activeWeights.informativeness)} / 共感: ${"%.2f".format(activeWeights.relatability)}", style = MaterialTheme.typography.bodySmall)
                    Text("ユーモア: ${"%.2f".format(activeWeights.humor)} / 論争性: ${"%.2f".format(activeWeights.controversy)} (上限0.80) / 深さ: ${"%.2f".format(activeWeights.depth)}", style = MaterialTheme.typography.bodySmall)
                    Text("トピック親和性: ${"%.2f".format(activeWeights.topicAffinity)} / 鮮度: ${"%.2f".format(activeWeights.freshness)} / 探索率: ${"%.2f".format(activeWeights.explorationRate)} (下限0.08)", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { viewModel.runAlgorithmOptimizeNow() }) {
                        Text("今すぐLLM自己改善を実行")
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("プロンプト調整（おすすめ）", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "ホームのおすすめタブで、見たい内容や頻度をプロンプトで指示して表示を調整できます。" +
                            "調整自体はタイムライン側の操作で、ここでは指示を解釈するモデルと補充生成の設定を変えます。" +
                            "補充生成のON/OFF・件数・遡り範囲は設定のアルゴリズム項目から変更できます。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (activeFeedTuning != null) {
                        Text(
                            "現在の調整: " + activeFeedTuning.describeJa(
                                System.currentTimeMillis(),
                            ).joinToString(" / "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(onClick = { viewModel.clearFeedTuning() }) {
                            Text("調整を解除")
                        }
                    }
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { feedModelMenuExpanded = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                selectedFeedPromptModel?.let { m ->
                                    val prov = providerById[m.providerId]?.displayName ?: m.providerId
                                    "${m.displayName} ($prov)"
                                } ?: if (feedPromptModels.isEmpty()) {
                                    "利用可能なテキストモデルがありません"
                                } else {
                                    "プロンプト調整で使うモデルを選択"
                                },
                            )
                        }
                        DropdownMenu(
                            expanded = feedModelMenuExpanded,
                            onDismissRequest = { feedModelMenuExpanded = false },
                        ) {
                            feedPromptModels.forEach { model ->
                                val prov = providerById[model.providerId]?.displayName
                                    ?: model.providerId
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(model.displayName)
                                            Text(
                                                "$prov / ${model.modelId}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    onClick = {
                                        viewModel.selectFeedPromptModel(model.id)
                                        feedModelMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (topics.isNotEmpty()) {
                Text("学習済み興味プロファイル (Top 15)", style = MaterialTheme.typography.titleSmall)
                Text(
                    "正の証拠と負の証拠は分けて記録されます。「カテゴリ × トピック」は複合キーです。興味なし記録: ${notInterested.size}件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                topics.sortedByDescending { it.positiveScore + it.negativeScore }
                    .take(15).forEach { t ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                PersonalizationProfile.displayLabel(t.topic),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "+${"%.2f".format(t.positiveScore)} / -${"%.2f".format(t.negativeScore)} (${t.interactionCount}回)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                HorizontalDivider()
            }

            Text("アルゴリズム重み履歴・ロールバック (${versions.size})", style = MaterialTheme.typography.titleMedium)
            versions.forEach { ver ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Version ${ver.version} ${if (ver.isActive) "（有効）" else ""}", style = MaterialTheme.typography.titleSmall)
                            if (!ver.isActive) {
                                OutlinedButton(onClick = { viewModel.rollbackAlgorithmVersion(ver.version) }) {
                                    Text("この版に戻す")
                                }
                            }
                        }
                        Text(ver.rationale, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}
