package com.solis.sns.domain.algorithm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeenPostsTest {

    @Test
    fun `half visible counts, less than half does not`() {
        assertTrue(SeenPostPolicy.isSufficientlyVisible(visiblePx = 100, itemPx = 200, viewportPx = 800))
        assertFalse(SeenPostPolicy.isSufficientlyVisible(visiblePx = 99, itemPx = 200, viewportPx = 800))
        assertFalse(SeenPostPolicy.isSufficientlyVisible(visiblePx = 0, itemPx = 200, viewportPx = 800))
    }

    @Test
    fun `card taller than viewport counts at half the viewport`() {
        // A 2000px card in an 800px viewport can never be half visible;
        // a 400px visible slice (half the viewport) is enough.
        assertTrue(SeenPostPolicy.isSufficientlyVisible(visiblePx = 400, itemPx = 2000, viewportPx = 800))
        assertFalse(SeenPostPolicy.isSufficientlyVisible(visiblePx = 399, itemPx = 2000, viewportPx = 800))
    }

    @Test
    fun `tracker reports after one continuous second, once`() {
        val tracker = SeenVisibilityTracker()
        assertEquals(emptyList<String>(), tracker.onSample(0L, setOf("p1")))
        assertEquals(emptyList<String>(), tracker.onSample(999L, setOf("p1")))
        assertEquals(listOf("p1"), tracker.onSample(1_000L, setOf("p1")))
        // Never reported twice in the same session.
        assertEquals(emptyList<String>(), tracker.onSample(5_000L, setOf("p1")))
    }

    @Test
    fun `leaving the visible set resets the clock`() {
        val tracker = SeenVisibilityTracker()
        tracker.onSample(0L, setOf("p1"))
        tracker.onSample(900L, emptySet())
        // Back on screen: the earlier 900ms glimpse does not add up.
        assertEquals(emptyList<String>(), tracker.onSample(1_000L, setOf("p1")))
        assertEquals(emptyList<String>(), tracker.onSample(1_999L, setOf("p1")))
        assertEquals(listOf("p1"), tracker.onSample(2_000L, setOf("p1")))
    }

    @Test
    fun `fast scroll past never becomes seen`() {
        val tracker = SeenVisibilityTracker()
        // Each post is sufficiently visible for a single 200ms sample.
        for (i in 0 until 10) {
            assertEquals(
                emptyList<String>(),
                tracker.onSample(i * 200L, setOf("p$i")),
            )
        }
    }

    @Test
    fun `clearPendingVisibility resets active timers without forgetting reported ids`() {
        val tracker = SeenVisibilityTracker()
        tracker.onSample(0L, setOf("p1"))
        assertEquals(listOf("p1"), tracker.onSample(1_000L, setOf("p1")))
        tracker.onSample(1_200L, setOf("p2"))
        // Simulate tab switch or app pause.
        tracker.clearPendingVisibility()
        // Returning 2s later must not immediately mark p2 seen, nor re-report p1.
        assertEquals(emptyList<String>(), tracker.onSample(3_200L, setOf("p1", "p2")))
        assertEquals(listOf("p2"), tracker.onSample(4_200L, setOf("p1", "p2")))
    }
}
