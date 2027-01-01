package com.solis.sns.domain.algorithm

/**
 * Keeps the on-screen feed order stable while the user is scrolled away
 * from the top. Re-ranking on every database emission used to reorder
 * visible items mid-scroll, which shifted the scroll position and made
 * the timeline stutter. When [preserveOrder] is true, existing items
 * keep their previous positions (with refreshed contents) and new items
 * are appended at the end; the fresh ranking applies once the user is
 * back at the top.
 */
object FeedOrderStabilizer {
    fun stabilize(
        previous: List<ScoredPost>,
        next: List<ScoredPost>,
        preserveOrder: Boolean,
    ): List<ScoredPost> {
        if (!preserveOrder || previous.isEmpty()) return next
        val nextById = next.associateBy { it.post.id }
        val kept = previous.mapNotNull { nextById[it.post.id] }
        val keptIds = kept.mapTo(HashSet()) { it.post.id }
        return kept + next.filter { it.post.id !in keptIds }
    }
}
