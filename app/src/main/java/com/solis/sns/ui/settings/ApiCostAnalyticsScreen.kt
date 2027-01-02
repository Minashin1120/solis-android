package com.solis.sns.ui.settings

import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.solis.sns.domain.analytics.ApiUsageAnalytics
import com.solis.sns.domain.analytics.ApiUsageBucket
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisUiTokens
import java.text.NumberFormat
import java.util.Locale

/**
 * API cost analytics: estimated cost and token usage by provider, model,
 * purpose, and day, from the on-device usage log. Costs are estimates
 * (provider-reported exact cost when available, otherwise the configured
 * per-model price table), not billing statements. Cache / reasoning token
 * breakdowns and provider name snapshots exist only for calls recorded
 * after they were added; older rows cannot be reconstructed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiCostAnalyticsScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    // Opening this screen self-heals any provider locked below 100%.
    LaunchedEffect(Unit) { viewModel.healStaleBudgetPauses() }
    val logs by viewModel.apiUsageLogs.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val limitStatus = remember(logs, providers, settings) {
        viewModel.currentApiLimitStatus(logs, providers, settings)
    }
    val result = remember(logs, providers) {
        ApiUsageAnalytics.aggregate(
            logs = logs,
            providerNames = providers.associate { it.id to it.displayName },
        )
    }

    val uiTokens = LocalSolisUiTokens.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("API費用アナリティクス", fontWeight = uiTokens.topBarTitleWeight) },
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionTitle("制限状態")
            ApiLimitStatusCard(
                status = limitStatus,
                title = "今日の上限とプロバイダー予算",
            )
            if (limitStatus.pausedProviders.isNotEmpty()) {
                Text(
                    text = "予算上限により停止中のプロバイダーがあります。再開時刻は上の制限状態に表示されています。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (result.totalCalls == 0) {
                Text(
                    text = "API利用記録がまだありません。AI住民の生成や設定アシスタントを使うと、ここに費用とトークンの内訳が表示されます。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }

            Text(
                text = "記録期間 ${result.firstDateKey} 〜 ${result.lastDateKey}。" +
                    "費用は端末内記録に基づく推定で、プロバイダの請求額そのものではありません。" +
                    "キャッシュ・推論トークンの内訳とプロバイダ名は記録開始以降の分のみで、過去分は遡って復元できません。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SummaryCard(
                title = "合計（推定）",
                lines = listOf(
                    "推定費用" to formatUsd(result.totalCostUsd),
                    "コール数" to "${result.totalCalls}回（成功${result.successCalls}・失敗${result.failedCalls}・安全ブロック${result.safetyBlockedCalls}）",
                    "トークン合計" to formatTokens(result.totalTokens),
                ),
            )

            SectionTitle("日別推移（推定費用・直近${result.byDay.size}日）")
            DailyCostChart(days = result.byDay)
            result.byDay.takeLast(7).reversed().forEach { day ->
                BucketRow(day, showTokens = true)
            }

            SectionTitle("トークン内訳")
            TokenBreakdown(
                prompt = result.promptTokens,
                completion = result.completionTokens,
                cached = result.cachedPromptTokens,
                cacheWrite = result.cacheWritePromptTokens,
                reasoning = result.reasoningTokens,
            )

            SectionTitle("プロバイダ別")
            result.byProvider.forEach { BucketBar(it, result.byProvider.maxOf { b -> b.costUsd }) }

            SectionTitle("モデル別")
            result.byModel.take(15).forEach { BucketBar(it, result.byModel.maxOf { b -> b.costUsd }) }
            if (result.byModel.size > 15) {
                Text(
                    text = "ほか${result.byModel.size - 15}モデルは省略しています。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionTitle("用途別")
            result.byPurpose.forEach { BucketBar(it, result.byPurpose.maxOf { b -> b.costUsd }) }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Column {
        HorizontalDivider()
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun SummaryCard(title: String, lines: List<Pair<String, String>>) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            lines.forEach { (label, value) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (label.isNotEmpty()) {
                        Text(text = label, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** Vertical bar chart of daily estimated cost, drawn with Canvas (no chart library). */
@Composable
private fun DailyCostChart(days: List<ApiUsageBucket>) {
    if (days.isEmpty()) return
    val barColor = MaterialTheme.colorScheme.primary
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val maxCost = days.maxOf { it.costUsd }.coerceAtLeast(0.000001)
    Column {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp),
        ) {
            val slot = size.width / days.size
            val barWidth = (slot * 0.62f).coerceAtLeast(2f)
            drawLine(
                color = axisColor,
                start = Offset(0f, size.height - 1f),
                end = Offset(size.width, size.height - 1f),
                strokeWidth = 1f,
            )
            days.forEachIndexed { index, day ->
                val fraction = (day.costUsd / maxCost).toFloat().coerceIn(0f, 1f)
                val barHeight = (size.height - 8f) * fraction
                if (barHeight > 0f) {
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(
                            x = index * slot + (slot - barWidth) / 2f,
                            y = size.height - barHeight,
                        ),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(3f, 3f),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = days.first().key,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "最大 ${formatUsd(maxCost)}/日",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = days.last().key,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TokenBreakdown(
    prompt: Long,
    completion: Long,
    cached: Long,
    cacheWrite: Long,
    reasoning: Long,
) {
    val rows = listOf(
        "入力" to prompt,
        "出力" to completion,
        "キャッシュ読取（入力の内数）" to cached,
        "キャッシュ書込" to cacheWrite,
        "推論（出力の内数として報告される場合あり）" to reasoning,
    )
    val max = rows.maxOf { it.second }.coerceAtLeast(1L)
    rows.forEach { (label, value) ->
        HorizontalBarRow(
            label = label,
            valueText = formatTokens(value),
            fraction = value.toFloat() / max.toFloat(),
        )
    }
}

@Composable
private fun BucketBar(bucket: ApiUsageBucket, maxCost: Double) {
    HorizontalBarRow(
        label = bucket.label,
        valueText = "${formatUsd(bucket.costUsd)} / ${bucket.calls}回 / ${formatTokens(bucket.totalTokens)}",
        fraction = if (maxCost > 0.0) (bucket.costUsd / maxCost).toFloat() else 0f,
    )
}

@Composable
private fun BucketRow(bucket: ApiUsageBucket, showTokens: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = bucket.label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = buildString {
                append(formatUsd(bucket.costUsd))
                append(" / ${bucket.calls}回")
                if (showTokens) append(" / ${formatTokens(bucket.totalTokens)}")
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun HorizontalBarRow(label: String, valueText: String, fraction: Float) {
    val barColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRoundRect(
                    color = trackColor,
                    cornerRadius = CornerRadius(5f, 5f),
                )
                val width = size.width * fraction.coerceIn(0f, 1f)
                if (width > 0f) {
                    drawRoundRect(
                        color = barColor,
                        size = Size(width, size.height),
                        cornerRadius = CornerRadius(5f, 5f),
                    )
                }
            }
        }
    }
}

private fun formatUsd(value: Double): String = "$" + "%.4f".format(value)

private fun formatTokens(value: Long): String =
    NumberFormat.getNumberInstance(Locale.US).format(value) + " tokens"
