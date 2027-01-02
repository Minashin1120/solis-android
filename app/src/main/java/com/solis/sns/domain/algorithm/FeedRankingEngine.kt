package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyStatus
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.simulation.PersonaInterestNote
import com.solis.sns.domain.simulation.PersonaReactionPolicy
import com.solis.sns.domain.simulation.ResidentTraits
import kotlinx.serialization.json.Json
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

enum class AiBrowseMode {
    FOR_YOU,
    FOLLOWING,
    SEARCH,
}

data class ScoredPost(
    val post: PostEntity,
    val analysis: PostAnalysisEntity?,
    val author: AccountEntity,
    val score: Double,
    val matchedTopics: List<String> = emptyList(),
)

/**
 * Deterministic weighted scoring engine & diversity reranker powering:
 * 1) Human owner's "For You" and chronological "Following" timelines
 * 2) AI residents' algorithm-driven browsing ("For You" ~75%, chronological "Following" with reposts ~15%, "Search" ~10%)
 *    enabling organic viral propagation and buzz/mini-flame cascades.
 *
 * Seen exclusion: a post the viewer has already been shown in a
 * recommended feed (`seen_posts`, one set per viewer — owner and every
 * resident) is a hard exclusion from that viewer's For You candidates,
 * permanently. Following/Global/search/profile/notification surfaces
 * never apply it.
 */
class FeedRankingEngine(
    private val random: Random = Random.Default,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    companion object {
        const val IN_NETWORK_BOOST = 0.35
        const val OWNER_POST_LIFT = 0.9
        const val RESIDENT_NOT_INTERESTED_PENALTY = 3.0
        /** Weight of per-resident reaction probability score in AI For You ranking. */
        const val RESIDENT_REACTION_PROBABILITY_WEIGHT = 1.0
        const val NEGATIVE_AUTHOR_MULTIPLIER = 2.2

        /** Negative topic/category/composite evidence counts extra, like authors. */
        const val NEGATIVE_TOPIC_MULTIPLIER = 2.0

        // Personalization composition: the specific category x topic
        // composite outweighs the free topic, which outweighs the broad
        // category. Exploration noise, diversity reranking, and the
        // in/out-of-network mix remain as anti-filter-bubble counterweights.
        const val TOPIC_AFFINITY_SHARE = 0.6
        const val CATEGORY_AFFINITY_SHARE = 0.4
        const val COMPOSITE_AFFINITY_SHARE = 0.8


        // For You selection: the tab shows algorithmically suitable posts
        // only, not the whole candidate pool. Small pools pass through
        // untouched so a young timeline never looks empty.
        const val FOR_YOU_MIN_POOL = 20
        const val FOR_YOU_KEEP_RATIO = 0.75
        const val FOR_YOU_MAX_PER_AUTHOR = 3
        const val FOR_YOU_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /**
         * Selects the For You subset from score-sorted candidates:
         * top [FOR_YOU_KEEP_RATIO] by score, at most
         * [FOR_YOU_MAX_PER_AUTHOR] posts per author, and nothing older
         * than [FOR_YOU_MAX_AGE_MS] unless the author is followed.
         * If selection would leave fewer than [FOR_YOU_MIN_POOL] posts,
         * the remainder is filled back in score order.
         */
        fun selectForYouCandidates(
            scored: List<ScoredPost>,
            followingIds: Set<String>,
            nowMs: Long,
        ): List<ScoredPost> {
            if (scored.size <= FOR_YOU_MIN_POOL) return scored
            val keepCount = (scored.size * FOR_YOU_KEEP_RATIO).toInt()
                .coerceAtLeast(FOR_YOU_MIN_POOL)
            val threshold = scored[keepCount - 1].score
            val perAuthor = mutableMapOf<String, Int>()
            val selected = mutableListOf<ScoredPost>()
            for (candidate in scored) {
                if (candidate.score < threshold) continue
                val followed = candidate.post.authorId in followingIds
                if (!followed && nowMs - candidate.post.createdAt > FOR_YOU_MAX_AGE_MS) continue
                val authorCount = perAuthor[candidate.post.authorId] ?: 0
                if (authorCount >= FOR_YOU_MAX_PER_AUTHOR) continue
                perAuthor[candidate.post.authorId] = authorCount + 1
                selected += candidate
            }
            if (selected.size >= FOR_YOU_MIN_POOL) return selected
            val chosenIds = selected.mapTo(mutableSetOf()) { it.post.id }
            for (candidate in scored) {
                if (selected.size >= FOR_YOU_MIN_POOL) break
                if (chosenIds.add(candidate.post.id)) selected += candidate
            }
            return selected.sortedByDescending { it.score }
        }

        /** Extra exploration noise for posts with no learned affinity data yet. */
        const val COLD_EXPLORATION_MULTIPLIER = 2.0

        /** Exploration noise scale: rate alone was too small to move ranks. */
        const val EXPLORATION_SCALE = 3.0

        /** Feature scores are percentile-normalized into +/- this range. */
        const val FEATURE_PERCENTILE_SCALE = 1.2

        /** A quote inherits half the affinity signal of the quoted post. */
        const val QUOTE_AFFINITY_SHARE = 0.5
    }


    /** A quote must not surface a hidden/muted/blocked/BLOCKED original. */
    private fun quotedOriginalVisible(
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

    private fun rawFeatureScore(analysis: PostAnalysisEntity?, weights: RankingWeights): Double =
        if (analysis != null) {
            weights.sentiment * analysis.sentiment +
                weights.informativeness * analysis.informativeness +
                weights.humor * analysis.humor +
                weights.relatability * analysis.relatability +
                weights.controversy * analysis.controversy +
                weights.creativity * analysis.creativity +
                weights.conversational * analysis.conversational +
                weights.depth * analysis.depth +
                weights.qualityScore * analysis.qualityScore
        } else {
            weights.qualityScore * 0.5
        }

    /**
     * Percentile-normalizes raw feature scores across the candidate pool.
     * Analysis scores cluster in a narrow band, so absolute differences
     * barely moved ranks; relative position spreads them out.
     */
    private fun featurePercentiles(rawScores: List<Double>): List<Double> {
        if (rawScores.size <= 1) return rawScores.map { 0.0 }
        val sorted = rawScores.sorted()
        return rawScores.map { score ->
            val rank = sorted.binarySearch(score).let { if (it < 0) -it - 1 else it }
            (rank.toDouble() / (sorted.size - 1) - 0.5) * 2.0 * FEATURE_PERCENTILE_SCALE
        }
    }

    fun rankForHuman(
        posts: List<PostEntity>,
        analysesByPostId: Map<String, PostAnalysisEntity>,
        accountsById: Map<String, AccountEntity>,
        weights: RankingWeights,
        topicAffinities: Map<String, Double>,
        authorAffinities: Map<String, Double>,
        /** Posts this viewer already saw in For You; hard-excluded, never re-recommended. */
        seenPostIds: Set<String> = emptySet(),
        followingIds: Set<String> = emptySet(),
        /** postId -> marked-at epoch ms for explicit not-interested marks. */
        notInterestedPosts: Map<String, Long> = emptyMap(),
        nowMs: Long,
    ): List<ScoredPost> {
        val postsById = posts.associateBy { it.id }
        val visible = posts.filter { post ->
            if (post.isHiddenBySafety) return@filter false
            // Seen in For You before: never recommended again. A repost
            // card shows the original, so a seen original excludes its
            // reposts too (a quote is a new post and stays eligible).
            if (post.id in seenPostIds) return@filter false
            if (post.repostOfPostId != null && post.repostOfPostId in seenPostIds) {
                return@filter false
            }
            if (post.repostOfPostId != null) {
                val original = postsById[post.repostOfPostId] ?: return@filter false
                if (original.isHiddenBySafety) return@filter false
                val origAuthor = accountsById[original.authorId]
                if (origAuthor != null && (origAuthor.isMuted || origAuthor.isBlocked)) {
                    return@filter false
                }
                if (analysesByPostId[original.id]?.safetyStatus == SafetyStatus.BLOCKED) {
                    return@filter false
                }
            }
            if (post.replyToPostId != null) return@filter false
            val author = accountsById[post.authorId] ?: return@filter false
            if (author.isMuted || author.isBlocked) return@filter false
            val analysis = analysesByPostId[post.id]
            if (analysis?.safetyStatus == SafetyStatus.BLOCKED) return@filter false
            if (!quotedOriginalVisible(post, postsById, analysesByPostId, accountsById)) {
                return@filter false
            }
            true
        }

        val featureTerms = featurePercentiles(
            visible.map { rawFeatureScore(analysesByPostId[it.id], weights) },
        )
        val rawScored = visible.mapIndexed { index, post ->
            val author = accountsById.getValue(post.authorId)
            val analysis = analysesByPostId[post.id]
            val topics = parseTopics(analysis?.topicsJson)
            val baseScore = computeBaseScore(
                post = post,
                analysis = analysis,
                topics = topics,
                weights = weights,
                topicAffinities = topicAffinities,
                authorAffinity = authorAffinities[post.authorId] ?: 0.0,
                nowMs = nowMs,
                featureScoreOverride = featureTerms[index],
            )
            // In-network boost: followed authors get a RealGraph-style lift,
            // but out-of-network candidates stay in the mix for discovery.
            val inNetworkBoost = if (post.authorId in followingIds) IN_NETWORK_BOOST else 0.0
            // Explicit not-interested: strong decaying penalty, never a hard
            // exclusion, so exploration can still surface the post rarely.
            val notInterestedPenalty = notInterestedPosts[post.id]
                ?.let { NotInterestedSuppression.penalty(it, nowMs) } ?: 0.0
            // Quote posts inherit part of the quoted post's affinity:
            // disliking the quoted topic/author sinks the quote too, and
            // liking it lifts the quote. Quoted topics join matchedTopics
            // so tuning rules and diversity see the full card.
            val quoted = post.quoteOfPostId?.let { postsById[it] }
            val quotedTopics = quoted?.let { parseTopics(analysesByPostId[it.id]?.topicsJson) }
                ?: emptyList()
            val quoteAffinity = if (quoted != null) {
                val quotedAuthorAffinity = authorAffinities[quoted.authorId] ?: 0.0
                val authorPart = if (quotedAuthorAffinity < 0) {
                    weights.authorAffinity * quotedAuthorAffinity * NEGATIVE_AUTHOR_MULTIPLIER
                } else {
                    weights.authorAffinity * quotedAuthorAffinity
                }
                QUOTE_AFFINITY_SHARE * (
                    topicAffinityTerm(quotedTopics, quoted.content, weights, topicAffinities) +
                        authorPart
                    )
            } else {
                0.0
            }
            ScoredPost(
                post, analysis, author,
                baseScore + inNetworkBoost + notInterestedPenalty + quoteAffinity,
                (topics + quotedTopics).distinct(),
            )
        }.sortedByDescending { it.score }

        val selected = selectForYouCandidates(rawScored, followingIds, nowMs)
        return applyDiversityRerank(mixInAndOutOfNetwork(selected, followingIds))
    }

    fun buildFollowingTimeline(
        posts: List<PostEntity>,
        analysesByPostId: Map<String, PostAnalysisEntity>,
        accountsById: Map<String, AccountEntity>,
        followingIds: Set<String>,
        ownerId: String?,
    ): List<ScoredPost> {
        val allowedAuthors = followingIds + listOfNotNull(ownerId)
        val postsById = posts.associateBy { it.id }
        return posts
            .filter { post ->
                if (post.isHiddenBySafety) return@filter false
                if (post.repostOfPostId != null) {
                    val original = postsById[post.repostOfPostId] ?: return@filter false
                    if (original.isHiddenBySafety) return@filter false
                    val origAuthor = accountsById[original.authorId]
                    if (origAuthor != null && (origAuthor.isMuted || origAuthor.isBlocked)) {
                        return@filter false
                    }
                    if (analysesByPostId[original.id]?.safetyStatus == SafetyStatus.BLOCKED) {
                        return@filter false
                    }
                }
                if (post.replyToPostId != null) return@filter false
                if (post.authorId !in allowedAuthors) return@filter false
                if (analysesByPostId[post.id]?.safetyStatus == SafetyStatus.BLOCKED) return@filter false
                val author = accountsById[post.authorId] ?: return@filter false
                if (author.isMuted || author.isBlocked) return@filter false
                if (!quotedOriginalVisible(post, postsById, analysesByPostId, accountsById)) {
                    return@filter false
                }
                true
            }
            .sortedByDescending { it.createdAt }
            .map { post ->
                val author = accountsById.getValue(post.authorId)
                val analysis = analysesByPostId[post.id]
                ScoredPost(post, analysis, author, post.createdAt.toDouble(), parseTopics(analysis?.topicsJson))
            }
    }

    /**
     * Global timeline: every visible post, reply, and repost from all
     * accounts, newest first (by the repost's own time for reposts), with
     * no ranking. Reposts surface the original post card labelled with
     * who reposted it. Safety-hidden posts (and posts whose analysis is
     * BLOCKED) never appear, including via a repost of them; muted and
     * blocked authors are excluded as in the other timelines, for both
     * the reposter and the original author. A repost whose original is
     * gone (deleted) is dropped rather than showing its copied body.
     */
    fun buildGlobalTimeline(
        posts: List<PostEntity>,
        analysesByPostId: Map<String, PostAnalysisEntity>,
        accountsById: Map<String, AccountEntity>,
    ): List<ScoredPost> {
        val postsById = posts.associateBy { it.id }
        return posts
            .filter { post ->
                if (post.isHiddenBySafety) return@filter false
                val author = accountsById[post.authorId] ?: return@filter false
                if (author.isMuted || author.isBlocked) return@filter false
                val analysis = analysesByPostId[post.id]
                if (analysis?.safetyStatus == SafetyStatus.BLOCKED) return@filter false
                if (!quotedOriginalVisible(post, postsById, analysesByPostId, accountsById)) {
                    return@filter false
                }
                val originalId = post.repostOfPostId
                if (originalId != null) {
                    val original = postsById[originalId] ?: return@filter false
                    if (original.isHiddenBySafety) return@filter false
                    val originalAuthor = accountsById[original.authorId] ?: return@filter false
                    if (originalAuthor.isMuted || originalAuthor.isBlocked) return@filter false
                    if (analysesByPostId[original.id]?.safetyStatus == SafetyStatus.BLOCKED) {
                        return@filter false
                    }
                }
                true
            }
            .sortedWith(compareByDescending<PostEntity> { it.createdAt }.thenByDescending { it.id })
            .map { post ->
                val author = accountsById.getValue(post.authorId)
                val analysis = analysesByPostId[post.id]
                ScoredPost(post, analysis, author, post.createdAt.toDouble(), parseTopics(analysis?.topicsJson))
            }
    }

    /**
     * Selects an AI resident's browse mode based on configured percentages (default 75/15/10).
     */
    fun pickAiBrowseMode(
        forYouPercent: Int,
        followingPercent: Int,
        searchPercent: Int,
    ): AiBrowseMode {
        val total = (forYouPercent + followingPercent + searchPercent).coerceAtLeast(1)
        val roll = random.nextInt(total)
        return when {
            roll < forYouPercent -> AiBrowseMode.FOR_YOU
            roll < forYouPercent + followingPercent -> AiBrowseMode.FOLLOWING
            else -> AiBrowseMode.SEARCH
        }
    }

    /**
     * Builds the feed an AI resident actually sees when deciding whether to react/repost/reply.
     * - FOR_YOU: Algorithmically ranked by AI's own interests + archetype + engagement E(p) (drives viral spread!)
     * - FOLLOWING: Chronological stream of followed accounts (including their reposts!)
     * - SEARCH: Posts matching one of the AI's interest topics or trending keywords
     */
    fun buildAiBrowseFeed(
        viewerAi: AccountEntity,
        mode: AiBrowseMode,
        posts: List<PostEntity>,
        analysesByPostId: Map<String, PostAnalysisEntity>,
        accountsById: Map<String, AccountEntity>,
        viewerFollowingIds: Set<String>,
        weights: RankingWeights,
        nowMs: Long,
        limit: Int = 20,
        /** Owner's not-interested marks (postId -> marked-at ms); lowers diffusion. */
        notInterestedPosts: Map<String, Long> = emptyMap(),
        /** This resident's own not-interested marks; sinks posts for them. */
        residentNotInterestedIds: Set<String> = emptySet(),
        /**
         * Posts this resident already browsed in a previous For You
         * sample; hard-excluded from FOR_YOU only (FOLLOWING and SEARCH
         * are not recommendations and keep showing them).
         */
        seenPostIds: Set<String> = emptySet(),
        /** Evolving persona interest notes (likes/dislikes/fading) for reaction probability scoring. */
        residentNotes: List<PersonaInterestNote> = emptyList(),
        /** Optional per-resident numeric traits; defaults to parsing [viewerAi.personaJson]. */
        residentTraits: ResidentTraits? = null,
        /** Global rebuttal slider (0..100) used when estimating rebuttal reply probability. */
        rebuttalPercent: Int = 30,
        /** Global adult-topic slider (0..100) used when estimating adult-post reaction probability. */
        nsfwPercent: Int = 0,
    ): List<ScoredPost> {
        // Owner prompt tuning never bends resident interests.
        val parsedInterests = parseTopics(viewerAi.interestTopicsJson)
        val aiInterests = parsedInterests.map { it.lowercase() }.toSet()
        val effectiveTraits = residentTraits ?: ResidentTraits.fromAccount(viewerAi)
        val postsById = posts.associateBy { it.id }

        // Replies are first-class browse candidates: a resident can see
        // replies to its own posts and other threads' replies, not only
        // top-level posts. Safety-hidden / analysis-BLOCKED posts and
        // muted or blocked authors never enter the candidate pool, and a
        // reply/repost whose parent/original is hidden, blocked, deleted,
        // or by a muted/blocked author is excluded with it.
        val candidatePosts = posts.filter { p ->
            if (p.isHiddenBySafety || p.authorId == viewerAi.id) return@filter false
            val author = accountsById[p.authorId] ?: return@filter false
            if (author.isMuted || author.isBlocked) return@filter false
            if (analysesByPostId[p.id]?.safetyStatus == SafetyStatus.BLOCKED) return@filter false
            val parent = p.replyToPostId?.let { postsById[it] }
            if (parent?.isHiddenBySafety == true) return@filter false
            if (parent != null &&
                analysesByPostId[parent.id]?.safetyStatus == SafetyStatus.BLOCKED
            ) {
                return@filter false
            }
            if (p.repostOfPostId != null) {
                val original = postsById[p.repostOfPostId] ?: return@filter false
                if (original.isHiddenBySafety) return@filter false
                val originalAuthor = accountsById[original.authorId] ?: return@filter false
                if (originalAuthor.isMuted || originalAuthor.isBlocked) return@filter false
                if (analysesByPostId[original.id]?.safetyStatus == SafetyStatus.BLOCKED) {
                    return@filter false
                }
            }
            // A quote whose original is hidden/blocked/muted must not enter
            // generation context (the embedded body would leak).
            if (!quotedOriginalVisible(p, postsById, analysesByPostId, accountsById)) {
                return@filter false
            }
            true
        }

        return when (mode) {
            AiBrowseMode.FOLLOWING -> {
                // Chronological posts and reposts made by accounts viewerAi follows
                candidatePosts
                    .filter { it.authorId in viewerFollowingIds }
                    .sortedByDescending { it.createdAt }
                    .mapNotNull { entry ->
                        // If it's a repost, surface the original post so the AI sees what was amplified!
                        val target = entry.repostOfPostId?.let { postsById[it] } ?: entry
                        if (target.isHiddenBySafety || target.authorId == viewerAi.id) return@mapNotNull null
                        val author = accountsById[target.authorId] ?: return@mapNotNull null
                        val analysis = analysesByPostId[target.id]
                        ScoredPost(target, analysis, author, entry.createdAt.toDouble(), parseTopics(analysis?.topicsJson))
                    }
                    .distinctBy { it.post.id }
                    .sortedBy { if (it.post.id in notInterestedPosts) 1 else 0 }
                    .let { selectBrowseSample(it, limit) }
            }

            AiBrowseMode.SEARCH -> {
                val queryTopic = aiInterests.randomOrNull(random)
                candidatePosts
                    .filter { it.repostOfPostId == null }
                    .mapNotNull { post ->
                        val author = accountsById[post.authorId] ?: return@mapNotNull null
                        val analysis = analysesByPostId[post.id]
                        val topics = parseTopics(analysis?.topicsJson)
                        val quoted = post.quoteOfPostId?.let { postsById[it] }
                        val quotedTopics = quoted?.let {
                            parseTopics(analysesByPostId[it.id]?.topicsJson)
                        } ?: emptyList()
                        val matches = queryTopic != null && (
                            post.content.lowercase().contains(queryTopic) ||
                                topics.any { it.lowercase().contains(queryTopic) } ||
                                quoted?.content?.lowercase()?.contains(queryTopic) == true ||
                                quotedTopics.any { it.lowercase().contains(queryTopic) }
                            )
                        if (!matches && queryTopic != null) return@mapNotNull null
                        val suppression = notInterestedPosts[post.id]
                            ?.let { NotInterestedSuppression.penalty(it, nowMs) } ?: 0.0
                        ScoredPost(post, analysis, author, engagementScore(post) + 1.0 + suppression, topics)
                    }
                    .sortedByDescending { it.score }
                    .let { selectBrowseSample(it, limit) }
            }

            AiBrowseMode.FOR_YOU -> {
                val isDebateOrSpice = viewerAi.archetypeCategory != ProviderSafetyPolicy.ARCHETYPE_GENERAL
                val interestMap = aiInterests.associateWith { 1.0 }
                val browseCandidates = candidatePosts.filter {
                    it.repostOfPostId == null && it.id !in seenPostIds
                }
                val browseFeatureTerms = featurePercentiles(
                    browseCandidates.map { rawFeatureScore(analysesByPostId[it.id], weights) },
                )
                browseCandidates
                    .mapIndexedNotNull { index, post ->
                        val author = accountsById[post.authorId] ?: return@mapIndexedNotNull null
                        val analysis = analysesByPostId[post.id]
                        val topics = parseTopics(analysis?.topicsJson)
                        var score = computeBaseScore(
                            post = post,
                            analysis = analysis,
                            topics = topics,
                            weights = weights,
                            topicAffinities = interestMap,
                            authorAffinity = if (post.authorId in viewerFollowingIds) 0.6 else 0.0,
                            nowMs = nowMs,
                            featureScoreOverride = browseFeatureTerms[index],
                        )
                        // Quoted topics matching the resident's interests
                        // lift the quote, at half the direct-match weight.
                        val quoted = post.quoteOfPostId?.let { postsById[it] }
                        if (quoted != null) {
                            val quotedTopics = parseTopics(
                                analysesByPostId[quoted.id]?.topicsJson,
                            )
                            score += QUOTE_AFFINITY_SHARE * topicAffinityTerm(
                                quotedTopics, quoted.content, weights, interestMap,
                            )
                        }
                        // Spice / debate personas pay extra attention to high-controversy/conversational posts
                        if (isDebateOrSpice && analysis != null) {
                            score += analysis.controversy * 0.85 + analysis.conversational * 0.35
                        }
                        // Per-resident reaction probability: posts this resident is
                        // more likely to like/repost/reply/follow rank higher, while
                        // posts likely to trigger not-interested sink.
                        val reactionJudgment = PersonaReactionPolicy.judge(
                            resident = viewerAi,
                            interestTopics = parsedInterests,
                            notes = residentNotes,
                            postTopics = topics,
                            analysis = analysis,
                            traits = effectiveTraits,
                            rebuttalPercent = rebuttalPercent,
                            nsfwPercent = nsfwPercent,
                            isAdultPost = post.isAdult,
                        )
                        score += RESIDENT_REACTION_PROBABILITY_WEIGHT *
                            reactionJudgment.expectedReactionScore
                        // Owner posts get a decaying visibility lift in
                        // resident feeds: without it an owner post must
                        // outrank every resident post on persona interest
                        // alone before anyone reacts, so appeals to spread
                        // die unseen. Full lift for 6h, gone by 48h.
                        if (author.isHumanOwner) {
                            val ageHours = (nowMs - post.createdAt)
                                .coerceAtLeast(0L) / 3_600_000.0
                            score += when {
                                ageHours <= 6.0 -> OWNER_POST_LIFT
                                ageHours >= 48.0 -> 0.0
                                else -> OWNER_POST_LIFT * (48.0 - ageHours) / 42.0
                            }
                        }
                        // Viral boost: posts already gathering reposts/replies cascade into more AIs' For You feeds
                        val eng = engagementScore(post)
                        if (eng >= 3.0) {
                            score += ln(1.0 + eng) * 0.65
                        }
                        // A post the owner marked not-interested also spreads
                        // less: it sinks in AI For You feeds, so fewer
                        // residents react to or repost it.
                        notInterestedPosts[post.id]?.let { markedAt ->
                            score += NotInterestedSuppression.penalty(markedAt, nowMs)
                        }
                        if (post.id in residentNotInterestedIds) {
                            score -= RESIDENT_NOT_INTERESTED_PENALTY
                        }
                        ScoredPost(post, analysis, author, score, topics)
                    }
                    .sortedByDescending { it.score }
                    .let { selectBrowseSample(it, limit) }
            }
        }
    }

    /**
     * Picks what a resident actually sees from the ranked candidate pool:
     * the top ~60% by algorithm score (the first entry stays the reaction
     * target) plus a random sample of the remaining candidates, so the
     * model sees a wider slice of the timeline than the strict top-N
     * while ranking still decides most of the view.
     */
    private fun selectBrowseSample(ranked: List<ScoredPost>, limit: Int): List<ScoredPost> {
        if (limit <= 0) return emptyList()
        if (ranked.size <= limit) return ranked
        val rankedCount = ((limit * 3) + 4) / 5
        val head = ranked.take(rankedCount)
        val tail = ranked.drop(rankedCount).shuffled(random).take(limit - rankedCount)
        return head + tail
    }

    fun engagementScore(post: PostEntity): Double =
        post.likeCount + 2.0 * post.replyCount + 2.5 * post.repostCount + 2.0 * post.quoteCount

    /** Weighted topic/category/composite affinity term for one post. */
    private fun topicAffinityTerm(
        topics: List<String>,
        content: String,
        weights: RankingWeights,
        topicAffinities: Map<String, Double>,
    ): Double {
        val freeTopics = topics.filter { PostCategories.categoryOfTag(it) == null }
        val categories = topics.mapNotNull { PostCategories.categoryOfTag(it) }
            .ifEmpty { PostCategories.classify(freeTopics, content) }
        fun affinityOf(key: String): Double? =
            topicAffinities[key] ?: topicAffinities[key.lowercase()]
        fun blend(values: List<Double>): Double {
            if (values.isEmpty()) return 0.0
            val avg = values.average()
            val min = values.min()
            // A strongly rejected topic must not be diluted by averaging
            // with the post's other topics: weight the worst signal heavily.
            return if (min < 0) min * 0.7 + avg * 0.3 else avg
        }
        fun negativeAdjusted(value: Double): Double =
            if (value < 0) value * NEGATIVE_TOPIC_MULTIPLIER else value
        val topicScore = blend(freeTopics.mapNotNull { affinityOf(it) })
        val categoryScore = blend(
            categories.mapNotNull { affinityOf(PostCategories.tag(it)) },
        )
        val compositeScore = blend(
            categories.flatMap { category ->
                freeTopics.mapNotNull { topic ->
                    affinityOf(PersonalizationProfile.categoryTopicKey(category, topic))
                }
            },
        )
        return weights.topicAffinity * (
            TOPIC_AFFINITY_SHARE * negativeAdjusted(topicScore) +
                CATEGORY_AFFINITY_SHARE * negativeAdjusted(categoryScore) +
                COMPOSITE_AFFINITY_SHARE * negativeAdjusted(compositeScore)
            )
    }

    private fun computeBaseScore(
        post: PostEntity,
        analysis: PostAnalysisEntity?,
        topics: List<String>,
        weights: RankingWeights,
        topicAffinities: Map<String, Double>,
        authorAffinity: Double,
        nowMs: Long,
        featureScoreOverride: Double? = null,
    ): Double {
        val featScore = featureScoreOverride ?: rawFeatureScore(analysis, weights)

        val freeTopics = topics.filter { PostCategories.categoryOfTag(it) == null }
        val categories = topics.mapNotNull { PostCategories.categoryOfTag(it) }
            .ifEmpty { PostCategories.classify(freeTopics, post.content) }
        fun affinityOf(key: String): Double? = topicAffinities[key] ?: topicAffinities[key.lowercase()]
        val hasAffinityData = freeTopics.any { affinityOf(it) != null } ||
            categories.any { affinityOf(PostCategories.tag(it)) != null } ||
            categories.any { category ->
                freeTopics.any { topic ->
                    affinityOf(PersonalizationProfile.categoryTopicKey(category, topic)) != null
                }
            } || authorAffinity != 0.0

        val social = ln(1.0 + engagementScore(post).coerceAtLeast(0.0))
        val ageHours = ((nowMs - post.createdAt).coerceAtLeast(0L)).toDouble() / 3_600_000.0
        val freshness = exp(-weights.freshnessDecayLambdaPerHour * ageHours)
        // Exploration stays (weight floor is guarded in WeightSafetyGuard)
        // and is boosted for posts the profile knows nothing about yet, so
        // stronger personalization does not become a filter bubble.
        val explore = random.nextDouble() * weights.explorationRate * EXPLORATION_SCALE *
            if (hasAffinityData) 1.0 else COLD_EXPLORATION_MULTIPLIER
        // Negative author affinity (not-interested / mute / block / short
        // dwell) counts extra: pushing away a disliked author matters more
        // than a small positive nudge.
        val authorTerm = if (authorAffinity < 0) {
            weights.authorAffinity * authorAffinity * NEGATIVE_AUTHOR_MULTIPLIER
        } else {
            weights.authorAffinity * authorAffinity
        }
        return featScore +
            topicAffinityTerm(topics, post.content, weights, topicAffinities) +
            authorTerm +
            weights.socialEngagement * social +
            weights.freshness * freshness +
            explore
    }

    private fun applyDiversityRerank(sorted: List<ScoredPost>): List<ScoredPost> {
        if (sorted.size <= 2) return sorted
        val remaining = sorted.toMutableList()
        val result = mutableListOf<ScoredPost>()

        while (remaining.isNotEmpty()) {
            val lastAuthor = result.lastOrNull()?.post?.authorId
            val lastWasSpice = result.lastOrNull()?.author?.archetypeCategory?.startsWith("SPICE_") == true
            val recentTopics = result.takeLast(2).flatMap { it.matchedTopics }.groupingBy { it }.eachCount()

            var bestIdx = 0
            var bestAdjusted = Double.NEGATIVE_INFINITY
            val window = minOf(remaining.size, 15)
            for (i in 0 until window) {
                val cand = remaining[i]
                var penalty = 0.0
                if (cand.post.authorId == lastAuthor) penalty += 0.75
                if (lastWasSpice && cand.author.archetypeCategory.startsWith("SPICE_")) penalty += 0.65
                if (cand.matchedTopics.any { (recentTopics[it] ?: 0) >= 2 }) penalty += 0.50
                // Same quoted original repeatedly, or a quote next to its
                // original, reads as duplication.
                val recent = result.takeLast(5)
                if (cand.post.quoteOfPostId != null &&
                    recent.any { it.post.quoteOfPostId == cand.post.quoteOfPostId }
                ) {
                    penalty += 0.60
                }
                if (recent.any {
                        it.post.id == cand.post.quoteOfPostId ||
                            it.post.quoteOfPostId == cand.post.id
                    }
                ) {
                    penalty += 0.60
                }
                val adj = cand.score - penalty
                if (adj > bestAdjusted) {
                    bestAdjusted = adj
                    bestIdx = i
                }
            }
            result.add(remaining.removeAt(bestIdx))
        }
        return result
    }

    /**
     * Interleaves in-network (followed) and out-of-network candidates so
     * neither completely crowds out the other: roughly 2 in-network slots
     * per 1 out-of-network slot near the top, score order kept within each.
     */
    private fun mixInAndOutOfNetwork(
        sorted: List<ScoredPost>,
        followingIds: Set<String>,
    ): List<ScoredPost> {
        if (followingIds.isEmpty() || sorted.size <= 3) return sorted
        val inNet = sorted.filter { it.post.authorId in followingIds }.toMutableList()
        val outNet = sorted.filter { it.post.authorId !in followingIds }.toMutableList()
        if (inNet.isEmpty() || outNet.isEmpty()) return sorted
        val result = mutableListOf<ScoredPost>()
        while (inNet.isNotEmpty() || outNet.isNotEmpty()) {
            repeat(2) { if (inNet.isNotEmpty()) result.add(inNet.removeAt(0)) }
            if (outNet.isNotEmpty()) result.add(outNet.removeAt(0))
            if (inNet.isEmpty()) {
                result.addAll(outNet)
                outNet.clear()
            }
        }
        return result
    }

    fun parseTopics(topicsJson: String?): List<String> {
        if (topicsJson.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<String>>(topicsJson) }.getOrDefault(emptyList())
    }
}
