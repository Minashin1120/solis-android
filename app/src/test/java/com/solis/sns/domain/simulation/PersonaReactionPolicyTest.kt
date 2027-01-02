package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaReactionPolicyTest {
    private fun resident(archetype: String = "GENERAL") = AccountEntity(
        id = "ai1", handle = "ai1", displayName = "AI1",
        archetypeCategory = archetype, createdAt = 1L,
    )

    private fun analysis(
        relatability: Double = 0.5,
        controversy: Double = 0.1,
    ) = PostAnalysisEntity(
        postId = "p1", relatability = relatability,
        controversy = controversy, analyzedAt = 1L,
    )

    @Test
    fun `interest match raises like probability`() {
        val matched = PersonaReactionPolicy.judge(
            resident(), listOf("猫"), emptyList(), listOf("猫"), analysis(),
        )
        val unmatched = PersonaReactionPolicy.judge(
            resident(), listOf("猫"), emptyList(), listOf("株"), analysis(),
        )
        assertTrue(matched.likeProbability > unmatched.likeProbability + 0.3)
        assertTrue(matched.notInterestedProbability < unmatched.notInterestedProbability)
    }

    @Test
    fun `dislike lowers affinity and raises not interested`() {
        val notes = listOf(
            PersonaInterestNote("株", kind = "dislike", freshness = "new", note = "", updatedAtMs = 1L),
        )
        val j = PersonaReactionPolicy.judge(
            resident(), emptyList(), notes, listOf("株"), analysis(),
        )
        assertTrue(j.affinity < 0.2)
        assertTrue(j.notInterestedProbability >= 0.3)
    }

    @Test
    fun `relatable post is easier to agree with`() {
        val high = PersonaReactionPolicy.judge(
            resident(), emptyList(), emptyList(), listOf("日常"), analysis(relatability = 0.95),
        )
        val low = PersonaReactionPolicy.judge(
            resident(), emptyList(), emptyList(), listOf("日常"), analysis(relatability = 0.05),
        )
        assertTrue(high.likeProbability > low.likeProbability)
    }

    @Test
    fun `debate archetype engages controversy more than general`() {
        val debate = PersonaReactionPolicy.judge(
            resident("DEBATE"), emptyList(), emptyList(), listOf("政治"),
            analysis(controversy = 0.9),
        )
        val general = PersonaReactionPolicy.judge(
            resident("GENERAL"), emptyList(), emptyList(), listOf("政治"),
            analysis(controversy = 0.9),
        )
        assertTrue(debate.replyProbability > general.replyProbability)
    }

    @Test
    fun `expectedReactionScore ranks likely reactions above dislikes`() {
        val notes = listOf(
            PersonaInterestNote("猫", kind = "like", freshness = "new", note = "", updatedAtMs = 1L),
            PersonaInterestNote("株", kind = "dislike", freshness = "new", note = "", updatedAtMs = 1L),
        )
        val liked = PersonaReactionPolicy.judge(
            resident(), emptyList(), notes, listOf("猫"), analysis(relatability = 0.8),
        )
        val neutral = PersonaReactionPolicy.judge(
            resident(), emptyList(), notes, listOf("天気"), analysis(relatability = 0.5),
        )
        val disliked = PersonaReactionPolicy.judge(
            resident(), emptyList(), notes, listOf("株"), analysis(relatability = 0.5),
        )
        assertTrue(liked.expectedReactionScore > neutral.expectedReactionScore)
        assertTrue(neutral.expectedReactionScore > disliked.expectedReactionScore)
    }
}
