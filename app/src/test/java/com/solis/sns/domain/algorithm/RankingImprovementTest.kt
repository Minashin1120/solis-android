package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RankingImprovementTest {

    private fun account(id: String) = AccountEntity(
        id = id,
        handle = id,
        displayName = id,
        createdAt = 1L,
    )

    private fun post(id: String, authorId: String, createdAt: Long, content: String = "投稿 $id") =
        PostEntity(id = id, authorId = authorId, content = content, createdAt = createdAt)

    private fun analysis(postId: String, topics: String) = PostAnalysisEntity(
        postId = postId,
        topicsJson = topics,
        analyzedAt = 1L,
    )

    @Test
    fun `weight guard floors prevent bland drift`() {
        val current = RankingWeights(
            controversy = 0.08,
            humor = 0.10,
            relatability = 0.10,
            conversational = 0.10,
            creativity = 0.10,
        )
        val blandProposal = RankingWeights(
            controversy = -1.0,
            humor = -1.0,
            relatability = -1.0,
            conversational = -1.0,
            creativity = -1.0,
            qualityScore = 2.5,
            informativeness = 2.0,
        )
        val guarded = WeightSafetyGuard.guard(current, blandProposal)
        assertTrue(guarded.controversy >= WeightSafetyGuard.MIN_CONTROVERSY_WEIGHT)
        assertTrue(guarded.humor >= WeightSafetyGuard.MIN_HUMOR_WEIGHT)
        assertTrue(guarded.relatability >= WeightSafetyGuard.MIN_RELATABILITY_WEIGHT)
        assertTrue(guarded.conversational >= WeightSafetyGuard.MIN_CONVERSATIONAL_WEIGHT)
        assertTrue(guarded.creativity >= WeightSafetyGuard.MIN_CREATIVITY_WEIGHT)
    }

    @Test
    fun `categories classify and round-trip through tags`() {
        val cats = PostCategories.classify(listOf("ラーメン"), "今日のラーメンうまい")
        assertTrue("食事" in cats)
        assertEquals("食事", PostCategories.categoryOfTag(PostCategories.tag("食事")))
        assertEquals(null, PostCategories.categoryOfTag("ラーメン"))
        assertTrue(PostCategories.ALL.all { PostCategories.isValid(it) })
    }

    @Test
    fun `negative author affinity pushes posts down`() {
        val engine = FeedRankingEngine(random = Random(1))
        val now = 10_000_000L
        val liked = account("ai_liked")
        val disliked = account("ai_disliked")
        val accounts = mapOf(liked.id to liked, disliked.id to disliked)
        val p1 = post("p1", liked.id, now - 60_000)
        val p2 = post("p2", disliked.id, now - 60_000)
        val analyses = mapOf(
            p1.id to analysis(p1.id, "[\"日常\",\"cat:日常\"]"),
            p2.id to analysis(p2.id, "[\"日常\",\"cat:日常\"]"),
        )
        val ranked = engine.rankForHuman(
            posts = listOf(p1, p2),
            analysesByPostId = analyses,
            accountsById = accounts,
            weights = RankingWeights(explorationRate = 0.0),
            topicAffinities = emptyMap(),
            authorAffinities = mapOf(liked.id to 1.0, disliked.id to -1.0),
            nowMs = now,
        )
        assertEquals("p1", ranked.first().post.id)
        assertTrue(ranked[0].score - ranked[1].score > 2.0)
    }

    @Test
    fun `category affinity lifts matching posts`() {
        val engine = FeedRankingEngine(random = Random(1))
        val now = 10_000_000L
        val a1 = account("ai_1")
        val a2 = account("ai_2")
        val accounts = mapOf(a1.id to a1, a2.id to a2)
        val food = post("food", a1.id, now - 60_000, "ラーメン食べた")
        val other = post("other", a2.id, now - 60_000, "会議おわった")
        val analyses = mapOf(
            food.id to analysis(food.id, "[\"ラーメン\",\"cat:食事\"]"),
            other.id to analysis(other.id, "[\"会議\",\"cat:仕事\"]"),
        )
        val ranked = engine.rankForHuman(
            posts = listOf(food, other),
            analysesByPostId = analyses,
            accountsById = accounts,
            weights = RankingWeights(explorationRate = 0.0),
            topicAffinities = mapOf("cat:食事" to 1.5),
            authorAffinities = emptyMap(),
            nowMs = now,
        )
        assertEquals("food", ranked.first().post.id)
    }

    @Test
    fun `in and out of network candidates are mixed`() {
        val engine = FeedRankingEngine(random = Random(1))
        val now = 10_000_000L
        val followed = account("ai_followed")
        val stranger = account("ai_stranger")
        val accounts = mapOf(followed.id to followed, stranger.id to stranger)
        val posts = (1..6).map { post("in$it", followed.id, now - it * 60_000L) } +
            (1..3).map { post("out$it", stranger.id, now - it * 60_000L) }
        val analyses = posts.associate { it.id to analysis(it.id, "[\"日常\",\"cat:日常\"]") }
        val ranked = engine.rankForHuman(
            posts = posts,
            analysesByPostId = analyses,
            accountsById = accounts,
            weights = RankingWeights(explorationRate = 0.0),
            topicAffinities = emptyMap(),
            authorAffinities = emptyMap(),
            followingIds = setOf(followed.id),
            nowMs = now,
        )
        val top6Authors = ranked.take(6).map { it.post.authorId }
        assertTrue("out-of-network should appear near top: $top6Authors", stranger.id in top6Authors)
        assertTrue("in-network should still lead: $top6Authors", followed.id in top6Authors)
    }
}
