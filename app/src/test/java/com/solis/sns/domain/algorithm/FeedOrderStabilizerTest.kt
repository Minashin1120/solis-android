package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedOrderStabilizerTest {
    private fun account(
        id: String = "a",
        displayName: String = id,
        isMuted: Boolean = false,
        isBlocked: Boolean = false,
    ) = AccountEntity(
        id = id,
        handle = id,
        displayName = displayName,
        isMuted = isMuted,
        isBlocked = isBlocked,
        createdAt = 0L,
    )

    private fun scored(
        id: String,
        score: Double = 0.0,
        author: AccountEntity = account(),
        post: PostEntity = PostEntity(id = id, authorId = author.id, content = id, createdAt = 0L),
    ) = ScoredPost(
        post = post,
        analysis = null,
        author = author,
        score = score,
    )

    @Test
    fun preservesOrderAndAppendsNewWhileScrolled() {
        val previous = listOf(scored("1"), scored("2"), scored("3"))
        val next = listOf(scored("4"), scored("3", 9.0), scored("1"))
        val result = FeedOrderStabilizer.stabilize(previous, next, preserveOrder = true)
        assertEquals(listOf("1", "3", "4"), result.map { it.post.id })
        assertEquals(9.0, result[1].score, 0.0)
    }

    @Test
    fun appliesFreshRankingAtTop() {
        val previous = listOf(scored("1"), scored("2"))
        val next = listOf(scored("2"), scored("1"))
        assertEquals(next, FeedOrderStabilizer.stabilize(previous, next, preserveOrder = false))
    }

    @Test
    fun refreshInPlaceKeepsOrderAndIgnoresNewPosts() {
        val author = account("a", displayName = "Old Name")
        val current = listOf(scored("1", author = author), scored("2", author = author))
        val updatedAuthor = author.copy(displayName = "New Name")
        val post1Updated = current[0].post.copy(likeCount = 5)
        val post2Updated = current[1].post.copy(replyCount = 2)
        val newPost = PostEntity(id = "3", authorId = "a", content = "new", createdAt = 10L)
        val analysis1 = PostAnalysisEntity(postId = "1", analyzedAt = 100L)

        val result = FeedOrderStabilizer.refreshInPlace(
            current = current,
            postsById = mapOf("1" to post1Updated, "2" to post2Updated, "3" to newPost),
            analysesByPostId = mapOf("1" to analysis1),
            accountsById = mapOf("a" to updatedAuthor),
        )

        assertEquals(listOf("1", "2"), result.map { it.post.id })
        assertEquals(5, result[0].post.likeCount)
        assertEquals(2, result[1].post.replyCount)
        assertEquals("New Name", result[0].author.displayName)
        assertEquals(analysis1, result[0].analysis)
    }

    @Test
    fun refreshInPlaceDropsDeletedHiddenBlockedAndMutedPosts() {
        val okAuthor = account("ok")
        val mutedAuthor = account("muted", isMuted = true)
        val blockedAuthor = account("blocked", isBlocked = true)

        val pOk = PostEntity(id = "ok", authorId = "ok", content = "ok", createdAt = 0L)
        val pDeleted = PostEntity(id = "deleted", authorId = "ok", content = "del", createdAt = 0L)
        val pSafetyHidden = PostEntity(id = "hidden", authorId = "ok", content = "h", isHiddenBySafety = true, createdAt = 0L)
        val pAnalysisBlocked = PostEntity(id = "ab", authorId = "ok", content = "ab", createdAt = 0L)
        val pMuted = PostEntity(id = "m", authorId = "muted", content = "m", createdAt = 0L)
        val pBlocked = PostEntity(id = "b", authorId = "blocked", content = "b", createdAt = 0L)
        val pRepostOfHidden = PostEntity(id = "rp", authorId = "ok", content = "", repostOfPostId = "hidden", createdAt = 0L)
        val pQuoteOfMuted = PostEntity(id = "qt", authorId = "ok", content = "qt", quoteOfPostId = "m", createdAt = 0L)

        val current = listOf(
            scored("ok", author = okAuthor, post = pOk),
            scored("deleted", author = okAuthor, post = pDeleted),
            scored("hidden", author = okAuthor, post = pSafetyHidden.copy(isHiddenBySafety = false)),
            scored("ab", author = okAuthor, post = pAnalysisBlocked),
            scored("m", author = mutedAuthor.copy(isMuted = false), post = pMuted),
            scored("b", author = blockedAuthor.copy(isBlocked = false), post = pBlocked),
            scored("rp", author = okAuthor, post = pRepostOfHidden),
            scored("qt", author = okAuthor, post = pQuoteOfMuted),
        )

        val result = FeedOrderStabilizer.refreshInPlace(
            current = current,
            postsById = mapOf(
                "ok" to pOk,
                "hidden" to pSafetyHidden,
                "ab" to pAnalysisBlocked,
                "m" to pMuted,
                "b" to pBlocked,
                "rp" to pRepostOfHidden,
                "qt" to pQuoteOfMuted,
            ),
            analysesByPostId = mapOf(
                "ab" to PostAnalysisEntity(postId = "ab", safetyStatus = SafetyStatus.BLOCKED, analyzedAt = 1L),
            ),
            accountsById = mapOf(
                "ok" to okAuthor,
                "muted" to mutedAuthor,
                "blocked" to blockedAuthor,
            ),
        )

        assertEquals(listOf("ok"), result.map { it.post.id })
    }
}
