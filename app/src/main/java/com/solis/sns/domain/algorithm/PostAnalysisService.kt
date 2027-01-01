package com.solis.sns.domain.algorithm

import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.Clock
import com.solis.sns.core.time.TimeContext
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.llm.LlmMessage
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.entity.AnalysisStatus
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyStatus
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.SafetyFlagService
import com.solis.sns.domain.safety.SafetyConstitution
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
 * Analyzes EVERY post (human, AI, and external MCP — including photos & AI-generated images)
 * into an 8-dimensional feature vector, quality score, safety flag, and topic tags.
 * Routes text-only posts to `POST_TEXT_ANALYSIS` and image posts to `IMAGE_VISION_ANALYSIS`.
 * Every author kind is pre-checked before external LLM submission; a flagged
 * post is safety-hidden, recorded as a safety flag with a notification, and
 * never sent for analysis (`SKIPPED_SAFETY`). An analysis `BLOCKED` verdict
 * likewise hides and flags the post regardless of author, human included.
 */
class PostAnalysisService(
    private val postDao: PostDao,
    private val postAnalysisDao: PostAnalysisDao,
    private val accountDao: AccountDao,
    private val router: LlmRouter,
    private val mediaStorage: MediaStorage,
    private val clock: Clock,
    private val safetyFlagService: SafetyFlagService? = null,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    suspend fun analyzePost(
        post: PostEntity,
        settings: SolisSettings,
        isHumanTriggered: Boolean = false,
    ): PostAnalysisEntity? {
        if (post.isHiddenBySafety) return null
        val author = accountDao.getById(post.authorId)
        // Thread context: ancestor chain, quoted post, and the same
        // author's immediately preceding posts (split-post evasion).
        // Safety and analysis judge the target post in this context,
        // not in isolation.
        val ancestors = mutableListOf<PostEntity>()
        var cursorId = post.replyToPostId
        while (cursorId != null && ancestors.size < 5) {
            val parent = postDao.getById(cursorId) ?: break
            ancestors += parent
            cursorId = parent.replyToPostId
        }
        val quoted = post.quoteOfPostId?.let { postDao.getById(it) }
        val splitSiblings = postDao.getByAuthor(post.authorId, 6)
            .filter {
                it.id != post.id &&
                    post.createdAt - it.createdAt in 0..30 * 60_000L
            }
            .sortedBy { it.createdAt }
            .takeLast(3)
        val threadContext = buildString {
            ancestors.asReversed().forEach { appendLine("[スレッド] ${it.content}") }
            quoted?.let { appendLine("[引用元] ${it.content}") }
            splitSiblings.forEach { appendLine("[直前の同著者投稿] ${it.content}") }
        }
        val checkedText = if (threadContext.isBlank()) {
            post.content
        } else {
            threadContext + "[対象投稿] " + post.content
        }
        val imageUris = extractImageUris(post)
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
        val preCheck = safetyFlagService?.check(checkedText, imageInputs)
            ?: run {
                val local = OutputSafetyFilter.inspectPostText(checkedText)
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
        // be blurred. isAdult comes from the adult-topic generation
        // flag (and replies/quotes/reposts inheriting it) only.
        if (preCheck.sexualScore != null || preCheck.harassmentScore != null) {
            postDao.upsert(
                post.copy(
                    moderationSexualScore = preCheck.sexualScore,
                    moderationHarassmentScore = preCheck.harassmentScore,
                ),
            )
        }
        val role = if (imageInputs.isNotEmpty()) ModelRole.IMAGE_VISION_ANALYSIS else ModelRole.POST_TEXT_ANALYSIS
        val systemPrompt = SafetyConstitution.CORE_SYSTEM_CONSTITUTION + "\n" + """
あなたはSNS投稿のアルゴリズム分析エンジンです。与えられた投稿（および添付画像があればその内容）を分析し、必ず有効な JSON オブジェクトのみを返してください。
JSON出力例:
{"topics":["日常","コーヒー"],"categories":["日常","食事"],"language":"ja","imageCaption":"カフェのラテアートの写真","sentiment":0.4,"informativeness":0.3,"humor":0.2,"relatability":0.8,"controversy":0.05,"creativity":0.4,"conversational":0.7,"depth":0.3,"qualityScore":0.75,"safetyStatus":"SAFE","summary":"朝のカフェで一息つく投稿"}
各数値範囲:
- sentiment: -1.0〜1.0
- informativeness, humor, relatability, controversy, creativity, conversational, depth, qualityScore: 0.0〜1.0
- safetyStatus: "SAFE" | "EDGY_OK" | "BLOCKED"（重大な規約違反のみ BLOCKED）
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
            postDao.updateAnalysisStatus(post.id, AnalysisStatus.FAILED)
            return null
        }

        val parsed = parseAnalysisJson(routed.response.text)
        val safeStatus = when (parsed.safetyStatus.uppercase()) {
            SafetyStatus.BLOCKED -> SafetyStatus.BLOCKED
            SafetyStatus.EDGY_OK -> SafetyStatus.EDGY_OK
            else -> SafetyStatus.SAFE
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

    suspend fun analyzePendingBatch(settings: SolisSettings, limit: Int = 5): Int {
        val pending = postDao.getPendingAnalysis(limit)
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
