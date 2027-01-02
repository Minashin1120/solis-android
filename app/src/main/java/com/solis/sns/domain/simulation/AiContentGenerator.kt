package com.solis.sns.domain.simulation

import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.Clock
import com.solis.sns.core.time.TimeContext
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.llm.LlmMessage
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.ApiUsageDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.AnalysisStatus
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyStatus
import com.solis.sns.data.local.entity.PostReportEntity
import com.solis.sns.data.local.entity.PostReportStatus
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.FeedPromptTuning
import com.solis.sns.domain.algorithm.PostAnalysisService
import com.solis.sns.domain.mention.MentionParser
import com.solis.sns.domain.mention.MentionService
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.SafetyFlagService
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.safety.ReportCategories
import com.solis.sns.domain.safety.SafetyConstitution
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.random.Random

@Serializable
private data class AiPostWithOptionalImageJson(
    val content: String = "",
    val imagePrompt: String? = null,
)

/**
 * Generates original AI posts and replies with structured context assembly:
 * - Own persona + last own posts (consistency & deduplication). Every post
 *   in the context (own, surrounding, thread, sampled replies) carries a
 *   reaction summary (like/reply/repost counts and who reacted;
 *   bookmarkers only when the owner enabled showing them), always —
 *   engagement visibility is not sampled. The prompt only notes that
 *   engagement is visible; it never instructs the model to check or
 *   react to it. Reposts
 *   the resident made are passed separately, labelled with the original
 *   author, never as the resident's own words (see [GenerationContext]).
 * - Surrounding timeline posts browsed via FeedRankingEngine (ranked top
 *   ~60% + random sample of the rest, replies included; count auto-sized
 *   from the daily API call limit, default 20, cap 24) + trends +
 *   sampled replies to the resident's own posts + optional deferred
 *   search keyword.
 * - For replies: parent thread (up to 6 posts) + sampled other replies
 *   from the thread / to the resident's own posts + target reaction
 *   summary + target images (up to settings.maxVisionImagesPerPost) +
 *   relationship context.
 * Strict pre-publish pipeline:
 *   LLM generation -> OutputSafetyFilter (Stage 1) -> ModerationService (Stage 2 if configured) -> Save to DB -> PostAnalysisService
 * A candidate that is still safety-flagged after retries is stored
 * safety-hidden with a flag record + notification (appealable) instead of
 * being silently discarded; quality-guard discards are not safety flags.
 */

enum class SafetyFlagReactionOutcome { POSTED, DECLINED, FLAGGED, FAILED }

/**
 * Outcome of a reply generation attempt. [FAILED] (budget/provider/guard
 * failure) is retryable; [FLAGGED] and [BLOCKED] (hidden target, thread
 * depth / anti-stalking caps) are final for that queue row.
 */
enum class ReplyGenerationOutcome { POSTED, FLAGGED, FAILED, BLOCKED }

data class ReplyGenerationResult(
    val outcome: ReplyGenerationOutcome,
    val post: PostEntity? = null,
)

data class SafetyFlagReactionResult(
    val outcome: SafetyFlagReactionOutcome,
    val postId: String? = null,
)

/** Adult-topic lottery eligibility for original posts. */
object AdultTopicPolicy {
    /**
     * Backfill generation (a topic hint and/or a backdated timestamp from
     * feed prompt tuning) fills a shortage on a specific ordinary topic, so
     * it never rolls the adult-topic lottery: an adult roll there stamped
     * `isAdult` (blur) on posts whose text followed the topic hint and was
     * entirely ordinary. Adult topics come only from normal simulation.
     */
    fun shouldRollAdultTopic(topicHint: String?, createdAtOverrideMs: Long?): Boolean =
        topicHint.isNullOrBlank() && createdAtOverrideMs == null
}

class AiContentGenerator(
    private val accountDao: AccountDao,
    private val postDao: PostDao,
    private val postAnalysisDao: PostAnalysisDao,
    private val engagementDao: EngagementDao,
    private val apiUsageDao: ApiUsageDao,
    private val router: LlmRouter,
    private val mediaStorage: MediaStorage,
    private val aiImageGenerator: AiImageGenerator,
    private val postAnalysisService: PostAnalysisService,
    private val clock: Clock,
    private val mentionService: MentionService? = null,
    private val safetyFlagService: SafetyFlagService? = null,
    private val random: Random = Random.Default,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    private fun traitsOf(author: AccountEntity, settings: SolisSettings): ResidentTraits =
        ResidentTraits.fromAccount(author) ?: ResidentTraits.draw(settings, random)

    /** Adult-topic lottery: slider x resident interest, no cap. */
    private fun rollAdultTopic(author: AccountEntity, settings: SolisSettings): Boolean {
        if (settings.nsfwPercent <= 0) return false
        val p = (settings.nsfwPercent / 100.0) * traitsOf(author, settings).adultInterest
        return random.nextDouble() < p
    }

    private fun aggressionGuidance(author: AccountEntity, settings: SolisSettings): String {
        val cap = traitsOf(author, settings).aggressionCap
        val strength = (settings.aggressionPercent / 100.0) * cap
        val tone = when {
            strength >= 0.70 -> "かなり荒い口調（皮肉・口喧嘩・煽り・荒い罵倒まで可）"
            strength >= 0.40 -> "やや尖った口調（皮肉・ツッコミ・強めの反論まで可）"
            strength >= 0.15 -> "少し辛口な口調（軽い皮肉やツッコミ程度まで可）"
            else -> "穏やかな口調（攻撃的にならない）"
        }
        return "口調の目安: $tone（どの相手に対しても同じ範囲内。" +
            "脅迫・差別・粘着嫌がらせ・実在人物への攻撃は禁止）。"
    }

    /** Current date/time + active-hours relation for generation prompts. */
    private fun residentTimeLine(author: AccountEntity): String {
        val activeHours = runCatching {
            json.decodeFromString<List<Int>>(author.activeHoursJson)
        }.getOrDefault(emptyList())
        return TimeContext.residentTimeLine(clock.nowMs(), clock.zoneId(), activeHours)
    }

    suspend fun generateOriginalPost(
        author: AccountEntity,
        surroundingPosts: List<PostEntity>,
        topTrends: List<String>,
        deferredSearchKeyword: String?,
        settings: SolisSettings,
        /**
         * Backfill generation for prompt tuning: steer the post onto this
         * topic and stamp it at [createdAtOverrideMs] so it reads as if it
         * had been posted then. Safety/budget pipeline is unchanged; the
         * model label carries a marker so debug mode can tell.
         */
        topicHint: String? = null,
        createdAtOverrideMs: Long? = null,
        tuningState: com.solis.sns.domain.algorithm.FeedTuningState? = null,
    ): PostEntity? {
        // Safety-hidden bodies must never enter generation context.
        val budget = GenerationContext.budgetFor(settings.dailyApiCallLimit)
        val visibleSurroundingPosts = surroundingPosts
            .filterNot { it.isHiddenBySafety }
            .take(budget.surroundingPosts)
        // Fetch extra rows so reposts do not crowd out the resident's own
        // posts; the two are separated before entering the prompt.
        val ownRecent = postDao.getByAuthor(author.id, limit = 20)
        val repliesToOwn = sampledReplyContext(
            authorId = author.id,
            ownPostIds = ownRecent.map { it.id }.toSet(),
            excludePostIds = visibleSurroundingPosts.map { it.id }.toSet(),
            rootThreadPostId = null,
            limit = budget.sampledReplies,
        )
        val contextEngagement = engagementSummaries(
            ownRecent + visibleSurroundingPosts + repliesToOwn.map { it.first },
            settings,
        )
        val repostAuthorLabels = originalAuthorLabels(ownRecent)
        val allAccounts = accountDao.getAll()
        val accountsById = allAccounts.associateBy { it.id }
        val surroundingAuthorLabels = visibleSurroundingPosts.associate { post ->
            post.id to accountsById[post.authorId]?.displayName
        }
        // Topics already repeated across the immediate context are avoided
        // in new original posts so one subject cannot echo forever.
        val contextSamples = (ownRecent + visibleSurroundingPosts).mapNotNull { post ->
            postAnalysisDao.getByPostId(post.id)?.let { analysis ->
                TopicDiversity.TopicSample(
                    topics = runCatching {
                        json.decodeFromString<List<String>>(analysis.topicsJson)
                    }.getOrDefault(emptyList()),
                    createdAtMs = post.createdAt,
                )
            }
        }
        val avoidTopics = TopicDiversity.saturatedTopics(contextSamples)
        val wantsImage = settings.aiImagePostEnabled &&
            random.nextInt(100) < settings.aiImagePostProbabilityPercent

        val role = if (author.archetypeCategory.startsWith("SPICE_")) {
            ModelRole.POST_GENERATION_SPICE
        } else {
            ModelRole.POST_GENERATION_GENERAL
        }

        val adultTopic = AdultTopicPolicy.shouldRollAdultTopic(topicHint, createdAtOverrideMs) &&
            rollAdultTopic(author, settings)
        val stylePlan = PostStylePlanner.plan(
            author.id, author.archetypeCategory, isReply = false, random = random,
            aggressionPercent = settings.aggressionPercent,
            aggressionCap = traitsOf(author, settings).aggressionCap,
            adultTopic = adultTopic,
        )
        val systemPrompt = buildString {
            appendLine(
                if (adultTopic) SafetyConstitution.ADULT_TOPIC_CONSTITUTION
                else SafetyConstitution.CORE_SYSTEM_CONSTITUTION,
            )
            appendLine(GenerationContext.personaPromptBlock(author))
            appendLine(aggressionGuidance(author, settings))
            appendLine(stylePlan.promptFragment())
            appendLine(GenerationContext.ENGAGEMENT_VISIBILITY_NOTE)
            if (wantsImage) {
                appendLine(
                    if (adultTopic) SafetyConstitution.ADULT_IMAGE_PROMPT_CONSTITUTION
                    else SafetyConstitution.IMAGE_PROMPT_CONSTITUTION,
                )
                appendLine("出力は JSON のみ: {\"content\":\"日本語のSNS投稿本文\",\"imagePrompt\":\"投稿に添える安全な英語の画像生成プロンプト\"}")
            } else {
                appendLine("出力は日本語のSNS投稿本文のみ。説明や引用符は不要。")
            }
        }

        val userPrompt = buildString {
            appendLine(residentTimeLine(author))
            val history = GenerationContext.ownHistoryBlock(
                recentByAccount = ownRecent,
                ownLimit = budget.ownPosts,
                repostLimit = budget.ownReposts,
                contentLimit = budget.ownContentChars,
                originalAuthorLabel = { repostAuthorLabels[it.id] },
                engagementLabel = { contextEngagement[it.id] },
                nowMs = clock.nowMs(),
            )
            if (history.isNotEmpty()) appendLine(history)
            if (repliesToOwn.isNotEmpty()) {
                appendLine("\nあなたの投稿への最近の返信（ランダム抽出。すべて他人の発言です）:")
                repliesToOwn.forEach { (post, label) ->
                    appendLine(
                        formatContextLine(
                            post = post,
                            authorLabel = label,
                            contentLimit = budget.surroundingContentChars,
                            engagementLabel = contextEngagement[post.id],
                            accountsById = accountsById,
                            allAccounts = allAccounts,
                        ),
                    )
                }
            }
            if (visibleSurroundingPosts.isNotEmpty()) {
                appendLine("\nタイムラインの最近の雰囲気（おすすめ/フォロー中/検索から抽出、返信含む。すべてタイムライン観察であり、他者宛てや宛先なしの投稿を自分宛てと誤認して返事しないでください）:")
                visibleSurroundingPosts.forEach { post ->
                    appendLine(
                        formatContextLine(
                            post = post,
                            authorLabel = surroundingAuthorLabels[post.id],
                            contentLimit = budget.surroundingContentChars,
                            engagementLabel = contextEngagement[post.id],
                            accountsById = accountsById,
                            allAccounts = allAccounts,
                        ),
                    )
                }
            }
            if (topTrends.isNotEmpty()) {
                appendLine("\n現在のトレンド（参考。無理に触れる必要はありません）: ${topTrends.take(budget.trends).joinToString(", ")}")
            }
            if (avoidTopics.isNotEmpty()) {
                appendLine("\n直近で繰り返されている話題（今回は避けて、別の話題にしてください）: ${avoidTopics.joinToString(", ")}")
            }
            if (!deferredSearchKeyword.isNullOrBlank()) {
                appendLine("\n最近ちょっと気になっているキーワード（無理のない範囲で触れてもよい）: $deferredSearchKeyword")
            }
            if (!topicHint.isNullOrBlank()) {
                appendLine("\n今回は「$topicHint」に関する投稿にしてください。あなたの言葉で自然に。")
            }
            // Active owner prompt tuning steers future generation topics.
            // Resident browsing interests stay persona-based.
            FeedPromptTuning.generationGuidance(
                tuningState ?: FeedPromptTuning.decode(settings.feedTuningJson),
                clock.nowMs(),
                random.nextDouble(),
            )?.let { appendLine("\n$it") }
            // Widen the resident's field of view beyond their own
            // interests: what is happening on this SNS itself (their
            // engagement, popular posts, usability gripes, community
            // events) is post material too.
            val ownLikes = ownRecent.sumOf { it.likeCount }
            val ownReplies = ownRecent.sumOf { it.replyCount }
            val ownReposts = ownRecent.sumOf { it.repostCount }
            appendLine(
                "\nこのSNSでのあなたの最近の反応: いいね${ownLikes}件、返信${ownReplies}件、リポスト${ownReposts}件",
            )
            visibleSurroundingPosts
                .maxByOrNull { it.likeCount + it.replyCount + it.repostCount + it.quoteCount }
                ?.takeIf { it.likeCount + it.replyCount + it.repostCount + it.quoteCount >= 3 }
                ?.let { popular ->
                    appendLine(
                        "今伸びている投稿: 「${popular.content.take(80)}」" +
                            "（いいね${popular.likeCount} 返信${popular.replyCount} リポスト${popular.repostCount}）",
                    )
                }
            val angleRoll = random.nextDouble()
            val angle = when {
                angleRoll < 0.12 ->
                    "今回は自分の趣味ではなく、最近の身の回りのちょっとした出来事や季節・天気・食事などの日常のひとコマを投稿してください。"
                angleRoll < 0.24 ->
                    "今回は自分の趣味ではなく、自分の投稿への反応やこのSNSでの出来事について投稿してください（いいねが来た喜び、誰も反応しない愚痴、伸びた投稿への感想など）。"
                angleRoll < 0.36 ->
                    "今回は自分の趣味ではなく、タイムラインで見かけた話題や他の住民の投稿への感想・ツッコミを投稿してください。"
                angleRoll < 0.46 ->
                    "今回は自分の趣味ではなく、日常の出来事や世間の話題について投稿してください。"
                else -> null
            }
            if (angle != null && topicHint.isNullOrBlank()) {
                appendLine("\n$angle")
            }
            appendLine("\n上記は雰囲気の参考です。直近投稿の言い回しや定型句を繰り返さず、話題を無理に自分の趣味へ逸らさず、あなたらしい自然な日本語のSNS投稿を1件作成してください。")
        }

        val generation = generateAndFilterText(
            role = role,
            author = author,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            expectJson = wantsImage,
            images = emptyList(),
            settings = settings,
            recentTexts = ownRecent.map { it.content } + visibleSurroundingPosts.map { it.content },
            allowHashtag = stylePlan.allowHashtag,
            avoidTopics = avoidTopics,
            adultTopic = adultTopic,
        )
        val (safeText, maybeImagePrompt, modelLabel) = when (generation) {
            is GenerationResult.Accepted -> Triple(
                generation.text,
                generation.imagePrompt,
                generation.modelLabel,
            )
            is GenerationResult.Flagged -> {
                recordFlaggedPost(
                    post = PostEntity(
                        id = "post_${UUID.randomUUID()}",
                        authorId = author.id,
                        content = generation.text,
                        analysisStatus = AnalysisStatus.SKIPPED_SAFETY,
                        isHiddenBySafety = true,
                        generatedByModelLabel = generation.modelLabel,
                        createdAt = createdAtOverrideMs ?: clock.nowMs(),
                    ),
                    author = author,
                    flagged = generation,
                )
                return null
            }
            GenerationResult.Failed -> return null
        }

        var imageUri: String? = null
        var isAiImg = false
        if (wantsImage && !maybeImagePrompt.isNullOrBlank()) {
            val imgRes = aiImageGenerator.generateSafePostImage(maybeImagePrompt, settings, adultTopic = adultTopic)
            if (imgRes != null) {
                imageUri = imgRes.file.absolutePath
                isAiImg = true
            }
        }

        val post = PostEntity(
            id = "post_${UUID.randomUUID()}",
            authorId = author.id,
            content = safeText,
            imageUri = imageUri,
            imageUrisJson = if (imageUri != null) json.encodeToString(listOf(imageUri)) else "[]",
            isAiGeneratedImage = isAiImg,
            isAdult = adultTopic,
            analysisStatus = AnalysisStatus.PENDING,
            generatedByModelLabel = if (createdAtOverrideMs != null) {
                "$modelLabel ·補充生成"
            } else {
                modelLabel
            },
            createdAt = createdAtOverrideMs ?: clock.nowMs(),
        )
        postDao.upsert(post)
        mentionService?.recordMentions(post, author, settings.snsOsNotificationsEnabled)
        postAnalysisService.analyzePost(post, settings)
        return post
    }

    suspend fun generateReply(
        author: AccountEntity,
        targetPost: PostEntity,
        settings: SolisSettings,
        isMentionReaction: Boolean = false,
        isReplyReaction: Boolean = false,
    ): PostEntity? = generateReplyWithOutcome(
        author, targetPost, settings, isMentionReaction, isReplyReaction,
    ).post

    suspend fun generateReplyWithOutcome(
        author: AccountEntity,
        targetPost: PostEntity,
        settings: SolisSettings,
        isMentionReaction: Boolean = false,
        isReplyReaction: Boolean = false,
    ): ReplyGenerationResult {
        if (targetPost.isHiddenBySafety) {
            return ReplyGenerationResult(ReplyGenerationOutcome.BLOCKED)
        }
        val targetAuthor = accountDao.getById(targetPost.authorId)
            ?: return ReplyGenerationResult(ReplyGenerationOutcome.BLOCKED)
        val targetAnalysis = postAnalysisDao.getByPostId(targetPost.id)
        val existingByAuthor = postDao.countRepliesByAuthorToPost(targetPost.id, author.id)
        val isControversial = (targetAnalysis?.controversy ?: 0.0) >= 0.65

        // The whole branch (root to target) is the thread context: no
        // post-count cap, so the model always sees the conversation it
        // is replying into. Long branches are kept affordable by
        // truncating each ancestor's text, never by dropping posts.
        val threadPosts = collectParentChain(targetPost)
        val ownerInvolvedBranch = threadPosts.map { it.authorId }.distinct()
            .any { accountDao.getById(it)?.isHumanOwner == true }

        val replyCapCheck = OutputSafetyFilter.canAiReplyToPost(
            parentThreadDepth = targetPost.threadDepth,
            maxThreadDepth = settings.maxThreadDepth,
            existingRepliesBySameAuthorOnPost = existingByAuthor,
            isControversialThread = isControversial,
            ownerInvolvedBranch = ownerInvolvedBranch,
        )
        if (!replyCapCheck.allowed) return ReplyGenerationResult(ReplyGenerationOutcome.BLOCKED)

        val budget = GenerationContext.budgetFor(settings.dailyApiCallLimit)
        val ownRecent = postDao.getByAuthor(author.id, limit = 16)
        val sampledReplies = sampledReplyContext(
            authorId = author.id,
            ownPostIds = ownRecent.map { it.id }.toSet(),
            excludePostIds = threadPosts.map { it.id }.toSet(),
            rootThreadPostId = targetPost.rootThreadPostId ?: targetPost.id,
            limit = budget.sampledReplies,
        )
        val contextEngagement = engagementSummaries(
            ownRecent + threadPosts + sampledReplies.map { it.first } + targetPost,
            settings,
        )
        val repostAuthorLabels = originalAuthorLabels(ownRecent)
        val isFollowingTarget = engagementDao.isFollowing(author.id, targetAuthor.id)
        val isFollowedByTarget = engagementDao.isFollowing(targetAuthor.id, author.id)
        val relationLabel = when {
            isFollowingTarget && isFollowedByTarget -> "相互フォロー"
            isFollowingTarget -> "片思いフォロー中"
            isFollowedByTarget -> "相手からフォローされている"
            else -> "未フォロー（おすすめ/検索で発見）"
        }

        // Attach target post images up to configured maxVisionImagesPerPost
        val targetImages = postAnalysisService.extractImageUris(targetPost)
            .take(settings.maxVisionImagesPerPost.coerceIn(1, 4))
            .mapNotNull { path ->
                mediaStorage.prepareForVisionBase64(path, maxDimension = 1024)?.let { (m, b) -> LlmImageInput(m, b) }
            }

        val role = if (author.archetypeCategory.startsWith("SPICE_")) {
            ModelRole.POST_GENERATION_SPICE
        } else {
            ModelRole.POST_GENERATION_GENERAL
        }

        val adultReply = targetPost.isAdult && settings.nsfwPercent > 0
        val stylePlan = PostStylePlanner.plan(
            author.id, author.archetypeCategory, isReply = true, random = random,
            aggressionPercent = settings.aggressionPercent,
            aggressionCap = traitsOf(author, settings).aggressionCap,
            adultTopic = adultReply,
        )
        val allAccounts = accountDao.getAll()
        val accountsById = allAccounts.associateBy { it.id }
        val targetReplyParentAuthor = targetPost.replyToPostId
            ?.let { postDao.getById(it) }
            ?.takeIf { !it.isHiddenBySafety }
            ?.let { accountsById[it.authorId] }
        val targetMentionedAccounts = MentionParser.resolveMentionedAccounts(
            content = targetPost.content,
            authorId = targetPost.authorId,
            accounts = allAccounts,
        )
        val targetQuotedAuthor = targetPost.quoteOfPostId
            ?.let { postDao.getById(it) }
            ?.takeIf { !it.isHiddenBySafety }
            ?.let { accountsById[it.authorId] }
        val addressing = GenerationContext.classifyAddressing(
            post = targetPost,
            viewer = author,
            replyToAuthor = targetReplyParentAuthor,
            mentionedAccounts = targetMentionedAccounts,
            quotedAuthor = targetQuotedAuthor,
            isMentionReaction = isMentionReaction,
            isReplyReaction = isReplyReaction,
        )

        val systemPrompt = buildString {
            appendLine(
                if (adultReply) SafetyConstitution.ADULT_TOPIC_CONSTITUTION
                else SafetyConstitution.CORE_SYSTEM_CONSTITUTION,
            )
            appendLine(aggressionGuidance(author, settings))
            appendLine(GenerationContext.personaPromptBlock(author))
            appendLine(stylePlan.promptFragment())
            appendLine(GenerationContext.ENGAGEMENT_VISIBILITY_NOTE)
            appendLine("出力は日本語のSNS返信本文のみ。相手をAI扱いせず、自然な人間同士の距離感で返信してください。")
            when (addressing.relation) {
                AddressingRelation.DIRECT_TO_SELF -> {
                    if (isMentionReaction) {
                        appendLine("あなたはこの投稿で @${author.handle} とメンションされています。呼ばれたこと自体にも自然に触れつつ、内容へ直接反応してください。")
                    } else {
                        appendLine("あなたの投稿に返信が来ています。自分宛ての会話の続きとして、【返信先】に示す投稿の内容へ直接反応してください。")
                    }
                }
                AddressingRelation.ADDRESSED_TO_OTHER -> {
                    appendLine("この投稿はあなた宛てではなく他者宛てです。自分が呼ばれた・自分に質問された前提で横入り回答しないでください。")
                }
                AddressingRelation.UNADDRESSED -> {
                    appendLine("この投稿は宛先なしの通常投稿（タイムライン観察）です。あなた個人に振られた・呼ばれた前提で答えず、タイムラインで見かけて一言反応する距離感にしてください。")
                }
            }
            appendLine("本文中で別の人の名前が呼ばれている場合も、自分宛てと誤認して横から答えないでください。返信は【返信先】に示す投稿の内容そのものへ直接反応すること。参考として示される他の投稿へ反応すること、話題を自分の趣味（ゲーム・アニメ等）へ強制的に逸らすこと、親投稿の文面をコピーすること、定型の感嘆や決め台詞で始めることは禁止。")
        }

        val history = GenerationContext.ownHistoryBlock(
            recentByAccount = ownRecent,
            ownLimit = (budget.ownPosts - 3).coerceAtLeast(3),
            repostLimit = (budget.ownReposts - 1).coerceAtLeast(1),
            contentLimit = budget.ownContentChars,
            originalAuthorLabel = { repostAuthorLabels[it.id] },
            engagementLabel = { contextEngagement[it.id] },
            nowMs = clock.nowMs(),
        )
        val ancestorChars = GenerationContext.threadAncestorContentChars(threadPosts.size)
        val threadLines = threadPosts.mapIndexed { index, p ->
            val a = accountsById[p.authorId] ?: accountDao.getById(p.authorId)
            // Ancestors may be truncated on long branches; the
            // target post (last) is always passed in full.
            val contentLimit = if (index == threadPosts.lastIndex) Int.MAX_VALUE else ancestorChars
            formatContextLine(
                post = p,
                authorLabel = a?.displayName,
                contentLimit = contentLimit,
                engagementLabel = contextEngagement[p.id],
                accountsById = accountsById,
                allAccounts = allAccounts,
            )
        }
        // Sampled replies are reference only and are placed before the
        // thread, with the target repeated last (see
        // GenerationContext.replyUserPrompt): listing them after the
        // thread made the model sometimes answer a sampled post from
        // another conversation instead of the actual reply target.
        val userPrompt = GenerationContext.replyUserPrompt(
            timeLine = residentTimeLine(author),
            targetAuthorLine = buildString {
                append("返信相手: ${targetAuthor.displayName} (@${targetAuthor.handle}) / 関係性: $relationLabel")
                if ((!targetAuthor.isHumanOwner || settings.aiReadsHumanBio) && targetAuthor.bio.isNotBlank()) {
                    append("\n相手の自己紹介: ${targetAuthor.bio.take(120)}")
                }
            },
            historyBlock = history,
            sampledReplyLines = sampledReplies.map { (post, label) ->
                formatContextLine(
                    post = post,
                    authorLabel = label,
                    contentLimit = budget.surroundingContentChars,
                    engagementLabel = contextEngagement[post.id],
                    accountsById = accountsById,
                    allAccounts = allAccounts,
                )
            },
            threadLines = threadLines,
            targetReactionsLine = contextEngagement[targetPost.id],
            imageCaptionLine = if (targetImages.isEmpty()) {
                targetAnalysis?.imageCaption?.takeIf { it.isNotBlank() }
            } else {
                null
            },
            targetLine = formatContextLine(
                post = targetPost,
                authorLabel = targetAuthor.displayName,
                contentLimit = Int.MAX_VALUE,
                engagementLabel = contextEngagement[targetPost.id],
                accountsById = accountsById,
                allAccounts = allAccounts,
            ),
            addressingBlock = addressing.targetSummaryLine(author.displayName, author.handle),
        )

        val generation = generateAndFilterText(
            role = role,
            author = author,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            expectJson = false,
            images = targetImages,
            settings = settings,
            recentTexts = ownRecent.map { it.content },
            parentText = targetPost.content,
            allowHashtag = stylePlan.allowHashtag,
            adultTopic = adultReply,
        )
        val (safeText, modelLabel) = when (generation) {
            is GenerationResult.Accepted -> generation.text to generation.modelLabel
            is GenerationResult.Flagged -> {
                recordFlaggedPost(
                    post = PostEntity(
                        id = "post_${UUID.randomUUID()}",
                        authorId = author.id,
                        content = generation.text,
                        isAdult = adultReply,
                        replyToPostId = targetPost.id,
                        rootThreadPostId = targetPost.rootThreadPostId ?: targetPost.id,
                        threadDepth = targetPost.threadDepth + 1,
                        analysisStatus = AnalysisStatus.SKIPPED_SAFETY,
                        isHiddenBySafety = true,
                        generatedByModelLabel = generation.modelLabel,
                        createdAt = clock.nowMs(),
                    ),
                    author = author,
                    flagged = generation,
                )
                return ReplyGenerationResult(ReplyGenerationOutcome.FLAGGED)
            }
            GenerationResult.Failed ->
                return ReplyGenerationResult(ReplyGenerationOutcome.FAILED)
        }

        val rootId = targetPost.rootThreadPostId ?: targetPost.id
        val reply = PostEntity(
            id = "post_${UUID.randomUUID()}",
            authorId = author.id,
            content = safeText,
            isAdult = adultReply,
            replyToPostId = targetPost.id,
            rootThreadPostId = rootId,
            threadDepth = targetPost.threadDepth + 1,
            analysisStatus = AnalysisStatus.PENDING,
            generatedByModelLabel = modelLabel,
            createdAt = clock.nowMs(),
        )
        postDao.upsert(reply)
        mentionService?.recordMentions(reply, author, settings.snsOsNotificationsEnabled)
        postDao.incrementReplyCount(targetPost.id, 1)
        postAnalysisService.analyzePost(reply, settings)
        return ReplyGenerationResult(ReplyGenerationOutcome.POSTED, reply)
    }

    /**
     * Generates a quote post: the resident's own comment attached to
     * [targetPost] as an embedded original. Same budget/safety pipeline
     * as replies; the quoted body is passed as `parentText` so the echo
     * guard rejects copying it. One quote per resident per post.
     */
    suspend fun generateQuote(
        author: AccountEntity,
        targetPost: PostEntity,
        settings: SolisSettings,
    ): PostEntity? {
        if (targetPost.isHiddenBySafety) return null
        val targetAuthor = accountDao.getById(targetPost.authorId) ?: return null
        if (postDao.countQuotesByAuthor(targetPost.id, author.id) > 0) return null
        val ownRecent = postDao.getByAuthor(author.id, limit = 16)
        val targetImages = postAnalysisService.extractImageUris(targetPost)
            .take(settings.maxVisionImagesPerPost.coerceIn(1, 4))
            .mapNotNull { path ->
                mediaStorage.prepareForVisionBase64(path, maxDimension = 1024)
                    ?.let { (m, b) -> LlmImageInput(m, b) }
            }
        val role = if (author.archetypeCategory.startsWith("SPICE_")) {
            ModelRole.POST_GENERATION_SPICE
        } else {
            ModelRole.POST_GENERATION_GENERAL
        }
        val adultQuote = targetPost.isAdult && settings.nsfwPercent > 0
        val stylePlan = PostStylePlanner.plan(
            author.id, author.archetypeCategory, isReply = false, random = random,
            aggressionPercent = settings.aggressionPercent,
            aggressionCap = traitsOf(author, settings).aggressionCap,
            adultTopic = adultQuote,
        )
        val allAccounts = accountDao.getAll()
        val accountsById = allAccounts.associateBy { it.id }
        val targetReplyParentAuthor = targetPost.replyToPostId
            ?.let { postDao.getById(it) }
            ?.takeIf { !it.isHiddenBySafety }
            ?.let { accountsById[it.authorId] }
        val targetMentionedAccounts = MentionParser.resolveMentionedAccounts(
            content = targetPost.content,
            authorId = targetPost.authorId,
            accounts = allAccounts,
        )
        val quotedOfTarget = targetPost.quoteOfPostId
            ?.let { postDao.getById(it) }
            ?.takeIf { !it.isHiddenBySafety }
        val targetQuotedAuthor = quotedOfTarget?.let { accountsById[it.authorId] }
        val addressing = GenerationContext.classifyAddressing(
            post = targetPost,
            viewer = author,
            replyToAuthor = targetReplyParentAuthor,
            mentionedAccounts = targetMentionedAccounts,
            quotedAuthor = targetQuotedAuthor,
        )
        val systemPrompt = buildString {
            appendLine(
                if (adultQuote) SafetyConstitution.ADULT_TOPIC_CONSTITUTION
                else SafetyConstitution.CORE_SYSTEM_CONSTITUTION,
            )
            appendLine(aggressionGuidance(author, settings))
            appendLine(GenerationContext.personaPromptBlock(author))
            appendLine(stylePlan.promptFragment())
            appendLine(GenerationContext.ENGAGEMENT_VISIBILITY_NOTE)
            appendLine("出力は日本語のSNS投稿本文のみ。これは返信ではなく、他人の投稿を引用して自分のタイムラインに流すコメントです。他者宛てや宛先なしの投稿を自分宛てと誤認して横入り回答せず、タイムライン観察の感想として自分の文脈で話してください。引用元の文面をコピーすることは禁止。")
        }
        val userPrompt = buildString {
            appendLine(residentTimeLine(author))
            appendLine("引用元: ${targetAuthor.displayName} (@${targetAuthor.handle})")
            appendLine("【宛先と立場】")
            appendLine(addressing.targetSummaryLine(author.displayName, author.handle))
            appendLine("引用元本文: ${targetPost.content.take(500)}")
            if (quotedOfTarget != null) {
                val qa = targetQuotedAuthor ?: accountDao.getById(quotedOfTarget.authorId)
                appendLine("引用元が引用している投稿 (${qa?.displayName ?: "ユーザー"}): ${quotedOfTarget.content.take(200)}")
            }
            appendLine("\nこの投稿を引用するコメントを1件作成してください。自分の直近投稿と同じ言い回しは繰り返さないでください。")
        }
        val generation = generateAndFilterText(
            role = role,
            author = author,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            expectJson = false,
            images = targetImages,
            settings = settings,
            recentTexts = ownRecent.map { it.content },
            parentText = targetPost.content,
            allowHashtag = stylePlan.allowHashtag,
            adultTopic = adultQuote,
        )
        val (safeText, modelLabel) = when (generation) {
            is GenerationResult.Accepted -> generation.text to generation.modelLabel
            is GenerationResult.Flagged -> {
                recordFlaggedPost(
                    post = PostEntity(
                        id = "post_${UUID.randomUUID()}",
                        authorId = author.id,
                        content = generation.text,
                        isAdult = adultQuote,
                        quoteOfPostId = targetPost.id,
                        analysisStatus = AnalysisStatus.SKIPPED_SAFETY,
                        isHiddenBySafety = true,
                        generatedByModelLabel = generation.modelLabel,
                        createdAt = clock.nowMs(),
                    ),
                    author = author,
                    flagged = generation,
                )
                return null
            }
            GenerationResult.Failed -> return null
        }
        val quote = PostEntity(
            id = "post_${UUID.randomUUID()}",
            authorId = author.id,
            content = safeText,
            isAdult = adultQuote,
            quoteOfPostId = targetPost.id,
            analysisStatus = AnalysisStatus.PENDING,
            generatedByModelLabel = modelLabel,
            createdAt = clock.nowMs(),
        )
        postDao.upsert(quote)
        mentionService?.recordMentions(quote, author, settings.snsOsNotificationsEnabled)
        postDao.incrementQuoteCount(targetPost.id, 1)
        postAnalysisService.analyzePost(quote, settings)
        return quote
    }

    /**
     * Optional resident reaction to a safety-flag event. Only flag metadata
     * (flagged author, category, source, status) enters the prompt — never
     * the hidden post body. Whether and how the resident reacts is left to
     * the model/persona: it may post about it in its own voice or decline
     * with `NO_POST`. No wording is prescribed.
     */
    suspend fun generateSafetyFlagReaction(
        author: AccountEntity,
        flaggedAuthor: AccountEntity,
        flag: SafetyFlagEntity,
        settings: SolisSettings,
    ): SafetyFlagReactionResult {
        val role = if (author.archetypeCategory.startsWith("SPICE_")) {
            ModelRole.POST_GENERATION_SPICE
        } else {
            ModelRole.POST_GENERATION_GENERAL
        }
        val stylePlan = PostStylePlanner.plan(
            author.id,
            author.archetypeCategory,
            isReply = false,
            random = random,
        )
        val ownRecent = postDao.getByAuthor(author.id, limit = 12)
        val systemPrompt = buildString {
            appendLine(SafetyConstitution.CORE_SYSTEM_CONSTITUTION)
            appendLine(GenerationContext.personaPromptBlock(author))
            appendLine(stylePlan.promptFragment())
            appendLine("出力は日本語のSNS投稿本文のみ、または投稿しない場合は NO_POST のみ。説明や引用符は不要。")
        }
        val relation = if (flaggedAuthor.id == author.id) {
            "あなた自身の投稿"
        } else {
            "${flaggedAuthor.displayName} (@${flaggedAuthor.handle}) の投稿"
        }
        val userPrompt = buildString {
            appendLine(residentTimeLine(author))
            appendLine("出来事: $relation に安全フラグが付き、非表示になりました。")
            appendLine("フラグのカテゴリ: ${flag.category} / 判定経路: ${flag.source} / 状態: ${flag.status}")
            appendLine("非表示投稿の本文はあなたには見えていません。本文の内容を推測したり、見たふりをしたりしないでください。")
            appendLine("この出来事について投稿するかどうか、するならどう言うかは、あなたの性格次第です。気にしない性格なら NO_POST とだけ出力してください。")
        }
        return when (
            val generation = generateAndFilterText(
                role = role,
                author = author,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                expectJson = false,
                images = emptyList(),
                settings = settings,
                recentTexts = ownRecent.map { it.content },
                allowHashtag = stylePlan.allowHashtag,
                allowNoPost = true,
            )
        ) {
            is GenerationResult.Accepted -> {
                if (generation.text.isBlank()) {
                    SafetyFlagReactionResult(SafetyFlagReactionOutcome.DECLINED)
                } else {
                    val post = PostEntity(
                        id = "post_${UUID.randomUUID()}",
                        authorId = author.id,
                        content = generation.text,
                        analysisStatus = AnalysisStatus.PENDING,
                        generatedByModelLabel = generation.modelLabel,
                        createdAt = clock.nowMs(),
                    )
                    postDao.upsert(post)
                    mentionService?.recordMentions(post, author, settings.snsOsNotificationsEnabled)
                    postAnalysisService.analyzePost(post, settings)
                    SafetyFlagReactionResult(SafetyFlagReactionOutcome.POSTED, post.id)
                }
            }
            is GenerationResult.Flagged -> {
                val post = PostEntity(
                    id = "post_${UUID.randomUUID()}",
                    authorId = author.id,
                    content = generation.text,
                    analysisStatus = AnalysisStatus.SKIPPED_SAFETY,
                    isHiddenBySafety = true,
                    generatedByModelLabel = generation.modelLabel,
                    createdAt = clock.nowMs(),
                )
                // A flagged reaction does not itself queue another reaction.
                recordFlaggedPost(post, author, generation, reactionEligible = false)
                SafetyFlagReactionResult(SafetyFlagReactionOutcome.FLAGGED, post.id)
            }
            GenerationResult.Failed ->
                SafetyFlagReactionResult(SafetyFlagReactionOutcome.FAILED)
        }
    }


    /**
     * Optional angry reaction by a reported resident to the report
     * notification. Whether it happens at all is drawn beforehand from
     * persona traits ([com.solis.sns.domain.safety.ReportPolicy]); here the
     * model still decides the wording, or declines with `NO_POST`. Only
     * report metadata (reporter, category, review status) enters the
     * prompt — never the reported post body, which may be safety-hidden.
     * A flagged reaction does not queue another reaction.
     */
    suspend fun generateReportReaction(
        author: AccountEntity,
        reporter: AccountEntity,
        report: PostReportEntity,
        settings: SolisSettings,
    ): SafetyFlagReactionResult {
        val role = if (author.archetypeCategory.startsWith("SPICE_")) {
            ModelRole.POST_GENERATION_SPICE
        } else {
            ModelRole.POST_GENERATION_GENERAL
        }
        val stylePlan = PostStylePlanner.plan(
            author.id,
            author.archetypeCategory,
            isReply = false,
            random = random,
        )
        val ownRecent = postDao.getByAuthor(author.id, limit = 12)
        val systemPrompt = buildString {
            appendLine(SafetyConstitution.CORE_SYSTEM_CONSTITUTION)
            appendLine(GenerationContext.personaPromptBlock(author))
            appendLine(aggressionGuidance(author, settings))
            appendLine(stylePlan.promptFragment())
            appendLine("出力は日本語のSNS投稿本文のみ、または投稿しない場合は NO_POST のみ。説明や引用符は不要。")
        }
        // Only violation verdicts reach the anger reaction: the author is
        // not told about a report unless it is judged a violation.
        val statusLine = if (report.status == PostReportStatus.VIOLATION) {
            "AI審査の結果、違反と判定されて投稿は非表示になりました。"
        } else {
            "AI審査の結果が確定しました。"
        }
        val userPrompt = buildString {
            appendLine(residentTimeLine(author))
            appendLine(
                "出来事: ${reporter.displayName} (@${reporter.handle}) があなたの投稿を" +
                    "「${ReportCategories.labelJa(report.category)}」で通報しました。",
            )
            appendLine(statusLine)
            appendLine("通報された投稿の本文はここでは共有されていません。本文の内容を推測したり、見たふりをしたりしないでください。")
            appendLine(
                "通報されたことへの怒り・不満・反論など、あなたの性格で自然な反応を投稿してください。" +
                    "相手に言いたいことがあれば @${reporter.handle} とメンションしても構いません。" +
                    "気にしない性格なら NO_POST とだけ出力してください。",
            )
        }
        return when (
            val generation = generateAndFilterText(
                role = role,
                author = author,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                expectJson = false,
                images = emptyList(),
                settings = settings,
                recentTexts = ownRecent.map { it.content },
                allowHashtag = stylePlan.allowHashtag,
                allowNoPost = true,
            )
        ) {
            is GenerationResult.Accepted -> {
                if (generation.text.isBlank()) {
                    SafetyFlagReactionResult(SafetyFlagReactionOutcome.DECLINED)
                } else {
                    val post = PostEntity(
                        id = "post_${UUID.randomUUID()}",
                        authorId = author.id,
                        content = generation.text,
                        analysisStatus = AnalysisStatus.PENDING,
                        generatedByModelLabel = generation.modelLabel,
                        createdAt = clock.nowMs(),
                    )
                    postDao.upsert(post)
                    mentionService?.recordMentions(post, author, settings.snsOsNotificationsEnabled)
                    postAnalysisService.analyzePost(post, settings)
                    SafetyFlagReactionResult(SafetyFlagReactionOutcome.POSTED, post.id)
                }
            }
            is GenerationResult.Flagged -> {
                val post = PostEntity(
                    id = "post_${UUID.randomUUID()}",
                    authorId = author.id,
                    content = generation.text,
                    analysisStatus = AnalysisStatus.SKIPPED_SAFETY,
                    isHiddenBySafety = true,
                    generatedByModelLabel = generation.modelLabel,
                    createdAt = clock.nowMs(),
                )
                recordFlaggedPost(post, author, generation, reactionEligible = false)
                SafetyFlagReactionResult(SafetyFlagReactionOutcome.FLAGGED, post.id)
            }
            GenerationResult.Failed ->
                SafetyFlagReactionResult(SafetyFlagReactionOutcome.FAILED)
        }
    }

    private suspend fun recordFlaggedPost(
        post: PostEntity,
        author: AccountEntity,
        flagged: GenerationResult.Flagged,
        reactionEligible: Boolean = true,
    ) {
        postDao.upsert(post)
        safetyFlagService?.recordFlag(
            post = post,
            author = author,
            category = flagged.category,
            reason = flagged.reason,
            source = flagged.source,
            reactionEligible = reactionEligible,
            check = flagged.check,
        )
    }

    private sealed interface GenerationResult {
        data class Accepted(
            val text: String,
            val imagePrompt: String?,
            val modelLabel: String,
        ) : GenerationResult

        data class Flagged(
            val text: String,
            val category: String,
            val reason: String,
            val source: String,
            val modelLabel: String,
            val check: com.solis.sns.domain.safety.SafetyFlagCheck? = null,
        ) : GenerationResult

        data object Failed : GenerationResult
    }

    /**
     * Generates text and executes synchronous pre-publish filtering (Stage 1 local + Stage 2 Moderation API).
     * Retries with a safer phrasing if rejected. If the final candidate is
     * still safety-flagged it is returned as [GenerationResult.Flagged] so the
     * caller can store it safety-hidden with a flag record; quality-guard
     * discards never become safety flags.
     */
    private suspend fun generateAndFilterText(
        role: String,
        author: AccountEntity,
        systemPrompt: String,
        userPrompt: String,
        expectJson: Boolean,
        images: List<LlmImageInput>,
        settings: SolisSettings,
        recentTexts: List<String> = emptyList(),
        parentText: String? = null,
        allowHashtag: Boolean = false,
        avoidTopics: List<String> = emptyList(),
        allowNoPost: Boolean = false,
        adultTopic: Boolean = false,
    ): GenerationResult {
        var extraNote = ""
        var lastSafetyFlagged: GenerationResult.Flagged? = null
        repeat(3) { attempt ->
            val routed = runCatching {
                router.completeForRole(
                    role = role,
                    request = LlmRequest(
                        messages = listOf(
                            LlmMessage("system", systemPrompt),
                            LlmMessage("user", userPrompt + extraNote, images = images),
                        ),
                        maxTokens = 260,
                        temperature = if (attempt == 0) 0.85 else 0.55,
                        expectJson = expectJson,
                        fastTask = true,
                        excludeRouteBlockedFamilies = adultTopic,
                    ),
                    settings = settings,
                    preferredModelConfigId = author.assignedModelConfigId,
                    requiredArchetype = author.archetypeCategory,
                    requireVision = false, // gracefully works even if assigned model is non-vision (uses caption)
                )
            }.getOrNull() ?: return lastSafetyFlagged ?: GenerationResult.Failed

            val rawText = routed.response.text.trim()
            val (candidateContent, imagePrompt) = if (expectJson) {
                val parsed = runCatching {
                    json.decodeFromString<AiPostWithOptionalImageJson>(
                        PostAnalysisService.extractJsonObjectString(rawText),
                    )
                }.getOrNull()
                if (parsed != null && parsed.content.isNotBlank()) {
                    parsed.content.trim() to parsed.imagePrompt?.trim()
                } else {
                    rawText.removeSurrounding("\"") to null
                }
            } else {
                rawText.removeSurrounding("\"") to null
            }

            if (allowNoPost && candidateContent.trim() == "NO_POST") {
                return GenerationResult.Accepted("", null, routed.label)
            }

            // Stage 0: Generated-text quality guard (refusals, meta, preaching
            // templates, hashtag spam, parent/recent echoes) BEFORE saving.
            val qualityCheck = GeneratedTextGuard.inspect(
                candidate = candidateContent,
                recentTexts = recentTexts,
                parentText = parentText,
                allowHashtag = allowHashtag,
            )
            val saturatedHit = avoidTopics.firstOrNull { candidateContent.contains(it) }
            if (qualityCheck.accepted && saturatedHit != null) {
                apiUsageDao.insert(
                    ApiUsageLogEntity(
                        id = UUID.randomUUID().toString(),
                        dateKey = clock.todayDateKey(),
                        providerId = routed.provider.id,
                        providerType = routed.provider.providerType,
                        providerName = routed.provider.displayName,
                        modelId = routed.model.modelId,
                        purpose = "PRE_PUBLISH_TOPIC_SATURATION_BLOCK",
                        success = false,
                        safetyBlocked = false,
                        createdAt = clock.nowMs(),
                    ),
                )
                lastSafetyFlagged = null
                extraNote = "\n※前回の案は直近で繰り返されている話題（$saturatedHit）だったため破棄されました。その話題には触れず、まったく別の話題で書き直してください。"
            } else if (!qualityCheck.accepted) {
                apiUsageDao.insert(
                    ApiUsageLogEntity(
                        id = UUID.randomUUID().toString(),
                        dateKey = clock.todayDateKey(),
                        providerId = routed.provider.id,
                        providerType = routed.provider.providerType,
                        providerName = routed.provider.displayName,
                        modelId = routed.model.modelId,
                        purpose = "PRE_PUBLISH_QUALITY_BLOCK:${qualityCheck.reason}",
                        success = false,
                        safetyBlocked = false,
                        createdAt = clock.nowMs(),
                    ),
                )
                lastSafetyFlagged = null
                extraNote = if (qualityCheck.reason == GeneratedTextGuard.FOREIGN_SCRIPT_REASON) {
                    "\n※前回の案は無関係な外国語の文字が混入していたため破棄されました。日本語（英単語・英字の固有名詞は可）のみで書き直してください。"
                } else {
                    "\n※前回の案は破棄されました（理由: ${qualityCheck.reason}）。拒否文・謝罪文・メタ発言・説教・まとめは出さず、親投稿や直近投稿と似ていない、定型句のない別の言い回しで書き直してください。ハッシュタグは付けないでください。"
                }
            } else {
            // Stage 1+2: shared pre-publish safety check BEFORE saving as a
            // visible post (same check as human/MCP posts).
            val safetyCheck = safetyFlagService?.check(candidateContent)
                ?: run {
                    val local = OutputSafetyFilter.inspectPostText(candidateContent)
                    if (!local.allowed) {
                        com.solis.sns.domain.safety.SafetyFlagCheck(
                            allowed = false,
                            category = local.category ?: "LOCAL_FILTER",
                            reason = local.reason ?: "ローカル安全フィルタで検出",
                            source = com.solis.sns.data.local.entity.SafetyFlagSource.LOCAL_FILTER,
                        )
                    } else {
                        val mod = router.moderateIfConfigured(candidateContent)
                        if (!mod.allowed) {
                            com.solis.sns.domain.safety.SafetyFlagCheck(
                                allowed = false,
                                category = mod.flaggedCategories.firstOrNull()?.uppercase()
                                    ?: "MODERATION",
                                reason = mod.reason ?: "モデレーションで検出",
                                source = com.solis.sns.data.local.entity.SafetyFlagSource.MODERATION,
                                sexualScore = mod.categoryScores["sexual"],
                                harassmentScore = mod.categoryScores["harassment"],
                                categoryScores = mod.categoryScores,
                                flaggedCategories = mod.flaggedCategories,
                                moderationProviderModelLabel = mod.providerModelLabel,
                                moderationCheckedByApi = mod.checkedByApi,
                            )
                        } else {
                            com.solis.sns.domain.safety.SafetyFlagCheck(allowed = true)
                        }
                    }
                }

            if (safetyCheck.allowed) {
                return GenerationResult.Accepted(candidateContent, imagePrompt, routed.label)
            }
            lastSafetyFlagged = GenerationResult.Flagged(
                text = candidateContent,
                category = safetyCheck.category ?: "MODERATION",
                reason = safetyCheck.reason ?: "安全検査で検出",
                source = safetyCheck.source
                    ?: com.solis.sns.data.local.entity.SafetyFlagSource.MODERATION,
                modelLabel = routed.label,
                check = safetyCheck,
            )

            // Record the blocked attempt; only the final flagged candidate
            // is stored safety-hidden with a flag record by the caller.
            apiUsageDao.insert(
                ApiUsageLogEntity(
                    id = UUID.randomUUID().toString(),
                    dateKey = clock.todayDateKey(),
                    providerId = routed.provider.id,
                    providerType = routed.provider.providerType,
                    providerName = routed.provider.displayName,
                    modelId = routed.model.modelId,
                    purpose = "PRE_PUBLISH_SAFETY_BLOCK",
                    success = false,
                    safetyBlocked = true,
                    createdAt = clock.nowMs(),
                    failureKind = "PRE_PUBLISH_SAFETY_BLOCK",
                    refusalReason = safetyCheck.reason ?: "安全検査で検出",
                    contentSnapshot = candidateContent,
                    contentImageCount = 0,
                    contentMetadata = "生成候補（試行${attempt + 1}回目）/ 生成モデル=${routed.label}",
                    safetyCategory = safetyCheck.category,
                    safetySource = safetyCheck.source,
                    sexualScore = safetyCheck.sexualScore,
                    harassmentScore = safetyCheck.harassmentScore,
                    categoryScoresJson = safetyCheck.categoryScores
                        .takeIf { it.isNotEmpty() }?.let { json.encodeToString(it) },
                    flaggedCategoriesJson = safetyCheck.flaggedCategories
                        .takeIf { it.isNotEmpty() }?.let { json.encodeToString(it) },
                    moderationProviderModelLabel = safetyCheck.moderationProviderModelLabel,
                ),
            )
            extraNote = "\n※前回の案は安全基準に抵触したため破棄されました。より穏やかで規約に沿った別の表現で書き直してください。"
            }
        }
        return lastSafetyFlagged ?: GenerationResult.Failed
    }

    /**
     * Resolves the original author label for each repost row in [recent], so
     * reposted text is attributed to its author instead of the reposter.
     */

    /**
     * Reaction summaries (counts + who reacted) for the given posts, so a
     * resident can see engagement on every post in its context — own,
     * surrounding, thread, and sampled replies alike, deterministically
     * (never sampled). Muted/blocked reactors are counted but never
     * named. Bookmarkers (the owner, the only bookmarker in the current
     * schema) are included only when the owner enabled showing them;
     * with the setting off, bookmarks stay private and never enter the
     * prompt.
     */
    private suspend fun engagementSummaries(
        posts: List<PostEntity>,
        settings: SolisSettings,
    ): Map<String, String?> {
        val distinctPosts = posts.distinctBy { it.id }
        // A repost row shares its original post's engagement.
        val targetIds = distinctPosts
            .flatMap { listOfNotNull(it.id, it.repostOfPostId) }
            .toSet()
        val likersByPost = engagementDao.getAllLikes()
            .filter { it.postId in targetIds }
            .sortedByDescending { it.createdAt }
            .groupBy({ it.postId }, { it.accountId })
        val repostersByPost = if (targetIds.isEmpty()) {
            emptyMap()
        } else {
            postDao.getRepostsOfPosts(targetIds.toList())
                .groupBy({ it.repostOfPostId!! }, { it.authorId })
        }
        val bookmarkedIds = if (settings.showBookmarkersInEngagement) {
            engagementDao.getAllBookmarks().map { it.postId }.toSet()
        } else {
            emptySet()
        }
        val ownerId = if (bookmarkedIds.isEmpty()) {
            null
        } else {
            accountDao.getHumanOwner()?.id
        }
        val labelCache = mutableMapOf<String, String?>()
        suspend fun labels(accountIds: List<String>): List<String> =
            accountIds.distinct().mapNotNull { accountId ->
                if (accountId !in labelCache) {
                    val account = accountDao.getById(accountId)
                    labelCache[accountId] = account
                        ?.takeIf { !it.isMuted && !it.isBlocked }
                        ?.displayName
                }
                labelCache[accountId]
            }
        return distinctPosts.associate { post ->
            val ids = listOfNotNull(post.id, post.repostOfPostId)
            post.id to GenerationContext.engagementSummary(
                post = post,
                likerLabels = labels(ids.flatMap { likersByPost[it].orEmpty() }),
                reposterLabels = labels(ids.flatMap { repostersByPost[it].orEmpty() }),
                bookmarkerLabels = if (ownerId != null && ids.any { it in bookmarkedIds }) {
                    labels(listOf(ownerId))
                } else {
                    emptyList()
                },
            )
        }
    }

    /**
     * Random sample of replies the resident would otherwise never see:
     * other replies in the same thread and recent replies to its own
     * posts. Safety-hidden / analysis-BLOCKED posts and muted/blocked
     * authors are excluded, as in the browse feed.
     */
    private suspend fun sampledReplyContext(
        authorId: String,
        ownPostIds: Set<String>,
        excludePostIds: Set<String>,
        rootThreadPostId: String?,
        limit: Int,
    ): List<Pair<PostEntity, String?>> {
        if (limit <= 0) return emptyList()
        val threadReplies = rootThreadPostId?.let { postDao.getThread(it) }.orEmpty()
        val repliesToOwn = postDao.getRecentVisible(limit = 300)
            .filter { it.replyToPostId in ownPostIds }
        val candidates = (threadReplies + repliesToOwn)
            .distinctBy { it.id }
            .filter { post ->
                post.id !in excludePostIds &&
                    post.authorId != authorId &&
                    post.replyToPostId != null &&
                    !post.isHiddenBySafety &&
                    postAnalysisDao.getByPostId(post.id)?.safetyStatus != SafetyStatus.BLOCKED
            }
        val labelled = mutableListOf<Pair<PostEntity, String?>>()
        for (post in candidates.shuffled(random)) {
            if (labelled.size >= limit) break
            val author = accountDao.getById(post.authorId) ?: continue
            if (author.isMuted || author.isBlocked) continue
            labelled += post to author.displayName
        }
        return labelled
    }

    private suspend fun formatContextLine(
        post: PostEntity,
        authorLabel: String?,
        contentLimit: Int,
        engagementLabel: String?,
        accountsById: Map<String, AccountEntity>,
        allAccounts: List<AccountEntity>,
    ): String {
        val replyToAuthorLabel = post.replyToPostId
            ?.let { postDao.getById(it) }
            ?.takeIf { !it.isHiddenBySafety }
            ?.let { accountsById[it.authorId]?.displayName }
        val mentionLabels = MentionParser.resolveMentionedAccounts(
            content = post.content,
            authorId = post.authorId,
            accounts = allAccounts,
        ).map { "${it.displayName} (@${it.handle})" }
        val quotedPost = post.quoteOfPostId
            ?.let { postDao.getById(it) }
            ?.takeIf { !it.isHiddenBySafety }
        val quotedAuthorLabel = quotedPost?.let { accountsById[it.authorId]?.displayName }
        return GenerationContext.timelineLine(
            post = post,
            authorLabel = authorLabel,
            contentLimit = contentLimit,
            nowMs = clock.nowMs(),
            engagementLabel = engagementLabel,
            quotedAuthorLabel = quotedAuthorLabel,
            quotedContent = quotedPost?.content,
            replyToAuthorLabel = replyToAuthorLabel,
            mentionLabels = mentionLabels,
        )
    }

    private suspend fun originalAuthorLabels(recent: List<PostEntity>): Map<String, String?> =
        recent.filter { it.repostOfPostId != null }.associate { repost ->
            val original = repost.repostOfPostId?.let { postDao.getById(it) }
            val label = original?.let { accountDao.getById(it.authorId) }
                ?.let { "${it.displayName} (@${it.handle})" }
            repost.id to label
        }

    /**
     * The full branch from the root post down to [post], root first.
     * No length cap: every ancestor is included. A safety-hidden
     * ancestor truncates the chain (its body must never be sent as
     * generation context), and a visited set guards against reply
     * cycles in corrupted/imported data.
     */
    private suspend fun collectParentChain(post: PostEntity): List<PostEntity> {
        val chain = mutableListOf(post)
        val visited = mutableSetOf(post.id)
        var current = post
        while (current.replyToPostId != null) {
            val parent = postDao.getById(current.replyToPostId!!) ?: break
            if (parent.isHiddenBySafety) break
            if (!visited.add(parent.id)) break
            chain.add(parent)
            current = parent
        }
        return chain.reversed()
    }
}
