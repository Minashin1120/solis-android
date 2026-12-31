package com.solis.sns.domain.simulation

import com.solis.sns.data.local.prefs.ActivityPace

/**
 * Posting-frequency knobs for each [ActivityPace].
 *
 * Background cycles run through WorkManager periodic work, whose minimum
 * interval is 15 minutes, so the faster paces raise frequency by letting
 * more residents act per cycle and by raising each actor's original-post
 * probability instead of shortening the interval below that floor.
 *
 * The number of actors per cycle is additionally capped by the daily API
 * call limit ([budgetActorCap]): raising the pace alone cannot run away
 * with API cost, because a small daily budget keeps the actor count small
 * and the quota manager still enforces the limit itself. To use the full
 * actor count of the fastest paces, raise the daily API call limit too.
 */
object ActivityPacePolicy {

    data class Spec(
        /** Background cycle interval. Never below the WorkManager 15-minute floor. */
        val intervalMinutes: Long,
        /** Residents that browse and act in one cycle (before the budget cap). */
        val actorsPerCycle: Int,
        /** Probability that an acting resident writes an original post. */
        val originalPostProbability: Double,
        /** Probability that a new resident spawns in a cycle (below the population cap). */
        val residentGrowthChance: Double,
    )

    fun spec(pace: ActivityPace): Spec = when (pace) {
        ActivityPace.RELAXED -> Spec(60L, 1, 0.45, 0.25)
        ActivityPace.NORMAL -> Spec(30L, 3, 0.60, 0.40)
        ActivityPace.LIVELY -> Spec(15L, 4, 0.70, 0.60)
        ActivityPace.VERY_LIVELY -> Spec(15L, 6, 0.80, 0.75)
        ActivityPace.HYPER -> Spec(15L, 8, 0.90, 0.85)
    }

    /**
     * Maximum actors per cycle allowed by the daily API call limit
     * (0 = unlimited). Each actor can spend several calls per cycle
     * (post, reply, analysis), so the cap grows in tiers with the budget.
     */
    fun budgetActorCap(dailyApiCallLimit: Int): Int = when {
        dailyApiCallLimit <= 0 -> 20
        dailyApiCallLimit <= 30 -> 2
        dailyApiCallLimit <= 60 -> 3
        dailyApiCallLimit <= 120 -> 6
        dailyApiCallLimit <= 240 -> 10
        dailyApiCallLimit <= 600 -> 16
        else -> 20
    }

    /** Actors that actually run this cycle: pace, population, and budget all bound it. */
    fun effectiveActors(pace: ActivityPace, activeResidents: Int, dailyApiCallLimit: Int): Int {
        if (activeResidents <= 0) return 0
        return minOf(spec(pace).actorsPerCycle, activeResidents, budgetActorCap(dailyApiCallLimit))
            .coerceAtLeast(1)
    }

    /**
     * Expected original posts per hour with enough active residents,
     * before budget pauses, safety blocks, and activity-hour filtering.
     */
    fun expectedOriginalPostsPerHour(pace: ActivityPace, dailyApiCallLimit: Int): Double {
        val spec = spec(pace)
        val actors = minOf(spec.actorsPerCycle, budgetActorCap(dailyApiCallLimit))
        return (60.0 / spec.intervalMinutes) * actors * spec.originalPostProbability
    }
}
