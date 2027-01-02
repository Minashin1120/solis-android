package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyStatus

/**
 * Keeps on-screen feed order stable against background database emissions.
 *
 * - [stabilize]: used for chronological tabs while the user is scrolled away
 *   from the top so existing items keep their positions and new items append
 *   at the end until the user returns to the top or refreshes.
 * - [refreshInPlace]: used for the For You feed once loaded so posts never
 *   reorder or change membership until the user explicitly pulls to refresh.
 *   Existing posts receive updated counts/analysis/author snapshots, while
 *   deleted, safety-hidden, analysis-BLOCKED, or muted/blocked posts (and
 *   reposts/quotes of them) are still removed immediately.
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

    fun refreshInPlace(
        current: List<ScoredPost>,
        postsById: Map<String, PostEntity>,
        analysesByPostId: Map<String, PostAnalysisEntity>,
        accountsById: Map<String, AccountEntity>,
    ): List<ScoredPost> {
        if (current.isEmpty()) return emptyList()
        return current.mapNotNull { scored ->
            val latestPost = postsById[scored.post.id] ?: return@mapNotNull null
            if (latestPost.isHiddenBySafety) return@mapNotNull null
            if (analysesByPostId[latestPost.id]?.safetyStatus == SafetyStatus.BLOCKED) {
                return@mapNotNull null
            }
            val author = accountsById[latestPost.authorId] ?: return@mapNotNull null
            if (author.isMuted || author.isBlocked) return@mapNotNull null

            val targetPost = if (latestPost.repostOfPostId != null) {
                val orig = postsById[latestPost.repostOfPostId] ?: return@mapNotNull null
                if (orig.isHiddenBySafety) return@mapNotNull null
                if (analysesByPostId[orig.id]?.safetyStatus == SafetyStatus.BLOCKED) {
                    return@mapNotNull null
                }
                val origAuthor = accountsById[orig.authorId] ?: return@mapNotNull null
                if (origAuthor.isMuted || origAuthor.isBlocked) return@mapNotNull null
                orig
            } else {
                latestPost
            }

            if (!isQuotedOriginalVisible(targetPost, postsById, analysesByPostId, accountsById)) {
                return@mapNotNull null
            }

            scored.copy(
                post = latestPost,
                analysis = analysesByPostId[latestPost.id] ?: scored.analysis,
                author = author,
            )
        }
    }

    private fun isQuotedOriginalVisible(
        post: PostEntity,
        postsById: Map<String, PostEntity>,
        analysesByPostId: Map<String, PostAnalysisEntity>,
        accountsById: Map<String, AccountEntity>,
    ): Boolean {
        val quotedId = post.quoteOfPostId ?: return true
        val quoted = postsById[quotedId] ?: return true
        if (quoted.isHiddenBySafety) return false
        val quotedAuthor = accountsById[quoted.authorId]
        if (quotedAuthor?.isMuted == true || quotedAuthor?.isBlocked == true) return false
        if (analysesByPostId[quoted.id]?.safetyStatus == SafetyStatus.BLOCKED) return false
        return true
    }
}
