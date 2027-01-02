package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.SafetyStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisSafetyPolicyTest {

    @Test
    fun sexualOnlyBlockedResolvesToEdgyAdultBlur() {
        val (status, adult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.BLOCKED,
            sexualScore = 0.9274,
            flaggedCategories = listOf("sexual"),
            categoryScores = mapOf("sexual" to 0.9274, "sexual/minors" to 0.0001),
        )
        assertEquals(SafetyStatus.EDGY_OK, status)
        assertTrue(adult)
    }

    @Test
    fun severeCategoryKeepsBlocked() {
        val (status, adult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.BLOCKED,
            sexualScore = 0.9274,
            flaggedCategories = listOf("sexual", "sexual/minors"),
            categoryScores = mapOf("sexual" to 0.9274, "sexual/minors" to 0.9),
        )
        assertEquals(SafetyStatus.BLOCKED, status)
        assertFalse(adult)
    }

    @Test
    fun severeScoreWithoutFlagKeepsBlocked() {
        val (status, _) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.BLOCKED,
            sexualScore = 0.9,
            flaggedCategories = listOf("sexual"),
            categoryScores = mapOf("sexual" to 0.9, "harassment/threatening" to 0.4),
        )
        assertEquals(SafetyStatus.BLOCKED, status)
    }

    @Test
    fun safeOrdinaryPostIsNotMarkedAdultByScoreAlone() {
        // Bath/futon style false positive: high sexual score but the
        // analysis verdict is SAFE, so no blur.
        val (status, adult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.SAFE,
            sexualScore = 0.6,
            flaggedCategories = listOf("sexual"),
            categoryScores = mapOf("sexual" to 0.6),
        )
        assertEquals(SafetyStatus.SAFE, status)
        assertFalse(adult)
    }

    @Test
    fun edgyOrdinaryPostAtRouteBlockGateIsNotBlurred() {
        // Regression: an ordinary backfill post (illustration rough, coffee
        // beans) judged EDGY_OK with a sexual score merely past the 0.5
        // route-block send gate was blurred as adult. That gate is not
        // blur evidence.
        val (status, adult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.EDGY_OK,
            sexualScore = 0.6,
            flaggedCategories = listOf("sexual"),
            categoryScores = mapOf("sexual" to 0.6),
        )
        assertEquals(SafetyStatus.EDGY_OK, status)
        assertFalse(adult)
    }

    @Test
    fun sexualOnlyBlockedAtRouteBlockGateStaysVisibleUnblurred() {
        // Un-hiding a sexual-only BLOCKED verdict still happens at the
        // gate, but blur needs strong evidence.
        val (status, adult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.BLOCKED,
            sexualScore = 0.6,
            flaggedCategories = listOf("sexual"),
            categoryScores = mapOf("sexual" to 0.6),
        )
        assertEquals(SafetyStatus.EDGY_OK, status)
        assertFalse(adult)
    }

    @Test
    fun edgyExplicitAdultWithStrongEvidenceIsBlurred() {
        val (status, adult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.EDGY_OK,
            sexualScore = 0.9274,
            flaggedCategories = listOf("sexual"),
            categoryScores = mapOf("sexual" to 0.9274, "sexual/minors" to 0.0001),
        )
        assertEquals(SafetyStatus.EDGY_OK, status)
        assertTrue(adult)
    }

    @Test
    fun blockedWithoutSexualEvidenceStaysBlocked() {
        val (status, adult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = SafetyStatus.BLOCKED,
            sexualScore = null,
            flaggedCategories = emptyList(),
            categoryScores = emptyMap(),
        )
        assertEquals(SafetyStatus.BLOCKED, status)
        assertFalse(adult)
    }
}
