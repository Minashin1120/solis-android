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
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.prefs.SolisSettings
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LlmRouterSettingsChatTest {

    private lateinit var db: SolisDatabase
    private val clock = FakeClock(1_767_200_000_000L)
    private val cipher = InMemorySecretCipher()

    @Before
    fun setUp() {
        db = SolisDatabase.createInMemory(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun router(): LlmRouter {
        val http = OkHttpClient()
        return LlmRouter(
            llmConfigDao = db.llmConfigDao(),
            roleRoutingManager = ModelRoleRoutingManager(db.llmConfigDao(), clock),
            quotaManager = ApiQuotaManager(db.llmConfigDao(), db.apiUsageDao(), clock),
            cipher = cipher,
            clock = clock,
            geminiProvider = GeminiProvider(http),
            anthropicProvider = AnthropicProvider(http),
            xaiGrokProvider = XaiGrokProvider(http),
            ideogramProvider = IdeogramProvider(http),
            openAiCompatibleProvider = OpenAiCompatibleProvider(http),
            moderationService = ModerationService(http),
        )
    }

    private suspend fun seedProviderAndModel(capability: String, modelEnabled: Boolean = true): String {
        val providerId = "prov_settings"
        db.llmConfigDao().upsertProvider(
            LlmProviderEntity(
                id = providerId,
                providerType = ProviderType.OPENAI_COMPATIBLE,
                displayName = "Test",
                baseUrl = "https://api.example.com/v1",
                encryptedApiKey = cipher.encrypt("test-key"),
                isEnabled = true,
                createdAt = clock.nowMs(),
            ),
        )
        val modelId = "model_settings"
        db.llmConfigDao().upsertModel(
            LlmModelConfigEntity(
                id = modelId,
                providerId = providerId,
                modelId = "gpt-test",
                displayName = "Test Model",
                modelCapability = capability,
                isEnabled = modelEnabled,
            ),
        )
        return modelId
    }

    @Test
    fun `settings chat rejects non-text models before any network call`() = runTest {
        val modelId = seedProviderAndModel(ModelCapability.IMAGE_GENERATION)
        val result = runCatching {
            router().completeForSettingsChat(
                modelConfigId = modelId,
                request = LlmRequest(messages = listOf(LlmMessage("user", "設定を教えて"))),
                settings = SolisSettings(),
            )
        }
        assertTrue(result.exceptionOrNull() is LlmCallException.NoAvailableModel)
    }

    @Test
    fun `settings chat rejects disabled models before any network call`() = runTest {
        val modelId = seedProviderAndModel(ModelCapability.TEXT_VISION, modelEnabled = false)
        val result = runCatching {
            router().completeForSettingsChat(
                modelConfigId = modelId,
                request = LlmRequest(messages = listOf(LlmMessage("user", "設定を教えて"))),
                settings = SolisSettings(),
            )
        }
        assertTrue(result.exceptionOrNull() is LlmCallException.NoAvailableModel)
    }
}
