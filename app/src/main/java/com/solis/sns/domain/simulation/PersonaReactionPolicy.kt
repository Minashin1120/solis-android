package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity

/**
 * Persona-driven reaction judgment: a resident reacts because the post
 * matches their interests or they can agree / relate to it, not because
 * a flat dice roll said so. Pure scoring over the persona's interest
 * notes (likes, dislikes, fading interests) and the post analysis;
 * no extra LLM call per reaction.
 */
object PersonaReactionPolicy {

    data class Judgment(
        /** 0..1 how much this resident cares about / agrees with the post. */
        val affinity: Double,
        /** 0..1 interest in the topic, separated from agreement. */
        val interest: Double = 0.0,
        /** 0..1 agreement with the post, separated from interest. */
        val agreement: Double = 0.5,
        val likeProbability: Double,
        val repostProbability: Double,
        val replyProbability: Double,
        val followProbability: Double,
        val notInterestedProbability: Double,
    ) {
        /**
         * Expected positive engagement minus not-interested likelihood used to
         * rank a resident's For You feed: posts this resident is more likely to
         * react to float higher, while posts likely to be dismissed sink.
         */
        val expectedReactionScore: Double
            get() = 1.0 * likeProbability +
                1.5 * repostProbability +
                1.8 * replyProbability +
                0.8 * followProbability -
                2.0 * notInterestedProbability
    }

    fun judge(
        resident: AccountEntity,
        interestTopics: List<String>,
        notes: List<PersonaInterestNote>,
        postTopics: List<String>,
        analysis: PostAnalysisEntity?,
        traits: ResidentTraits? = null,
        rebuttalPercent: Int = 30,
        nsfwPercent: Int = 0,
        isAdultPost: Boolean = false,
    ): Judgment {
        val topics = postTopics.map { it.lowercase() }.toSet()
        val likes = (interestTopics + notes.filter { it.kind == "like" && it.freshness != "fading" }
            .map { it.topic }).map { it.lowercase() }.toSet()
        val dislikes = notes.filter { it.kind == "dislike" || it.freshness == "fading" }
            .map { it.topic.lowercase() }.toSet()

        val likeHits = topics.count { it in likes }
        val dislikeHits = topics.count { it in dislikes }
        // Interest: first match matters most, extra matches add less.
        var affinity = when {
            likeHits == 0 -> 0.0
            likeHits == 1 -> 0.45
            else -> 0.45 + 0.15 * (likeHits - 1).coerceAtMost(2)
        }
        affinity -= 0.35 * dislikeHits.coerceAtMost(2)

        // Agreement / relatability from analysis features.
        if (analysis != null) {
            affinity += 0.20 * analysis.relatability
            affinity += 0.10 * ((analysis.sentiment + 1.0) / 2.0)
            affinity += 0.10 * analysis.qualityScore
            affinity += 0.08 * analysis.humor
            // Debate/spice archetypes engage with controversy; others shy away.
            val archetype = resident.archetypeCategory.uppercase()
            affinity += if ("DEBATE" in archetype || "SPICE" in archetype || "CONTROVERS" in archetype) {
                0.18 * analysis.controversy
            } else {
                -0.12 * analysis.controversy
            }
        }
        affinity = affinity.coerceIn(0.0, 1.0)

        // Interest vs agreement, separated: high interest + low agreement
        // drives rebuttal replies/quotes scaled by the rebuttal slider and
        // the resident's rebuttal tendency. Low interest stays ignore.
        var interest = when {
            likeHits == 0 -> 0.15
            likeHits == 1 -> 0.65
            else -> 0.85
        }
        if (isAdultPost) {
            val adultInterest = traits?.adultInterest ?: 0.0
            interest = if (nsfwPercent <= 0) interest * 0.3
            else (interest * 0.4 + adultInterest * (nsfwPercent / 100.0)).coerceIn(0.0, 1.0)
        }
        var agreement = 0.5
        if (analysis != null) {
            agreement = (0.35 + 0.35 * analysis.relatability +
                0.30 * ((analysis.sentiment + 1.0) / 2.0) -
                0.25 * analysis.controversy).coerceIn(0.0, 1.0)
        }
        if (dislikeHits > 0) agreement = (agreement - 0.3 * dislikeHits).coerceIn(0.0, 1.0)
        val rebuttalDrive = interest * (1.0 - agreement) *
            (rebuttalPercent.coerceIn(0, 100) / 100.0) *
            (0.3 + 0.7 * (traits?.rebuttalTendency ?: 0.5))

        val conversational = analysis?.conversational ?: 0.5
        val activity = resident.activityLevel.coerceIn(0.0, 1.0)
        return Judgment(
            affinity = affinity,
            interest = interest,
            agreement = agreement,
            likeProbability = (0.04 + 0.80 * affinity).coerceIn(0.0, 0.92),
            repostProbability = (0.01 + 0.42 * affinity).coerceIn(0.0, 0.55),
            replyProbability = (0.03 + 0.38 * affinity + 0.22 * conversational * affinity +
                0.10 * activity * conversational + 0.55 * rebuttalDrive).coerceIn(0.0, 0.9),
            followProbability = (0.02 + 0.38 * affinity).coerceIn(0.0, 0.50),
            notInterestedProbability = when {
                isAdultPost && (traits?.adultInterest ?: 0.0) < 0.3 -> 0.35
                dislikeHits > 0 -> 0.30
                likeHits > 0 -> 0.01
                affinity >= 0.35 -> 0.03
                else -> 0.12
            },
        )
    }
}
