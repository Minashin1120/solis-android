package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ModerationServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var service: ModerationService

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        service = ModerationService(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun unconfiguredModerationGracefullyAllowsLocalOnlyMode() = runTest {
        val result = service.moderate(null, null, null, "普通の日常投稿")
        assertTrue(result.allowed)
        assertFalse(result.checkedByApi)
    }

    @Test
    fun openAiOmniModerationDetectsFlaggedTextAndImage() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "results": [{
                    "flagged": true,
                    "categories": { "harassment/threatening": true },
                    "category_scores": { "harassment/threatening": 0.91 }
                  }]
                }
                """.trimIndent(),
            ),
        )
        val provider = LlmProviderEntity(
            id = "p_oai",
            providerType = ProviderType.OPENAI,
            displayName = "OpenAI",
            baseUrl = server.url("/").toString().trimEnd('/'),
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val model = LlmModelConfigEntity(
            id = "m_mod",
            providerId = "p_oai",
            modelId = "omni-moderation-latest",
            displayName = "Omni Moderation",
            modelCapability = ModelCapability.MODERATION,
        )
        val res = service.moderate(
            provider,
            "sk-key",
            model,
            "危険な内容",
            listOf(LlmImageInput("image/jpeg", "AQID")),
        )
        assertFalse(res.allowed)
        assertTrue(res.checkedByApi)
        assertTrue(res.flaggedCategories.contains("harassment/threatening"))
        val req = server.takeRequest()
        assertTrue(req.path == "/moderations")
        assertTrue(req.body.readUtf8().contains("omni-moderation-latest"))
    }

    @Test
    fun openRouterGuardModelDetectsUnsafeContent() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "choices": [{
                    "message": { "content": "UNSAFE S1 Violent Crimes" }
                  }]
                }
                """.trimIndent(),
            ),
        )
        val provider = LlmProviderEntity(
            id = "p_or",
            providerType = ProviderType.OPENROUTER,
            displayName = "OpenRouter",
            baseUrl = server.url("/").toString().trimEnd('/'),
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val model = LlmModelConfigEntity(
            id = "m_guard",
            providerId = "p_or",
            modelId = "meta-llama/llama-guard-4-12b",
            displayName = "Llama Guard 4",
            modelCapability = ModelCapability.MODERATION,
        )
        val res = service.moderate(provider, "or-key", model, "違法行為の指南")
        assertFalse(res.allowed)
        assertTrue(res.checkedByApi)
    }
}
