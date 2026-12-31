package com.solis.sns.domain.analytics

import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max

/** Current budget-limit state for one provider, in its active budget window. */
data class ProviderLimitStatus(
    val providerId: String,
    val providerName: String,
    val isEnabled: Boolean,
    val usedTokens: Long,
    val tokenLimit: Long?,
    val usedCostUsd: Double,
    val costLimitUsd: Double?,
    val pausedUntilEpochMs: Long?,
    val circuitBrokenReason: String?,
) {
    val remainingTokens: Long? get() = tokenLimit?.let { max(0L, it - usedTokens) }
    val remainingCostUsd: Double? get() = costLimitUsd?.let { max(0.0, it - usedCostUsd) }
    val isBudgetPaused: Boolean get() = pausedUntilEpochMs != null
}

/**
 * Snapshot of every user-configured API limit: today's call counts against
 * the daily caps and each provider's usage against its token / cost limits,
 * including budget-cooldown pauses. Derived only from the on-device usage
 * log and provider rows, mirroring ApiQuotaManager counting rules
 * (successful calls for daily caps; all settled usage in the provider's
 * budget window for token / cost totals).
 */
data class ApiLimitStatus(
    val todayDateKey: String,
    val todayCalls: Int,
    /** 0 means unlimited. Excludes settings-assistant calls when separated. */
    val dailyCallLimit: Int,
    val settingsChatBudgetSeparated: Boolean,
    val settingsChatTodayCalls: Int,
    val settingsChatDailyCallLimit: Int,
    val providers: List<ProviderLimitStatus>,
) {
    val remainingTodayCalls: Int?
        get() = if (dailyCallLimit > 0) max(0, dailyCallLimit - todayCalls) else null
    val remainingSettingsChatCalls: Int
        get() = max(0, settingsChatDailyCallLimit - settingsChatTodayCalls)
    val pausedProviders: List<ProviderLimitStatus> get() = providers.filter { it.isBudgetPaused }
}

object ApiLimitStatusBuilder {
    const val SETTINGS_CHAT_PURPOSE = "SETTINGS_CHAT"

    fun build(
        logs: List<ApiUsageLogEntity>,
        providers: List<LlmProviderEntity>,
        todayDateKey: String,
        nowEpochMs: Long,
        dailyCallLimit: Int,
        settingsChatBudgetSeparated: Boolean,
        settingsChatDailyCallLimit: Int,
    ): ApiLimitStatus {
        val todaySuccessful = logs.filter { it.dateKey == todayDateKey && it.success }
        val settingsChatTodayCalls = todaySuccessful.count { it.purpose == SETTINGS_CHAT_PURPOSE }
        val todayCalls = if (settingsChatBudgetSeparated) {
            todaySuccessful.count { it.purpose != SETTINGS_CHAT_PURPOSE }
        } else {
            todaySuccessful.size
        }
        return ApiLimitStatus(
            todayDateKey = todayDateKey,
            todayCalls = todayCalls,
            dailyCallLimit = dailyCallLimit,
            settingsChatBudgetSeparated = settingsChatBudgetSeparated,
            settingsChatTodayCalls = settingsChatTodayCalls,
            settingsChatDailyCallLimit = settingsChatDailyCallLimit,
            providers = providers.map { provider ->
                val windowLogs = logs.filter {
                    it.providerId == provider.id && it.createdAt >= provider.budgetWindowStartEpochMs
                }
                ProviderLimitStatus(
                    providerId = provider.id,
                    providerName = provider.displayName,
                    isEnabled = provider.isEnabled,
                    usedTokens = windowLogs.sumOf { it.promptTokens + it.completionTokens },
                    tokenLimit = provider.tokenLimit?.takeIf { it > 0L },
                    usedCostUsd = windowLogs.sumOf { it.costUsd },
                    costLimitUsd = provider.costLimitUsd?.takeIf { it > 0.0 },
                    pausedUntilEpochMs = provider.budgetPausedUntilEpochMs?.takeIf { it > nowEpochMs },
                    circuitBrokenReason = provider.circuitBrokenReason,
                )
            },
        )
    }

    /** Human-readable limit lines shared by the analytics screen and the assistant summary. */
    fun summaryLines(
        status: ApiLimitStatus,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): List<String> {
        val lines = mutableListOf<String>()
        lines += if (status.dailyCallLimit > 0) {
            val scope = if (status.settingsChatBudgetSeparated) "（設定アシスタント除く）" else ""
            "今日 ${status.todayCalls}/${status.dailyCallLimit}回$scope（残り${status.remainingTodayCalls}回）"
        } else {
            "今日 ${status.todayCalls}回（全体上限なし）"
        }
        if (status.settingsChatBudgetSeparated) {
            lines += "設定アシスタント専用: 今日 " +
                "${status.settingsChatTodayCalls}/${status.settingsChatDailyCallLimit}回" +
                "（残り${status.remainingSettingsChatCalls}回）"
        }
        if (status.providers.isEmpty()) {
            lines += "プロバイダー未登録"
        }
        status.providers.forEach { lines += providerLine(it, timeZone) }
        return lines
    }

    fun providerLine(
        provider: ProviderLimitStatus,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val tokenPart = provider.tokenLimit?.let { limit ->
            "${formatCount(provider.usedTokens)}/${formatCount(limit)} tokens" +
                "（残り${formatCount(provider.remainingTokens ?: 0L)}）"
        } ?: "${formatCount(provider.usedTokens)} tokens（上限なし）"
        val costPart = provider.costLimitUsd?.let { limit ->
            "${formatUsd(provider.usedCostUsd)}/${formatUsd(limit)}" +
                "（残り${formatUsd(provider.remainingCostUsd ?: 0.0)}）"
        } ?: "${formatUsd(provider.usedCostUsd)}（上限なし）"
        val statePart = when {
            provider.pausedUntilEpochMs != null ->
                "予算停止中（再開 ${formatEpochMs(provider.pausedUntilEpochMs, timeZone)}）"
            !provider.circuitBrokenReason.isNullOrBlank() -> "保護停止中"
            !provider.isEnabled -> "無効"
            else -> "停止なし"
        }
        return "${provider.providerName}: $tokenPart / $costPart / $statePart"
    }

    fun formatEpochMs(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.JAPAN)
            .apply { this.timeZone = timeZone }
            .format(Date(epochMs))

    private fun formatCount(value: Long): String =
        NumberFormat.getNumberInstance(Locale.US).format(value)

    private fun formatUsd(value: Double): String = "$" + "%.4f".format(Locale.US, value)
}
