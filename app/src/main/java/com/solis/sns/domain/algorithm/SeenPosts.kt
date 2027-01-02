package com.solis.sns.domain.algorithm

/**
 * When a recommended-feed card counts as "seen" for the human owner.
 *
 * A post is recorded as seen once at least half of it (or, for a card
 * taller than the viewport, a visible slice at least half the viewport
 * tall) has stayed on screen continuously for [MIN_VISIBLE_DURATION_MS].
 * Fast scroll-pasts therefore do not count, while anything the owner
 * actually had in front of them does. Seen posts are permanently
 * excluded from that viewer's recommended candidates; AI residents get
 * the same treatment for the For You sample they browse each cycle
 * (see `SimulationEngine`), recorded in the same `seen_posts` table.
 */
object SeenPostPolicy {
    /** Fraction of the card (capped at the viewport) that must be visible. */
    const val MIN_VISIBLE_FRACTION = 0.5

    /** How long the card must stay sufficiently visible, continuously. */
    const val MIN_VISIBLE_DURATION_MS = 1_000L

    fun isSufficientlyVisible(visiblePx: Int, itemPx: Int, viewportPx: Int): Boolean {
        if (visiblePx <= 0 || itemPx <= 0 || viewportPx <= 0) return false
        val basisPx = minOf(itemPx, viewportPx)
        return visiblePx >= basisPx * MIN_VISIBLE_FRACTION
    }
}

/**
 * Turns periodic visibility samples into one-shot seen events.
 *
 * Feed it the set of post IDs that are sufficiently visible right now
 * (see [SeenPostPolicy.isSufficientlyVisible]); it returns the IDs that
 * have now been continuously visible for the required duration and have
 * not been reported before. Leaving the sufficiently-visible set resets
 * a post's clock, so brief repeated glimpses never add up to seen.
 */
class SeenVisibilityTracker(
    private val minDurationMs: Long = SeenPostPolicy.MIN_VISIBLE_DURATION_MS,
) {
    private val visibleSinceMs = mutableMapOf<String, Long>()
    private val reportedIds = mutableSetOf<String>()

    fun onSample(nowMs: Long, sufficientlyVisibleIds: Set<String>): List<String> {
        visibleSinceMs.keys.retainAll(sufficientlyVisibleIds)
        val newlySeen = mutableListOf<String>()
        for (postId in sufficientlyVisibleIds) {
            if (postId in reportedIds) continue
            val sinceMs = visibleSinceMs.getOrPut(postId) { nowMs }
            if (nowMs - sinceMs >= minDurationMs) {
                reportedIds += postId
                visibleSinceMs.remove(postId)
                newlySeen += postId
            }
        }
        return newlySeen
    }

    /** Clears in-progress visibility clocks (e.g. on tab switch or app pause) while keeping reported IDs. */
    fun clearPendingVisibility() {
        visibleSinceMs.clear()
    }

    fun reset() {
        visibleSinceMs.clear()
        reportedIds.clear()
    }
}
