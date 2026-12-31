package com.solis.sns.data.llm

import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun concurrentBudgetReservationsNeverExceedProviderLimitAndAutoResumeAfterCooldown() = runTest {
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
        assertNotNull(db.llmConfigDao().getProviderById("p_budget")?.budgetPausedUntilEpochMs)

        // Release in-flight reservations
        approved.forEach { quota.releaseReservation(it.reservation) }
        assertEquals(0, quota.activeReservationCount())

        // Still paused at +30 minutes
        clock.advanceMs(30 * 60_000L)
        val stillPaused = quota.reserveBudget(provider, estimate, 100, 20, false)
        assertTrue(stillPaused is ReservationResult.Rejected)

        // Auto-resumes after 60-minute cooldown window expires
        clock.advanceMs(31 * 60_000L)
        val resumed = quota.reserveBudget(provider, estimate, 100, 20, false)
        assertTrue("Provider must auto-reset window and resume after cooldown", resumed is ReservationResult.Approved)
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
}
