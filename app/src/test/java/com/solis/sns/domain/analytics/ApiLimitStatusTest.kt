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
            logs = emptyList(),
            providers = listOf(provider(pausedUntil = 1_600_000_000_000L)),
            todayDateKey = "2027-01-01",
            nowEpochMs = 1_700_000_000_000L,
            dailyCallLimit = 0,
            settingsChatBudgetSeparated = false,
            settingsChatDailyCallLimit = 30,
        )
        assertNull(status.remainingTodayCalls)
        assertNull(status.providers.single().pausedUntilEpochMs)
        val lines = ApiLimitStatusBuilder.summaryLines(status)
        assertTrue(lines.first().contains("全体上限なし"))
        assertTrue(lines.any { it.contains("停止なし") })
    }

    @Test
    fun `assistant summary includes limit status even without usage logs`() {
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
        assertTrue(text.contains("予算停止中"))
    }
}
