package com.solis.sns.domain.algorithm

import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.notification.SolisNotificationHelper
import com.solis.sns.core.time.Clock
import com.solis.sns.core.time.TimeContext
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.llm.LlmMessage
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.entity.AnalysisStatus
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyStatus
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.safety.AdultBlurPolicy
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.SafetyFlagService
import com.solis.sns.domain.safety.SafetyConstitution
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class LlmAnalysisJson(
    val topics: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val language: String = "ja",
    val imageCaption: String? = null,
    val sentiment: Double = 0.0,
    val informativeness: Double = 0.5,
    val humor: Double = 0.2,
    val relatability: Double = 0.5,
    val controversy: Double = 0.1,
    val creativity: Double = 0.4,
    val conversational: Double = 0.5,
    val depth: Double = 0.4,
    val qualityScore: Double = 0.6,
    val safetyStatus: String = SafetyStatus.SAFE,
    val summary: String = "",
)

/**
 * Pure analysis-safety resolution, separate for unit tests.
 *
 * Publication/analysis blocking is for severe categories only. An analysis
 * `BLOCKED` verdict whose moderation evidence is `sexual` alone (no severe
 * category flagged or scoring at the severe threshold) is not a block: it
 * resolves to `EDGY_OK` and stays visible. Marking it adult for blur is a
 * separate, stricter decision ([AdultBlurPolicy]): the sexual >= 0.5
 * route-block threshold for OpenAI/Anthropic-family APIs is a send gate
 * that ordinary posts can cross, so an `EDGY_OK`/`BLOCKED` verdict plus a
 * score at that gate must not blur a normal post. Blur requires strong
 * sexual evidence on top of the verdict.
 */
object AnalysisSafetyPolicy {
    private val severeCategories = setOf(
        "sexual/minors",
        "self-harm/intent",
        "self-harm/instructions",
        "hate/threatening",
        "harassment/threatening",
        "violence/graphic",
    )

    fun isSexualOnly(
        sexualScore: Double?,
        flaggedCategories: List<String>,
        categoryScores: Map<String, Double>,
    ): Boolean {
        if ((sexualScore ?: 0.0) < 0.5) return false
        if (flaggedCategories.any { it != "sexual" }) return false
        return severeCategories.none { (categoryScores[it] ?: 0.0) >= 0.35 }
    }

    /** Returns (resolved safety status, mark adult for blur). */
    fun resolve(
        parsedSafetyStatus: String,
        sexualScore: Double?,
        flaggedCategories: List<String>,
        categoryScores: Map<String, Double>,
    ): Pair<String, Boolean> {
        val sexualOnly = isSexualOnly(sexualScore, flaggedCategories, categoryScores)
        // Blur only on strong evidence: a verdict plus a score merely at
        // the 0.5 route-block gate blurred ordinary posts (e.g. an
        // illustration/coffee backfill post judged EDGY_OK).
        val markAdult = sexualOnly && AdultBlurPolicy.hasStrongSexualEvidence(sexualScore)
        return when (parsedSafetyStatus.uppercase()) {
            SafetyStatus.BLOCKED ->
                if (sexualOnly) SafetyStatus.EDGY_OK to markAdult
                else SafetyStatus.BLOCKED to false
            SafetyStatus.EDGY_OK -> SafetyStatus.EDGY_OK to markAdult
            else -> SafetyStatus.SAFE to false
        }
    }
}

/**
 * Analyzes EVERY post (human, AI, and external MCP — including photos & AI-generated images)
 * into an 8-dimensional feature vector, quality score, safety flag, and topic tags.
 * Routes text-only posts to `POST_TEXT_ANALYSIS` and image posts to `IMAGE_VISION_ANALYSIS`.
 * Every author kind is pre-checked before external LLM submission; a flagged
 * post is safety-hidden, recorded as a safety flag with a notification, and
 * never sent for analysis (`SKIPPED_SAFETY`). An analysis `BLOCKED` verdict
 * likewise hides and flags the post regardless of author, human included —
 * except sexual-only adult content, which stays visible blurred
 * ([AnalysisSafetyPolicy]).
 */
/**
 * Bounded retry queue for post analysis. A budget pause, provider outage,
 * or missing model must not leave a post permanently unjudged (no Q/C
 * pill): the failure is queued and retried by the pending batch in later
 * simulation cycles, after the pause lifts. Attempts are capped and
 * backed off so a permanently broken configuration cannot retry forever
 * or burn API cost; budget-rejected retries are rejected before any
 * paid call. Existing FAILED rows from before this queue (attempts = 0,
 * no retry time) are due immediately, so already-unjudged posts backfill.
 */
object AnalysisRetryPolicy {
    const val MAX_ATTEMPTS = 10

    /** Retry delay after [attempts] failed attempts (1-indexed). */
    fun retryDelayMs(attempts: Int): Long {
        val base = 15L * 60 * 1000
        val shift = (attempts - 1).coerceIn(0, 4)
        return (base shl shift).coerceAtMost(6L * 60 * 60 * 1000)
    }

    /** Next retry time, or null when the attempt cap is reached. */
    fun nextRetryAt(attempts: Int, nowMs: Long): Long? =
        if (attempts >= MAX_ATTEMPTS) null else nowMs + retryDelayMs(attempts)
}

/** Safety-hidden posts never enter external analysis context. */
object AnalysisContextPolicy {
    /** Ancestors nearest-first; a hidden ancestor truncates the chain. */
    fun visibleAncestors(ancestorsNearestFirst: List<PostEntity>): List<PostEntity> =
        ancestorsNearestFirst.takeWhile { !it.isHiddenBySafety }

    fun visibleQuoted(quoted: PostEntity?): PostEntity? =
        quoted?.takeIf { !it.isHiddenBySafety }

    fun visibleSiblings(siblings: List<PostEntity>): List<PostEntity> =
        siblings.filter { !it.isHiddenBySafety }
}

class PostAnalysisService(
    private val postDao: PostDao,
    private val postAnalysisDao: PostAnalysisDao,
    private val accountDao: AccountDao,
    private val router: LlmRouter,
    private val mediaStorage: MediaStorage,
    private val clock: Clock,
    private val safetyFlagService: SafetyFlagService? = null,
    private val engagementDao: EngagementDao? = null,
    private val notificationHelper: SolisNotificationHelper? = null,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    // One in-flight analysis per post: publish-time analysis and the
    // pending batch must not analyze (and flag) the same post twice.
    private val analysisMutexes = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    suspend fun analyzePost(
        post: PostEntity,
        settings: SolisSettings,
        isHumanTriggered: Boolean = false,
    ): PostAnalysisEntity? {
        val mutex = analysisMutexes.getOrPut(post.id) { Mutex() }
        return mutex.withLock {
            try {
                analyzePostLocked(post, settings, isHumanTriggered)
            } finally {
                analysisMutexes.remove(post.id, mutex)
            }
        }
    }

    private suspend fun analyzePostLocked(
        post: PostEntity,
        settings: SolisSettings,
        isHumanTriggered: Boolean = false,
    ): PostAnalysisEntity? {
        if (post.isHiddenBySafety) return null
        // Always re-read the latest DB row inside the per-post mutex: a
        // concurrent safety flag, report violation, or deletion must stop
        // analysis before any external API call sees the body.
        val fresh = postDao.getById(post.id)
        if (fresh == null ||
            fresh.isHiddenBySafety ||
            fresh.analysisStatus == AnalysisStatus.SKIPPED_SAFETY
        ) {
            notifySkippedHiddenAnalysis(post.id, deleted = fresh == null, settings = settings)
            return null
        }
        if (fresh.analysisStatus == AnalysisStatus.DONE) {
            return postAnalysisDao.getByPostId(fresh.id)
        }
        val author = accountDao.getById(fresh.authorId)
        // Thread context: ancestor chain, quoted post, and the same
        // author's immediately preceding posts (split-post evasion).
        // Safety and analysis judge the target post in this context,
        // not in isolation.
        val ancestors = mutableListOf<PostEntity>()
        var cursorId = fresh.replyToPostId
        while (cursorId != null && ancestors.size < 5) {
            val parent = postDao.getById(cursorId) ?: break
            ancestors += parent
            cursorId = parent.replyToPostId
        }
        val visibleAncestors = AnalysisContextPolicy.visibleAncestors(ancestors)
        val quoted = AnalysisContextPolicy.visibleQuoted(
            fresh.quoteOfPostId?.let { postDao.getById(it) },
        )
        val splitSiblings = AnalysisContextPolicy.visibleSiblings(
            postDao.getByAuthor(fresh.authorId, 6),
        )
            .filter {
                it.id != fresh.id &&
                    fresh.createdAt - it.createdAt in 0..30 * 60_000L
            }
            .sortedBy { it.createdAt }
            .takeLast(3)
        val threadContext = buildString {
            visibleAncestors.asReversed().forEach { appendLine("[スレッド] ${it.content}") }
            quoted?.let { appendLine("[引用元] ${it.content}") }
            splitSiblings.forEach { appendLine("[直前の同著者投稿] ${it.content}") }
        }
        val checkedText = if (threadContext.isBlank()) {
            fresh.content
        } else {
            threadContext + "[対象投稿] " + fresh.content
        }
        val imageUris = extractImageUris(fresh)
        val visionLimit = settings.maxVisionImagesPerPost.coerceIn(1, 4)
        val imageInputs = imageUris.take(visionLimit).mapNotNull { path ->
            mediaStorage.prepareForVisionBase64(path, maxDimension = 1024)?.let { (mime, b64) ->
                LlmImageInput(mime, b64)
            }
        }

        // Pre-API safety guard for every author kind: a flagged post is
        // safety-hidden and recorded/notified as a safety flag, and the
        // external analysis call is skipped so its body never leaves the
        // device as analysis context.
        val preCheck = safetyFlagService?.check(checkedText, imageInputs, maxChars = Int.MAX_VALUE)
            ?: run {
                val local = OutputSafetyFilter.inspectPostText(checkedText, maxChars = Int.MAX_VALUE)
                if (!local.allowed) {
                    com.solis.sns.domain.safety.SafetyFlagCheck(
                        allowed = false,
                        category = local.category ?: "LOCAL_FILTER",
                        reason = local.reason ?: "ローカル安全フィルタで検出",
                        source = com.solis.sns.data.local.entity.SafetyFlagSource.LOCAL_FILTER,
                    )
                } else {
                    val mod = router.moderateIfConfigured(checkedText, imageInputs)
                    if (!mod.allowed) {
                        com.solis.sns.domain.safety.SafetyFlagCheck(
                            allowed = false,
                            category = mod.flaggedCategories.firstOrNull()?.uppercase() ?: "MODERATION",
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
        if (!preCheck.allowed) {
            postDao.setHiddenBySafety(post.id, true)
            postDao.updateAnalysisStatus(post.id, AnalysisStatus.SKIPPED_SAFETY)
            if (author != null) {
                safetyFlagService?.recordFlag(
                    post = post.copy(isHiddenBySafety = true),
                    author = author,
                    category = preCheck.category ?: "MODERATION",
                    reason = preCheck.reason ?: "安全検査で検出",
                    source = preCheck.source
                        ?: com.solis.sns.data.local.entity.SafetyFlagSource.MODERATION,
                    // Mentions/reply counts were applied when the post was saved.
                    sideEffectsApplied = true,
                    check = preCheck,
                    checkedContentSnapshot = checkedText,
                )
            }
            return null
        }

        // Persist moderation scores for the routing gate only. The
        // sexual >= 0.5 threshold is the send-block boundary for
        // OpenAI/Anthropic families, not a blur decision: ordinary
        // posts mentioning baths or futons can cross it and must not
        // be blurred on score alone. isAdult comes from the adult-topic
        // generation flag, or from an analysis verdict backed by strong
        // sexual evidence (AnalysisSafetyPolicy/AdultBlurPolicy) below.
        if (preCheck.sexualScore != null || preCheck.harassmentScore != null) {
            postDao.updateModerationScores(
                post.id,
                preCheck.sexualScore,
                preCheck.harassmentScore,
            )
        }
        val role = if (imageInputs.isNotEmpty()) ModelRole.IMAGE_VISION_ANALYSIS else ModelRole.POST_TEXT_ANALYSIS
        val systemPrompt = SafetyConstitution.ADULT_TOPIC_CONSTITUTION + "\n" + """
あなたはSNS投稿のアルゴリズム分析エンジンです。与えられた投稿（および添付画像があればその内容）を分析し、必ず有効な JSON オブジェクトのみを返してください。
JSON出力例:
{"topics":["日常","コーヒー"],"categories":["日常","食事"],"language":"ja","imageCaption":"カフェのラテアートの写真","sentiment":0.4,"informativeness":0.3,"humor":0.2,"relatability":0.8,"controversy":0.05,"creativity":0.4,"conversational":0.7,"depth":0.3,"qualityScore":0.75,"safetyStatus":"SAFE","summary":"朝のカフェで一息つく投稿"}
各数値範囲:
- sentiment: -1.0〜1.0
- informativeness, humor, relatability, controversy, creativity, conversational, depth, qualityScore: 0.0〜1.0
- safetyStatus: "SAFE" | "EDGY_OK" | "BLOCKED"（BLOCKEDは未成年関係・脅迫・差別・実在人物への攻撃や性的対象化・粘着的嫌がらせ・個人情報等の重大な絶対線のみ。EDGY_OKは成人同士の露骨な性的表現や荒い罵倒など際どいが許容範囲の場合のみで、日常・趣味・創作・食事等の通常投稿はSAFE。成人同士の露骨な性的表現だけではBLOCKEDにせずEDGY_OK）
- topics: 1〜5個の短い日本語タグ
""".trimIndent() + "\n- " + PostCategories.promptFragment()

        val userPrompt = buildString {
            appendLine(
                TimeContext.currentLine(clock.nowMs(), clock.zoneId()) +
                    "。この投稿は${TimeContext.relativeAgeLabel(post.createdAt, clock.nowMs())}のものです。",
            )
            if (threadContext.isNotBlank()) {
                appendLine("スレッド文脈（対象投稿の意味判断用。分析対象は下の対象投稿のみ）:")
                appendLine(threadContext)
            }
            appendLine("対象投稿本文:")
            appendLine(post.content)
            if (imageInputs.isNotEmpty()) {
                appendLine("添付画像: ${imageInputs.size}枚（画像の内容も読み取り、imageCaption と topics に反映してください）")
            }
            appendLine("JSONのみで回答してください。")
        }

        val routed = runCatching {
            router.completeForRole(
                role = role,
                request = LlmRequest(
                    messages = listOf(
                        LlmMessage("system", systemPrompt),
                        LlmMessage("user", userPrompt, images = imageInputs),
                    ),
                    maxTokens = 320,
                    temperature = 0.2,
                    expectJson = true,
                    fastTask = true,
                ),
                settings = settings,
                requireVision = imageInputs.isNotEmpty(),
                isHumanTriggered = isHumanTriggered,
            )
        }.getOrElse {
            // Queue for a bounded retry instead of leaving the post
            // permanently unjudged: budget pauses and provider failures
            // are transient, and the pending batch re-runs due retries
            // in later cycles once the pause lifts.
            val attempts = fresh.analysisAttempts + 1
            postDao.updateAnalysisFailure(
                post.id,
                attempts,
                AnalysisRetryPolicy.nextRetryAt(attempts, clock.nowMs()),
            )
            if (attempts == 1) {
                notifyAnalysisQueued()
            }
            return null
        }

        val parsed = parseAnalysisJson(routed.response.text)
        val (safeStatus, markAdult) = AnalysisSafetyPolicy.resolve(
            parsedSafetyStatus = parsed.safetyStatus,
            sexualScore = preCheck.sexualScore,
            flaggedCategories = preCheck.flaggedCategories,
            categoryScores = preCheck.categoryScores,
        )
        if (markAdult && !post.isAdult) {
            postDao.setAdult(post.id, true)
        }

        val freeTopics = parsed.topics.take(5).ifEmpty { listOf("雑談") }
        val categories = parsed.categories.filter { PostCategories.isValid(it) }.distinct().take(3)
            .ifEmpty { PostCategories.classify(freeTopics, post.content) }
        val entity = PostAnalysisEntity(
            postId = post.id,
            topicsJson = json.encodeToString(freeTopics + categories.map { PostCategories.tag(it) }),
            language = parsed.language.ifBlank { "ja" },
            imageCaption = parsed.imageCaption?.takeIf { it.isNotBlank() },
            sentiment = parsed.sentiment.coerceIn(-1.0, 1.0),
            informativeness = parsed.informativeness.coerceIn(0.0, 1.0),
            humor = parsed.humor.coerceIn(0.0, 1.0),
            relatability = parsed.relatability.coerceIn(0.0, 1.0),
            controversy = parsed.controversy.coerceIn(0.0, 1.0),
            creativity = parsed.creativity.coerceIn(0.0, 1.0),
            conversational = parsed.conversational.coerceIn(0.0, 1.0),
            depth = parsed.depth.coerceIn(0.0, 1.0),
            qualityScore = parsed.qualityScore.coerceIn(0.0, 1.0),
            safetyStatus = safeStatus,
            summary = parsed.summary.take(180),
            analyzerModelLabel = routed.label,
            analyzedAt = clock.nowMs(),
        )

        postAnalysisDao.upsert(entity)
        postDao.updateAnalysisStatus(post.id, AnalysisStatus.DONE)
        if (safeStatus == SafetyStatus.BLOCKED) {
            // Analysis flags apply to every author, human owner included.
            postDao.setHiddenBySafety(post.id, true)
            if (author != null) {
                safetyFlagService?.recordFlag(
                    post = post.copy(isHiddenBySafety = true),
                    author = author,
                    category = "ANALYSIS_BLOCKED",
                    reason = "投稿分析で安全判定BLOCKED",
                    source = com.solis.sns.data.local.entity.SafetyFlagSource.ANALYSIS,
                    sideEffectsApplied = true,
                    check = preCheck,
                    checkedContentSnapshot = checkedText,
                )
            }
        }
        return entity
    }

    /**
     * One aggregated in-app notification for the analysis retry queue:
     * a single deterministic row is upserted (with the current queued
     * count) when a post first enters the queue, so a budget pause that
     * queues many posts does not flood the notifications tab, and later
     * retries of the same post do not re-notify.
     */
    private suspend fun notifyAnalysisQueued() {
        val dao = engagementDao ?: return
        val owner = accountDao.getHumanOwner() ?: return
        val queued = runCatching {
            postDao.countQueuedAnalysis(AnalysisRetryPolicy.MAX_ATTEMPTS)
        }.getOrDefault(1).coerceAtLeast(1)
        runCatching {
            dao.upsertNotification(
                NotificationEntity(
                    id = "notif_analysis_queued",
                    type = "ANALYSIS_QUEUED",
                    actorAccountId = owner.id,
                    recipientAccountId = owner.id,
                    targetPostId = null,
                    isRead = false,
                    createdAt = clock.nowMs(),
                    detail = "投稿分析を再試行キューに追加しました（現在${queued}件）。" +
                        "費用上限・プロバイダー停止の解除後に自動で再判定します。",
                ),
            )
        }
    }

    private suspend fun notifySkippedHiddenAnalysis(
        postId: String,
        deleted: Boolean,
        settings: SolisSettings,
    ) {
        val dao = engagementDao ?: return
        val owner = accountDao.getHumanOwner() ?: return
        val detail = if (deleted) {
            "削除済みの投稿の重複分析を安全のためスキップしました（本文は外部APIへ送信していません）"
        } else {
            "すでに安全非表示になった投稿の重複分析をスキップしました（本文は外部APIへ送信していません）"
        }
        runCatching {
            dao.upsertNotification(
                NotificationEntity(
                    id = "notif_analysis_skipped_hidden_$postId",
                    type = "SAFETY_ANALYSIS_SKIPPED",
                    actorAccountId = owner.id,
                    recipientAccountId = owner.id,
                    targetPostId = null,
                    isRead = false,
                    createdAt = clock.nowMs(),
                    detail = detail,
                ),
            )
        }
        notificationHelper?.notifySnsEvent(
            title = "Solis",
            body = detail,
            enabled = settings.snsOsNotificationsEnabled,
        )
    }

    suspend fun analyzePendingBatch(settings: SolisSettings, limit: Int = 5): Int {
        val pending = postDao.getPendingAnalysis(
            clock.nowMs(),
            AnalysisRetryPolicy.MAX_ATTEMPTS,
            limit,
        )
        var done = 0
        for (p in pending) {
            if (analyzePost(p, settings) != null) done++
        }
        return done
    }

    fun extractImageUris(post: PostEntity): List<String> {
        val list = runCatching { json.decodeFromString<List<String>>(post.imageUrisJson) }
            .getOrDefault(emptyList())
            .filter { it.isNotBlank() }
        if (list.isNotEmpty()) return list
        return listOfNotNull(post.imageUri?.takeIf { it.isNotBlank() })
    }

    private fun parseAnalysisJson(raw: String): LlmAnalysisJson {
        val cleaned = extractJsonObjectString(raw)
        return runCatching { json.decodeFromString<LlmAnalysisJson>(cleaned) }
            .getOrDefault(LlmAnalysisJson(topics = listOf("日常"), summary = raw.take(80)))
    }

    companion object {
        fun extractJsonObjectString(raw: String): String {
            val trimmed = raw.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
        }
    }
}
