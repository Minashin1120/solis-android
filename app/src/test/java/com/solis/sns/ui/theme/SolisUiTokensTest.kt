package com.solis.sns.ui.theme

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SolisUiTokensTest {

    @Test
    fun classicModeKeepsFlatEdgeToEdgeLayoutAndDividers() {
        val tokens = SolisUiTokens.forMode(refresh = false)
        assertFalse(tokens.refresh)
        assertEquals(0.dp, tokens.timelineHorizontalMargin)
        assertEquals(0.dp, tokens.postCardVerticalMargin)
        assertEquals(0.dp, tokens.postCardCornerRadius)
        assertEquals(0.dp, tokens.bottomNavCornerRadius)
        assertFalse(tokens.topBarMatchesBackground)
        assertTrue(tokens.useCardDividers)
    }

    @Test
    fun refreshModeUsesRoundedCardsFloatingNavAndNoDividers() {
        val tokens = SolisUiTokens.forMode(refresh = true)
        assertTrue(tokens.refresh)
        assertTrue(tokens.timelineHorizontalMargin > 0.dp)
        assertTrue(tokens.postCardVerticalMargin > 0.dp)
        assertTrue(tokens.postCardCornerRadius > tokens.quotedCardCornerRadius)
        assertTrue(tokens.quotedCardCornerRadius > 0.dp)
        assertTrue(tokens.sectionCardCornerRadius > 0.dp)
        assertTrue(tokens.bottomNavCornerRadius > 0.dp)
        assertTrue(tokens.topBarMatchesBackground)
        assertFalse(tokens.useCardDividers)
    }
}
