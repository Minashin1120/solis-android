package com.solis.sns.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.solis.sns.domain.analytics.ApiLimitStatus
import com.solis.sns.domain.analytics.ApiLimitStatusBuilder
import com.solis.sns.domain.analytics.ApiLimitStatusPresentation
import com.solis.sns.domain.analytics.LimitUsageLevel
import com.solis.sns.domain.analytics.ProviderLimitState
import com.solis.sns.domain.analytics.ProviderLimitStatus
import com.solis.sns.ui.theme.LocalSolisSemanticColors
import com.solis.sns.ui.theme.LocalSolisUiTokens
import java.text.NumberFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Shared, structured limit-status UI used by both the API cost analytics screen
 * and the LLM provider screen. All numbers come from the existing
 * [ApiLimitStatus] / [ProviderLimitStatus] fields; counting rules are unchanged.
 */
@Composable
fun ApiLimitStatusCard(
    status: ApiLimitStatus,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    showProviderDetails: Boolean = true,
    title: String = "今日の上限とプロバイダー予算",
    timeZone: TimeZone = TimeZone.getDefault(),
) {
    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    Card(
        shape = RoundedCornerShape(uiTokens.sectionCardCornerRadius),
        colors = CardDefaults.cardColors(
            containerColor = if (uiTokens.refresh) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
        border = if (uiTokens.refresh) BorderStroke(1.dp, semantic.cardBorder) else null,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 12.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )

            val scopeSuffix = if (status.settingsChatBudgetSeparated) "（設定アシスタント除く）" else ""
            DailyCallLimitRow(
                label = "全体$scopeSuffix",
                used = status.todayCalls,
                limit = status.dailyCallLimit.takeIf { it > 0 },
                remaining = status.remainingTodayCalls,
                ratio = ApiLimitStatusPresentation.dailyCallRatio(status),
                barDescription = "今日の全体コール上限",
                compact = compact,
            )
            if (status.settingsChatBudgetSeparated) {
                val assistantLimit = status.settingsChatDailyCallLimit.takeIf { it > 0 }
                DailyCallLimitRow(
                    label = "設定アシスタント専用",
                    used = status.settingsChatTodayCalls,
                    limit = assistantLimit,
                    remaining = if (assistantLimit != null) status.remainingSettingsChatCalls else null,
                    ratio = ApiLimitStatusPresentation.settingsChatRatio(status),
                    barDescription = "設定アシスタントの日次コール上限",
                    compact = compact,
                )
            }

            if (showProviderDetails) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (status.providers.isEmpty()) {
                    Text(
                        text = "登録済みプロバイダーはありません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    status.providers.forEachIndexed { index, provider ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        ProviderLimitStatusBlock(
                            provider = provider,
                            compact = compact,
                            timeZone = timeZone,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyCallLimitRow(
    label: String,
    used: Int,
    limit: Int?,
    remaining: Int?,
    ratio: Double?,
    barDescription: String,
    compact: Boolean,
) {
    val usedText = "${formatCount(used.toLong())}回"
    UsageMeterRow(
        label = label,
        usedText = usedText,
        limitText = limit?.let { "${formatCount(it.toLong())}回" },
        remainingText = remaining?.let { "${formatCount(it.toLong())}回" },
        ratio = ratio,
        barDescription = barDescription,
        compact = compact,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProviderLimitStatusBlock(
    provider: ProviderLimitStatus,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    showName: Boolean = true,
    timeZone: TimeZone = TimeZone.getDefault(),
) {
    val state = ApiLimitStatusPresentation.providerState(provider)
    val budgetPaused = state == ProviderLimitState.BUDGET_PAUSED
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showName) {
                Text(
                    text = provider.providerName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ProviderStateChip(
                state = state,
                pausedUntilEpochMs = provider.pausedUntilEpochMs,
                timeZone = timeZone,
            )
        }

        val tokenRatio = ApiLimitStatusPresentation.tokenRatio(provider)
        UsageMeterRow(
            label = "トークン",
            usedText = "${formatCount(provider.usedTokens)} tokens",
            limitText = provider.tokenLimit?.let { "${formatCount(it)} tokens" },
            remainingText = provider.remainingTokens?.let { "${formatCount(it)} tokens" },
            ratio = tokenRatio,
            barDescription = "${provider.providerName} のトークン使用量",
            compact = compact,
            forceError = budgetPaused,
        )

        val costRatio = ApiLimitStatusPresentation.costRatio(provider)
        UsageMeterRow(
            label = "金額",
            usedText = formatLimitUsd(provider.usedCostUsd),
            limitText = provider.costLimitUsd?.let { formatLimitUsd(it) },
            remainingText = provider.remainingCostUsd?.let { formatLimitUsd(it) },
            ratio = costRatio,
            barDescription = "${provider.providerName} の金額使用量",
            compact = compact,
            forceError = budgetPaused,
        )
    }
}

@Composable
private fun ProviderStateChip(
    state: ProviderLimitState,
    pausedUntilEpochMs: Long?,
    timeZone: TimeZone,
) {
    val text = when (state) {
        ProviderLimitState.ACTIVE -> "停止なし"
        ProviderLimitState.BUDGET_PAUSED -> pausedUntilEpochMs?.let {
            "予算停止中（再開 ${ApiLimitStatusBuilder.formatEpochMs(it, timeZone)}）"
        } ?: "予算停止中"
        ProviderLimitState.SAFETY_PAUSED -> "保護停止中"
        ProviderLimitState.DISABLED -> "無効"
    }
    val containerColor: Color
    val contentColor: Color
    when (state) {
        ProviderLimitState.ACTIVE -> {
            containerColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f)
            contentColor = MaterialTheme.colorScheme.tertiary
        }
        ProviderLimitState.BUDGET_PAUSED,
        ProviderLimitState.SAFETY_PAUSED,
        -> {
            containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
            contentColor = MaterialTheme.colorScheme.error
        }
        ProviderLimitState.DISABLED -> {
            containerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
    }
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun UsageMeterRow(
    label: String,
    usedText: String,
    limitText: String?,
    remainingText: String?,
    ratio: Double?,
    barDescription: String,
    compact: Boolean,
    forceError: Boolean = false,
) {
    val baseLevel = ApiLimitStatusPresentation.usageLevel(ratio)
    val level = if (forceError && ratio != null) LimitUsageLevel.ERROR else baseLevel
    val percent = ApiLimitStatusPresentation.usagePercent(ratio)
    val overLimit = ratio != null && ratio > 1.0
    val detailText = if (limitText == null) {
        "使用 $usedText"
    } else {
        buildString {
            append("使用 $usedText / $limitText")
            append("・残り ${remainingText ?: "-"}")
            if (overLimit) append("（上限超過）")
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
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
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (percent != null) "${percent}%" else "上限なし",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = if (percent != null) usageTextColor(level) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = detailText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (limitText != null && ratio != null && percent != null) {
            val description = buildString {
                append(barDescription)
                append(" 使用率 ${percent}%、")
                append("使用 $usedText / $limitText、")
                append("残り ${remainingText ?: "-"}")
                if (overLimit) append("、上限超過")
            }
            LimitProgressBar(
                fraction = ApiLimitStatusPresentation.barFraction(ratio),
                color = usageBarColor(level),
                contentDescription = description,
                compact = compact,
            )
        }
    }
}

@Composable
private fun LimitProgressBar(
    fraction: Float,
    color: Color,
    contentDescription: String,
    compact: Boolean,
) {
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val barHeight = if (compact) 8.dp else 10.dp
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(barHeight)
            .semantics {
                this.contentDescription = contentDescription
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.height / 2f
            drawRoundRect(
                color = trackColor,
                cornerRadius = CornerRadius(radius, radius),
            )
            val width = size.width * fraction.coerceIn(0f, 1f)
            if (width > 0f) {
                drawRoundRect(
                    color = color,
                    size = Size(width, size.height),
                    cornerRadius = CornerRadius(radius, radius),
                )
            }
        }
    }
}

@Composable
private fun usageBarColor(level: LimitUsageLevel): Color = when (level) {
    LimitUsageLevel.WARNING -> LocalSolisSemanticColors.current.warning
    LimitUsageLevel.ERROR -> MaterialTheme.colorScheme.error
    LimitUsageLevel.NORMAL,
    LimitUsageLevel.UNLIMITED,
    -> MaterialTheme.colorScheme.tertiary
}

@Composable
private fun usageTextColor(level: LimitUsageLevel): Color = when (level) {
    LimitUsageLevel.WARNING -> LocalSolisSemanticColors.current.warning
    LimitUsageLevel.ERROR -> MaterialTheme.colorScheme.error
    LimitUsageLevel.NORMAL,
    LimitUsageLevel.UNLIMITED,
    -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun formatCount(value: Long): String =
    NumberFormat.getNumberInstance(Locale.US).format(value)

private fun formatLimitUsd(value: Double): String = "$" + "%.4f".format(Locale.US, value)
