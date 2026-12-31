package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PersonalizationProfileTest {

    private val dayMs = 86_400_000L
    private val now = 100 * dayMs

    @Test
    fun `positive and negative evidence are kept separately`() {
        var profile = AffinityProfile()
        repeat(3) {
            profile = PersonalizationProfile.applySignal(
                profile, InteractionEventType.LIKE,
                InterestSignals.reward(InteractionEventType.LIKE), now,
            )
        }
        val positiveBefore = profile.positiveScore
        profile = PersonalizationProfile.applySignal(
            profile, InteractionEventType.NOT_INTERESTED,
            InterestSignals.reward(InteractionEventType.NOT_INTERESTED), now,
        )
        assertTrue(profile.positiveScore > 0.0)
        assertTrue(profile.negativeScore > 0.0)
        // One rejection relieves but does not erase the positive history.
        assertTrue(profile.positiveScore > positiveBefore * 0.8)
        assertEquals(3, profile.eventCounts[InteractionEventType.LIKE])
        assertEquals(1, profile.eventCounts[InteractionEventType.NOT_INTERESTED])
        assertEquals(4, profile.interactionCount)
    }

    @Test
    fun `explicit signals outweigh passive ones`() {
        fun after(event: String, dwell: Long = 0L): AffinityProfile =
            PersonalizationProfile.applySignal(
                AffinityProfile(), event, InterestSignals.reward(event, dwell), now,
            )
        assertTrue(
            after(InteractionEventType.REPLY).positiveScore >
                after(InteractionEventType.LIKE).positiveScore,
        )
        assertTrue(
            after(InteractionEventType.LIKE).positiveScore >
                after(InteractionEventType.DETAIL_OPEN).positiveScore,
        )
        assertTrue(
            after(InteractionEventType.DETAIL_OPEN).positiveScore >
                after(InteractionEventType.DWELL, 10_000L).positiveScore,
        )
        assertTrue(
            after(InteractionEventType.NOT_INTERESTED).negativeScore >
                after(InteractionEventType.DWELL, 800L).negativeScore,
        )
        assertTrue(InterestSignals.reward(InteractionEventType.FOLLOW) > 0.0)
        assertTrue(InterestSignals.reward(InteractionEventType.UNFOLLOW) < 0.0)
    }

    @Test
    fun `scores saturate and decay over time`() {
        var profile = AffinityProfile()
        repeat(50) {
            profile = PersonalizationProfile.applySignal(
                profile, InteractionEventType.REPLY,
                InterestSignals.reward(InteractionEventType.REPLY), now,
            )
        }
        assertTrue(profile.positiveScore <= PersonalizationProfile.MAX_SCORE)

        val fresh = PersonalizationProfile.effectiveScore(profile, now)
        val after45Days = PersonalizationProfile.effectiveScore(profile, now + 45 * dayMs)
        assertTrue(after45Days < fresh)
        // Positive half-life is 45 days: roughly half remains.
        assertEquals(fresh / 2, after45Days, 0.05)

        val negative = PersonalizationProfile.applySignal(
            AffinityProfile(), InteractionEventType.NOT_INTERESTED,
            InterestSignals.reward(InteractionEventType.NOT_INTERESTED), now,
        )
        val negFresh = PersonalizationProfile.effectiveScore(negative, now)
        val negAfter21Days = PersonalizationProfile.effectiveScore(negative, now + 21 * dayMs)
        assertTrue(negFresh < 0.0)
        assertEquals(negFresh / 2, negAfter21Days, 0.05)
    }

    @Test
    fun `confidence shrinks a single signal`() {
        val single = PersonalizationProfile.applySignal(
            AffinityProfile(), InteractionEventType.LIKE,
            InterestSignals.reward(InteractionEventType.LIKE), now,
        )
        assertTrue(
            PersonalizationProfile.effectiveScore(single, now) < single.positiveScore,
        )
    }

    @Test
    fun `affinity keys include topic category and composite with strengths`() {
        val keys = PersonalizationProfile.affinityKeysFor(
            topics = listOf("ラーメン", "cat:食事"),
            categories = listOf("食事"),
        )
        val byKey = keys.associate { it.key to it.strength }
        assertEquals(1.0, byKey["ラーメン"]!!, 0.001)
        assertEquals(0.8, byKey["cat:食事"]!!, 0.001)
        assertEquals(1.15, byKey["cat:食事|topic:ラーメン"]!!, 0.001)
        assertEquals(
            "食事 × ラーメン",
            PersonalizationProfile.displayLabel("cat:食事|topic:ラーメン"),
        )
    }

    @Test
    fun `not interested penalty is strong, decays, and never fully excludes`() {
        val fresh = NotInterestedSuppression.penalty(now, now)
        val after14Days = NotInterestedSuppression.penalty(now, now + 14 * dayMs)
        val afterYear = NotInterestedSuppression.penalty(now, now + 365 * dayMs)
        assertEquals(-NotInterestedSuppression.INITIAL_PENALTY, fresh, 0.001)
        assertTrue(after14Days > fresh)
        assertTrue(afterYear > after14Days)
        // Floor: still slightly suppressed, but finite so exploration can win.
        assertEquals(-NotInterestedSuppression.PENALTY_FLOOR, afterYear, 0.01)

        assertEquals(0.25, NotInterestedSuppression.diffusionMultiplier(now, now), 0.001)
        val later = NotInterestedSuppression.diffusionMultiplier(now, now + 14 * dayMs)
        assertTrue(later in 0.25..1.0)
        assertTrue(later > 0.25)
        assertEquals(
            1.0,
            NotInterestedSuppression.diffusionMultiplier(now, now + 365 * dayMs),
            0.01,
        )
    }

    @Test
    fun `not interested post sinks in human ranking but stays in the list`() {
        val engine = FeedRankingEngine(random = Random(1))
        val author = AccountEntity(id = "ai_1", handle = "ai_1", displayName = "ai_1", createdAt = 1L)
        val marked = PostEntity(id = "marked", authorId = author.id, content = "投稿", createdAt = now - 60_000)
        val plain = PostEntity(id = "plain", authorId = author.id, content = "投稿", createdAt = now - 60_000)
        val analyses = listOf(marked, plain).associate {
            it.id to PostAnalysisEntity(postId = it.id, topicsJson = "[\"日常\",\"cat:日常\"]", analyzedAt = 1L)
        }
        val ranked = engine.rankForHuman(
            posts = listOf(marked, plain),
            analysesByPostId = analyses,
            accountsById = mapOf(author.id to author),
            weights = RankingWeights(explorationRate = 0.0),
            topicAffinities = emptyMap(),
            authorAffinities = emptyMap(),
            notInterestedPosts = mapOf(marked.id to now),
            nowMs = now,
        )
        assertEquals(2, ranked.size)
        assertEquals("plain", ranked.first().post.id)
        assertTrue(ranked[0].score - ranked[1].score > 2.0)
    }

    @Test
    fun `composite affinity lifts the specific sub-interest`() {
        val engine = FeedRankingEngine(random = Random(1))
        val a1 = AccountEntity(id = "ai_1", handle = "ai_1", displayName = "ai_1", createdAt = 1L)
        val a2 = AccountEntity(id = "ai_2", handle = "ai_2", displayName = "ai_2", createdAt = 1L)
        val ramen = PostEntity(id = "ramen", authorId = a1.id, content = "ラーメン", createdAt = now - 60_000)
        val cafe = PostEntity(id = "cafe", authorId = a2.id, content = "カフェ", createdAt = now - 60_000)
        val analyses = mapOf(
            ramen.id to PostAnalysisEntity(
                postId = ramen.id, topicsJson = "[\"ラーメン\",\"cat:食事\"]", analyzedAt = 1L,
            ),
            cafe.id to PostAnalysisEntity(
                postId = cafe.id, topicsJson = "[\"カフェ\",\"cat:食事\"]", analyzedAt = 1L,
            ),
        )
        // Same broad category for both; only the composite differs.
        val ranked = engine.rankForHuman(
            posts = listOf(cafe, ramen),
            analysesByPostId = analyses,
            accountsById = mapOf(a1.id to a1, a2.id to a2),
            weights = RankingWeights(explorationRate = 0.0),
            topicAffinities = mapOf("cat:食事|topic:ラーメン" to 1.5),
            authorAffinities = emptyMap(),
            nowMs = now,
        )
        assertEquals("ramen", ranked.first().post.id)
    }

    @Test
    fun `not interested post sinks in AI browse feed`() {
        val engine = FeedRankingEngine(random = Random(1))
        val viewer = AccountEntity(
            id = "viewer", handle = "viewer", displayName = "viewer",
            interestTopicsJson = "[\"日常\"]", createdAt = 1L,
        )
        val author = AccountEntity(id = "ai_1", handle = "ai_1", displayName = "ai_1", createdAt = 1L)
        val marked = PostEntity(id = "marked", authorId = author.id, content = "日常の投稿", createdAt = now - 60_000)
        val plain = PostEntity(id = "plain", authorId = author.id, content = "日常の投稿", createdAt = now - 60_000)
        val analyses = listOf(marked, plain).associate {
            it.id to PostAnalysisEntity(postId = it.id, topicsJson = "[\"日常\",\"cat:日常\"]", analyzedAt = 1L)
        }
        val feed = engine.buildAiBrowseFeed(
            viewerAi = viewer,
            mode = AiBrowseMode.FOR_YOU,
            posts = listOf(marked, plain),
            analysesByPostId = analyses,
            accountsById = mapOf(viewer.id to viewer, author.id to author),
            viewerFollowingIds = emptySet(),
            weights = RankingWeights(explorationRate = 0.0),
            nowMs = now,
            notInterestedPosts = mapOf(marked.id to now),
        )
        assertEquals("plain", feed.first().post.id)
    }
}
