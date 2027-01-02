package com.solis.sns.domain.algorithm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisRetryPolicyTest {

    @Test
    fun retryDelayBacksOffAndCaps() {
        assertEquals(15L * 60 * 1000, AnalysisRetryPolicy.retryDelayMs(1))
        assertEquals(30L * 60 * 1000, AnalysisRetryPolicy.retryDelayMs(2))
        assertEquals(60L * 60 * 1000, AnalysisRetryPolicy.retryDelayMs(3))
        assertEquals(6L * 60 * 60 * 1000, AnalysisRetryPolicy.retryDelayMs(9))
    }

    @Test
    fun nextRetryStopsAtAttemptCap() {
        val now = 1_000_000L
        assertEquals(
            now + AnalysisRetryPolicy.retryDelayMs(1),
            AnalysisRetryPolicy.nextRetryAt(1, now),
        )
        assertTrue(
            AnalysisRetryPolicy.nextRetryAt(AnalysisRetryPolicy.MAX_ATTEMPTS - 1, now) != null,
        )
        assertNull(AnalysisRetryPolicy.nextRetryAt(AnalysisRetryPolicy.MAX_ATTEMPTS, now))
    }
}
