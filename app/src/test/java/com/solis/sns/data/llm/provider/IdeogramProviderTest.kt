package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.ImageGenRequest
import com.solis.sns.data.llm.LlmCallException
import com.solis.sns.data.llm.ProviderPresets
import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class IdeogramProviderTest {

    private lateinit var server: MockWebServer
    private val httpClient = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun provider() = LlmProviderEntity(
        id = "p_ideogram",
        providerType = ProviderType.IDEOGRAM,
        displayName = "Ideogram",
        baseUrl = server.url("/v2").toString().trimEnd('/'),
        encryptedApiKey = "",
        createdAt = 1L,
    )

    private fun model() = LlmModelConfigEntity(
        id = "m_ideogram_4_6",
        providerId = "p_ideogram",
        modelId = "ideogram-4-6",
        displayName = "Ideogram 4.6",
        modelCapability = ModelCapability.IMAGE_GENERATION,
        supportsVision = false,
        pricePerImageUsd = 0.03,
    )

    @Test
    fun presetRegistersIdeogram46AsImageModel() {
        val preset = ProviderPresets.byType(ProviderType.IDEOGRAM)
        assertEquals("https://api.ideogram.ai/v2", preset.defaultBaseUrl)
        val spec = preset.models.single()
        assertEquals("ideogram-4-6", spec.modelId)
        assertEquals(ModelCapability.IMAGE_GENERATION, spec.capability)
        assertEquals(0.03, spec.pricePerImageUsd, 0.000001)
    }

    @Test
    fun sizeAndQualityMapping() {
        assertEquals("1024x1024", IdeogramProvider.ideogramSize("1:1", "1k"))
        assertEquals("1024x576", IdeogramProvider.ideogramSize("16:9", "1k"))
        assertEquals("2048x2048", IdeogramProvider.ideogramSize("1:1", "2k"))
        assertEquals("low", IdeogramProvider.ideogramQuality("low"))
        assertEquals("very_low", IdeogramProvider.ideogramQuality("turbo"))
    }

    @Test
    fun generateUsesApiKeyHeaderMultipartAndDownloadsImage() = runTest {
        val imageUrl = server.url("/img/result.png").toString()
        server.enqueue(
            MockResponse().setBody(
                """{"generation_kind":"sampling","generation_id":"g1","seed":7,"data":[{"prompt":"p","resolution":"1024x1024","is_image_safe":true,"seed":7,"url":"$imageUrl"}]}""",
            ),
        )
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "image/png")
                .setBody(okio.Buffer().write(byteArrayOf(1, 2, 3))),
        )
        val resp = IdeogramProvider(httpClient).generateImage(
            provider(),
            "test-key",
            model(),
            ImageGenRequest(prompt = "a cat", aspectRatio = "1:1", resolution = "1k", quality = "low"),
        )
        assertEquals("image/png", resp.mimeType)
        assertEquals(3, resp.imageBytes.size)
        val request = server.takeRequest()
        assertEquals("/v2/image/generate/ideogram-4-6", request.path)
        assertEquals("test-key", request.getHeader("Api-Key"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("name=\"prompt\""))
        assertTrue(body.contains("a cat"))
        assertTrue(body.contains("name=\"quality\""))
        assertTrue(body.contains("1024x1024"))
    }

    @Test
    fun unsafeImageIsSafetyRefusal() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"generation_kind":"sampling","generation_id":"g1","seed":7,"data":[{"prompt":"p","resolution":"1024x1024","is_image_safe":false,"seed":7,"url":""}]}""",
            ),
        )
        try {
            IdeogramProvider(httpClient).generateImage(
                provider(),
                "test-key",
                model(),
                ImageGenRequest(prompt = "x"),
            )
            fail("expected SafetyRefusal")
        } catch (e: LlmCallException.SafetyRefusal) {
            assertTrue(e.isSafetyOrPolicyRefusal)
        }
    }

    @Test
    fun promptSafety422IsSafetyRefusalAnd401IsAuthFailure() = runTest {
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":"unsafe"}"""))
        try {
            IdeogramProvider(httpClient).generateImage(
                provider(),
                "test-key",
                model(),
                ImageGenRequest(prompt = "x"),
            )
            fail("expected SafetyRefusal")
        } catch (e: LlmCallException.SafetyRefusal) {
            assertEquals(422, e.httpStatus)
        }
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"bad key"}"""))
        try {
            IdeogramProvider(httpClient).generateImage(
                provider(),
                "bad-key",
                model(),
                ImageGenRequest(prompt = "x"),
            )
            fail("expected AuthOrForbidden")
        } catch (e: LlmCallException.AuthOrForbidden) {
            assertTrue(e.isAuthFailure)
        }
    }
}
