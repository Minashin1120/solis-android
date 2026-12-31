package com.solis.sns.ui.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashAnimationPolicyTest {

    @Test
    fun totalDurationIsAboutOneSecond() {
        assertEquals(1000, SplashAnimationPolicy.TOTAL_DURATION_MS)
    }

    @Test
    fun ringSweepClampsProgress() {
        assertEquals(0f, SplashAnimationPolicy.ringSweepDegrees(-1f), 0f)
        assertEquals(180f, SplashAnimationPolicy.ringSweepDegrees(0.5f), 0f)
        assertEquals(360f, SplashAnimationPolicy.ringSweepDegrees(2f), 0f)
    }

    @Test
    fun dotAppearsInSecondHalf() {
        assertEquals(0f, SplashAnimationPolicy.dotProgress(0.25f), 0f)
        assertEquals(0f, SplashAnimationPolicy.dotProgress(0.5f), 0f)
        assertTrue(SplashAnimationPolicy.dotProgress(0.75f) > 0f)
        assertEquals(1f, SplashAnimationPolicy.dotProgress(1f), 0f)
    }
}
