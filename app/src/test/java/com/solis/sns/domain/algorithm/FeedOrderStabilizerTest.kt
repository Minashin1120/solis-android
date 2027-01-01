package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class FeedOrderStabilizerTest {
    private fun scored(id: String, score: Double = 0.0) = ScoredPost(
        post = PostEntity(id = id, authorId = "a", content = id, createdAt = 0L),
        analysis = null,
        author = AccountEntity(id = "a", handle = "a", displayName = "a", createdAt = 0L),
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
}
