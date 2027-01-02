package com.solis.sns.domain.analytics

import com.solis.sns.data.local.entity.ApiUsageLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiUsageAnalyticsTest {

    private fun log(
        id: String,
        dateKey: String,
        providerId: String,
        providerName: String,
        modelId: String,
        purpose: String,
        prompt: Long,
        completion: Long,
        cost: Double,
        success: Boolean = true,
        cached: Long = 0L,
        reasoning: Long = 0L,
        cacheWrite: Long = 0L,
        safetyBlocked: Boolean = false,
    ) = ApiUsageLogEntity(
        id = id,
        dateKey = dateKey,
        providerId = providerId,
        modelId = modelId,
        purpose = purpose,
        promptTokens = prompt,
        completionTokens = completion,
        costUsd = cost,
        success = success,
        safetyBlocked = safetyBlocked,
        createdAt = id.hashCode().toLong(),
        cachedPromptTokens = cached,
        cacheWritePromptTokens = cacheWrite,
        reasoningTokens = reasoning,
        providerName = providerName,
    )

    @Test
    fun `aggregates by provider model purpose and day`() {
        val logs = listOf(
            log("1", "2027-01-01", "p1", "Gemini", "gemini-3.5-flash-lite", "SETTINGS_CHAT", 100, 50, 0.01, cached = 40, reasoning = 10),
            log("2", "2027-01-01", "p1", "Gemini", "gemini-3.5-flash-lite", "POST_GENERATION_GENERAL", 200, 80, 0.02),
            log("3", "2027-01-02", "p2", "DeepSeek", "deepseek-flash", "POST_GENERATION_GENERAL", 300, 90, 0.03, success = false),
            log("4", "2027-01-02", "p2", "DeepSeek", "deepseek-flash", "PRE_PUBLISH_QUALITY_BLOCK:too short", 0, 0, 0.0, success = false),
        )
        val result = ApiUsageAnalytics.aggregate(logs)
        assertEquals(4, result.totalCalls)
        assertEquals(2, result.successCalls)
        assertEquals(600L, result.promptTokens)
        assertEquals(40L, result.cachedPromptTokens)
        assertEquals(10L, result.reasoningTokens)
        assertEquals(0.06, result.totalCostUsd, 0.000001)
        assertEquals("DeepSeek", result.byProvider.first().label)
        assertEquals(2, result.byDay.size)
        assertEquals("2027-01-01", result.firstDateKey)
        // Detailed block reasons collapse into one purpose bucket.
        assertTrue(result.byPurpose.any { it.key == "PRE_PUBLISH_QUALITY_BLOCK" })
        assertTrue(result.byPurpose.any { it.label == "設定アシスタント" })
    }

    @Test
    fun `assistant summary contains aggregates and no secrets`() {
        val logs = listOf(
            log("1", "2027-01-01", "p1", "Gemini", "m", "SETTINGS_CHAT", 100, 50, 0.01),
        )
        val text = ApiUsageAnalytics.summaryTextForAssistant(
            ApiUsageAnalytics.aggregate(logs),
            todayDateKey = "2027-01-01",
        )
        assertTrue(text.contains("推定費用合計"))
        assertTrue(text.contains("本日(2027-01-01)"))
        assertTrue(text.contains("遡って復元できない"))
    }

    @Test
    fun `empty logs aggregate to zeros`() {
        val result = ApiUsageAnalytics.aggregate(emptyList())
        assertEquals(0, result.totalCalls)
        assertTrue(result.byDay.isEmpty())
        assertTrue(
            ApiUsageAnalytics.summaryTextForAssistant(result, "2027-01-01")
                .contains("記録がまだありません"),
        )
    }
    @Test
    fun `assistant summary shows safety blocks cache write truncation and daily tokens`() {
        val logs = buildList {
            // 10 providers/models over 16 days: every breakdown truncates.
            for (i in 1..16) {
                add(
                    log(
                        id = "d$i",
                        dateKey = "2027-01-%02d".format(i),
                        providerId = "p${i % 10}",
                        providerName = "Provider${i % 10}",
                        modelId = "m${i % 10}",
                        purpose = if (i == 1) "REPORT_REVIEW" else "POST_GENERATION_GENERAL",
                        prompt = 100,
                        completion = 50,
                        cost = 0.01 * i,
                        cacheWrite = 7,
                        safetyBlocked = i == 2,
                    ),
                )
            }
        }
        val result = ApiUsageAnalytics.aggregate(logs)
        assertEquals(1, result.safetyBlockedCalls)
        assertEquals(112L, result.cacheWritePromptTokens)
        assertTrue(result.byPurpose.any { it.label == "通報審査" })
        val text = ApiUsageAnalytics.summaryTextForAssistant(result, "2027-01-16")
        assertTrue(text.contains("安全ブロック1"))
        assertTrue(text.contains("キャッシュ書込 112"))
        assertTrue(text.contains("通報審査"))
        // Provider/model lists are top-8 of 10; the rest is stated, not hidden.
        assertTrue(text.contains("ほか2件は省略"))
        // Daily rows carry tokens and the omitted days are stated.
        assertTrue(text.contains("2027-01-16: 1回"))
        assertTrue(text.contains("150 tokens"))
        assertTrue(text.contains("ほか2日分は省略"))
    }
}
