package com.solis.sns.domain.algorithm

import kotlin.math.exp
import kotlin.math.pow

/**
 * Detailed per-key interest profile learned from the owner's engagement.
 *
 * Positive and negative evidence accumulate separately ([positiveScore] and
 * [negativeScore] are both magnitudes in `0.0..2.0`) so that, for example,
 * loving a category in general while rejecting one topic inside it does not
 * cancel into a meaningless zero: both facts stay on record and ranking
 * combines them. [eventCounts] keeps the breakdown of which engagement types
 * (like / reply / repost / bookmark / detail-open / dwell / follow /
 * not-interested / ...) produced the profile.
 *
 * Pure logic only: persistence lives in the affinity entities, and this type
 * converts to/from them in [InteractionTracker] and the UI layer.
 */
data class AffinityProfile(
    val positiveScore: Double = 0.0,
    val negativeScore: Double = 0.0,
    val interactionCount: Int = 0,
    val eventCounts: Map<String, Int> = emptyMap(),
    val lastPositiveAt: Long? = null,
    val lastNegativeAt: Long? = null,
    val updatedAt: Long = 0L,
) {
    /** Net score without decay/confidence, for display and legacy storage. */
    val netScore: Double get() = (positiveScore - negativeScore).coerceIn(-2.0, 2.0)
}

/**
 * Engagement signal definitions: how strong each owner action is as evidence
 * of interest (positive) or disinterest (negative), and how fast it moves a
 * profile. Explicit strong actions (reply, repost, follow, not-interested)
 * outweigh passive ones (detail-open, dwell).
 */
object InterestSignals {

    fun reward(eventType: String, dwellTimeMs: Long = 0L): Double = when (eventType) {
        InteractionEventType.LIKE -> 1.0
        InteractionEventType.REPLY -> 1.6
        InteractionEventType.REPOST -> 1.5
        InteractionEventType.QUOTE -> 1.5
        InteractionEventType.BOOKMARK -> 1.35
        InteractionEventType.FOLLOW -> 1.25
        InteractionEventType.DETAIL_OPEN -> 0.45
        InteractionEventType.SEARCH -> 0.35
        InteractionEventType.DWELL -> when {
            dwellTimeMs >= 30_000L -> 0.9
            dwellTimeMs >= 15_000L -> 0.7
            dwellTimeMs >= 5_000L -> 0.35
            dwellTimeMs >= 1_500L -> 0.0 // neutral glance: not recorded as a signal
            else -> -0.25 // glanced and scrolled past: weak negative signal
        }
        InteractionEventType.SKIP -> -0.15
        InteractionEventType.UNLIKE -> -0.4
        InteractionEventType.UNBOOKMARK -> -0.3
        InteractionEventType.UNFOLLOW -> -0.5
        InteractionEventType.NOT_INTERESTED -> -1.7
        InteractionEventType.MUTE -> -1.8
        InteractionEventType.BLOCK -> -2.0
        else -> 0.0
    }

    /** Per-event learning rate: explicit verdicts move the profile fastest. */
    fun learningRate(eventType: String, reward: Double): Double = when (eventType) {
        InteractionEventType.NOT_INTERESTED,
        InteractionEventType.MUTE,
        InteractionEventType.BLOCK -> 0.45
        InteractionEventType.REPLY,
        InteractionEventType.REPOST,
        InteractionEventType.QUOTE,
        InteractionEventType.FOLLOW -> 0.35
        InteractionEventType.LIKE,
        InteractionEventType.BOOKMARK -> 0.30
        InteractionEventType.UNLIKE,
        InteractionEventType.UNBOOKMARK,
        InteractionEventType.UNFOLLOW -> 0.25
        InteractionEventType.DETAIL_OPEN,
        InteractionEventType.SEARCH -> 0.18
        InteractionEventType.DWELL -> if (reward >= 0.0) 0.15 else 0.10
        else -> 0.20
    }
}

object PersonalizationProfile {

    /** Positive interest fades slowly; tastes are sticky. */
    const val POSITIVE_HALF_LIFE_DAYS = 45.0

    /** Negative evidence fades faster so one bad stretch is not a life sentence. */
    const val NEGATIVE_HALF_LIFE_DAYS = 21.0

    const val MAX_SCORE = 2.0

    private const val DAY_MS = 86_400_000.0

    /** How much an opposite-sign signal relieves the other side (never erases it). */
    private const val OPPOSITE_RELIEF = 0.10

    fun decayFactor(ageMs: Long, halfLifeDays: Double): Double {
        if (ageMs <= 0L) return 1.0
        return 0.5.pow(ageMs / DAY_MS / halfLifeDays)
    }

    /** Profile with both sides decayed from [AffinityProfile.updatedAt] to [nowMs]. */
    fun decayed(profile: AffinityProfile, nowMs: Long): AffinityProfile {
        val ageMs = (nowMs - profile.updatedAt).coerceAtLeast(0L)
        if (ageMs == 0L || profile.updatedAt == 0L) return profile
        return profile.copy(
            positiveScore = profile.positiveScore * decayFactor(ageMs, POSITIVE_HALF_LIFE_DAYS),
            negativeScore = profile.negativeScore * decayFactor(ageMs, NEGATIVE_HALF_LIFE_DAYS),
        )
    }

    /**
     * Applies one engagement signal. [strength] scales how much this key
     * learns from the event (e.g. a category x topic composite learns more
     * than the broad category; the author learns less from a single
     * not-interested tap than the topic does).
     */
    fun applySignal(
        profile: AffinityProfile,
        eventType: String,
        reward: Double,
        nowMs: Long,
        strength: Double = 1.0,
    ): AffinityProfile {
        if (reward == 0.0) return profile
        val base = decayed(profile, nowMs)
        val alpha = (InterestSignals.learningRate(eventType, reward) * strength).coerceIn(0.0, 0.9)
        var positive = base.positiveScore
        var negative = base.negativeScore
        if (reward > 0.0) {
            // Saturating increment: repeated likes approach the cap instead
            // of blowing past it, and a weak signal never drags a strong
            // profile down toward itself.
            positive += alpha * reward * (1.0 - positive / (MAX_SCORE * 1.25))
            negative *= (1.0 - OPPOSITE_RELIEF * strength.coerceAtMost(1.0))
        } else {
            negative += alpha * (-reward) * (1.0 - negative / (MAX_SCORE * 1.25))
            positive *= (1.0 - OPPOSITE_RELIEF * strength.coerceAtMost(1.0))
        }
        return base.copy(
            positiveScore = positive.coerceIn(0.0, MAX_SCORE),
            negativeScore = negative.coerceIn(0.0, MAX_SCORE),
            interactionCount = base.interactionCount + 1,
            eventCounts = base.eventCounts + (eventType to ((base.eventCounts[eventType] ?: 0) + 1)),
            lastPositiveAt = if (reward > 0.0) nowMs else base.lastPositiveAt,
            lastNegativeAt = if (reward < 0.0) nowMs else base.lastNegativeAt,
            updatedAt = nowMs,
        )
    }

    /**
     * Score used by ranking: decayed net evidence shrunk by confidence, so a
     * single accidental tap does not outweigh a long history, while a few
     * consistent signals already count substantially.
     */
    fun effectiveScore(profile: AffinityProfile, nowMs: Long): Double {
        val decayed = decayed(profile, nowMs)
        val confidence = 0.4 + 0.6 * (1.0 - exp(-profile.interactionCount / 6.0))
        return ((decayed.positiveScore - decayed.negativeScore) * confidence)
            .coerceIn(-MAX_SCORE, MAX_SCORE)
    }

    // --- Affinity keys -------------------------------------------------------

    /** Category x topic composite key, the most specific level of the profile. */
    fun categoryTopicKey(category: String, topic: String): String =
        "${PostCategories.tag(category)}|topic:${topic.trim().lowercase()}"

    fun isCompositeKey(key: String): Boolean = key.contains("|topic:")

    /** Human-readable label for the Algorithm Insight screen. */
    fun displayLabel(key: String): String {
        if (isCompositeKey(key)) {
            val category = key.substringBefore("|topic:").removePrefix("cat:")
            val topic = key.substringAfter("|topic:")
            return "$category × $topic"
        }
        PostCategories.categoryOfTag(key)?.let { return it }
        return key
    }

    data class WeightedKey(val key: String, val strength: Double)

    /**
     * Keys one post teaches, from broad to specific. Composites learn the
     * most (they pinpoint the exact sub-interest), categories the least per
     * event (they generalize). Counts are capped so one event writes a
     * bounded number of rows.
     */
    fun affinityKeysFor(topics: List<String>, categories: List<String>): List<WeightedKey> {
        val freeTopics = topics
            .filter { PostCategories.categoryOfTag(it) == null }
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(5)
        val cats = categories.filter { PostCategories.isValid(it) }.distinct().take(3)
        val keys = mutableListOf<WeightedKey>()
        freeTopics.forEach { keys += WeightedKey(it, 1.0) }
        cats.forEach { keys += WeightedKey(PostCategories.tag(it), 0.8) }
        for (category in cats.take(2)) {
            for (topic in freeTopics.take(3)) {
                keys += WeightedKey(categoryTopicKey(category, topic), 1.15)
            }
        }
        return keys
    }
}

/**
 * Exposure suppression for a post the owner marked not-interested. Strong at
 * first, decaying with a 14-day half-life toward a small floor: the post is
 * pushed far down the For You feed and deprioritized as an AI reaction /
 * repost target, but never hard-excluded, so exploration can still surface
 * it rarely and a changed mind is not locked out.
 */
object NotInterestedSuppression {

    const val INITIAL_PENALTY = 2.2
    const val PENALTY_FLOOR = 0.35
    const val HALF_LIFE_DAYS = 14.0

    /** Ranking penalty (negative) for a post marked at [markedAtMs]. */
    fun penalty(markedAtMs: Long, nowMs: Long): Double {
        val decay = PersonalizationProfile.decayFactor(
            (nowMs - markedAtMs).coerceAtLeast(0L),
            HALF_LIFE_DAYS,
        )
        return -(PENALTY_FLOOR + (INITIAL_PENALTY - PENALTY_FLOOR) * decay)
    }

    /**
     * Multiplier in `0.25..1.0` applied to AI-resident reaction probabilities
     * (like / repost / reply / follow) and browse-feed scores, so a
     * not-interested post also spreads less through the community.
     */
    fun diffusionMultiplier(markedAtMs: Long, nowMs: Long): Double {
        val decay = PersonalizationProfile.decayFactor(
            (nowMs - markedAtMs).coerceAtLeast(0L),
            HALF_LIFE_DAYS,
        )
        return 1.0 - 0.75 * decay
    }
}
