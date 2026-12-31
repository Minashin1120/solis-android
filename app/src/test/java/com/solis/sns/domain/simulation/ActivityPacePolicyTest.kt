package com.solis.sns.domain.simulation

import com.solis.sns.data.local.prefs.ActivityPace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityPacePolicyTest {

    @Test
    fun `interval never goes below the workmanager floor`() {
        ActivityPace.entries.forEach { pace ->
            assertTrue(ActivityPacePolicy.spec(pace).intervalMinutes >= 15L)
        }
        assertEquals(60L, ActivityPacePolicy.spec(ActivityPace.RELAXED).intervalMinutes)
        assertEquals(30L, ActivityPacePolicy.spec(ActivityPace.NORMAL).intervalMinutes)
        assertEquals(15L, ActivityPacePolicy.spec(ActivityPace.HYPER).intervalMinutes)
    }

    @Test
    fun `faster paces act with more residents and post more often`() {
        val specs = ActivityPace.entries.map { ActivityPacePolicy.spec(it) }
        assertEquals(listOf(1, 3, 4, 6, 8), specs.map { it.actorsPerCycle })
        assertTrue(specs.zipWithNext().all { (a, b) -> b.originalPostProbability > a.originalPostProbability })
        // Expected original posts per hour at the default 120 calls/day.
        assertEquals(3.6, ActivityPacePolicy.expectedOriginalPostsPerHour(ActivityPace.NORMAL, 120), 0.001)
        assertEquals(11.2, ActivityPacePolicy.expectedOriginalPostsPerHour(ActivityPace.LIVELY, 120), 0.001)
        assertEquals(19.2, ActivityPacePolicy.expectedOriginalPostsPerHour(ActivityPace.VERY_LIVELY, 120), 0.001)
    }

    @Test
    fun `daily api limit caps actors so cost cannot run away`() {
        // Default budget caps even the fastest pace at 6 actors per cycle.
        assertEquals(6, ActivityPacePolicy.effectiveActors(ActivityPace.HYPER, activeResidents = 50, dailyApiCallLimit = 120))
        // Raising the budget unlocks the full pace; lowering it throttles.
        assertEquals(8, ActivityPacePolicy.effectiveActors(ActivityPace.HYPER, activeResidents = 50, dailyApiCallLimit = 240))
        assertEquals(3, ActivityPacePolicy.effectiveActors(ActivityPace.HYPER, activeResidents = 50, dailyApiCallLimit = 60))
        assertEquals(2, ActivityPacePolicy.effectiveActors(ActivityPace.HYPER, activeResidents = 50, dailyApiCallLimit = 30))
        // Unlimited budget uses the pace as-is; population still bounds it.
        assertEquals(8, ActivityPacePolicy.effectiveActors(ActivityPace.HYPER, activeResidents = 50, dailyApiCallLimit = 0))
        assertEquals(2, ActivityPacePolicy.effectiveActors(ActivityPace.HYPER, activeResidents = 2, dailyApiCallLimit = 0))
        assertEquals(0, ActivityPacePolicy.effectiveActors(ActivityPace.HYPER, activeResidents = 0, dailyApiCallLimit = 0))
        // A slow pace is never sped up by a large budget.
        assertEquals(1, ActivityPacePolicy.effectiveActors(ActivityPace.RELAXED, activeResidents = 50, dailyApiCallLimit = 0))
    }
}
