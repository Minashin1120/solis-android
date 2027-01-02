package com.solis.sns.data.llm

import com.solis.sns.core.crypto.InMemorySecretCipher
import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.llm.provider.AnthropicProvider
import com.solis.sns.data.llm.provider.GeminiProvider
import com.solis.sns.data.llm.provider.ModerationService
import com.solis.sns.data.llm.provider.OpenAiCompatibleProvider
import com.solis.sns.data.llm.provider.IdeogramProvider
import com.solis.sns.data.llm.provider.XaiGrokProvider
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.RoleFallbackPolicy
import com.solis.sns.data.local.entity.RoleSelectionMode
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
class ModelRoleRoutingTest {

    private lateinit var db: SolisDatabase
    private lateinit var clock: FakeClock
    private lateinit var routing: ModelRoleRoutingManager
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        db = SolisDatabase.createInMemory(RuntimeEnvironment.getApplication())
        clock = FakeClock(1_767_200_000_000L)
        routing = ModelRoleRoutingManager(db.llmConfigDao(), clock)
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    @Test
    fun allEightRolesResolveWithRecommendedDefaultsAndRespectPausePolicy() = runTest {
        val dsProv = LlmProviderEntity(
            id = "p_ds",
            providerType = ProviderType.DEEPSEEK,
            displayName = "DeepSeek",
            baseUrl = "https://api.deepseek.com",
            encryptedApiKey = "",
            createdAt = clock.nowMs(),
        )
        val grokProv = LlmProviderEntity(
            id = "p_grok",
            providerType = ProviderType.XAI_GROK,
            displayName = "SpaceXSI Grok",
            baseUrl = "https://api.grok.com/v1",
            encryptedApiKey = "",
            createdAt = clock.nowMs(),
        )
        val openaiProv = LlmProviderEntity(
            id = "p_oai",
            providerType = ProviderType.OPENAI,
            displayName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(dsProv)
        db.llmConfigDao().upsertProvider(grokProv)
        db.llmConfigDao().upsertProvider(openaiProv)

        db.llmConfigDao().upsertModels(ProviderPresets.byType(ProviderType.DEEPSEEK).models.map { it.toEntity("p_ds") })
        db.llmConfigDao().upsertModels(ProviderPresets.byType(ProviderType.XAI_GROK).models.map { it.toEntity("p_grok") })
        db.llmConfigDao().upsertModels(ProviderPresets.byType(ProviderType.OPENAI).models.map { it.toEntity("p_oai") })

        routing.ensureRecommendedDefaults(forceOverwrite = true)

        // All 8 roles must have saved rows
        assertEquals(8, db.llmConfigDao().getAllRoleAssignments().size)

        // Spice role must NEVER resolve to DeepSeek
        val spiceTarget = routing.resolveForRole(
            role = ModelRole.POST_GENERATION_SPICE,
            requiredArchetype = ProviderSafetyPolicy.ARCHETYPE_SHARP_TONGUE,
        )
        assertNotNull(spiceTarget)
        assertTrue(spiceTarget!!.provider.providerType != ProviderType.DEEPSEEK)

        // Image generation resolves to Grok Imagine
        val imgTarget = routing.resolveForRole(ModelRole.IMAGE_GENERATION)
        assertNotNull(imgTarget)
        assertEquals(ProviderType.XAI_GROK, imgTarget!!.provider.providerType)

        // Safety moderation resolves to OpenAI omni-moderation-latest
        val modTarget = routing.resolveForRole(ModelRole.SAFETY_MODERATION)
        assertNotNull(modTarget)
        assertEquals("omni-moderation-latest", modTarget!!.model.modelId)

        // Pin ALGORITHM_SELF_IMPROVEMENT to Grok 4.7 with PAUSE_ROLE fallback
        routing.saveRoleAssignment(
            role = ModelRole.ALGORITHM_SELF_IMPROVEMENT,
            selectionMode = RoleSelectionMode.SINGLE,
            selectedModelConfigIds = listOf("p_grok__grok-4.7"),
            fallbackPolicy = RoleFallbackPolicy.PAUSE_ROLE,
        )
        assertEquals("grok-4.7", routing.resolveForRole(ModelRole.ALGORITHM_SELF_IMPROVEMENT)?.model?.modelId)

        // When Grok provider is paused and policy is PAUSE_ROLE, resolve returns null (no silent switch)
        db.llmConfigDao().setProviderEnabled("p_grok", false)
        assertNull(routing.resolveForRole(ModelRole.ALGORITHM_SELF_IMPROVEMENT))

        // Switch policy to FALLBACK_ANY_ACTIVE -> gracefully falls back to another active text model
        routing.saveRoleAssignment(
            role = ModelRole.ALGORITHM_SELF_IMPROVEMENT,
            selectionMode = RoleSelectionMode.SINGLE,
            selectedModelConfigIds = listOf("p_grok__grok-4.7"),
            fallbackPolicy = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
        )
        assertNotNull(routing.resolveForRole(ModelRole.ALGORITHM_SELF_IMPROVEMENT))
    }

    @Test
    fun excludeRouteBlockedFamiliesNeverResolvesOpenAiOrAnthropic() = runTest {
        for ((id, type) in listOf(
            "p_oai" to ProviderType.OPENAI,
            "p_ant" to ProviderType.ANTHROPIC,
            "p_ds" to ProviderType.DEEPSEEK,
        )) {
            db.llmConfigDao().upsertProvider(
                LlmProviderEntity(
                    id = id, providerType = type, displayName = id,
                    baseUrl = "https://example.invalid", encryptedApiKey = "",
                    createdAt = clock.nowMs(),
                ),
            )
            db.llmConfigDao().upsertModels(
                ProviderPresets.byType(type).models.map { it.toEntity(id) },
            )
        }
        routing.ensureRecommendedDefaults(forceOverwrite = true)
        repeat(20) {
            val target = routing.resolveForRole(
                role = ModelRole.POST_TEXT_ANALYSIS,
                excludeRouteBlockedFamilies = true,
            )
            assertNotNull(target)
            assertFalse(
                ProviderSafetyPolicy.isRouteBlockedFamily(
                    target!!.provider.providerType, target.model.modelId,
                ),
            )
        }
        // Only blocked families available -> null, never a blocked target.
        db.llmConfigDao().setProviderEnabled("p_ds", false)
        assertNull(
            routing.resolveForRole(
                role = ModelRole.POST_TEXT_ANALYSIS,
                excludeRouteBlockedFamilies = true,
            ),
        )
    }

    @Test
    fun oneStrikeCircuitBreakerImmediatelyPausesProviderOn403OrSafetyRefusal() = runTest {
        val cipher = InMemorySecretCipher()
        val prov = LlmProviderEntity(
            id = "p_test",
            providerType = ProviderType.OPENAI,
            displayName = "OpenAI-Test",
            baseUrl = server.url("/").toString().trimEnd('/'),
            encryptedApiKey = cipher.encrypt("sk-test"),
            isEnabled = true,
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(prov)
        val models = ProviderPresets.byType(ProviderType.OPENAI).models.map { it.toEntity("p_test") }
        db.llmConfigDao().upsertModels(models)
        routing.ensureRecommendedDefaults(forceOverwrite = true)

        var alertTriggered = false
        val http = OkHttpClient()
        val quota = ApiQuotaManager(db.llmConfigDao(), db.apiUsageDao(), clock)
        val router = LlmRouter(
            llmConfigDao = db.llmConfigDao(),
            roleRoutingManager = routing,
            quotaManager = quota,
            cipher = cipher,
            clock = clock,
            geminiProvider = GeminiProvider(http),
            anthropicProvider = AnthropicProvider(http),
            xaiGrokProvider = XaiGrokProvider(http),
            ideogramProvider = IdeogramProvider(http),
            openAiCompatibleProvider = OpenAiCompatibleProvider(http),
            moderationService = ModerationService(http),
            onCircuitBreakerTripped = { _, _ -> alertTriggered = true },
        )

        // Route-block gate: OpenAI-family targets are moderation-checked first
        // (fail-closed when unchecked), so the moderation call must pass
        // before the generation/analysis call can reach the provider.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"results":[{"flagged":false,"categories":{},"category_scores":{"sexual":0.0,"harassment":0.0}}]}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"account suspended"}"""))
        var caughtAuth = false
        try {
            router.completeForRole(
                role = ModelRole.POST_TEXT_ANALYSIS,
                request = LlmRequest(listOf(LlmMessage("user", "analyze"))),
                settings = SolisSettings(),
            )
        } catch (e: LlmCallException.AuthOrForbidden) {
            caughtAuth = true
        }

        assertTrue(caughtAuth)
        assertTrue("Circuit breaker callback must fire on first 403", alertTriggered)
        assertEquals("Moderation check + one provider call, no retry after 403", 2, server.requestCount)
        assertEquals("/moderations", server.takeRequest().path)
        assertTrue(server.takeRequest().path != "/moderations")
        val updated = db.llmConfigDao().getProviderById("p_test")!!
        assertFalse("Provider must be immediately disabled after 1 strike", updated.isEnabled)
        assertNotNull(updated.circuitBrokenReason)
        // Full refusal detail is recorded for the moderation history.
        val refusalLog = db.apiUsageDao().getAll()
            .single { it.failureKind == "AUTH_OR_FORBIDDEN" }
        assertEquals(403, refusalLog.httpStatus)
        assertTrue(refusalLog.refusalReason.orEmpty().contains("403"))
        assertTrue(refusalLog.circuitBreakerReason.orEmpty().contains("403"))
        assertTrue(refusalLog.contentSnapshot.orEmpty().contains("analyze"))
        assertEquals("POST_TEXT_ANALYSIS", refusalLog.purpose)
    }
    @Test
    fun openAiModerationResolvesDuringBudgetPauseButPaidRolesStayPaused() = runTest {
        val pausedUntil = clock.nowMs() + 24L * 60 * 60_000L
        val openaiProv = LlmProviderEntity(
            id = "p_oai_paused",
            providerType = ProviderType.OPENAI,
            displayName = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            encryptedApiKey = "",
            budgetPausedUntilEpochMs = pausedUntil,
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(openaiProv)
        db.llmConfigDao().upsertModels(
            ProviderPresets.byType(ProviderType.OPENAI).models.map { it.toEntity("p_oai_paused") },
        )
        routing.ensureRecommendedDefaults(forceOverwrite = true)

        // Free Moderation API: budget pause must not block it.
        val modTarget = routing.resolveForRole(ModelRole.SAFETY_MODERATION)
        assertNotNull(modTarget)
        assertEquals("omni-moderation-latest", modTarget!!.model.modelId)

        // Paid OpenAI roles remain budget-paused.
        assertNull(routing.resolveForRole(ModelRole.POST_TEXT_ANALYSIS))

        // Protection stop (401/403 circuit breaker) still blocks moderation.
        db.llmConfigDao().upsertProvider(
            openaiProv.copy(circuitBrokenReason = "HTTP 403"),
        )
        assertNull(routing.resolveForRole(ModelRole.SAFETY_MODERATION))
    }

    @Test
    fun openRouterGuardModerationStillRespectsBudgetPause() = runTest {
        val openRouterProv = LlmProviderEntity(
            id = "p_or_paused",
            providerType = ProviderType.OPENROUTER,
            displayName = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            encryptedApiKey = "",
            budgetPausedUntilEpochMs = clock.nowMs() + 24L * 60 * 60_000L,
            createdAt = clock.nowMs(),
        )
        db.llmConfigDao().upsertProvider(openRouterProv)
        db.llmConfigDao().upsertModels(
            ProviderPresets.byType(ProviderType.OPENROUTER).models.map { it.toEntity("p_or_paused") },
        )
        routing.ensureRecommendedDefaults(forceOverwrite = true)

        // Paid guard models are not exempt from the budget pause.
        assertNull(routing.resolveForRole(ModelRole.SAFETY_MODERATION))
    }

}
