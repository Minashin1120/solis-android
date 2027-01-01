package com.solis.sns.domain.algorithm

import kotlinx.serialization.Serializable

@Serializable
data class RankingWeights(
    val sentiment: Double = 0.05,
    val informativeness: Double = 0.35,
    val humor: Double = 0.75,
    val relatability: Double = 0.45,
    val controversy: Double = 0.45,
    val creativity: Double = 0.70,
    val conversational: Double = 0.60,
    val depth: Double = 0.35,
    val qualityScore: Double = 0.35,
    val topicAffinity: Double = 1.20,
    val authorAffinity: Double = 1.00,
    val socialEngagement: Double = 0.55,
    val freshness: Double = 0.70,
    val freshnessDecayLambdaPerHour: Double = 0.06,
    val explorationRate: Double = 0.35,
)

/**
 * Layer 4 Safety: Prevents radicalization and runaway drift in LLM-proposed ranking weights.
 * Enforces:
 * - Max step delta per optimization cycle: +/- 0.25
 * - Controversy upper cap: <= +0.80, and a floor so self-improvement
 *   cannot drift the feed toward uniformly bland content
 * - Quality lower floor: >= +0.20
 * - Floors for humor / relatability / conversational / creativity so the
 *   objective stays engagement- and human-likeness-oriented, not
 *   quality/informativeness-only
 * - Exploration rate floor: >= 0.20
 */
object WeightSafetyGuard {
    const val MAX_STEP_DELTA = 0.25
    const val MAX_CONTROVERSY_WEIGHT = 0.80
    const val MIN_CONTROVERSY_WEIGHT = 0.25
    const val MIN_HUMOR_WEIGHT = 0.40
    const val MIN_RELATABILITY_WEIGHT = 0.30
    const val MIN_CONVERSATIONAL_WEIGHT = 0.35
    const val MIN_CREATIVITY_WEIGHT = 0.40
    const val MIN_QUALITY_WEIGHT = 0.20
    const val MIN_EXPLORATION_RATE = 0.20
    const val MAX_EXPLORATION_RATE = 0.60

    private fun clampStep(current: Double, proposed: Double, minVal: Double, maxVal: Double): Double {
        val safeProposed = if (proposed.isFinite()) proposed else current
        val stepped = safeProposed.coerceIn(current - MAX_STEP_DELTA, current + MAX_STEP_DELTA)
        return stepped.coerceIn(minVal, maxVal)
    }

    fun guard(current: RankingWeights, proposed: RankingWeights): RankingWeights = RankingWeights(
        sentiment = clampStep(current.sentiment, proposed.sentiment, -1.5, 1.5),
        informativeness = clampStep(current.informativeness, proposed.informativeness, -0.5, 2.0),
        humor = clampStep(current.humor, proposed.humor, MIN_HUMOR_WEIGHT, 2.0),
        relatability = clampStep(current.relatability, proposed.relatability, MIN_RELATABILITY_WEIGHT, 2.0),
        controversy = clampStep(current.controversy, proposed.controversy, MIN_CONTROVERSY_WEIGHT, MAX_CONTROVERSY_WEIGHT),
        creativity = clampStep(current.creativity, proposed.creativity, MIN_CREATIVITY_WEIGHT, 2.0),
        conversational = clampStep(current.conversational, proposed.conversational, MIN_CONVERSATIONAL_WEIGHT, 2.0),
        depth = clampStep(current.depth, proposed.depth, -0.5, 2.0),
        qualityScore = clampStep(current.qualityScore, proposed.qualityScore, MIN_QUALITY_WEIGHT, 2.5),
        topicAffinity = clampStep(current.topicAffinity, proposed.topicAffinity, 0.1, 2.5),
        authorAffinity = clampStep(current.authorAffinity, proposed.authorAffinity, 0.1, 2.5),
        socialEngagement = clampStep(current.socialEngagement, proposed.socialEngagement, 0.0, 1.8),
        freshness = clampStep(current.freshness, proposed.freshness, 0.1, 2.0),
        freshnessDecayLambdaPerHour = clampStep(
            current.freshnessDecayLambdaPerHour,
            proposed.freshnessDecayLambdaPerHour,
            0.03,
            0.50,
        ),
        explorationRate = clampStep(
            current.explorationRate,
            proposed.explorationRate,
            MIN_EXPLORATION_RATE,
            MAX_EXPLORATION_RATE,
        ),
    )
}
