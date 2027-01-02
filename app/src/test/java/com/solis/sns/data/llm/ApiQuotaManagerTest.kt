package com.solis.sns.data.llm

import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.ModelRole
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApiQuotaManagerTest {

    private lateinit var db: SolisDatabase
    private lateinit var clock: FakeClock
    private lateinit var quota: ApiQuotaManager

    @Before
    fun setUp() {
        db = SolisDatabase.createInMemory(RuntimeEnvironment.getApplication())
        clock = FakeClock(1_767_200_000_000L)
        quota = ApiQuotaManager(db.llmConfigDao(), db.apiUsageDao(), clock)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun tokenEstimatorAccountsForJapaneseVisionAndImageGenerationPricing() {
        val textModel = LlmModelConfigEntity(
            id = "m1",
            providerId = "p1",
            modelId = "grok-4.3",
            displayName = "Grok 4.3",
            inputPricePerMillionUsd = 1.25,
            outputPricePerMillionUsd = 2.50,
        )
        val noImg = TokenEstimator.estimateRequest(
            textModel,
            LlmRequest(listOf(LlmMessage("user", "今日の東京は晴れです")), maxTokens = 100),
        )
        val withImg = TokenEstimator.estimateRequest(
            textModel,
            LlmRequest(
                listOf(LlmMessage("user", "今日の東京は晴れです", listOf(LlmImageInput("image/jpeg", "AA==")))),
                maxTokens = 100,
            ),
        )
        assertTrue(withImg.estimatedPromptTokens > noImg.estimatedPromptTokens + 500)

        val imgModel = LlmModelConfigEntity(
            id = "m_img",
            providerId = "p1",
            modelId = "grok-imagine-image-2.0",
            displayName = "Grok Imagine 2.0",
            modelCapability = ModelCapability.IMAGE_GENERATION,
            pricePerImageUsd = 0.04,
        )
        val imgEst = TokenEstimator.estimateImageGeneration(imgModel, "夕焼けの海")
        assertEquals(0.04, imgEst.estimatedCostUsd, 1e-9)
    }

    @Test
    fun concurrentBudgetReservationsNeverExceedProviderLimitWithoutPausingBelowLimit() = runTest {
        val provider = LlmProviderEntity(
            id = "p_budget",
            providerType = ProviderType.OPENAI,
            displayName = "BudgetOpenAI",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            tokenLimit = 1000L,
            budgetPauseDurationMinutes = 60,
            budgetWindowStartEpochMs = clock.nowMs(),
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(provider)

        val estimate = TokenCostEstimate(
            estimatedPromptTokens = 300L,
            estimatedCompletionTokens = 100L,
            estimatedCostUsd = 0.001,
        ) // 400 tokens each -> at most 2 can fit into 1000 token limit

        val results = (1..6).map {
            async {
                quota.reserveBudget(
                    provider = provider,
                    estimate = estimate,
                    dailyGlobalCallLimit = 100,
                    humanReservePercent = 20,
                    isHumanTriggered = false,
                )
            }
        }.awaitAll()

        val approved = results.filterIsInstance<ReservationResult.Approved>()
        val rejected = results.filterIsInstance<ReservationResult.Rejected>()

        assertEquals("Only 2 concurrent requests of 400 tokens may fit in 1000 limit", 2, approved.size)
        assertEquals(4, rejected.size)
        // Estimates crossing the limit reject only those calls; settled usage
        // is still 0%, so the provider must not be budget-paused.
        assertNull(db.llmConfigDao().getProviderById("p_budget")?.budgetPausedUntilEpochMs)
        assertTrue(rejected.all { it.providerPausedUntilMs == null })

        // Release in-flight reservations: the provider is usable right away.
        approved.forEach { quota.releaseReservation(it.reservation) }
        assertEquals(0, quota.activeReservationCount())
        val afterRelease = quota.reserveBudget(provider, estimate, 100, 20, false)
        assertTrue("Provider must not stay locked below 100%", afterRelease is ReservationResult.Approved)
    }

    @Test
    fun humanPriorityReserveProtectsLast20PercentOfDailyQuota() = runTest {
        val provider = LlmProviderEntity(
            id = "p_daily",
            providerType = ProviderType.GEMINI,
            displayName = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            encryptedApiKey = "",
            budgetWindowStartEpochMs = clock.nowMs(),
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(provider)
        val model = LlmModelConfigEntity(
            id = "m_daily",
            providerId = "p_daily",
            modelId = "gemini-3.5-flash-lite",
            displayName = "Gemini",
        )
        val est = TokenCostEstimate(50, 50, 0.0001)

        // Daily limit = 10, human reserve = 20% -> autonomous cap = 8
        repeat(8) {
            val res = quota.reserveBudget(provider, est, dailyGlobalCallLimit = 10, humanReservePercent = 20, isHumanTriggered = false)
            assertTrue(res is ReservationResult.Approved)
            quota.settleReservation((res as ReservationResult.Approved).reservation, model, "SIM", LlmUsage(50, 50), 100, true)
        }

        // 9th call by autonomous AI is rejected
        val aiBlocked = quota.reserveBudget(provider, est, dailyGlobalCallLimit = 10, humanReservePercent = 20, isHumanTriggered = false)
        assertTrue(aiBlocked is ReservationResult.Rejected)

        // 9th call triggered by human owner is approved
        val humanAllowed = quota.reserveBudget(provider, est, dailyGlobalCallLimit = 10, humanReservePercent = 20, isHumanTriggered = true)
        assertTrue(humanAllowed is ReservationResult.Approved)
    }

    @Test
    fun separatedSettingsAssistantBudgetIsIndependentFromSnsGlobalBudget() = runTest {
        val provider = LlmProviderEntity(
            id = "p_split",
            providerType = ProviderType.GEMINI,
            displayName = "SplitBudget",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            encryptedApiKey = "",
            budgetWindowStartEpochMs = clock.nowMs(),
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(provider)
        val model = LlmModelConfigEntity(
            id = "m_split",
            providerId = "p_split",
            modelId = "gemini-3.5-flash-lite",
            displayName = "Split",
        )
        val est = TokenCostEstimate(10, 10, 0.0001)

        // Dedicated limit = 2, global limit = 1. Dedicated calls ignore the global cap.
        repeat(2) { i ->
            val res = quota.reserveBudget(
                provider = provider,
                estimate = est,
                dailyGlobalCallLimit = 1,
                humanReservePercent = 0,
                isHumanTriggered = true,
                purposeKey = ApiPurpose.SETTINGS_CHAT,
                purposeDailyLimit = 2,
            )
            assertTrue("dedicated call $i should pass", res is ReservationResult.Approved)
            quota.settleReservation(
                (res as ReservationResult.Approved).reservation,
                model,
                ApiPurpose.SETTINGS_CHAT,
                LlmUsage(10, 10),
                50,
                true,
            )
        }
        val thirdDedicated = quota.reserveBudget(
            provider = provider,
            estimate = est,
            dailyGlobalCallLimit = 1,
            humanReservePercent = 0,
            isHumanTriggered = true,
            purposeKey = ApiPurpose.SETTINGS_CHAT,
            purposeDailyLimit = 2,
        )
        assertTrue(thirdDedicated is ReservationResult.Rejected)

        // SNS global limit (1) excludes the 2 settings-chat logs, so the first SNS call passes.
        val snsFirst = quota.reserveBudget(
            provider = provider,
            estimate = est,
            dailyGlobalCallLimit = 1,
            humanReservePercent = 0,
            isHumanTriggered = true,
            excludePurpose = ApiPurpose.SETTINGS_CHAT,
        )
        assertTrue(snsFirst is ReservationResult.Approved)
        quota.settleReservation(
            (snsFirst as ReservationResult.Approved).reservation,
            model,
            "POST_GENERATION_GENERAL",
            LlmUsage(10, 10),
            50,
            true,
        )
        val snsSecond = quota.reserveBudget(
            provider = provider,
            estimate = est,
            dailyGlobalCallLimit = 1,
            humanReservePercent = 0,
            isHumanTriggered = true,
            excludePurpose = ApiPurpose.SETTINGS_CHAT,
        )
        assertTrue(snsSecond is ReservationResult.Rejected)
    }

    @Test
    fun separatedSettingsAssistantWithZeroLimitIsRejectedInsteadOfUnlimited() = runTest {
        val provider = LlmProviderEntity(
            id = "p_split_zero",
            providerType = ProviderType.GEMINI,
            displayName = "SplitZero",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            encryptedApiKey = "",
            budgetWindowStartEpochMs = clock.nowMs(),
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(provider)
        val est = TokenCostEstimate(10, 10, 0.0001)

        val res = quota.reserveBudget(
            provider = provider,
            estimate = est,
            dailyGlobalCallLimit = 1,
            humanReservePercent = 0,
            isHumanTriggered = true,
            purposeKey = ApiPurpose.SETTINGS_CHAT,
            purposeDailyLimit = 0,
        )
        assertTrue("zero dedicated limit must not become unlimited", res is ReservationResult.Rejected)

        val nullLimit = quota.reserveBudget(
            provider = provider,
            estimate = est,
            dailyGlobalCallLimit = 1,
            humanReservePercent = 0,
            isHumanTriggered = true,
            purposeKey = ApiPurpose.SETTINGS_CHAT,
            purposeDailyLimit = null,
        )
        assertTrue("missing dedicated limit must be rejected", nullLimit is ReservationResult.Rejected)
    }

    @Test
    fun estimateCrossingCostLimitAt84PercentRejectsCallWithoutPausing() = runTest {
        val provider = LlmProviderEntity(
            id = "p_cost84",
            providerType = ProviderType.OPENAI,
            displayName = "Cost84",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            costLimitUsd = 0.20,
            budgetPauseDurationMinutes = 60,
            budgetWindowStartEpochMs = clock.nowMs(),
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(provider)
        val model = LlmModelConfigEntity(
            id = "m_cost84",
            providerId = "p_cost84",
            modelId = "m",
            displayName = "M",
        )
        // Settle $0.1682 of $0.20 (84%), like the reported screenshot.
        val first = quota.reserveBudget(
            provider,
            TokenCostEstimate(10, 10, 0.01),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        )
        assertTrue(first is ReservationResult.Approved)
        quota.settleReservation(
            (first as ReservationResult.Approved).reservation,
            model,
            "SIM",
            LlmUsage(10, 10, exactCostUsd = 0.1682),
            100,
            true,
        )
        assertNull(db.llmConfigDao().getProviderById("p_cost84")?.budgetPausedUntilEpochMs)

        // An estimate that would cross the limit is rejected, but no pause.
        val tooBig = quota.reserveBudget(
            provider,
            TokenCostEstimate(10, 10, 0.05),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        )
        assertTrue(tooBig is ReservationResult.Rejected)
        assertNull((tooBig as ReservationResult.Rejected).providerPausedUntilMs)
        assertNull(db.llmConfigDao().getProviderById("p_cost84")?.budgetPausedUntilEpochMs)

        // A smaller call that fits the remaining 16% still goes through.
        val fits = quota.reserveBudget(
            provider,
            TokenCostEstimate(10, 10, 0.03),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        )
        assertTrue(fits is ReservationResult.Approved)
    }

    @Test
    fun healStaleBudgetPausesUnlocksBelowLimitAndKeepsPauseAtLimit() = runTest {
        val now = clock.nowMs()
        val below = LlmProviderEntity(
            id = "p_below",
            providerType = ProviderType.OPENAI,
            displayName = "Below",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            costLimitUsd = 0.10,
            budgetPausedUntilEpochMs = now + 3L * 24 * 60 * 60_000L,
            budgetWindowStartEpochMs = now,
            createdAt = now,
        )
        val atLimit = below.copy(
            id = "p_at",
            displayName = "AtLimit",
        )
        db.llmConfigDao().upsertProvider(below)
        db.llmConfigDao().upsertProvider(atLimit)
        val model = LlmModelConfigEntity(
            id = "m_heal",
            providerId = "p_at",
            modelId = "m",
            displayName = "M",
        )
        // Record settled usage reaching 100% only for p_at, bypassing the
        // pause it already carries by settling a reservation made directly.
        val reservation = BudgetReservation(
            id = "r_heal",
            providerId = "p_at",
            estimatedTokens = 20,
            estimatedCostUsd = 0.10,
            createdAtMs = now,
        )
        quota.settleReservation(
            reservation,
            model,
            "SIM",
            LlmUsage(10, 10, exactCostUsd = 0.10),
            100,
            true,
        )

        val healed = quota.healStaleBudgetPauses()
        assertEquals(1, healed)
        assertNull(db.llmConfigDao().getProviderById("p_below")?.budgetPausedUntilEpochMs)
        assertNotNull(db.llmConfigDao().getProviderById("p_at")?.budgetPausedUntilEpochMs)

        // Reserve also self-heals a stale pause without waiting for the worker.
        db.llmConfigDao().setProviderBudgetPause("p_below", now + 60_000L)
        val res = quota.reserveBudget(
            below,
            TokenCostEstimate(10, 10, 0.001),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        )
        assertTrue(res is ReservationResult.Approved)
        assertNull(db.llmConfigDao().getProviderById("p_below")?.budgetPausedUntilEpochMs)
    }

    @Test
    fun settledUsageReachingLimitPausesAndResumesAfterCooldown() = runTest {
        val provider = LlmProviderEntity(
            id = "p_hit",
            providerType = ProviderType.OPENAI,
            displayName = "Hit",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            tokenLimit = 1000L,
            budgetPauseDurationMinutes = 60,
            budgetWindowStartEpochMs = clock.nowMs(),
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(provider)
        val model = LlmModelConfigEntity(
            id = "m_hit",
            providerId = "p_hit",
            modelId = "m",
            displayName = "M",
        )
        val res = quota.reserveBudget(
            provider,
            TokenCostEstimate(600, 400, 0.001),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        )
        assertTrue(res is ReservationResult.Approved)
        quota.settleReservation(
            (res as ReservationResult.Approved).reservation,
            model,
            "SIM",
            LlmUsage(600, 400),
            100,
            true,
        )
        // 100% settled: paused now.
        assertNotNull(db.llmConfigDao().getProviderById("p_hit")?.budgetPausedUntilEpochMs)
        val paused = quota.reserveBudget(
            provider,
            TokenCostEstimate(10, 10, 0.001),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        )
        assertTrue(paused is ReservationResult.Rejected)
        assertNotNull((paused as ReservationResult.Rejected).providerPausedUntilMs)

        clock.advanceMs(61 * 60_000L)
        val resumed = quota.reserveBudget(
            provider,
            TokenCostEstimate(10, 10, 0.001),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        )
        assertTrue("Provider must auto-reset window and resume after cooldown", resumed is ReservationResult.Approved)
    }

    @Test
    fun settleReservationDoesNotExtendActivePauseDeadline() = runTest {
        val now = clock.nowMs()
        val provider = LlmProviderEntity(
            id = "p_concurrent_pause",
            providerType = ProviderType.OPENAI,
            displayName = "ConcurrentPause",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            tokenLimit = 1000L,
            budgetPauseDurationMinutes = 60,
            budgetWindowStartEpochMs = now,
            createdAt = now,
        )
        db.llmConfigDao().upsertProvider(provider)
        val model = LlmModelConfigEntity(
            id = "m_concurrent_pause",
            providerId = "p_concurrent_pause",
            modelId = "m",
            displayName = "M",
        )
        val first = quota.reserveBudget(provider, TokenCostEstimate(400, 100, 0.001), 100, 0, true)
        val second = quota.reserveBudget(provider, TokenCostEstimate(400, 100, 0.001), 100, 0, true)
        assertTrue(first is ReservationResult.Approved)
        assertTrue(second is ReservationResult.Approved)

        // First settlement reaches 100% and sets pause deadline.
        quota.settleReservation(
            (first as ReservationResult.Approved).reservation,
            model,
            "SIM",
            LlmUsage(600, 400),
            100,
            true,
        )
        val originalPauseUntil = db.llmConfigDao().getProviderById("p_concurrent_pause")?.budgetPausedUntilEpochMs
        assertNotNull(originalPauseUntil)

        // Second in-flight call settles 5 minutes later: must not push the deadline out.
        clock.advanceMs(5 * 60_000L)
        quota.settleReservation(
            (second as ReservationResult.Approved).reservation,
            model,
            "SIM",
            LlmUsage(100, 100),
            100,
            true,
        )
        val afterSecondPauseUntil = db.llmConfigDao().getProviderById("p_concurrent_pause")?.budgetPausedUntilEpochMs
        assertEquals(originalPauseUntil, afterSecondPauseUntil)
    }

    @Test
    fun getProviderUsageSummaryTreatsExpiredPauseAsResetWindow() = runTest {
        val now = clock.nowMs()
        val provider = LlmProviderEntity(
            id = "p_expired_summary",
            providerType = ProviderType.OPENAI,
            displayName = "ExpiredSummary",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            tokenLimit = 1000L,
            budgetPauseDurationMinutes = 60,
            budgetWindowStartEpochMs = now,
            createdAt = now,
        )
        db.llmConfigDao().upsertProvider(provider)
        val model = LlmModelConfigEntity(
            id = "m_expired_summary",
            providerId = "p_expired_summary",
            modelId = "m",
            displayName = "M",
        )
        val res = quota.reserveBudget(provider, TokenCostEstimate(500, 500, 0.001), 100, 0, true)
        assertTrue(res is ReservationResult.Approved)
        quota.settleReservation(
            (res as ReservationResult.Approved).reservation,
            model,
            "SIM",
            LlmUsage(500, 500, exactCostUsd = 0.25),
            100,
            true,
        )
        val pausedRow = db.llmConfigDao().getProviderById("p_expired_summary")!!
        assertNotNull(pausedRow.budgetPausedUntilEpochMs)

        // After cooldown expires, summary reports the reset window even before DB mutation.
        clock.advanceMs(61 * 60_000L)
        val summary = quota.getProviderUsageSummary(pausedRow)
        assertEquals(0L, summary.usedTokens)
        assertEquals(0.0, summary.usedCostUsd, 1e-9)
        assertNull(summary.pausedUntilEpochMs)
    }

    @Test
    fun rejectedResultsDistinguishProviderScopedFromDailyCaps() = runTest {
        val now = clock.nowMs()
        val provider = LlmProviderEntity(
            id = "p_scope",
            providerType = ProviderType.OPENAI,
            displayName = "Scope",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            costLimitUsd = 0.01,
            budgetWindowStartEpochMs = now,
            createdAt = now,
        )
        db.llmConfigDao().upsertProvider(provider)

        // Provider-level estimate rejection is provider-scoped (can fail over).
        val providerRejected = quota.reserveBudget(
            provider = provider,
            estimate = TokenCostEstimate(100, 100, 0.05),
            dailyGlobalCallLimit = 100,
            humanReservePercent = 0,
            isHumanTriggered = true,
        ) as ReservationResult.Rejected
        assertTrue(providerRejected.isProviderScoped)

        // Global daily cap rejection is NOT provider-scoped.
        val model = LlmModelConfigEntity(
            id = "m_scope",
            providerId = "p_scope",
            modelId = "m",
            displayName = "M",
        )
        val ok = quota.reserveBudget(
            provider = provider,
            estimate = TokenCostEstimate(10, 10, 0.001),
            dailyGlobalCallLimit = 1,
            humanReservePercent = 0,
            isHumanTriggered = true,
        ) as ReservationResult.Approved
        quota.settleReservation(ok.reservation, model, "SIM", LlmUsage(10, 10, exactCostUsd = 0.001), 50, true)

        val dailyRejected = quota.reserveBudget(
            provider = provider,
            estimate = TokenCostEstimate(10, 10, 0.001),
            dailyGlobalCallLimit = 1,
            humanReservePercent = 0,
            isHumanTriggered = true,
        ) as ReservationResult.Rejected
        assertFalse(dailyRejected.isProviderScoped)
    }

    @Test
    fun roleRoutingHealsStaleAndExpiredPausesAndRespectsExcludedProviders() = runTest {
        val now = clock.nowMs()
        val staleProvider = LlmProviderEntity(
            id = "p_stale",
            providerType = ProviderType.GEMINI,
            displayName = "Stale",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            encryptedApiKey = "enc",
            costLimitUsd = 1.0,
            budgetPausedUntilEpochMs = now + 60_000L,
            budgetWindowStartEpochMs = now,
            createdAt = now,
        )
        val expiredProvider = LlmProviderEntity(
            id = "p_expired",
            providerType = ProviderType.DEEPSEEK,
            displayName = "Expired",
            baseUrl = "https://api.deepseek.com/v1",
            encryptedApiKey = "enc",
            costLimitUsd = 1.0,
            budgetPausedUntilEpochMs = now - 1_000L,
            budgetWindowStartEpochMs = now - 100_000L,
            createdAt = now,
        )
        db.llmConfigDao().upsertProvider(staleProvider)
        db.llmConfigDao().upsertProvider(expiredProvider)
        db.llmConfigDao().upsertModel(
            LlmModelConfigEntity(
                id = "m_stale",
                providerId = "p_stale",
                modelId = "gemini-3.5-flash-lite",
                displayName = "Stale Model",
                inputPricePerMillionUsd = 0.1,
                outputPricePerMillionUsd = 0.1,
            ),
        )
        db.llmConfigDao().upsertModel(
            LlmModelConfigEntity(
                id = "m_expired",
                providerId = "p_expired",
                modelId = "deepseek-chat",
                displayName = "Expired Model",
                inputPricePerMillionUsd = 0.2,
                outputPricePerMillionUsd = 0.2,
            ),
        )

        val routing = ModelRoleRoutingManager(
            llmConfigDao = db.llmConfigDao(),
            clock = clock,
            onStaleBudgetPauseCheck = { quota.healStaleBudgetPauses() },
        )
        val first = routing.resolveForRole(role = ModelRole.POST_TEXT_ANALYSIS)
        assertNotNull(first)
        // Both stale and expired pauses were healed in DB.
        assertNull(db.llmConfigDao().getProviderById("p_stale")?.budgetPausedUntilEpochMs)
        assertNull(db.llmConfigDao().getProviderById("p_expired")?.budgetPausedUntilEpochMs)
        assertEquals(now, db.llmConfigDao().getProviderById("p_expired")?.budgetWindowStartEpochMs)

        // Excluding the first provider resolves the second provider instead.
        val fallback = routing.resolveForRole(
            role = ModelRole.POST_TEXT_ANALYSIS,
            excludeProviderIds = setOf(first!!.provider.id),
        )
        assertNotNull(fallback)
        assertTrue(fallback!!.provider.id != first.provider.id)
    }
}
