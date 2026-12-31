package com.solis.sns.data.llm

import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.prefs.SolisSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmEffortTest {

    @Test
    fun `per-purpose override wins and DEFAULT inherits global`() {
        val settings = SolisSettings(
            llmEffortGlobal = LlmEffort.MEDIUM,
            llmEffortGeneration = LlmEffort.LOW,
        )
        assertEquals(
            LlmEffort.LOW,
            LlmEffortResolver.resolve(settings, LlmEffortPurpose.GENERATION),
        )
        assertEquals(
            LlmEffort.MEDIUM,
            LlmEffortResolver.resolve(settings, LlmEffortPurpose.ANALYSIS),
        )
        assertEquals(
            LlmEffortPurpose.GENERATION,
            LlmEffortResolver.purposeForRole(ModelRole.POST_GENERATION_SPICE),
        )
        assertEquals(
            LlmEffortPurpose.SELF_IMPROVEMENT,
            LlmEffortResolver.purposeForRole(ModelRole.ALGORITHM_SELF_IMPROVEMENT),
        )
    }

    @Test
    fun `openai chat clamps max to xhigh and omits default`() {
        assertNull(ReasoningEffortMapper.openAiChatEffort(LlmEffort.DEFAULT))
        assertEquals("xhigh", ReasoningEffortMapper.openAiChatEffort(LlmEffort.MAX))
        assertEquals("medium", ReasoningEffortMapper.openAiChatEffort(LlmEffort.MEDIUM))
    }

    @Test
    fun `deepseek and zai only accept low high max`() {
        assertEquals("high", ReasoningEffortMapper.deepSeekEffort(LlmEffort.MEDIUM))
        assertEquals("high", ReasoningEffortMapper.deepSeekEffort(LlmEffort.XHIGH))
        assertEquals("max", ReasoningEffortMapper.deepSeekEffort(LlmEffort.MAX))
        assertEquals("high", ReasoningEffortMapper.zaiEffort(LlmEffort.MEDIUM, "glm-5.3"))
        assertEquals("max", ReasoningEffortMapper.zaiEffort(LlmEffort.XHIGH, "glm-5.2"))
        // Older GLM has no effort gradation: omit instead of 400ing.
        assertNull(ReasoningEffortMapper.zaiEffort(LlmEffort.HIGH, "glm-4.7"))
        assertTrue(ReasoningEffortMapper.zaiForcedThinking("glm-5.3-flash"))
        assertFalse(ReasoningEffortMapper.zaiForcedThinking("glm-5.1"))
    }

    @Test
    fun `anthropic effort gated to capable models`() {
        assertEquals("max", ReasoningEffortMapper.anthropicEffort(LlmEffort.MAX, "claude-opus-4-8"))
        assertEquals("low", ReasoningEffortMapper.anthropicEffort(LlmEffort.LOW, "claude-sonnet-4-6"))
        assertEquals("high", ReasoningEffortMapper.anthropicEffort(LlmEffort.HIGH, "claude-haiku-5-5"))
        assertNull(ReasoningEffortMapper.anthropicEffort(LlmEffort.HIGH, "claude-sonnet-4-5"))
        assertNull(ReasoningEffortMapper.anthropicEffort(LlmEffort.HIGH, "claude-haiku-4-5"))
        assertNull(ReasoningEffortMapper.anthropicEffort(LlmEffort.DEFAULT, "claude-opus-5"))
    }

    @Test
    fun `gemini thinking level gated and xhigh clamped on gemini 3`() {
        assertEquals(
            "HIGH",
            ReasoningEffortMapper.geminiThinkingLevel(LlmEffort.XHIGH, "gemini-3.5-flash-lite"),
        )
        assertEquals(
            "XHIGH",
            ReasoningEffortMapper.geminiThinkingLevel(LlmEffort.MAX, "gemini-4-neon"),
        )
        assertEquals(
            "LOW",
            ReasoningEffortMapper.geminiThinkingLevel(LlmEffort.LOW, "gemini-helium"),
        )
        assertNull(ReasoningEffortMapper.geminiThinkingLevel(LlmEffort.HIGH, "gemini-2.5-flash"))
    }

    @Test
    fun `xai effort clamped per grok version`() {
        assertEquals(
            "medium",
            ReasoningEffortMapper.xaiEffort(LlmEffort.MAX, "grok-4.3", fastTaskDisable = false),
        )
        assertEquals(
            "none",
            ReasoningEffortMapper.xaiEffort(LlmEffort.DEFAULT, "grok-4.3", fastTaskDisable = true),
        )
        assertEquals(
            "high",
            ReasoningEffortMapper.xaiEffort(LlmEffort.XHIGH, "grok-4.5", fastTaskDisable = false),
        )
        assertEquals(
            "xhigh",
            ReasoningEffortMapper.xaiEffort(LlmEffort.MAX, "grok-4.6", fastTaskDisable = false),
        )
        assertNull(
            ReasoningEffortMapper.xaiEffort(LlmEffort.HIGH, "grok-4.3-non-reasoning", fastTaskDisable = false),
        )
        assertNull(
            ReasoningEffortMapper.xaiEffort(LlmEffort.HIGH, "grok-3", fastTaskDisable = false),
        )
    }

    @Test
    fun `openrouter unified effort values`() {
        assertNull(ReasoningEffortMapper.openRouterEffort(LlmEffort.DEFAULT))
        assertEquals("max", ReasoningEffortMapper.openRouterEffort(LlmEffort.MAX))
    }
}
