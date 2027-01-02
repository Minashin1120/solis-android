package com.solis.sns.domain.simulation

import com.solis.sns.core.notification.SolisNotificationHelper
import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.AlgorithmDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.MentionDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.dao.PostReportDao
import com.solis.sns.data.local.dao.SafetyFlagDao
import com.solis.sns.data.local.dao.SearchHistoryDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.AnalysisStatus
import com.solis.sns.data.local.entity.FollowEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SeenPostEntity
import com.solis.sns.data.local.prefs.AppPreferences
import com.solis.sns.data.local.prefs.SearchTopicStrength
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.AiBrowseMode
import com.solis.sns.domain.algorithm.AlgorithmSelfImprovementEngine
import com.solis.sns.domain.algorithm.FeedPromptTuning
import com.solis.sns.domain.algorithm.FeedRankingEngine
import com.solis.sns.domain.algorithm.NotInterestedSuppression
import com.solis.sns.domain.algorithm.PostAnalysisService
import com.solis.sns.domain.mention.MentionParser
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.ReportOutcomeType
import com.solis.sns.domain.safety.ReportPolicy
import com.solis.sns.domain.safety.ReportService
import com.solis.sns.domain.mention.MentionReactionPolicy
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.random.Random

data class SimulationCycleReport(
    val accountsCreated: Int = 0,
    val postsCreated: Int = 0,
    val repliesCreated: Int = 0,
    val repostsCreated: Int = 0,
    val quotesCreated: Int = 0,
    val likesCreated: Int = 0,
    val followsCreated: Int = 0,
    val pendingAnalyzed: Int = 0,
    /** Resident reports filed this cycle (at most one). */
    val reportsCreated: Int = 0,
    val selfImproved: Boolean = false,
    /** True when the cycle stopped early at its time budget (partial work kept). */
    val timedOut: Boolean = false,
)

/**
 * Autonomous SNS ecosystem simulation engine:
 * - Starts from an empty timeline (0 AI residents, 0 posts) and organically grows up to `settings.maxAiResidents` (default 50).
 * - Respects time-of-day active hours (`activeHoursJson`) when `settings.timeOfDaySyncEnabled` is ON.
 * - No instant reactions to human posts from ordinary residents; delayed organic reactions default to 0
 *   (ignored) with rare interest-matched replies/reposts. The exception is the rare fixed
 *   instant-responder trait (see [InstantResponderPolicy]): at most one such resident, only inside
 *   their fixed active hours, may reply to an owner post within roughly ten seconds.
 *   Ordinary reactions can cascade through other AIs' For You / Following feeds into buzz or
 *   mini-flames (up to viral caps).
 * - Picks safe `search_history` queries probabilistically (never real-time on search) to organically weave into future posts.
 */
class SimulationEngine(
    private val accountDao: AccountDao,
    private val postDao: PostDao,
    private val postAnalysisDao: PostAnalysisDao,
    private val engagementDao: EngagementDao,
    private val mentionDao: MentionDao,
    private val safetyFlagDao: SafetyFlagDao? = null,
    private val postReportDao: PostReportDao? = null,
    private val reportService: ReportService? = null,
    private val searchHistoryDao: SearchHistoryDao,
    /** Owner interest profile access for not-interested diffusion suppression. */
    private val algorithmDao: AlgorithmDao? = null,
    private val personaEvolution: PersonaEvolution? = null,
    private val preferences: AppPreferences,
    private val feedRankingEngine: FeedRankingEngine,
    private val postAnalysisService: PostAnalysisService,
    private val selfImprovementEngine: AlgorithmSelfImprovementEngine,
    private val accountGenerator: AiAccountGenerator,
    private val contentGenerator: AiContentGenerator,
    private val notificationHelper: SolisNotificationHelper?,
    private val clock: Clock,
    private val random: Random = Random.Default,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    /** Last instant reaction (or attempt) per resident, for the instant-responder cooldown. */
    private val lastInstantReactionAt = mutableMapOf<String, Long>()

    /** Owner posts with an instant reaction already in flight, to avoid duplicates. */
    private val instantInFlightPostIds = mutableSetOf<String>()

    suspend fun runCycle(
        manualTrigger: Boolean = false,
        overrideSettings: SolisSettings? = null,
        // Overall wall-clock budget. Each LLM call has its own HTTP
        // timeout, but a cycle is many sequential calls (analysis,
        // mentions, per-actor generation with regeneration attempts),
        // so without a cycle deadline a slow provider makes a manual
        // cycle appear to run forever. Work already done is kept and
        // the report is marked timedOut.
        timeBudgetMs: Long = if (manualTrigger) MANUAL_CYCLE_BUDGET_MS else BACKGROUND_CYCLE_BUDGET_MS,
    ): SimulationCycleReport {
        val deadlineMs = clock.nowMs() + timeBudgetMs
        fun pastDeadline() = clock.nowMs() >= deadlineMs
        val settings = overrideSettings ?: preferences.current()
        if (settings.globalSimulationPaused && !manualTrigger) {
            return SimulationCycleReport()
        }

        val now = clock.nowMs()
        val currentHour = clock.currentHourOfDay()

        var accountsCreated = 0
        var postsCreated = 0
        var repliesCreated = 0
        var repostsCreated = 0
        var quotesCreated = 0
        var likesCreated = 0
        var followsCreated = 0
        var reportsCreated = 0

        // 1) Analyze pending posts first (including recent human posts before delayed reaction check)
        val analyzed = postAnalysisService.analyzePendingBatch(settings, limit = 4)

        // 1b) Priority: react to pending @mentions of AI residents
        if (!pastDeadline()) {
            repliesCreated += processPendingMentions(settings, manualTrigger = manualTrigger)
        }

        // 1c) Safety-flag events: a resident may (or may not) post about a
        // flag, depending on persona. Only flag metadata is shared.
        if (!pastDeadline()) {
            postsCreated += processPendingSafetyFlagReactions(settings, manualTrigger = manualTrigger)
        }

        // 1d) Post reports: retry due AI reviews that could not run when
        // filed, then let reported residents react to their report
        // notification (anger drawn from persona traits, metadata only).
        if (!pastDeadline()) {
            runCatching { reportService?.processPendingReports(settings) }
        }
        if (!pastDeadline()) {
            postsCreated += processPendingReportReactions(settings, manualTrigger = manualTrigger)
        }

        // 2) Optionally pick a deferred search keyword (never real-time on search)
        val pickedSearchEntry = pickDeferredSearchEntry(settings)

        // 3) Organic AI resident growth (from empty start up to settings.maxAiResidents)
        val currentAiCount = accountDao.countAutonomousAiAccounts()
        val growthChance = when {
            currentAiCount == 0 -> 1.0 // First cycle welcomes the very first AI resident
            currentAiCount < 5 -> if (manualTrigger) 0.85 else 0.65
            currentAiCount < settings.maxAiResidents ->
                ActivityPacePolicy.spec(settings.activityPace).residentGrowthChance
            else -> 0.0
        }
        if (!pastDeadline() && currentAiCount < settings.maxAiResidents && random.nextDouble() < growthChance) {
            val created = accountGenerator.generateAccountIfUnderCap(
                settings = settings,
                seedTopicFromSearch = pickedSearchEntry?.query,
            )
            if (created != null) {
                accountsCreated++
                pickedSearchEntry?.let { searchHistoryDao.markUsedForGeneration(it.id, now) }
            }
        }

        val allAccounts = accountDao.getAll()
        val accountsById = allAccounts.associateBy { it.id }
        val humanOwner = allAccounts.firstOrNull { it.isHumanOwner }
        val autonomousAis = allAccounts.filter { !it.isHumanOwner && !it.isExternalAgent && !it.isBlocked }
        if (autonomousAis.isEmpty()) {
            preferences.update { it.copy(lastSimulationEpochMs = now) }
            return SimulationCycleReport(
                accountsCreated = accountsCreated,
                pendingAnalyzed = analyzed,
                reportsCreated = reportsCreated,
                timedOut = pastDeadline(),
            )
        }

        // Filter AIs active at current hour when time-of-day sync is enabled
        val activeAis = if (settings.timeOfDaySyncEnabled && !manualTrigger) {
            autonomousAis.filter { isAiActiveAtHour(it, currentHour) }.ifEmpty { autonomousAis.take(1) }
        } else {
            autonomousAis
        }

        val recentPosts = postDao.getRecentVisible(limit = 300)
        // Posts the owner marked not-interested spread less: they sink in AI
        // browse feeds and draw fewer reactions/reposts (decaying, not zero).
        val notInterestedPosts = algorithmDao?.getAllNotInterestedPosts()
            ?.associate { it.postId to it.createdAt } ?: emptyMap()
        val analysesByPostId = postAnalysisDao.getAll().associateBy { it.postId }
        // Explicit tuning lives in the interest profile; settings JSON is
        // only a legacy fallback. It steers future generation topics,
        // never resident browsing interests (persona-based).
        val tuningState = algorithmDao?.getAllTopicAffinities()
            ?.let { FeedPromptTuning.stateFromProfile(it) }
            ?: FeedPromptTuning.decode(settings.feedTuningJson)
        val weights = selfImprovementEngine.getActiveWeights()
        // Trends come from recent posts only, age-decayed, with saturated
        // topics excluded; counting every analysis ever made turns one
        // frequent topic into a permanent generation prompt.
        val topTrends = TopicDiversity.topTrends(
            samples = recentPosts.mapNotNull { post ->
                analysesByPostId[post.id]?.let { analysis ->
                    TopicDiversity.TopicSample(
                        topics = feedRankingEngine.parseTopics(analysis.topicsJson),
                        createdAtMs = post.createdAt,
                    )
                }
            },
            nowMs = now,
        )

        // 4) Select AI residents to browse & act this cycle. The pace sets
        // the actor count and post probability; the daily API call limit
        // caps actors so a fast pace cannot outrun the budget.
        val paceSpec = ActivityPacePolicy.spec(settings.activityPace)
        val actorsCount = ActivityPacePolicy.effectiveActors(
            pace = settings.activityPace,
            activeResidents = activeAis.size,
            dailyApiCallLimit = settings.dailyApiCallLimit,
        )
        val actingAis = activeAis.shuffled(random).take(actorsCount)

        var timedOut = pastDeadline()
        for (aiRaw in actingAis) {
            if (pastDeadline()) {
                timedOut = true
                break
            }
            // One-time uniform trait assignment for pre-existing residents.
            val ai = if (ResidentTraits.fromAccount(aiRaw) == null) {
                val withTraits = aiRaw.copy(
                    personaJson = ResidentTraits.mergeIntoPersonaJson(
                        aiRaw.personaJson,
                        ResidentTraits.draw(settings, random),
                    ),
                )
                runCatching { accountDao.upsert(withTraits) }
                withTraits
            } else {
                aiRaw
            }
            // Rare spontaneous persona evolution: new interest, fading
            // interest, or a new dislike, written into the persona.
            if (random.nextDouble() < PersonaEvolution.SPONTANEOUS_PROBABILITY) {
                runCatching {
                    personaEvolution?.maybeEvolve(ai, topTrends, now)
                }
            }
            val browseMode = feedRankingEngine.pickAiBrowseMode(
                forYouPercent = settings.aiBrowseForYouPercent,
                followingPercent = settings.aiBrowseFollowingPercent,
                searchPercent = settings.aiBrowseSearchPercent,
            )
            val aiFollowees = engagementDao.getFolloweeIds(ai.id).toSet()
            // Seen exclusion, same rule as the owner's For You: posts this
            // resident already browsed in a previous For You sample are
            // never recommended to them again. FOLLOWING/SEARCH browsing
            // is not a recommendation and is unaffected.
            val residentSeenPostIds = if (browseMode == AiBrowseMode.FOR_YOU) {
                algorithmDao?.getSeenPostIds(ai.id)?.toSet() ?: emptySet()
            } else {
                emptySet()
            }
            val aiNotes = personaEvolution?.notesOf(ai) ?: emptyList()
            val aiTraits = ResidentTraits.fromAccount(ai)
            val browsedFeed = feedRankingEngine.buildAiBrowseFeed(
                viewerAi = ai,
                mode = browseMode,
                posts = recentPosts,
                analysesByPostId = analysesByPostId,
                accountsById = accountsById,
                viewerFollowingIds = aiFollowees,
                weights = weights,
                nowMs = now,
                limit = GenerationContext.budgetFor(settings.dailyApiCallLimit).surroundingPosts,
                notInterestedPosts = notInterestedPosts,
                residentNotInterestedIds =
                    personaEvolution?.notInterestedIds(ai) ?: emptySet(),
                seenPostIds = residentSeenPostIds,
                residentNotes = aiNotes,
                residentTraits = aiTraits,
                rebuttalPercent = settings.rebuttalPercent,
                nsfwPercent = settings.nsfwPercent,
            )

            // Action A: Original post (always if timeline empty, otherwise pace probability)
            val willRunActionA = recentPosts.isEmpty() || random.nextDouble() < paceSpec.originalPostProbability
            if (willRunActionA && browseMode == AiBrowseMode.FOR_YOU && browsedFeed.isNotEmpty()) {
                // Only mark the whole browse sample seen when it is actually
                // passed to the model as surroundingPosts in Action A.
                runCatching {
                    algorithmDao?.insertSeenPosts(
                        browsedFeed.map { scored ->
                            SeenPostEntity(
                                viewerId = ai.id,
                                postId = scored.post.id,
                                authorId = scored.post.authorId,
                                seenAt = now,
                            )
                        },
                    )
                }
            }
            if (willRunActionA) {
                val searchTopic = if (accountsCreated == 0) pickedSearchEntry?.query else null
                val newPost = contentGenerator.generateOriginalPost(
                    author = ai,
                    surroundingPosts = browsedFeed.map { it.post },
                    topTrends = topTrends,
                    deferredSearchKeyword = searchTopic,
                    settings = settings,
                    tuningState = tuningState,
                )
                if (newPost != null) {
                    postsCreated++
                    if (searchTopic != null && pickedSearchEntry != null) {
                        searchHistoryDao.markUsedForGeneration(pickedSearchEntry.id, now)
                    }
                }
            }

            // Action B: Algorithm-driven reactions (like / repost / reply / follow) on browsed posts
            // Reaction target is a weighted pick from the top of the
            // browsed feed, not strictly #1: with only #1 ever reacted
            // to, anything ranked second or lower could never spread.
            val topCandidate = run {
                val head = browsedFeed.take(
                    settings.aiReactionCandidateCount.coerceIn(1, 20),
                )
                if (head.isEmpty()) {
                    null
                } else {
                    val weights = head.indices.map { 1.0 / (it + 1) }
                    var roll = random.nextDouble() * weights.sum()
                    var picked = head.last()
                    for ((index, weight) in weights.withIndex()) {
                        roll -= weight
                        if (roll <= 0.0) {
                            picked = head[index]
                            break
                        }
                    }
                    picked
                }
            }
            if (topCandidate != null) {
                if (!willRunActionA && browseMode == AiBrowseMode.FOR_YOU) {
                    runCatching {
                        algorithmDao?.insertSeenPosts(
                            listOf(
                                SeenPostEntity(
                                    viewerId = ai.id,
                                    postId = topCandidate.post.id,
                                    authorId = topCandidate.post.authorId,
                                    seenAt = now,
                                ),
                            ),
                        )
                    }
                }
                val targetPost = topCandidate.post
                val targetAuthor = topCandidate.author
                val ageMs = now - targetPost.createdAt
                // Persona judgment: interest match / agreement decides
                // reaction probabilities, not flat dice.
                val targetTopicsForJudgment = feedRankingEngine.parseTopics(
                    analysesByPostId[targetPost.id]?.topicsJson,
                )
                val judgment = PersonaReactionPolicy.judge(
                    resident = ai,
                    interestTopics = feedRankingEngine.parseTopics(ai.interestTopicsJson),
                    notes = aiNotes,
                    postTopics = targetTopicsForJudgment,
                    analysis = analysesByPostId[targetPost.id],
                    traits = aiTraits,
                    rebuttalPercent = settings.rebuttalPercent,
                    nsfwPercent = settings.nsfwPercent,
                    isAdultPost = targetPost.isAdult,
                )

                // Enforce delayed reaction for human posts (no instant reflex replies under 2 minutes unless manual cycle)
                val delayedEnoughForHuman = !targetAuthor.isHumanOwner || manualTrigger || ageMs >= 120_000L
                val passedHumanZeroGate = if (targetAuthor.isHumanOwner && targetPost.replyCount == 0 && targetPost.repostCount == 0 && targetPost.quoteCount == 0) {
                    // 0 reactions is the baseline; occasionally a random handful notice it (or buzz takes over once engagement > 0)
                    judgment.affinity >= 0.55 ||
                        random.nextDouble() >= settings.humanPostZeroReactionBaseRate * (1.0 - judgment.affinity)
                } else {
                    true
                }

                // Residents can also report a post they browsed (the human
                // owner's included, AI report included) when it looks
                // reportable from on-device signals. Deliberately rare and
                // capped at one resident report per cycle; filing runs the
                // same AI review (budget/route-block gate included) as the
                // owner's report button.
                var reportedAndHidden = false
                if (reportsCreated == 0 && reportService != null &&
                    targetAuthor.id != ai.id && !targetPost.isHiddenBySafety &&
                    targetPost.repostOfPostId == null
                ) {
                    val reportCategory = ReportPolicy.residentReportCategory(
                        post = targetPost,
                        analysis = analysesByPostId[targetPost.id],
                    )
                    if (reportCategory != null &&
                        random.nextDouble() < ReportPolicy.residentReportProbability(
                            post = targetPost,
                            analysis = analysesByPostId[targetPost.id],
                            category = reportCategory,
                        )
                    ) {
                        val outcome = runCatching {
                            reportService?.submitReport(
                                reporter = ai,
                                post = targetPost,
                                category = reportCategory,
                                settings = settings,
                            )
                        }.getOrNull()
                        if (outcome != null &&
                            outcome.type != ReportOutcomeType.REJECTED &&
                            outcome.type != ReportOutcomeType.DUPLICATE
                        ) {
                            reportsCreated++
                        }
                        if (outcome?.type == ReportOutcomeType.VIOLATION) {
                            // The review just hid this post; do not like,
                            // repost, reply to, or follow from it in the
                            // same cycle.
                            reportedAndHidden = true
                        }
                    }
                }

                // Residents can press "not interested" themselves: a
                // small chance instead of reacting, higher when the
                // post's topics match none of their persona interests.
                val targetTopics = targetTopicsForJudgment
                val notInterestedChance = judgment.notInterestedProbability
                if (reportedAndHidden) {
                    // Skip all further reactions to the now-hidden post.
                } else if (targetAuthor.id != ai.id &&
                    random.nextDouble() < notInterestedChance
                ) {
                    runCatching {
                        personaEvolution?.markNotInterested(
                            ai, targetPost.id, targetTopics, now,
                        )
                    }
                } else if (delayedEnoughForHuman && passedHumanZeroGate && targetPost.analysisStatus != AnalysisStatus.SKIPPED_SAFETY) {
                    val diffusion = notInterestedPosts[targetPost.id]
                        ?.let { NotInterestedSuppression.diffusionMultiplier(it, now) } ?: 1.0
                    // Like
                    if (!engagementDao.isLiked(ai.id, targetPost.id) && random.nextDouble() < judgment.likeProbability * diffusion) {
                        engagementDao.insertLike(LikeEntity(ai.id, targetPost.id, now))
                        postDao.incrementLikeCount(targetPost.id, 1)
                        likesCreated++
                        if (targetAuthor.isHumanOwner) {
                            notifyHuman(ai, "LIKE", targetPost.id, "${ai.displayName}があなたの投稿にいいねしました", settings, now)
                        }
                    }

                    // Repost (drives organic spread into other AIs' Following & For You feeds!)
                    val canRepost = targetPost.repostCount < settings.viralMaxRepostsPerPost &&
                        postDao.countRepostsByAuthor(targetPost.id, ai.id) == 0
                    val viralBoost = if (feedRankingEngine.engagementScore(targetPost) >= 3.0) 0.20 else 0.0
                    if (canRepost && random.nextDouble() < (judgment.repostProbability + viralBoost) * diffusion) {
                        val rp = PostEntity(
                            id = "repost_${UUID.randomUUID()}",
                            authorId = ai.id,
                            content = targetPost.content,
                            isAdult = targetPost.isAdult,
                            moderationSexualScore = targetPost.moderationSexualScore,
                            moderationHarassmentScore = targetPost.moderationHarassmentScore,
                            repostOfPostId = targetPost.id,
                            analysisStatus = AnalysisStatus.DONE,
                            createdAt = now,
                        )
                        postDao.upsert(rp)
                        postDao.incrementRepostCount(targetPost.id, 1)
                        repostsCreated++
                        if (targetAuthor.isHumanOwner) {
                            notifyHuman(ai, "REPOST", targetPost.id, "${ai.displayName}があなたの投稿をリポストしました", settings, now)
                        }
                    }

                    // Text reaction: reply or quote, exclusive so one
                    // resident never generates both for the same post.
                    // Quote share is 1/3 of the text-reaction roll.
                    // Do not butt in with a spontaneous Action B reply to a
                    // post explicitly addressed to someone else (reply to
                    // another person's post or mention of other accounts only).
                    val replyParentAuthorId = targetPost.replyToPostId
                        ?.let { postDao.getById(it)?.authorId }
                    val mentionedIds = MentionParser.resolveMentionedAccounts(
                        content = targetPost.content,
                        authorId = targetPost.authorId,
                        accounts = allAccounts,
                    ).map { it.id }.toSet()
                    val addressedToOther = (
                        replyParentAuthorId != null &&
                            replyParentAuthorId != ai.id &&
                            ai.id !in mentionedIds
                        ) || (mentionedIds.isNotEmpty() && ai.id !in mentionedIds)
                    val canReply = !addressedToOther &&
                        targetPost.replyCount < settings.viralMaxRepliesPerPost
                    val canQuote = targetPost.quoteCount < settings.viralMaxRepliesPerPost &&
                        targetPost.repostOfPostId == null &&
                        postDao.countQuotesByAuthor(targetPost.id, ai.id) == 0
                    // No thread depth cap: reply probability decays with
                    // depth (faster on controversial branches) so threads
                    // end naturally.
                    val depthDecay = OutputSafetyFilter.threadDepthDecay(
                        parentThreadDepth = targetPost.threadDepth,
                        isControversialThread = judgment.agreement < 0.4,
                    )
                    if ((canReply || canQuote) &&
                        random.nextDouble() < (judgment.replyProbability + viralBoost) * diffusion * depthDecay
                    ) {
                        if (canQuote && random.nextDouble() < 1.0 / 3.0) {
                            val quote = contentGenerator.generateQuote(ai, targetPost, settings)
                            if (quote != null) {
                                // QUOTE notification/queue is handled by
                                // MentionService.recordMentions.
                                quotesCreated++
                            }
                        } else if (canReply) {
                            val reply = contentGenerator.generateReply(ai, targetPost, settings)
                            if (reply != null) {
                                repliesCreated++
                                if (targetAuthor.isHumanOwner && !mentionsAccount(reply, targetAuthor.id)) {
                                    notifyHuman(ai, "REPLY", reply.id, "${ai.displayName}: ${reply.content.take(60)}", settings, now)
                                }
                            }
                        }
                    }

                    // Follow if interested
                    if (targetAuthor.id != ai.id && !engagementDao.isFollowing(ai.id, targetAuthor.id) && random.nextDouble() < judgment.followProbability * diffusion) {
                        engagementDao.insertFollow(FollowEntity(ai.id, targetAuthor.id, now))
                        followsCreated++
                        if (targetAuthor.isHumanOwner) {
                            notifyHuman(ai, "FOLLOW", null, "${ai.displayName}があなたをフォローしました", settings, now)
                        }
                    }
                }
            }
        }

        // 5) Check periodic LLM algorithm self-improvement (silent; visible in Debug Mode only)
        val improved = if (pastDeadline()) {
            timedOut = true
            false
        } else {
            selfImprovementEngine.maybeOptimize(settings) != null
        }
        preferences.update {
            it.copy(
                lastSimulationEpochMs = now,
                lastSelfImproveEpochMs = if (improved) now else it.lastSelfImproveEpochMs,
            )
        }

        return SimulationCycleReport(
            accountsCreated = accountsCreated,
            postsCreated = postsCreated,
            repliesCreated = repliesCreated,
            repostsCreated = repostsCreated,
            quotesCreated = quotesCreated,
            likesCreated = likesCreated,
            followsCreated = followsCreated,
            pendingAnalyzed = analyzed,
            reportsCreated = reportsCreated,
            selfImproved = improved,
            timedOut = timedOut,
        )
    }

    companion object {
        /** Manual "run now" cycle budget: long enough for several generations, never endless. */
        const val MANUAL_CYCLE_BUDGET_MS = 180_000L

        /** Background (WorkManager) cycle budget. */
        const val BACKGROUND_CYCLE_BUDGET_MS = 600_000L
    }


    /**
     * Reacts to unprocessed priority-queue rows of autonomous AI residents
     * (explicit mentions and replies to their posts) with high probability
     * after a short delay. Repeat/mass mentions decay the probability (see
     * [MentionReactionPolicy]); the same decay, hourly caps and thread-depth
     * limits bound AI-to-AI conversation loops. A generation failure
     * (budget/provider) leaves the row queued for retry until expiry
     * instead of consuming it, and a declined probability roll schedules
     * a later revisit (bounded attempts, decaying probability) so the
     * resident can still notice the reply/mention after the fact.
     * Generation goes through the normal
     * budget/safety/provider pipeline. Returns replies created.
     */
    suspend fun processPendingMentions(
        settings: SolisSettings,
        manualTrigger: Boolean = false,
        forceDue: Boolean = false,
        limit: Int = 3,
        instantOnly: Boolean = false,
    ): Int {
        if (settings.globalSimulationPaused && !manualTrigger) return 0
        val now = clock.nowMs()
        val currentHour = clock.currentHourOfDay()
        var created = 0
        var considered = 0
        // Scan all pending mentions so older mentions for currently inactive residents never block
        // newer mentions beyond a fixed LIMIT; only [limit] due mentions are considered per cycle.
        for (mention in mentionDao.getAllUnprocessed()) {
            if (considered >= limit) break
            val target = accountDao.getById(mention.mentionedAccountId)
            val post = postDao.getById(mention.postId)
            val expired = MentionReactionPolicy.isExpired(mention.createdAt, now)
            if (target == null || post == null || expired ||
                target.isHumanOwner || target.isExternalAgent ||
                target.isBlocked || target.isMuted ||
                post.isHiddenBySafety || post.authorId == target.id ||
                post.analysisStatus == AnalysisStatus.SKIPPED_SAFETY
            ) {
                mentionDao.markReactionProcessed(mention.postId, mention.mentionedAccountId, null, null)
                continue
            }
            val instantResponder = InstantResponderPolicy.isInstantResponder(target)
            if (instantOnly && !instantResponder) continue // leave for the normal mention pass
            val minDelayMs = if (instantResponder) {
                InstantResponderPolicy.delayMsFor(target.id)
            } else {
                MentionReactionPolicy.MIN_DELAY_MS
            }
            if (!MentionReactionPolicy.isDue(
                    mention.createdAt, now, forceDue || manualTrigger, minDelayMs,
                )
            ) continue
            if (!manualTrigger &&
                MentionReactionPolicy.isRevisitPending(mention.nextReactionAt, now)
            ) {
                // Declined earlier; the resident has not come back to this
                // reply/mention yet. The short-delay priority pass must not
                // re-roll it immediately.
                continue
            }
            if (instantResponder &&
                !InstantResponderPolicy.isActiveAtHour(target, currentHour)
            ) {
                // Instant responders never react outside their fixed active
                // hours; the mention stays queued for when they are active.
                continue
            }
            if (settings.timeOfDaySyncEnabled && !manualTrigger && !forceDue &&
                !isAiActiveAtHour(target, currentHour)
            ) {
                continue // leave queued until the resident is active (or it expires)
            }
            considered++
            val probability = MentionReactionPolicy.reactionProbability(
                mentionCountInPost = mentionDao.countForPost(post.id),
                recentMentionsFromSameAuthor = mentionDao.countRecentFromAuthor(
                    mentionedAccountId = target.id,
                    authorId = post.authorId,
                    sinceMs = now - MentionReactionPolicy.RECENT_WINDOW_MS,
                    excludePostId = post.id,
                ),
                recentReactionsByTarget = mentionDao.countRecentReactions(
                    accountId = target.id,
                    sinceMs = now - MentionReactionPolicy.RECENT_WINDOW_MS,
                ),
                attempt = mention.reactionAttempts,
            )
            val result = if (random.nextDouble() < probability) {
                contentGenerator.generateReplyWithOutcome(
                    target,
                    post,
                    settings,
                    isMentionReaction = mention.kind == "MENTION",
                    isReplyReaction = mention.kind == "REPLY" || mention.kind == "QUOTE",
                )
            } else {
                null
            }
            if (result?.outcome == ReplyGenerationOutcome.FAILED) {
                // Budget/provider failure: keep the row queued so the
                // reaction can still happen after the limit lifts (the
                // 24-hour expiry above eventually drops it).
                continue
            }
            if (result == null) {
                // The roll declined this time. Do not consume the row:
                // schedule a revisit tens of minutes to a few hours later
                // (bounded attempts, decaying probability) so the resident
                // can notice the reply/mention after the fact.
                val revisitAt = MentionReactionPolicy.revisitAtMs(
                    mentionCreatedAtMs = mention.createdAt,
                    nowMs = now,
                    attemptsSoFar = mention.reactionAttempts,
                    randomFraction = random.nextDouble(),
                )
                if (revisitAt != null) {
                    mentionDao.scheduleReactionRevisit(
                        postId = mention.postId,
                        mentionedAccountId = mention.mentionedAccountId,
                        attempts = mention.reactionAttempts + 1,
                        nextReactionAt = revisitAt,
                    )
                    continue
                }
            }
            val reply = result?.post
            mentionDao.markReactionProcessed(
                postId = mention.postId,
                mentionedAccountId = mention.mentionedAccountId,
                reactionPostId = reply?.id,
                reactedAt = if (reply != null) clock.nowMs() else null,
            )
            if (reply != null) {
                created++
                if (instantResponder) lastInstantReactionAt[target.id] = clock.nowMs()
                val postAuthor = accountDao.getById(post.authorId)
                if (postAuthor?.isHumanOwner == true && !mentionsAccount(reply, postAuthor.id)) {
                    notifyHuman(
                        target, "REPLY", reply.id,
                        "${target.displayName}: ${reply.content.take(60)}", settings, clock.nowMs(),
                    )
                }
            }
        }
        return created
    }

    /**
     * Instant-responder reaction to a fresh owner post. Called by the UI
     * roughly [InstantResponderPolicy.MIN_DELAY_MS]..[InstantResponderPolicy.MAX_DELAY_MS]
     * after the owner posts; generation latency comes on top, landing the
     * reply at roughly ten seconds. At most one resident reacts, only
     * inside their fixed active hours and past their cooldown, and the
     * reply goes through the normal budget/safety generation pipeline, so
     * budget pauses or provider limits simply mean no (or a late) reply.
     * Residents already mentioned in the post are excluded; their mention
     * reaction handles them. Returns 1 when a reply was created.
     */
    suspend fun processInstantOwnerPostReaction(
        postId: String,
        settings: SolisSettings,
    ): Int {
        if (settings.globalSimulationPaused) return 0
        synchronized(instantInFlightPostIds) {
            if (!instantInFlightPostIds.add(postId)) return 0
        }
        try {
            val post = postDao.getById(postId) ?: return 0
            val owner = accountDao.getById(post.authorId) ?: return 0
            if (!owner.isHumanOwner || post.isHiddenBySafety ||
                post.analysisStatus == AnalysisStatus.SKIPPED_SAFETY ||
                post.replyCount >= settings.viralMaxRepliesPerPost
            ) {
                return 0
            }
            val now = clock.nowMs()
            val mentionedIds = MentionParser.resolveMentionedAccounts(
                content = post.content,
                authorId = post.authorId,
                accounts = accountDao.getAll(),
            ).map { it.id }.toSet()
            val responder = InstantResponderPolicy.selectResponders(
                accounts = accountDao.getAutonomousAiAccounts(),
                hour = clock.currentHourOfDay(),
                nowMs = now,
                lastReactionAtByAccount = lastInstantReactionAt,
                excludeAccountIds = mentionedIds,
            ).firstOrNull() ?: return 0
            // Record the attempt either way so frequent owner posts do not
            // re-roll the same resident every few seconds.
            lastInstantReactionAt[responder.id] = now
            val diffusion = algorithmDao?.getAllNotInterestedPosts()
                ?.firstOrNull { it.postId == post.id }
                ?.let { NotInterestedSuppression.diffusionMultiplier(it.createdAt, now) } ?: 1.0
            if (random.nextDouble() >=
                InstantResponderPolicy.OWNER_POST_REACTION_PROBABILITY * diffusion
            ) {
                return 0
            }
            val reply = contentGenerator.generateReply(responder, post, settings) ?: return 0
            if (!mentionsAccount(reply, owner.id)) {
                notifyHuman(
                    responder, "REPLY", reply.id,
                    "${responder.displayName}: ${reply.content.take(60)}",
                    settings, clock.nowMs(),
                )
            }
            return 1
        } finally {
            synchronized(instantInFlightPostIds) { instantInFlightPostIds.remove(postId) }
        }
    }

    /**
     * Considers pending safety-flag events for an optional resident reaction.
     * The flagged resident reacts to its own flag when it is an autonomous AI;
     * for human/MCP flags another active resident is picked. The model
     * decides by persona whether to post at all (`NO_POST` declines); no
     * wording is prescribed and the hidden post body is never shared.
     * Each flag is considered once; provider/budget failures stay queued
     * until the 24-hour expiry. Returns posts created.
     */
    suspend fun processPendingSafetyFlagReactions(
        settings: SolisSettings,
        manualTrigger: Boolean = false,
        limit: Int = 2,
    ): Int {
        val dao = safetyFlagDao ?: return 0
        if (settings.globalSimulationPaused && !manualTrigger) return 0
        val now = clock.nowMs()
        val currentHour = clock.currentHourOfDay()
        var created = 0
        var considered = 0
        for (flag in dao.getAllUnprocessedReactions()) {
            if (considered >= limit) break
            val flaggedAuthor = accountDao.getById(flag.authorAccountId)
            val post = postDao.getById(flag.postId)
            val expired = now - flag.createdAt > 24 * 60 * 60 * 1000L
            if (flaggedAuthor == null || post == null || expired) {
                dao.markReactionProcessed(flag.id, null, now)
                continue
            }
            val reactor = if (!flaggedAuthor.isHumanOwner && !flaggedAuthor.isExternalAgent &&
                !flaggedAuthor.isBlocked && !flaggedAuthor.isMuted
            ) {
                flaggedAuthor
            } else {
                accountDao.getAutonomousAiAccounts()
                    .filter { !it.isBlocked && !it.isMuted }
                    .shuffled(random)
                    .firstOrNull()
            }
            if (reactor == null) {
                // No resident can react yet; leave the event queued until a
                // resident exists or the 24-hour expiry above drops it.
                continue
            }
            if (settings.timeOfDaySyncEnabled && !manualTrigger &&
                !isAiActiveAtHour(reactor, currentHour)
            ) {
                continue // leave queued until the resident is active (or it expires)
            }
            considered++
            val result = contentGenerator.generateSafetyFlagReaction(
                author = reactor,
                flaggedAuthor = flaggedAuthor,
                flag = flag,
                settings = settings,
            )
            when (result.outcome) {
                SafetyFlagReactionOutcome.POSTED -> {
                    created++
                    markFlagReactionProcessed(dao, flag.id, result.postId, reactor)
                }
                SafetyFlagReactionOutcome.DECLINED,
                SafetyFlagReactionOutcome.FLAGGED -> {
                    markFlagReactionProcessed(dao, flag.id, result.postId, reactor)
                }
                SafetyFlagReactionOutcome.FAILED -> {
                    // Leave queued; expiry above eventually drops it.
                }
            }
        }
        return created
    }


    /**
     * Considers decided reports for a reported resident's anger reaction.
     * The author learns about a report only when the verdict is a
     * violation, so the reaction roll (persona traits plus the global
     * aggression setting) is drawn only for violation verdicts;
     * no-violation rows are consumed silently and pending rows never
     * reach here. A declined roll or a `NO_POST` consumes the row, while
     * a generation failure (budget/provider) stays queued until 24 hours
     * after the verdict. Human/external authors never react here.
     * Returns posts created.
     */
    suspend fun processPendingReportReactions(
        settings: SolisSettings,
        manualTrigger: Boolean = false,
        limit: Int = 2,
    ): Int {
        val dao = postReportDao ?: return 0
        if (settings.globalSimulationPaused && !manualTrigger) return 0
        val now = clock.nowMs()
        val currentHour = clock.currentHourOfDay()
        var created = 0
        var considered = 0
        for (report in dao.getAllUnprocessedReactions()) {
            if (considered >= limit) break
            val author = accountDao.getById(report.authorAccountId)
            val reporter = accountDao.getById(report.reporterAccountId)
            val decidedAt = report.resolvedAt ?: report.createdAt
            val expired = now - decidedAt > 24 * 60 * 60 * 1000L
            if (!ReportPolicy.shouldConsiderAngerReaction(report.status) ||
                author == null || reporter == null || expired ||
                author.isHumanOwner || author.isExternalAgent ||
                author.isBlocked || author.isMuted
            ) {
                dao.markReactionProcessed(report.id, null, now)
                continue
            }
            if (settings.timeOfDaySyncEnabled && !manualTrigger &&
                !isAiActiveAtHour(author, currentHour)
            ) {
                continue // leave queued until the resident is active (or it expires)
            }
            considered++
            val angerProbability = ReportPolicy.angerReactionProbability(
                traits = ResidentTraits.fromAccount(author),
                aggressionPercent = settings.aggressionPercent,
                category = report.category,
                status = report.status,
            )
            if (random.nextDouble() >= angerProbability) {
                dao.markReactionProcessed(report.id, null, now)
                continue
            }
            val result = contentGenerator.generateReportReaction(
                author = author,
                reporter = reporter,
                report = report,
                settings = settings,
            )
            when (result.outcome) {
                SafetyFlagReactionOutcome.POSTED -> {
                    created++
                    dao.markReactionProcessed(report.id, result.postId, clock.nowMs())
                }
                SafetyFlagReactionOutcome.DECLINED,
                SafetyFlagReactionOutcome.FLAGGED -> {
                    dao.markReactionProcessed(report.id, result.postId, clock.nowMs())
                }
                SafetyFlagReactionOutcome.FAILED -> {
                    // Leave queued; expiry above eventually drops it.
                }
            }
        }
        return created
    }

    /**
     * Marks a flag reaction processed, snapshotting the reaction post (and
     * its author) into the flag row so the moderation history keeps the
     * reaction detail even after that post is deleted.
     */
    private suspend fun markFlagReactionProcessed(
        dao: com.solis.sns.data.local.dao.SafetyFlagDao,
        flagId: String,
        reactionPostId: String?,
        reactor: AccountEntity,
    ) {
        val now = clock.nowMs()
        val reactionPost = reactionPostId?.let { postDao.getById(it) }
        if (reactionPost == null) {
            dao.markReactionProcessed(flagId, reactionPostId, now)
        } else {
            dao.markReactionProcessedWithSnapshot(
                id = flagId,
                reactionPostId = reactionPost.id,
                reactedAt = now,
                authorDisplayName = reactor.displayName,
                authorHandle = reactor.handle,
                postContent = reactionPost.content,
                postCreatedAt = reactionPost.createdAt,
            )
        }
    }

    private suspend fun pickDeferredSearchEntry(settings: SolisSettings) =
        if (!settings.searchHistoryDeferredGenEnabled) {
            null
        } else {
            val prob = when (settings.searchTopicStrength) {
                SearchTopicStrength.WEAK -> 0.22
                SearchTopicStrength.MEDIUM -> 0.45
                SearchTopicStrength.STRONG -> 0.70
            }
            if (random.nextDouble() < prob) {
                searchHistoryDao.getCandidateTopicsForGeneration(limit = 6).randomOrNull(random)
            } else {
                null
            }
        }

    /** True when a reply mentions [accountId], in which case MentionService already sent the notification. */
    private suspend fun mentionsAccount(post: PostEntity, accountId: String): Boolean =
        MentionParser.resolveMentionedAccounts(
            content = post.content,
            authorId = post.authorId,
            accounts = accountDao.getAll(),
        ).any { it.id == accountId }

    private suspend fun notifyHuman(
        actor: AccountEntity,
        type: String,
        targetPostId: String?,
        message: String,
        settings: SolisSettings,
        nowMs: Long,
    ) {
        engagementDao.upsertNotification(
            NotificationEntity(
                id = "notif_${UUID.randomUUID()}",
                type = type,
                actorAccountId = actor.id,
                targetPostId = targetPostId,
                isRead = false,
                createdAt = nowMs,
            ),
        )
        notificationHelper?.notifySnsEvent(
            title = "Solis",
            body = message,
            enabled = settings.snsOsNotificationsEnabled,
        )
    }

    private fun isAiActiveAtHour(ai: AccountEntity, hour: Int): Boolean {
        val hours = runCatching { json.decodeFromString<List<Int>>(ai.activeHoursJson) }
            .getOrDefault((7..23).toList())
        return hour in hours
    }

}
