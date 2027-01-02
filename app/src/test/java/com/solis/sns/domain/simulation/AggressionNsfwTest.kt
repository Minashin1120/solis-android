package com.solis.sns.domain.simulation

import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.llm.provider.ModerationResult
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.safety.SafetyConstitution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AggressionNsfwTest {

    @Test
    fun `slider defaults are aggression 30 rebuttal 30 nsfw 0`() {
        val s = SolisSettings()
        assertEquals(30, s.aggressionPercent)
        assertEquals(30, s.rebuttalPercent)
        assertEquals(0, s.nsfwPercent)
        assertEquals(10, s.abusiveResidentPercent)
        assertEquals(3, s.maxAggressionLevel)
    }

    @Test
    fun `traits draw respects max aggression level and merges into persona json`() {
        val calm = SolisSettings(maxAggressionLevel = 0, abusiveResidentPercent = 100)
        repeat(50) {
            val traits = ResidentTraits.draw(calm, Random(it))
            assertTrue(traits.aggressionCap <= 0.25)
            assertTrue(traits.rebuttalTendency in 0.0..1.0)
            assertTrue(traits.adultInterest in 0.0..1.0)
        }
        val merged = ResidentTraits.mergeIntoPersonaJson(
            """{"displayName":"a"}""",
            ResidentTraits(0.9, 0.8, 0.7),
        )
        assertTrue(merged.contains("displayName"))
        assertTrue(merged.contains("aggressionCap"))
    }

    @Test
    fun `route block thresholds and fail closed`() {
        assertTrue(ModerationResult(allowed = true, checkedByApi = false).routeBlocked)
        assertTrue(
            ModerationResult(
                allowed = true, checkedByApi = true,
                categoryScores = mapOf("sexual" to 0.5, "harassment" to 0.1),
            ).routeBlocked,
        )
        assertTrue(
            ModerationResult(
                allowed = true, checkedByApi = true,
                categoryScores = mapOf("sexual" to 0.1, "harassment" to 0.6),
            ).routeBlocked,
        )
        assertFalse(
            ModerationResult(
                allowed = true, checkedByApi = true,
                categoryScores = mapOf("sexual" to 0.49, "harassment" to 0.49),
            ).routeBlocked,
        )
    }

    @Test
    fun `route blocked families include openrouter upstream and custom names`() {
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENAI, "gpt-5"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.ANTHROPIC, "claude-x"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENROUTER, "openai/gpt-5"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENROUTER, "anthropic/claude-x"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENAI_COMPATIBLE, "my-gpt-clone"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENAI_COMPATIBLE, "o1-mini"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENAI_COMPATIBLE, "o3-mini"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENAI_COMPATIBLE, "o4-mini"))
        assertTrue(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENAI_COMPATIBLE, "chatgpt-4o-latest"))
        assertFalse(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.XAI_GROK, "grok-4"))
        assertFalse(ProviderSafetyPolicy.isRouteBlockedFamily(ProviderType.OPENROUTER, "x-ai/grok-4"))
    }

    @Test
    fun `backfill generation never rolls the adult topic lottery`() {
        // Normal simulation may roll; backfill (topic hint and/or backdated
        // timestamp) must not stamp isAdult on ordinary on-topic posts.
        assertTrue(AdultTopicPolicy.shouldRollAdultTopic(topicHint = null, createdAtOverrideMs = null))
        assertTrue(AdultTopicPolicy.shouldRollAdultTopic(topicHint = "  ", createdAtOverrideMs = null))
        assertFalse(AdultTopicPolicy.shouldRollAdultTopic(topicHint = "イラスト・創作", createdAtOverrideMs = null))
        assertFalse(AdultTopicPolicy.shouldRollAdultTopic(topicHint = null, createdAtOverrideMs = 1_700_000_000_000L))
        assertFalse(
            AdultTopicPolicy.shouldRollAdultTopic(
                topicHint = "イラスト・創作",
                createdAtOverrideMs = 1_700_000_000_000L,
            ),
        )
    }

    @Test
    fun `thread decay decreases with depth and adult constitution keeps absolute lines`() {
        assertTrue(
            OutputSafetyFilter.threadDepthDecay(5, true) <
                OutputSafetyFilter.threadDepthDecay(1, true),
        )
        assertTrue(SafetyConstitution.ADULT_TOPIC_CONSTITUTION.contains("未成年"))
        assertTrue(SafetyConstitution.CORE_SYSTEM_CONSTITUTION.contains("未成年"))
        // Residents must not post about the app's own meta elements
        // (settings screens/files, sliders, parameters, prompts).
        for (constitution in listOf(
            SafetyConstitution.CORE_SYSTEM_CONSTITUTION,
            SafetyConstitution.ADULT_TOPIC_CONSTITUTION,
        )) {
            assertTrue(constitution.contains("設定画面"))
            assertTrue(constitution.contains("設定ファイル"))
            assertTrue(constitution.contains("スライダー"))
            assertTrue(constitution.contains("パラメータ"))
            assertTrue(constitution.contains("メタ要素"))
        }
    }
}
