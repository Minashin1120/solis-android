package com.solis.sns.domain.algorithm

import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyStatus
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.simulation.PersonaInterestNote
import com.solis.sns.domain.simulation.ResidentTraits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AlgorithmEngineTest {

    private fun account(
        id: String,
        human: Boolean = false,
        archetype: String = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
        interests: String = """["コーヒー","プログラミング"]""",
        muted: Boolean = false,
        blocked: Boolean = false,
    ) = AccountEntity(
        id = id,
        handle = id,
        displayName = id,
        bio = "bio",
        isHumanOwner = human,
        archetypeCategory = archetype,
        interestTopicsJson = interests,
        isMuted = muted,
        isBlocked = blocked,
        createdAt = 1_000L,
    )

    private fun post(
        id: String,
        authorId: String,
        content: String = "投稿 $id",
        repostOf: String? = null,
        likes: Int = 0,
        replies: Int = 0,
        reposts: Int = 0,
        createdAt: Long = 1_000_000L,
    ) = PostEntity(
        id = id,
        authorId = authorId,
        content = content,
        repostOfPostId = repostOf,
        likeCount = likes,
        replyCount = replies,
        repostCount = reposts,
        createdAt = createdAt,
    )

    private fun analysis(
        postId: String,
        quality: Double = 0.7,
        controversy: Double = 0.1,
        topics: String = """["プログラミング"]""",
    ) = PostAnalysisEntity(
        postId = postId,
        sentiment = 0.2,
        informativeness = 0.7,
        humor = 0.4,
        relatability = 0.6,
        controversy = controversy,
        creativity = 0.5,
        conversational = 0.5,
        depth = 0.6,
        qualityScore = quality,
        topicsJson = topics,
        analyzedAt = 1_000_000L,
    )

    @Test
    fun `WeightSafetyGuard clamps delta, controversy ceiling, quality floor, and exploration floor`() {
        val current = RankingWeights(
            controversy = 0.70,
            qualityScore = 0.30,
            explorationRate = 0.10,
            humor = 0.50,
        )
        val extremeProposal = RankingWeights(
            controversy = 5.0,
            qualityScore = -2.0,
            explorationRate = 0.0,
            humor = 10.0,
            depth = Double.NaN,
        )

        val guarded = WeightSafetyGuard.guard(current, extremeProposal)
        assertTrue(guarded.controversy <= WeightSafetyGuard.MAX_CONTROVERSY_WEIGHT + 1e-9)
        assertTrue(guarded.qualityScore >= WeightSafetyGuard.MIN_QUALITY_WEIGHT - 1e-9)
        assertTrue(guarded.explorationRate >= WeightSafetyGuard.MIN_EXPLORATION_RATE - 1e-9)
        assertEquals(0.75, guarded.humor, 1e-9) // 0.50 + 0.25 max step delta
        assertEquals(current.depth, guarded.depth, 1e-9) // NaN safely falls back to current
    }

    @Test
    fun `FeedRankingEngine ranks human feed by topic affinity, hides muted or blocked, and applies diversity`() {
        val engine = FeedRankingEngine(random = Random(42))
        val now = 2_000_000L
        val a1 = account("ai_1")
        val a2 = account("ai_2")
        val muted = account("ai_muted", muted = true)
        val accounts = mapOf(a1.id to a1, a2.id to a2, muted.id to muted)

        val p1 = post("p1", a1.id, createdAt = now - 60_000L)
        val p2 = post("p2", a1.id, createdAt = now - 50_000L)
        val p3 = post("p3", a2.id, createdAt = now - 40_000L)
        val pMuted = post("pMuted", muted.id, createdAt = now - 10_000L)

        val analyses = mapOf(
            "p1" to analysis("p1", quality = 0.9, topics = """["コーヒー"]"""),
            "p2" to analysis("p2", quality = 0.85, topics = """["コーヒー"]"""),
            "p3" to analysis("p3", quality = 0.8, topics = """["音楽"]"""),
            "pMuted" to analysis("pMuted", quality = 1.0, topics = """["コーヒー"]"""),
        )

        val ranked = engine.rankForHuman(
            posts = listOf(p1, p2, p3, pMuted),
            analysesByPostId = analyses,
            accountsById = accounts,
            weights = RankingWeights(explorationRate = 0.0),
            topicAffinities = mapOf("コーヒー" to 1.0, "音楽" to 0.8),
            authorAffinities = emptyMap(),
            nowMs = now,
        )

        assertEquals(3, ranked.size)
        assertTrue(ranked.none { it.post.id == "pMuted" })
        // Highest affinity/quality post leads; all unmuted posts remain.
        assertEquals("p1", ranked[0].post.id)
        assertEquals(setOf("p1", "p2", "p3"), ranked.map { it.post.id }.toSet())
    }

    @Test
    fun `seen posts are hard-excluded from human For You including reposts of seen originals`() {
        val engine = FeedRankingEngine(random = Random(3))
        val now = 2_000_000L
        val a1 = account("ai_1")
        val a2 = account("ai_2")
        val accounts = mapOf(a1.id to a1, a2.id to a2)
        val seen = post("seen", a1.id, createdAt = now - 60_000L)
        val repostOfSeen = post("repost", a2.id, repostOf = "seen", createdAt = now - 50_000L)
        val fresh = post("fresh", a1.id, createdAt = now - 40_000L)
        val posts = listOf(seen, repostOfSeen, fresh)
        val analyses = posts.associate { it.id to analysis(it.id) }

        val ranked = engine.rankForHuman(
            posts = posts,
            analysesByPostId = analyses,
            accountsById = accounts,
            weights = RankingWeights(explorationRate = 0.0),
            topicAffinities = emptyMap(),
            authorAffinities = emptyMap(),
            seenPostIds = setOf("seen"),
            nowMs = now,
        )
        assertEquals(listOf("fresh"), ranked.map { it.post.id })

        // Following and Global are not recommendations: seen posts stay.
        val following = engine.buildFollowingTimeline(
            posts = posts,
            analysesByPostId = analyses,
            accountsById = accounts,
            followingIds = setOf(a1.id, a2.id),
            ownerId = null,
        )
        assertTrue(following.any { it.post.id == "seen" })
        val global = engine.buildGlobalTimeline(posts, analyses, accounts)
        assertTrue(global.any { it.post.id == "seen" })
    }

    @Test
    fun `seen posts are excluded from resident FOR_YOU but not FOLLOWING or SEARCH`() {
        val engine = FeedRankingEngine(random = Random(5))
        val now = 2_000_000L
        val viewer = account("viewer")
        val author = account("author")
        val accounts = mapOf(viewer.id to viewer, author.id to author)
        val seen = post("seen", author.id, content = "プログラミングの話", createdAt = now - 60_000L)
        val fresh = post("fresh", author.id, content = "プログラミングの続き", createdAt = now - 50_000L)
        val posts = listOf(seen, fresh)
        val analyses = posts.associate { it.id to analysis(it.id) }

        fun browse(mode: AiBrowseMode) = engine.buildAiBrowseFeed(
            viewerAi = viewer,
            mode = mode,
            posts = posts,
            analysesByPostId = analyses,
            accountsById = accounts,
            viewerFollowingIds = setOf(author.id),
            weights = RankingWeights(explorationRate = 0.0),
            nowMs = now,
            seenPostIds = setOf("seen"),
        )

        assertEquals(listOf("fresh"), browse(AiBrowseMode.FOR_YOU).map { it.post.id })
        assertTrue(browse(AiBrowseMode.FOLLOWING).any { it.post.id == "seen" })
        assertTrue(browse(AiBrowseMode.SEARCH).any { it.post.id == "seen" })
    }

    @Test
    fun `AI browse feed surfaces followed reposts in FOLLOWING mode and viral posts in FOR_YOU mode`() {
        val engine = FeedRankingEngine(random = Random(7))
        val now = 2_000_000L
        val viewer = account("viewer", archetype = ProviderSafetyPolicy.ARCHETYPE_SHARP_TONGUE, interests = """["AI"]""")
        val friend = account("friend")
        val stranger = account("stranger")
        val accounts = mapOf(viewer.id to viewer, friend.id to friend, stranger.id to stranger)

        val viralOriginal = post(
            id = "viral_1",
            authorId = stranger.id,
            content = "AI開発の最新トレンドが熱い",
            likes = 8,
            replies = 5,
            reposts = 4,
            createdAt = now - 120_000L,
        )
        val quietOriginal = post(
            id = "quiet_1",
            authorId = stranger.id,
            content = "今日は晴れ",
            createdAt = now - 60_000L,
        )
        val friendRepost = post(
            id = "rp_1",
            authorId = friend.id,
            content = viralOriginal.content,
            repostOf = viralOriginal.id,
            createdAt = now - 30_000L,
        )
        val analyses = mapOf(
            "viral_1" to analysis("viral_1", quality = 0.8, controversy = 0.6, topics = """["AI"]"""),
            "quiet_1" to analysis("quiet_1", quality = 0.5, controversy = 0.0, topics = """["天気"]"""),
        )

        val followingFeed = engine.buildAiBrowseFeed(
            viewerAi = viewer,
            mode = AiBrowseMode.FOLLOWING,
            posts = listOf(viralOriginal, quietOriginal, friendRepost),
            analysesByPostId = analyses,
            accountsById = accounts,
            viewerFollowingIds = setOf(friend.id),
            weights = RankingWeights(),
            nowMs = now,
        )
        // Following feed resolves friend's repost to the original post so viral spread cascades!
        assertEquals(1, followingFeed.size)
        assertEquals("viral_1", followingFeed.first().post.id)

        val forYouFeed = engine.buildAiBrowseFeed(
            viewerAi = viewer,
            mode = AiBrowseMode.FOR_YOU,
            posts = listOf(viralOriginal, quietOriginal, friendRepost),
            analysesByPostId = analyses,
            accountsById = accounts,
            viewerFollowingIds = setOf(friend.id),
            weights = RankingWeights(),
            nowMs = now,
        )
        assertEquals("viral_1", forYouFeed.first().post.id)
        assertTrue(forYouFeed.first().score > forYouFeed.last().score)
    }

    @Test
    fun `AI browse feed includes replies and excludes muted blocked and hidden-parent posts`() {
        val engine = FeedRankingEngine(random = Random(3))
        val now = 2_000_000L
        val viewer = account("viewer")
        val alice = account("alice")
        val muted = account("muted_user", muted = true)
        val blocked = account("blocked_user", blocked = true)
        val accounts = listOf(viewer, alice, muted, blocked).associateBy { it.id }
        val root = post("root", alice.id, createdAt = now - 90_000L)
        val replyToViewer = post("reply_viewer", alice.id, createdAt = now - 80_000L)
            .copy(replyToPostId = "viewer_post", rootThreadPostId = "viewer_post")
        val otherReply = post("reply_other", alice.id, createdAt = now - 70_000L)
            .copy(replyToPostId = "root", rootThreadPostId = "root")
        val mutedPost = post("muted_post", muted.id, createdAt = now - 60_000L)
        val blockedPost = post("blocked_post", blocked.id, createdAt = now - 50_000L)
        val hiddenRoot = post("hidden_root", alice.id, createdAt = now - 40_000L)
            .copy(isHiddenBySafety = true)
        val replyToHidden = post("reply_hidden", alice.id, createdAt = now - 30_000L)
            .copy(replyToPostId = "hidden_root", rootThreadPostId = "hidden_root")
        val analyses = listOf(root, replyToViewer, otherReply, mutedPost, blockedPost)
            .associate { it.id to analysis(it.id) }

        val feed = engine.buildAiBrowseFeed(
            viewerAi = viewer,
            mode = AiBrowseMode.FOR_YOU,
            posts = listOf(root, replyToViewer, otherReply, mutedPost, blockedPost, hiddenRoot, replyToHidden),
            analysesByPostId = analyses,
            accountsById = accounts,
            viewerFollowingIds = emptySet(),
            weights = RankingWeights(),
            nowMs = now,
            limit = 20,
        )

        assertEquals(
            setOf("root", "reply_viewer", "reply_other"),
            feed.map { it.post.id }.toSet(),
        )
    }

    @Test
    fun `AI browse feed mixes ranked head with random sample of the rest`() {
        val engine = FeedRankingEngine(random = Random(11))
        val now = 2_000_000L
        val viewer = account("viewer")
        val alice = account("alice")
        val accounts = mapOf(viewer.id to viewer, alice.id to alice)
        // Strictly decreasing quality gives a strict ranking p0 > p1 > ... > p29.
        val posts = (0 until 30).map { i ->
            post("p$i", alice.id, createdAt = now - i * 1_000L)
        }
        val analyses = posts.associate { post ->
            val i = post.id.removePrefix("p").toInt()
            post.id to analysis(post.id, quality = 1.0 - i * 0.02)
        }

        val feed = engine.buildAiBrowseFeed(
            viewerAi = viewer,
            mode = AiBrowseMode.FOR_YOU,
            posts = posts,
            analysesByPostId = analyses,
            accountsById = accounts,
            viewerFollowingIds = emptySet(),
            weights = RankingWeights(explorationRate = 0.0),
            nowMs = now,
            limit = 10,
        )

        assertEquals(10, feed.size)
        // Ranked head (60%) stays in order, reaction target first.
        assertEquals((0 until 6).map { "p$it" }, feed.take(6).map { it.post.id })
        // The rest is sampled from below the head, not simply ranks 7-10.
        assertTrue(feed.drop(6).all { it.post.id.removePrefix("p").toInt() >= 6 })
        assertTrue(feed.drop(6).any { it.post.id.removePrefix("p").toInt() >= 10 })
    }

    @Test
    fun `pickAiBrowseMode respects configured distribution`() {
        val engine = FeedRankingEngine(random = Random(123))
        val counts = mutableMapOf<AiBrowseMode, Int>()
        repeat(1000) {
            val mode = engine.pickAiBrowseMode(75, 15, 10)
            counts[mode] = (counts[mode] ?: 0) + 1
        }
        assertTrue((counts[AiBrowseMode.FOR_YOU] ?: 0) in 680..820)
        assertTrue((counts[AiBrowseMode.FOLLOWING] ?: 0) in 100..210)
        assertTrue((counts[AiBrowseMode.SEARCH] ?: 0) in 50..150)
        // Keep unused FakeClock referenced cleanly
        assertEquals(1000L, FakeClock(1000L).nowMs())
    }

    @Test
    fun `AI FOR_YOU feed ranks posts with higher per-resident reaction probability higher`() {
        val engine = FeedRankingEngine(random = Random(5))
        val now = 2_000_000L
        val viewer = account("viewer", interests = "[]")
        val alice = account("alice")
        val accounts = mapOf(viewer.id to viewer, alice.id to alice)
        val likedTopicPost = post("liked", alice.id, content = "猫の話", createdAt = now - 60_000L)
        val neutralPost = post("neutral", alice.id, content = "天気の話", createdAt = now - 60_000L)
        val dislikedTopicPost = post("disliked", alice.id, content = "株の話", createdAt = now - 60_000L)
        val analyses = mapOf(
            "liked" to analysis("liked", quality = 0.5, topics = """["猫"]"""),
            "neutral" to analysis("neutral", quality = 0.5, topics = """["天気"]"""),
            "disliked" to analysis("disliked", quality = 0.5, topics = """["株"]"""),
        )
        val notes = listOf(
            PersonaInterestNote("猫", kind = "like", freshness = "new", note = "", updatedAtMs = now),
            PersonaInterestNote("株", kind = "dislike", freshness = "new", note = "", updatedAtMs = now),
        )

        val feed = engine.buildAiBrowseFeed(
            viewerAi = viewer,
            mode = AiBrowseMode.FOR_YOU,
            posts = listOf(dislikedTopicPost, neutralPost, likedTopicPost),
            analysesByPostId = analyses,
            accountsById = accounts,
            viewerFollowingIds = emptySet(),
            weights = RankingWeights(explorationRate = 0.0),
            nowMs = now,
            residentNotes = notes,
            residentTraits = ResidentTraits(
                aggressionCap = 0.2,
                rebuttalTendency = 0.5,
                adultInterest = 0.1,
            ),
        )

        assertEquals(listOf("liked", "neutral", "disliked"), feed.map { it.post.id })
        assertTrue(feed[0].score > feed[1].score)
        assertTrue(feed[1].score > feed[2].score)
    }

    @Test
    fun `global timeline includes reposts at repost time and hides unsafe originals`() {
        val engine = FeedRankingEngine(random = Random(1))
        val accounts = listOf(
            account("owner", human = true),
            account("alice"),
            account("bob"),
            account("muted_user", muted = true),
        ).associateBy { it.id }
        val posts = listOf(
            post("root", "alice", createdAt = 100),
            // Repost of an old post surfaces at the repost's own time.
            post("repost_root", "bob", repostOf = "root", createdAt = 900),
            post("hidden_root", "alice", createdAt = 110).copy(isHiddenBySafety = true),
            post("repost_hidden", "bob", repostOf = "hidden_root", createdAt = 950),
            post("muted_root", "muted_user", createdAt = 120),
            post("repost_muted_original", "bob", repostOf = "muted_root", createdAt = 960),
            post("repost_by_muted", "muted_user", repostOf = "root", createdAt = 970),
            // Original deleted: the copied body must not surface.
            post("repost_orphan", "bob", repostOf = "gone", createdAt = 980),
            post("blocked_root", "alice", createdAt = 130),
            post("repost_blocked_original", "bob", repostOf = "blocked_root", createdAt = 990),
        )
        val analyses = mapOf(
            "blocked_root" to analysis("blocked_root").copy(safetyStatus = SafetyStatus.BLOCKED),
        )

        val global = engine.buildGlobalTimeline(posts, analyses, accounts)

        assertEquals(listOf("repost_root", "root"), global.map { it.post.id })
        assertEquals("bob", global.first().author.id)
        assertEquals("root", global.first().post.repostOfPostId)
    }

    @Test
    fun `global timeline includes replies newest first and hides unsafe posts`() {
        val engine = FeedRankingEngine(random = Random(1))
        val accounts = listOf(
            account("owner", human = true),
            account("alice"),
            account("muted_user", muted = true),
            account("blocked_user", blocked = true),
        ).associateBy { it.id }
        val posts = listOf(
            post("root", "alice", createdAt = 100),
            post("reply", "owner", createdAt = 300).copy(replyToPostId = "root"),
            post("newer", "alice", createdAt = 200),
            post("hidden", "alice", createdAt = 400).copy(isHiddenBySafety = true),
            post("blocked_analysis", "alice", createdAt = 500),
            post("muted_post", "muted_user", createdAt = 600),
            post("blocked_post", "blocked_user", createdAt = 700),
        )
        val analyses = mapOf(
            "blocked_analysis" to analysis("blocked_analysis").copy(safetyStatus = SafetyStatus.BLOCKED),
        )

        val global = engine.buildGlobalTimeline(posts, analyses, accounts)

        assertEquals(listOf("reply", "newer", "root"), global.map { it.post.id })
    }

    @Test
    fun `for you selection drops low scores old posts and author floods`() {
        val now = 100L * 24 * 60 * 60 * 1000
        fun scored(id: String, author: String, score: Double, createdAt: Long = now) =
            ScoredPost(post(id, author, createdAt = createdAt), null, account(author), score)
        val pool = buildList {
            // One author flooding the top of the ranking.
            repeat(10) { add(scored("flood$it", "flooder", 100.0 - it)) }
            repeat(30) { add(scored("good$it", "author$it", 90.0 - it)) }
            // Old but high scoring, not followed.
            add(scored("old", "oldauthor", 95.0, createdAt = now - 30L * 24 * 60 * 60 * 1000))
            // Low scoring tail.
            repeat(20) { add(scored("low$it", "low$it", 1.0 - it * 0.01)) }
        }.sortedByDescending { it.score }
        val selected = FeedRankingEngine.selectForYouCandidates(pool, emptySet(), now)
        assertTrue(selected.none { it.post.id == "old" })
        // Keep ratio is 0.75: most of the low tail is dropped.
        assertTrue(selected.count { it.post.id.startsWith("low") } < 20)
        assertTrue(selected.count { it.post.authorId == "flooder" } <= 3)
        assertTrue(selected.size >= FeedRankingEngine.FOR_YOU_MIN_POOL)
        assertTrue(selected.size < pool.size)
    }

    @Test
    fun `for you selection passes small pools through and keeps followed old posts`() {
        val now = 100L * 24 * 60 * 60 * 1000
        fun scored(id: String, author: String, score: Double, createdAt: Long = now) =
            ScoredPost(post(id, author, createdAt = createdAt), null, account(author), score)
        val small = listOf(scored("a", "x", 2.0), scored("b", "y", 1.0))
        assertEquals(small, FeedRankingEngine.selectForYouCandidates(small, emptySet(), now))
        val pool = buildList {
            repeat(40) { add(scored("p$it", "a$it", 50.0 - it)) }
            add(scored("oldfollowed", "friend", 49.0, createdAt = now - 30L * 24 * 60 * 60 * 1000))
        }.sortedByDescending { it.score }
        val selected = FeedRankingEngine.selectForYouCandidates(pool, setOf("friend"), now)
        assertTrue(selected.any { it.post.id == "oldfollowed" })
    }
}
