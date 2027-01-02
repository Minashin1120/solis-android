package com.solis.sns.domain.analytics

import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class ApiLimitStatusTest {

    private fun provider(
        id: String = "p1",
        pausedUntil: Long? = null,
        windowStart: Long = 1_000L,
    ) = LlmProviderEntity(
        id = id,
        providerType = "OPENAI",
        displayName = "Provider $id",
        baseUrl = "https://example.invalid",
        encryptedApiKey = "encrypted",
        tokenLimit = 10_000L,
        costLimitUsd = 1.0,
        budgetPausedUntilEpochMs = pausedUntil,
        budgetWindowStartEpochMs = windowStart,
        createdAt = 0L,
    )

    private fun log(
        id: String,
        providerId: String = "p1",
        purpose: String = "POST_GENERATION_GENERAL",
        success: Boolean = true,
        createdAt: Long = 2_000L,
        dateKey: String = "2027-01-01",
    ) = ApiUsageLogEntity(
        id = id,
        dateKey = dateKey,
        providerId = providerId,
        modelId = "m",
        purpose = purpose,
        promptTokens = 100L,
        completionTokens = 50L,
        costUsd = 0.25,
        success = success,
        createdAt = createdAt,
    )

    @Test
    fun `builds daily and provider limit state with pause`() {
        val status = ApiLimitStatusBuilder.build(
            logs = listOf(
                log("1"),
                log("2", purpose = "SETTINGS_CHAT"),
                log("3", success = false),
                log("4", createdAt = 500L, dateKey = "2026-12-31"),
                log("5", dateKey = "2026-12-31"),
            ),
            providers = listOf(provider(pausedUntil = 1_800_000_000_000L)),
            todayDateKey = "2027-01-01",
            nowEpochMs = 1_700_000_000_000L,
            dailyCallLimit = 120,
            settingsChatBudgetSeparated = true,
            settingsChatDailyCallLimit = 30,
        )

        // Daily cap counts successful calls and excludes the separated assistant.
        assertEquals(1, status.todayCalls)
        assertEquals(119, status.remainingTodayCalls)
        assertEquals(1, status.settingsChatTodayCalls)
        assertEquals(29, status.remainingSettingsChatCalls)

        // Provider window excludes the pre-window row but includes failures,
        // matching ApiQuotaManager token/cost sums.
        val provider = status.providers.single()
        assertEquals(600L, provider.usedTokens)
        assertEquals(9_400L, provider.remainingTokens)
        assertEquals(1.0, provider.usedCostUsd, 0.000001)
        assertEquals(0.0, provider.remainingCostUsd!!, 0.000001)
        assertEquals(1_800_000_000_000L, provider.pausedUntilEpochMs)
        assertEquals(1, status.pausedProviders.size)

        val lines = ApiLimitStatusBuilder.summaryLines(status, TimeZone.getTimeZone("Asia/Tokyo"))
        assertTrue(lines.any { it.contains("今日 1/120回") && it.contains("残り119回") })
        assertTrue(lines.any { it.contains("設定アシスタント専用: 今日 1/30回") })
        assertTrue(lines.any { it.contains("600/10,000 tokens") && it.contains("予算停止中（再開 ") })
    }

    @Test
    fun `expired pause and unlimited daily cap are not reported as limits`() {
        val status = ApiLimitStatusBuilder.build(
            logs = listOf(
                log("1"),
                log("2"),
                log("3"),
                log("4"),
            ),
            providers = listOf(provider(pausedUntil = 1_600_000_000_000L)),
            todayDateKey = "2027-01-01",
            nowEpochMs = 1_700_000_000_000L,
            dailyCallLimit = 0,
            settingsChatBudgetSeparated = false,
            settingsChatDailyCallLimit = 30,
        )
        assertNull(status.remainingTodayCalls)
        val p = status.providers.single()
        assertNull(p.pausedUntilEpochMs)
        // Expired pause resets the provider window to 0 usage instead of
        // showing stale 100%+ usage from the ended cooldown.
        assertEquals(0L, p.usedTokens)
        assertEquals(0.0, p.usedCostUsd, 0.000001)
        val lines = ApiLimitStatusBuilder.summaryLines(status)
        assertTrue(lines.first().contains("全体上限なし"))
        assertTrue(lines.any { it.contains("停止なし") })
    }

    @Test
    fun `stale pause below limit is not reported as budget paused`() {
        // Older builds paused when an estimate would cross the limit, e.g.
        // at 84% or 99% used. With no settled usage at the limit, the pause
        // is stale and must not be reported (self-heal clears it in the DB).
        val status = ApiLimitStatusBuilder.build(
            logs = emptyList(),
            providers = listOf(provider(pausedUntil = 1_800_000_000_000L)),
            todayDateKey = "2027-01-01",
            nowEpochMs = 1_700_000_000_000L,
            dailyCallLimit = 120,
            settingsChatBudgetSeparated = false,
            settingsChatDailyCallLimit = 30,
        )
        val text = ApiUsageAnalytics.summaryTextForAssistant(
            result = ApiUsageAnalytics.aggregate(emptyList()),
            todayDateKey = "2027-01-01",
            limitStatus = status,
        )
        assertTrue(text.contains("制限状態"))
        assertTrue(text.contains("今日 0/120回"))
        assertTrue(text.contains("停止なし"))
        assertNull(status.providers.single().pausedUntilEpochMs)
    }

    @Test
    fun `usage ratio helpers handle unlimited zero over-limit and rounding`() {
        assertNull(ApiLimitStatusPresentation.ratioOf(10L, null))
        assertNull(ApiLimitStatusPresentation.ratioOf(10L, 0L))
        assertNull(ApiLimitStatusPresentation.ratioOf(10L, -5L))
        assertEquals(0.5, ApiLimitStatusPresentation.ratioOf(50L, 100L)!!, 0.000001)
        assertNull(ApiLimitStatusPresentation.ratioOf(0.1, null))
        assertNull(ApiLimitStatusPresentation.ratioOf(0.1, 0.0))
        assertEquals(0.25, ApiLimitStatusPresentation.ratioOf(0.25, 1.0)!!, 0.000001)

        assertNull(ApiLimitStatusPresentation.usagePercent(null))
        assertEquals(33, ApiLimitStatusPresentation.usagePercent(1.0 / 3.0))
        assertEquals(67, ApiLimitStatusPresentation.usagePercent(2.0 / 3.0))

        // Over-limit usage keeps its real percentage; only the bar fraction clamps.
        val over = ApiLimitStatusPresentation.ratioOf(150L, 100L)!!
        assertEquals(1.5, over, 0.000001)
        assertEquals(150, ApiLimitStatusPresentation.usagePercent(over))
        assertEquals(1f, ApiLimitStatusPresentation.barFraction(over), 0f)
        assertEquals(0f, ApiLimitStatusPresentation.barFraction(null), 0f)
        assertEquals(0.8f, ApiLimitStatusPresentation.barFraction(0.8), 0.000001f)
    }

    @Test
    fun `usage level classifies warning at 80 percent and error at 100 percent`() {
        assertEquals(LimitUsageLevel.UNLIMITED, ApiLimitStatusPresentation.usageLevel(null))
        assertEquals(LimitUsageLevel.NORMAL, ApiLimitStatusPresentation.usageLevel(0.79))
        assertEquals(LimitUsageLevel.WARNING, ApiLimitStatusPresentation.usageLevel(0.8))
        assertEquals(LimitUsageLevel.WARNING, ApiLimitStatusPresentation.usageLevel(0.99))
        assertEquals(LimitUsageLevel.ERROR, ApiLimitStatusPresentation.usageLevel(1.0))
        assertEquals(LimitUsageLevel.ERROR, ApiLimitStatusPresentation.usageLevel(1.5))
    }

    @Test
    fun `provider state priority and ratio helpers use existing fields`() {
        fun status(
            enabled: Boolean = true,
            pausedUntil: Long? = null,
            reason: String? = null,
            usedTokens: Long = 50L,
            tokenLimit: Long? = 100L,
            usedCost: Double = 0.25,
            costLimit: Double? = 1.0,
        ) = ProviderLimitStatus(
            providerId = "p1",
            providerName = "Provider p1",
            isEnabled = enabled,
            usedTokens = usedTokens,
            tokenLimit = tokenLimit,
            usedCostUsd = usedCost,
            costLimitUsd = costLimit,
            pausedUntilEpochMs = pausedUntil,
            circuitBrokenReason = reason,
        )

        assertEquals(
            ProviderLimitState.BUDGET_PAUSED,
            ApiLimitStatusPresentation.providerState(
                status(enabled = false, pausedUntil = 1L, reason = "401"),
            ),
        )
        assertEquals(
            ProviderLimitState.SAFETY_PAUSED,
            ApiLimitStatusPresentation.providerState(status(enabled = false, reason = "401")),
        )
        assertEquals(
            ProviderLimitState.DISABLED,
            ApiLimitStatusPresentation.providerState(status(enabled = false)),
        )
        assertEquals(
            ProviderLimitState.ACTIVE,
            ApiLimitStatusPresentation.providerState(status(reason = "  ")),
        )

        val provider = status(usedTokens = 150L, tokenLimit = 100L, usedCost = 1.5, costLimit = 1.0)
        assertEquals(1.5, ApiLimitStatusPresentation.tokenRatio(provider)!!, 0.000001)
        assertEquals(1.5, ApiLimitStatusPresentation.costRatio(provider)!!, 0.000001)
        assertNull(ApiLimitStatusPresentation.tokenRatio(status(tokenLimit = null)))
        assertNull(ApiLimitStatusPresentation.costRatio(status(costLimit = 0.0)))

        val built = ApiLimitStatusBuilder.build(
            logs = listOf(log("1"), log("2", purpose = "SETTINGS_CHAT")),
            providers = emptyList(),
            todayDateKey = "2027-01-01",
            nowEpochMs = 1_700_000_000_000L,
            dailyCallLimit = 4,
            settingsChatBudgetSeparated = true,
            settingsChatDailyCallLimit = 2,
        )
        // today excludes the separated assistant call: 1 of 4.
        assertEquals(0.25, ApiLimitStatusPresentation.dailyCallRatio(built)!!, 0.000001)
        // assistant: 1 of 2.
        assertEquals(0.5, ApiLimitStatusPresentation.settingsChatRatio(built)!!, 0.000001)

        val unlimited = ApiLimitStatusBuilder.build(
            logs = emptyList(),
            providers = emptyList(),
            todayDateKey = "2027-01-01",
            nowEpochMs = 1_700_000_000_000L,
            dailyCallLimit = 0,
            settingsChatBudgetSeparated = false,
            settingsChatDailyCallLimit = 0,
        )
        assertNull(ApiLimitStatusPresentation.dailyCallRatio(unlimited))
    }
}
