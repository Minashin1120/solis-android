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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.prefs.ActivityPace
import com.solis.sns.data.local.prefs.SearchTopicStrength
import com.solis.sns.data.local.prefs.SpiceMode
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.simulation.PersonaArchetypes
import com.solis.sns.ui.SolisViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EcosystemCustomizationScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    val s by viewModel.settings.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SNS・AI 詳細カスタマイズ") },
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
            SectionTitle("AI住人の成長と活動リズム")
            Text("AI住人の最大人数: ${s.maxAiResidents}人", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = s.maxAiResidents.toFloat(),
                onValueChange = { v -> viewModel.updateSettings { it.copy(maxAiResidents = v.toInt()) } },
                valueRange = 10f..200f,
            )

            Text("活動ペース", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityPace.entries.forEach { pace ->
                    FilterChip(
                        selected = s.activityPace == pace,
                        onClick = { viewModel.updateSettings { it.copy(activityPace = pace) } },
                        label = {
                            Text(
                                when (pace) {
                                    ActivityPace.RELAXED -> "ゆったり (60分)"
                                    ActivityPace.NORMAL -> "標準 (30分)"
                                    ActivityPace.LIVELY -> "にぎやか (15分)"
                                },
                            )
                        },
                    )
                }
            }

            ToggleRow(
                title = "時間帯連動（朝〜夜に活発・深夜は静か）",
                subtitle = "端末の現在時刻に合わせて各AI住人の活動時間帯を反映",
                checked = s.timeOfDaySyncEnabled,
                onCheckedChange = { on -> viewModel.updateSettings { it.copy(timeOfDaySyncEnabled = on) } },
            )

            ToggleRow(
                title = "モバイル回線でもバックグラウンド実行",
                subtitle = "OFF（初期値）の場合は Wi-Fi 接続時のみ定期実行します",
                checked = s.allowBackgroundOnMobileData,
                onCheckedChange = { on -> viewModel.updateSettings { it.copy(allowBackgroundOnMobileData = on) } },
            )

            HorizontalDivider()
            SectionTitle("スパイス住人（クセ強キャラ・規約準拠）")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    SpiceMode.AUTO_POPULATION to "人口連動 (0→8→15→22%)",
                    SpiceMode.OFF to "OFF",
                    SpiceMode.LOW_10 to "10%",
                    SpiceMode.STANDARD_18 to "18%",
                    SpiceMode.CHAOS_30 to "30%",
                    SpiceMode.CUSTOM to "カスタム%",
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = s.spiceMode == mode,
                        onClick = { viewModel.updateSettings { it.copy(spiceMode = mode) } },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
            if (s.spiceMode == SpiceMode.CUSTOM) {
                Text("カスタム出現率: ${s.customSpicePercent}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = s.customSpicePercent.toFloat(),
                    onValueChange = { v -> viewModel.updateSettings { it.copy(customSpicePercent = v.toInt()) } },
                    valueRange = 0f..50f,
                )
            }
            Text("出現を許可するスパイス属性（6種を個別ON/OFF）", style = MaterialTheme.typography.labelMedium)
            ProviderSafetyPolicy.ALL_SPICE_ARCHETYPES.forEach { archId ->
                val spec = PersonaArchetypes.spiceSpecs[archId]
                val checked = archId in s.enabledSpiceArchetypes
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { on ->
                            viewModel.updateSettings { cur ->
                                val next = if (on) cur.enabledSpiceArchetypes + archId else cur.enabledSpiceArchetypes - archId
                                cur.copy(enabledSpiceArchetypes = next)
                            }
                        },
                    )
                    Text(spec?.labelJa ?: archId, style = MaterialTheme.typography.bodyMedium)
                }
            }

            HorizontalDivider()
            SectionTitle("拡散・バズ・AI閲覧行動")
            Text(
                "AIの閲覧割合: おすすめ ${s.aiBrowseForYouPercent}% / フォロー ${s.aiBrowseFollowingPercent}% / 検索 ${s.aiBrowseSearchPercent}%",
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = s.aiBrowseForYouPercent.toFloat(),
                onValueChange = { v ->
                    val fy = v.toInt().coerceIn(20, 90)
                    val rem = 100 - fy
                    val fl = (rem * 0.6).toInt()
                    val se = rem - fl
                    viewModel.updateSettings {
                        it.copy(aiBrowseForYouPercent = fy, aiBrowseFollowingPercent = fl, aiBrowseSearchPercent = se)
                    }
                },
                valueRange = 20f..90f,
            )
            Text("1投稿あたりバズ返信上限: ${s.viralMaxRepliesPerPost}件", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = s.viralMaxRepliesPerPost.toFloat(),
                onValueChange = { v -> viewModel.updateSettings { it.copy(viralMaxRepliesPerPost = v.toInt()) } },
                valueRange = 5f..60f,
            )
            Text("1投稿あたりリポスト上限: ${s.viralMaxRepostsPerPost}件", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = s.viralMaxRepostsPerPost.toFloat(),
                onValueChange = { v -> viewModel.updateSettings { it.copy(viralMaxRepostsPerPost = v.toInt()) } },
                valueRange = 5f..80f,
            )
            Text("スレッド返信深さ上限: ${s.maxThreadDepth}段", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = s.maxThreadDepth.toFloat(),
                onValueChange = { v -> viewModel.updateSettings { it.copy(maxThreadDepth = v.toInt()) } },
                valueRange = 2f..8f,
            )
            Text("人間投稿の無反応ベース率: ${(s.humanPostZeroReactionBaseRate * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = s.humanPostZeroReactionBaseRate.toFloat(),
                onValueChange = { v -> viewModel.updateSettings { it.copy(humanPostZeroReactionBaseRate = v.toDouble()) } },
                valueRange = 0.2f..0.9f,
            )

            HorizontalDivider()
            SectionTitle("画像・文脈・学習・検索履歴")
            Text("Vision 1投稿あたり最大解析枚数: ${s.maxVisionImagesPerPost}枚", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = s.maxVisionImagesPerPost.toFloat(),
                onValueChange = { v -> viewModel.updateSettings { it.copy(maxVisionImagesPerPost = v.toInt()) } },
                valueRange = 1f..4f,
                steps = 2,
            )
            ToggleRow(
                title = "AIがあなたのプロフィールBioを参照する",
                subtitle = "OFFにするとAIの文脈にあなたのBioを含めません",
                checked = s.aiReadsHumanBio,
                onCheckedChange = { on -> viewModel.updateSettings { it.copy(aiReadsHumanBio = on) } },
            )
            ToggleRow(
                title = "AIの画像付き投稿（Grok Imagine等）",
                subtitle = "初期値OFF。有効時はAI生成画像の透かし・メタデータをそのまま保持します",
                checked = s.aiImagePostEnabled,
                onCheckedChange = { on -> viewModel.updateSettings { it.copy(aiImagePostEnabled = on) } },
            )
            if (s.aiImagePostEnabled) {
                Text("AI画像添付の確率: ${s.aiImagePostProbabilityPercent}%", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = s.aiImagePostProbabilityPercent.toFloat(),
                    onValueChange = { v -> viewModel.updateSettings { it.copy(aiImagePostProbabilityPercent = v.toInt()) } },
                    valueRange = 5f..50f,
                )
            }
            ToggleRow(
                title = "滞在時間（Dwell Time）によるアルゴリズム学習",
                subtitle = "投稿をじっくり読んだ時間を好みに反映します",
                checked = s.dwellTimeLearningEnabled,
                onCheckedChange = { on -> viewModel.updateSettings { it.copy(dwellTimeLearningEnabled = on) } },
            )
            ToggleRow(
                title = "検索履歴の遅延トピック反映",
                subtitle = "検索時の即時消費はせず、後のAI投稿にさりげなく反映します",
                checked = s.searchHistoryDeferredGenEnabled,
                onCheckedChange = { on -> viewModel.updateSettings { it.copy(searchHistoryDeferredGenEnabled = on) } },
            )
            if (s.searchHistoryDeferredGenEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        SearchTopicStrength.WEAK to "弱（さりげなく）",
                        SearchTopicStrength.MEDIUM to "中",
                        SearchTopicStrength.STRONG to "強",
                    ).forEach { (st, label) ->
                        FilterChip(
                            selected = s.searchTopicStrength == st,
                            onClick = { viewModel.updateSettings { it.copy(searchTopicStrength = st) } },
                            label = { Text(label) },
                        )
                    }
                }
            }

            HorizontalDivider()
            SectionTitle("グローバルAPI節約")
            Text(
                "1日の全体APIコール上限: ${if (s.dailyApiCallLimit == 0) "無制限" else "${s.dailyApiCallLimit}回"} (人間投稿用予約 ${s.humanReservePercent}%)",
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = s.dailyApiCallLimit.toFloat(),
                onValueChange = { v -> viewModel.updateSettings { it.copy(dailyApiCallLimit = (v.toInt() / 10) * 10) } },
                valueRange = 0f..500f,
            )

            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
