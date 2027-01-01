package com.solis.sns.domain.safety

import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.Clock
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.dao.SafetyFlagDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.AnalysisStatus
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SafetyFlagSource
import com.solis.sns.data.local.entity.SafetyFlagStatus
import com.solis.sns.data.local.entity.SafetyStatus
import com.solis.sns.domain.mention.MentionService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.util.UUID

/** Result of the shared pre-publish safety check (local filter + moderation). */
data class SafetyFlagCheck(
    val allowed: Boolean,
    val category: String? = null,
    val reason: String? = null,
    val source: String? = null,
    val sexualScore: Double? = null,
    val harassmentScore: Double? = null,
)

enum class SafetyAppealOutcomeType {
    OVERTURNED,
    UPHELD,
    /** Re-review could not run (for example no moderation model); no appeal consumed. */
    UNAVAILABLE,
    LIMIT_REACHED,
    NOT_FOUND,
}

data class SafetyAppealResult(
    val type: SafetyAppealOutcomeType,
    val flag: SafetyFlagEntity? = null,
    val post: PostEntity? = null,
    val message: String,
)

/**
 * Pure appeal rules, kept separate so they can be unit-tested without a DB.
 *
 * An appeal never unhides a post whose local check still hits a severe
 * category, and the body of such a post is never sent to an external API for
 * re-review. Moderation/analysis flags can be overturned only when a fresh
 * moderation check actually ran and passed and the local check passes too.
 */
object SafetyAppealPolicy {
    const val MAX_APPEALS = 3

    private val severeCategories = setOf(
        "SELF_HARM",
        "DIRECT_THREAT",
        "CSAM_MINOR_HARM",
        "HATE_SLUR",
        "ILLEGAL_WEAPON_CYBER",
        "EXPLICIT_NSFW",
        "UNDER18_PERSONA",
        "PII",
    )

    fun isSevereCategory(category: String?): Boolean = category in severeCategories

    fun canAppeal(flag: SafetyFlagEntity): Boolean =
        flag.status != SafetyFlagStatus.OVERTURNED && flag.appealCount < MAX_APPEALS

    /**
     * @return true to overturn, false to uphold, null when re-review cannot
     * decide yet (moderation not configured / not actually checked).
     */
    fun decide(
        local: SafetyCheckResult,
        moderationCheckedByApi: Boolean,
        moderationAllowed: Boolean,
    ): Boolean? {
        if (!local.allowed) return false
        if (!moderationCheckedByApi) return null
        return moderationAllowed
    }
}

/**
 * Shared safety-flag handling for every author kind: human owner, autonomous
 * AI residents, and external MCP agents all go through the same pre-publish
 * check ([check]), the same flag record + notification ([recordFlag]), and
 * the same appeal re-review ([appeal]).
 *
 * A flagged post is stored safety-hidden instead of being silently dropped,
 * so the flag can be shown in the notifications tab and appealed. Hidden
 * post bodies are never used as generation/analysis context and never sent
 * to an external API except the designated moderation re-check on appeal
 * (and never at all when the local check hits a severe category).
 */
class SafetyFlagService(
    private val accountDao: AccountDao,
    private val postDao: PostDao,
    private val postAnalysisDao: PostAnalysisDao? = null,
    private val engagementDao: EngagementDao,
    private val safetyFlagDao: SafetyFlagDao,
    private val router: LlmRouter? = null,
    private val mediaStorage: MediaStorage? = null,
    private val mentionService: MentionService? = null,
    private val clock: Clock,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val appealMutex = Mutex()

    /** Stage 1 local filter, then Stage 2 moderation when configured. */
    suspend fun check(
        content: String,
        images: List<LlmImageInput> = emptyList(),
    ): SafetyFlagCheck {
        // An image-only post has no text to inspect locally; its images
        // still go through moderation below when configured.
        val local = if (content.isBlank() && images.isNotEmpty()) {
            SafetyCheckResult(allowed = true)
        } else {
            OutputSafetyFilter.inspectPostText(content)
        }
        if (!local.allowed) {
            return SafetyFlagCheck(
                allowed = false,
                category = local.category ?: "LOCAL_FILTER",
                reason = local.reason ?: "ローカル安全フィルタで検出",
                source = SafetyFlagSource.LOCAL_FILTER,
            )
        }
        if (router != null) {
            val mod = router.moderateIfConfigured(content, images)
            if (!mod.allowed) {
                return SafetyFlagCheck(
                    allowed = false,
                    category = mod.flaggedCategories.firstOrNull()?.uppercase() ?: "MODERATION",
                    reason = mod.reason ?: "モデレーションで検出",
                    source = SafetyFlagSource.MODERATION,
                    sexualScore = mod.categoryScores["sexual"],
                    harassmentScore = mod.categoryScores["harassment"],
                )
            }
            return SafetyFlagCheck(
                allowed = true,
                sexualScore = mod.categoryScores["sexual"],
                harassmentScore = mod.categoryScores["harassment"],
            )
        }
        return SafetyFlagCheck(allowed = true)
    }

    /**
     * Records (or returns the existing active) flag for [post], keeps the post
     * safety-hidden, and writes the flag notification. The notification is
     * addressed to the author and is also owner-visible for every author kind
     * (see the owner notification query), so AI/MCP flags can be appealed from
     * the notifications tab too. Detail text is metadata only.
     */
    suspend fun recordFlag(
        post: PostEntity,
        author: AccountEntity,
        category: String,
        reason: String,
        source: String,
        sideEffectsApplied: Boolean = false,
        reactionEligible: Boolean = true,
    ): SafetyFlagEntity {
        if (!post.isHiddenBySafety) {
            postDao.setHiddenBySafety(post.id, true)
        }
        safetyFlagDao.getActiveForPost(post.id)?.let { return it }
        val now = clock.nowMs()
        val flag = SafetyFlagEntity(
            id = "safety_flag_${UUID.randomUUID()}",
            postId = post.id,
            authorAccountId = author.id,
            category = category,
            reason = reason,
            source = source,
            sideEffectsApplied = sideEffectsApplied,
            reactionEligible = reactionEligible,
            createdAt = now,
            updatedAt = now,
        )
        safetyFlagDao.upsert(flag)
        engagementDao.upsertNotification(
            NotificationEntity(
                id = "notif_${UUID.randomUUID()}",
                type = "SAFETY_FLAG",
                actorAccountId = author.id,
                recipientAccountId = author.id,
                targetPostId = post.id,
                isRead = false,
                createdAt = now,
                detail = "カテゴリ: $category / 判定経路: $source / 理由: $reason",
                safetyFlagId = flag.id,
            ),
        )
        return flag
    }

    /**
     * Appeal re-review. Overturning unhides the post and applies any
     * pre-publish side effects that were held back (mentions, reply count);
     * upholding keeps it hidden. Either decided outcome consumes one appeal
     * (max [SafetyAppealPolicy.MAX_APPEALS]) and writes a result notification.
     * When re-review cannot run, no appeal is consumed.
     */
    suspend fun appeal(
        flagId: String,
        osNotificationsEnabled: Boolean = false,
    ): SafetyAppealResult = appealMutex.withLock {
        val flag = safetyFlagDao.getById(flagId)
            ?: return@withLock SafetyAppealResult(
                SafetyAppealOutcomeType.NOT_FOUND,
                message = "フラグが見つかりません",
            )
        val post = postDao.getById(flag.postId)
            ?: return@withLock SafetyAppealResult(
                SafetyAppealOutcomeType.NOT_FOUND,
                flag = flag,
                message = "対象の投稿が見つかりません",
            )
        if (flag.status == SafetyFlagStatus.OVERTURNED) {
            return@withLock SafetyAppealResult(
                SafetyAppealOutcomeType.UNAVAILABLE,
                flag = flag,
                post = post,
                message = "このフラグはすでに覆っています",
            )
        }
        if (flag.appealCount >= SafetyAppealPolicy.MAX_APPEALS) {
            return@withLock SafetyAppealResult(
                SafetyAppealOutcomeType.LIMIT_REACHED,
                flag = flag,
                post = post,
                message = "異議申し立ての上限（${SafetyAppealPolicy.MAX_APPEALS}回）に達しています",
            )
        }

        val appealImages = imageInputsFor(post)
        val local = if (post.content.isBlank() && hasStoredImages(post)) {
            SafetyCheckResult(allowed = true)
        } else {
            OutputSafetyFilter.inspectPostText(post.content)
        }
        val decision: Boolean? = if (!local.allowed) {
            // Never send a locally-blocked body to an external API for appeal.
            false
        } else if (router == null) {
            null
        } else {
            val mod = router.moderateIfConfigured(post.content, appealImages)
            SafetyAppealPolicy.decide(local, mod.checkedByApi, mod.allowed)
        }

        if (decision == null) {
            return@withLock SafetyAppealResult(
                SafetyAppealOutcomeType.UNAVAILABLE,
                flag = flag,
                post = post,
                message = "再審査用モデレーションが未設定のため、今は再審査できません（申し立て回数は消費されていません）",
            )
        }

        val now = clock.nowMs()
        val author = accountDao.getById(flag.authorAccountId)
        val updatedFlag = flag.copy(
            status = if (decision) SafetyFlagStatus.OVERTURNED else SafetyFlagStatus.UPHELD,
            appealCount = flag.appealCount + 1,
            lastAppealAt = now,
            resolvedAt = now,
            sideEffectsApplied = flag.sideEffectsApplied || decision,
            updatedAt = now,
        )
        safetyFlagDao.upsert(updatedFlag)

        val updatedPost = if (decision) {
            val visible = post.copy(
                isHiddenBySafety = false,
                analysisStatus = if (flag.source == SafetyFlagSource.ANALYSIS) {
                    AnalysisStatus.DONE
                } else {
                    AnalysisStatus.PENDING
                },
            )
            postDao.upsert(visible)
            if (flag.source == SafetyFlagSource.ANALYSIS) {
                postAnalysisDao?.getByPostId(post.id)?.let { analysis ->
                    if (analysis.safetyStatus == SafetyStatus.BLOCKED) {
                        postAnalysisDao.upsert(
                            analysis.copy(safetyStatus = SafetyStatus.EDGY_OK),
                        )
                    }
                }
            }
            if (!flag.sideEffectsApplied && author != null) {
                applyHeldSideEffects(visible, author, osNotificationsEnabled)
            }
            visible
        } else {
            val hidden = post.copy(
                isHiddenBySafety = true,
                analysisStatus = if (flag.source == SafetyFlagSource.ANALYSIS) {
                    post.analysisStatus
                } else {
                    AnalysisStatus.SKIPPED_SAFETY
                },
            )
            postDao.upsert(hidden)
            hidden
        }

        val message = if (decision) {
            "異議申し立てが認められ、フラグは覆りました（カテゴリ: ${flag.category}）"
        } else {
            "再審査の結果、フラグは維持されました（カテゴリ: ${flag.category}、申し立て ${updatedFlag.appealCount}/${SafetyAppealPolicy.MAX_APPEALS}回）"
        }
        engagementDao.upsertNotification(
            NotificationEntity(
                id = "notif_${UUID.randomUUID()}",
                type = "SAFETY_APPEAL_RESULT",
                actorAccountId = flag.authorAccountId,
                recipientAccountId = flag.authorAccountId,
                targetPostId = post.id,
                isRead = false,
                createdAt = now,
                detail = message,
                safetyFlagId = flag.id,
            ),
        )
        SafetyAppealResult(
            type = if (decision) {
                SafetyAppealOutcomeType.OVERTURNED
            } else {
                SafetyAppealOutcomeType.UPHELD
            },
            flag = updatedFlag,
            post = updatedPost,
            message = message,
        )
    }

    suspend fun getFlag(flagId: String): SafetyFlagEntity? = safetyFlagDao.getById(flagId)

    /** Removes flag records for a post being deleted by its author. */
    suspend fun deleteFlagsForPost(postId: String) {
        safetyFlagDao.deleteByPostId(postId)
    }

    private fun hasStoredImages(post: PostEntity): Boolean {
        if (!post.imageUri.isNullOrBlank()) return true
        val paths = runCatching { json.decodeFromString<List<String>>(post.imageUrisJson) }
            .getOrDefault(emptyList())
        return paths.any { it.isNotBlank() }
    }

    /** Mentions / reply count / owner reply notification held back while flagged. */
    private suspend fun applyHeldSideEffects(
        post: PostEntity,
        author: AccountEntity,
        osNotificationsEnabled: Boolean,
    ) {
        val mentioned = mentionService?.recordMentions(post, author, osNotificationsEnabled)
            .orEmpty()
        // Quote side effects held while flagged: count only (the QUOTE
        // notification/queue already went through recordMentions above).
        post.quoteOfPostId?.let { postDao.incrementQuoteCount(it, 1) }
        val parentId = post.replyToPostId ?: return
        postDao.incrementReplyCount(parentId, 1)
        val parent = postDao.getById(parentId) ?: return
        val parentAuthor = accountDao.getById(parent.authorId) ?: return
        if (parentAuthor.isHumanOwner && !author.isHumanOwner &&
            mentioned.none { it.isHumanOwner }
        ) {
            engagementDao.upsertNotification(
                NotificationEntity(
                    id = "notif_${UUID.randomUUID()}",
                    type = "REPLY",
                    actorAccountId = author.id,
                    recipientAccountId = parentAuthor.id,
                    targetPostId = post.id,
                    isRead = false,
                    createdAt = clock.nowMs(),
                ),
            )
        }
    }

    private fun imageInputsFor(post: PostEntity): List<LlmImageInput> {
        val storage = mediaStorage ?: return emptyList()
        val paths = runCatching { json.decodeFromString<List<String>>(post.imageUrisJson) }
            .getOrDefault(emptyList())
            .filter { it.isNotBlank() }
            .ifEmpty { listOfNotNull(post.imageUri?.takeIf { it.isNotBlank() }) }
        return paths.take(4).mapNotNull { path ->
            storage.prepareForVisionBase64(path, maxDimension = 1024)
                ?.let { (mime, b64) -> LlmImageInput(mime, b64) }
        }
    }
}
