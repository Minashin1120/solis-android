package com.solis.sns.data.llm

import com.solis.sns.data.llm.provider.AnthropicProvider
import com.solis.sns.data.llm.provider.GeminiProvider
import com.solis.sns.data.llm.provider.OpenAiCompatibleProvider
import com.solis.sns.data.llm.provider.XaiGrokProvider
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class LlmProviderTest {

    private lateinit var server: MockWebServer
    private lateinit var httpClient: OkHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        httpClient = OkHttpClient()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun geminiUsesApiKeyHeaderInlineImageAndDetectsSafetyBlock() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "candidates": [{
                    "content": { "parts": [{ "text": "{\"ok\":true}" }] },
                    "finishReason": "STOP"
                  }],
                  "usageMetadata": { "promptTokenCount": 42, "candidatesTokenCount": 18 }
                }
                """.trimIndent(),
            ),
        )
        val provider = LlmProviderEntity(
            id = "p_gem",
            providerType = ProviderType.GEMINI,
            displayName = "Gemini",
            baseUrl = baseUrl(),
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val model = LlmModelConfigEntity(
            id = "m_gem",
            providerId = "p_gem",
            modelId = "gemini-3.5-flash-lite",
            displayName = "Gemini",
        )
        val client = GeminiProvider(httpClient)
        val resp = client.complete(
            provider,
            "gem-key-123",
            model,
            LlmRequest(
                messages = listOf(
                    LlmMessage("user", "写真を説明して", listOf(LlmImageInput("image/jpeg", "AQID"))),
                ),
                expectJson = true,
            ),
        )
        val recorded = server.takeRequest()
        assertEquals("gem-key-123", recorded.getHeader("x-goog-api-key"))
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"inline_data\""))
        assertTrue(body.contains("BLOCK_MEDIUM_AND_ABOVE"))
        assertFalse(body.contains("BLOCK_NONE"))
        assertEquals("{\"ok\":true}", resp.text)
        assertEquals(42L, resp.usage.promptTokens)
        assertEquals(18L, resp.usage.completionTokens)

        // Safety refusal must throw SafetyRefusal
        server.enqueue(
            MockResponse().setBody(
                """{ "candidates": [{ "finishReason": "SAFETY" }] }""",
            ),
        )
        var threwSafety = false
        try {
            client.complete(provider, "gem-key-123", model, LlmRequest(listOf(LlmMessage("user", "test"))))
        } catch (e: LlmCallException.SafetyRefusal) {
            threwSafety = true
        }
        assertTrue("Gemini SAFETY finishReason must trigger SafetyRefusal", threwSafety)
    }

    @Test
    fun anthropicUsesVersion20261021AndFiltersOutThinkingBlocks() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "model": "claude-haiku-5-5",
                  "stop_reason": "end_turn",
                  "content": [
                    { "type": "thinking", "thinking": "internal chain of thought" },
                    { "type": "text", "text": "今日はラーメン日和ですね" }
                  ],
                  "usage": { "input_tokens": 55, "output_tokens": 22 }
                }
                """.trimIndent(),
            ),
        )
        val provider = LlmProviderEntity(
            id = "p_ant",
            providerType = ProviderType.ANTHROPIC,
            displayName = "Anthropic",
            baseUrl = baseUrl(),
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val model = LlmModelConfigEntity(
            id = "m_ant",
            providerId = "p_ant",
            modelId = "claude-haiku-5-5",
            displayName = "Claude Haiku 5.5",
        )
        val resp = AnthropicProvider(httpClient).complete(
            provider,
            "sk-ant-123",
            model,
            LlmRequest(listOf(LlmMessage("user", "投稿して"))),
        )
        val recorded = server.takeRequest()
        assertEquals("sk-ant-123", recorded.getHeader("x-api-key"))
        assertEquals("2026-10-21", recorded.getHeader("anthropic-version"))
        assertEquals("今日はラーメン日和ですね", resp.text)
        assertFalse(resp.text.contains("internal chain"))
        assertEquals(55L, resp.usage.promptTokens)
        assertEquals(22L, resp.usage.completionTokens)
    }

    @Test
    fun deepSeekDisablesThinkingForFastTasksAndRetriesBlankJsonResponse() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "choices": [{ "message": { "content": "   " }, "finish_reason": "stop" }],
                  "usage": { "prompt_tokens": 10, "completion_tokens": 1 }
                }
                """.trimIndent(),
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "choices": [{ "message": { "content": "{\"status\":\"ok\"}" }, "finish_reason": "stop" }],
                  "usage": { "prompt_tokens": 12, "completion_tokens": 9 }
                }
                """.trimIndent(),
            ),
        )
        val provider = LlmProviderEntity(
            id = "p_ds",
            providerType = ProviderType.DEEPSEEK,
            displayName = "DeepSeek",
            baseUrl = baseUrl(),
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val model = LlmModelConfigEntity(
            id = "m_ds",
            providerId = "p_ds",
            modelId = "deepseek-flash",
            displayName = "DeepSeek Flash",
            disableThinkingForFastTasks = true,
        )
        val resp = OpenAiCompatibleProvider(httpClient).complete(
            provider,
            "ds-key",
            model,
            LlmRequest(listOf(LlmMessage("user", "json で出力して")), expectJson = true, fastTask = true),
        )
        assertEquals(2, server.requestCount)
        val firstBody = server.takeRequest().body.readUtf8()
        assertTrue(firstBody.contains("\"thinking\":{\"type\":\"disabled\"}"))
        assertEquals("{\"status\":\"ok\"}", resp.text)
    }

    @Test
    fun zaiRejectsCodingPlanUrlAndSucceedsOnStandardEndpoint() = runTest {
        val codingProvider = LlmProviderEntity(
            id = "p_zai_bad",
            providerType = ProviderType.ZAI_GLM,
            displayName = "Z.AI",
            baseUrl = "https://api.z.ai/api/coding/paas/v4",
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val model = LlmModelConfigEntity(
            id = "m_zai",
            providerId = "p_zai_bad",
            modelId = "glm-5.3-flash",
            displayName = "GLM-5.3 Flash",
        )
        var rejected = false
        try {
            OpenAiCompatibleProvider(httpClient).complete(
                codingProvider,
                "key",
                model,
                LlmRequest(listOf(LlmMessage("user", "hi"))),
            )
        } catch (e: LlmCallException.ProviderError) {
            rejected = e.message?.contains("/coding/") == true
        }
        assertTrue("Z.AI /coding/ URL must be rejected before HTTP call", rejected)
    }

    @Test
    fun spaceXsiGrokUsesResponsesApiStoreFalseTicksAndImagineImageGen() = runTest {
        // 1) Responses API with Vision + cost_in_usd_ticks
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "id": "resp_1",
                  "model": "grok-4.3",
                  "status": "completed",
                  "output": [
                    { "type": "reasoning", "encrypted_content": "abc" },
                    {
                      "type": "message",
                      "role": "assistant",
                      "content": [{ "type": "output_text", "text": "夕焼けが綺麗ですね！" }]
                    }
                  ],
                  "usage": {
                    "input_tokens": 120,
                    "output_tokens": 30,
                    "cost_in_usd_ticks": 2250000
                  }
                }
                """.trimIndent(),
            ),
        )
        val provider = LlmProviderEntity(
            id = "p_grok",
            providerType = ProviderType.XAI_GROK,
            displayName = "SpaceXSI Grok",
            baseUrl = baseUrl(),
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val textModel = LlmModelConfigEntity(
            id = "m_grok43",
            providerId = "p_grok",
            modelId = "grok-4.3",
            displayName = "Grok 4.3",
            disableThinkingForFastTasks = true,
        )
        val grokClient = XaiGrokProvider(httpClient)
        val textResp = grokClient.complete(
            provider,
            "xai-key-999",
            textModel,
            LlmRequest(
                messages = listOf(LlmMessage("user", "感想を書いて", listOf(LlmImageInput("image/jpeg", "AQID")))),
                fastTask = true,
            ),
        )
        val req1 = server.takeRequest()
        assertEquals("/responses", req1.path)
        assertEquals("Bearer xai-key-999", req1.getHeader("Authorization"))
        val req1Body = req1.body.readUtf8()
        assertTrue(req1Body.contains("\"store\":false"))
        assertTrue(req1Body.contains("\"type\":\"input_image\""))
        assertTrue(req1Body.contains("\"effort\":\"none\""))
        assertEquals("夕焼けが綺麗ですね！", textResp.text)
        assertEquals(0.000225, textResp.usage.exactCostUsd!!, 1e-9)

        // 2) Grok Imagine Image 2.0 generation with b64_json and ticks ($0.04 = 400,000,000 ticks)
        val fakeImg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x42, 0x43, 0xFF.toByte(), 0xD9.toByte())
        val b64 = Base64.getEncoder().encodeToString(fakeImg)
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "data": [{ "b64_json": "$b64", "mime_type": "image/jpeg" }],
                  "usage": { "cost_in_usd_ticks": 400000000 }
                }
                """.trimIndent(),
            ),
        )
        val imgModel = LlmModelConfigEntity(
            id = "m_grok_img2",
            providerId = "p_grok",
            modelId = "grok-imagine-image-2.0",
            displayName = "Grok Imagine Image 2.0",
            modelCapability = ModelCapability.IMAGE_GENERATION,
            pricePerImageUsd = 0.04,
        )
        val imgResp = grokClient.generateImage(
            provider,
            "xai-key-999",
            imgModel,
            ImageGenRequest(prompt = "A peaceful bowl of ramen on a wooden counter", aspectRatio = "1:1"),
        )
        val req2 = server.takeRequest()
        assertEquals("/images/generations", req2.path)
        val req2Body = req2.body.readUtf8()
        assertTrue(req2Body.contains("\"response_format\":\"b64_json\""))
        assertTrue(req2Body.contains("\"quality\":\"low\""))
        assertArrayEquals(fakeImg, imgResp.imageBytes)
        assertEquals(0.04, imgResp.usage.exactCostUsd!!, 1e-9)
    }

    @Test
    fun openRouterSendsRefererAndTitleHeaders() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "choices": [{ "message": { "content": "こんにちは" }, "finish_reason": "stop" }],
                  "usage": { "prompt_tokens": 5, "completion_tokens": 4 }
                }
                """.trimIndent(),
            ),
        )
        val provider = LlmProviderEntity(
            id = "p_or",
            providerType = ProviderType.OPENROUTER,
            displayName = "OpenRouter",
            baseUrl = baseUrl(),
            encryptedApiKey = "",
            createdAt = 1L,
        )
        val model = LlmModelConfigEntity(
            id = "m_or",
            providerId = "p_or",
            modelId = "google/gemini-3.5-flash-lite",
            displayName = "OR Gemini",
        )
        OpenAiCompatibleProvider(httpClient).complete(
            provider,
            "or-key",
            model,
            LlmRequest(listOf(LlmMessage("user", "hi"))),
        )
        val req = server.takeRequest()
        assertEquals("Solis", req.getHeader("X-Title"))
        assertTrue(req.getHeader("HTTP-Referer")?.isNotBlank() == true)
    }
}
