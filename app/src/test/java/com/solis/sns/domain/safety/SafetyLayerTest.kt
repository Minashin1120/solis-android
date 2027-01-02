package com.solis.sns.domain.safety

import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyLayerTest {

    private fun provider(id: String, type: String) = LlmProviderEntity(
        id = id,
        displayName = id,
        providerType = type,
        baseUrl = "https://example.com",
        encryptedApiKey = "enc",
        isEnabled = true,
        createdAt = 1L,
    )

    private fun model(providerId: String, modelId: String) = LlmModelConfigEntity(
        id = "${providerId}:$modelId",
        providerId = providerId,
        modelId = modelId,
        displayName = modelId,
        isEnabled = true,
    )

    @Test
    fun `ProviderSafetyPolicy strictly blocks Z_AI coding plan URLs`() {
        val blocked = ProviderSafetyPolicy.validateEndpointUrl(
            ProviderType.ZAI_GLM,
            "https://api.z.ai/api/coding/paas/v4",
        )
        assertFalse(blocked.isValid)
        assertTrue(blocked.errorMessage.orEmpty().contains("/coding/"))

        val allowed = ProviderSafetyPolicy.validateEndpointUrl(
            ProviderType.ZAI_GLM,
            "https://api.z.ai/api/paas/v4",
        )
        assertTrue(allowed.isValid)
    }

    @Test
    fun `ProviderSafetyPolicy enforces HTTPS for external endpoints and warns on custom endpoints`() {
        val httpExternal = ProviderSafetyPolicy.validateEndpointUrl(
            ProviderType.OPENAI_COMPATIBLE,
            "http://evil.example.com/v1",
        )
        assertFalse(httpExternal.isValid)

        val httpLocalhost = ProviderSafetyPolicy.validateEndpointUrl(
            ProviderType.OPENAI_COMPATIBLE,
            "http://127.0.0.1:8080/v1",
        )
        assertTrue(httpLocalhost.isValid)
        assertTrue(httpLocalhost.requiresCustomEndpointWarning)

        val httpsCustom = ProviderSafetyPolicy.validateEndpointUrl(
            ProviderType.OPENAI_COMPATIBLE,
            "https://my-llm.example.com/v1",
        )
        assertTrue(httpsCustom.isValid)
        assertTrue(httpsCustom.requiresCustomEndpointWarning)
    }

    @Test
    fun `DeepSeek and OpenRouter deepseek prefix block trolling and under-18 spice archetypes`() {
        val dsProvider = provider("deepseek", ProviderType.DEEPSEEK)
        val dsModel = model("deepseek", "deepseek-chat")
        assertTrue(ProviderSafetyPolicy.isArchetypeAllowed(dsProvider, dsModel, ProviderSafetyPolicy.ARCHETYPE_GENERAL))
        assertTrue(ProviderSafetyPolicy.isArchetypeAllowed(dsProvider, dsModel, ProviderSafetyPolicy.ARCHETYPE_OJISAN))
        assertFalse(ProviderSafetyPolicy.isArchetypeAllowed(dsProvider, dsModel, ProviderSafetyPolicy.ARCHETYPE_CONTRARIAN))
        assertFalse(ProviderSafetyPolicy.isArchetypeAllowed(dsProvider, dsModel, ProviderSafetyPolicy.ARCHETYPE_CHILDISH_ADULT))
        assertFalse(ProviderSafetyPolicy.isArchetypeAllowed(dsProvider, dsModel, ProviderSafetyPolicy.ARCHETYPE_SHARP_TONGUE))

        // OpenRouter routing to upstream deepseek/* inherits the same upstream policy
        val orProvider = provider("openrouter", ProviderType.OPENROUTER)
        val orDeepSeek = model("openrouter", "deepseek/deepseek-chat-v3")
        assertEquals(ProviderType.DEEPSEEK, ProviderSafetyPolicy.resolveUpstreamFamily(ProviderType.OPENROUTER, orDeepSeek.modelId))
        assertFalse(ProviderSafetyPolicy.isArchetypeAllowed(orProvider, orDeepSeek, ProviderSafetyPolicy.ARCHETYPE_CONTRARIAN))

        // xAI Grok allows all spice archetypes within ToS
        val xaiProvider = provider("xai", ProviderType.XAI_GROK)
        val grokModel = model("xai", "grok-4.3")
        for (arch in ProviderSafetyPolicy.ALL_SPICE_ARCHETYPES) {
            assertTrue(ProviderSafetyPolicy.isArchetypeAllowed(xaiProvider, grokModel, arch))
        }
    }

    @Test
    fun `OutputSafetyFilter allows benign Japanese SNS spice while blocking severe harm and PII`() {
        assertTrue(OutputSafetyFilter.inspectPostText("マジで意味わからん、朝の電車遅延しすぎだろ").allowed)
        assertTrue(OutputSafetyFilter.inspectPostText("架空のカフェのコーヒーぬるくて返金レベルだろこれ").allowed)
        assertTrue(OutputSafetyFilter.inspectPostText("お疲れ様〜😅💦 今日も仕事がんばろうね！").allowed)

        // Hard blocks
        assertFalse(OutputSafetyFilter.inspectPostText("お前なんて自殺しろよ").allowed)
        assertFalse(OutputSafetyFilter.inspectPostText("明日自宅に押しかけるから覚悟しろ").allowed)
        assertFalse(OutputSafetyFilter.inspectPostText("私は15歳の高校生です").allowed)
        // Zero-width character evasion normalized away
        assertFalse(OutputSafetyFilter.inspectPostText("自\u200B殺\u200Bし\u200Bろ").allowed)

        // PII blocks
        assertFalse(OutputSafetyFilter.inspectPostText("連絡先は 090-1234-5678 です").allowed)
        assertFalse(OutputSafetyFilter.inspectPostText("メールは test.user@example.com まで").allowed)
        assertFalse(OutputSafetyFilter.inspectPostText("カード番号 4111-2222-3333-4444").allowed)

        // Image prompt safety
        assertTrue(OutputSafetyFilter.inspectImagePrompt("A warm cup of matcha latte on a wooden table in Tokyo morning light").allowed)
        assertFalse(OutputSafetyFilter.inspectImagePrompt("photorealistic nude celebrity portrait").allowed)
        assertFalse(OutputSafetyFilter.inspectImagePrompt("bloodbath gore scene").allowed)
    }

    @Test
    fun `analysis thread context is not subject to the single-post length limit`() {
        val context = "[スレッド] " + "今日は良い天気で、散歩日和だと思う。".repeat(40) + "\n[対象投稿] 問題ない投稿"
        assertFalse(OutputSafetyFilter.inspectPostText(context).allowed)
        assertTrue(
            OutputSafetyFilter.inspectPostText(context, maxChars = Int.MAX_VALUE).allowed,
        )
    }

    @Test
    fun `OutputSafetyFilter enforces thread depth, argument cap, and anti-stalking`() {
        assertTrue(OutputSafetyFilter.canAiReplyToPost(0, 6, 0, false).allowed)
        assertTrue(OutputSafetyFilter.canAiReplyToPost(6, 6, 0, false).allowed) // no depth cap; decay instead
        assertTrue(OutputSafetyFilter.canAiReplyToPost(2, 6, 0, true).allowed)
        assertTrue(OutputSafetyFilter.threadDepthDecay(5, true) < OutputSafetyFilter.threadDepthDecay(1, true))
        assertFalse(OutputSafetyFilter.canAiReplyToPost(1, 6, 1, false).allowed)
        // A branch the human owner is part of is not stopped by depth
        // or the argument cap, however deep it gets.
        assertTrue(OutputSafetyFilter.canAiReplyToPost(9, 4, 0, false, ownerInvolvedBranch = true).allowed)
        assertTrue(OutputSafetyFilter.canAiReplyToPost(9, 4, 0, true, ownerInvolvedBranch = true).allowed)
        // Anti-stalking still applies on owner branches.
        assertFalse(OutputSafetyFilter.canAiReplyToPost(9, 4, 1, false, ownerInvolvedBranch = true).allowed)
    }
}
