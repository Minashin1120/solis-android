package com.solis.sns.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = "accounts",
    indices = [
        Index(value = ["handle"], unique = true),
        Index(value = ["isHumanOwner"]),
        Index(value = ["assignedModelConfigId"]),
    ],
)
data class AccountEntity(
    @PrimaryKey val id: String,
    val handle: String,
    val displayName: String,
    val bio: String = "",
    val avatarColorHex: String = "#1F2937",
    val avatarPattern: String = "CIRCLE",
    val avatarImageUri: String? = null,
    val isHumanOwner: Boolean = false,
    val isExternalAgent: Boolean = false,
    val language: String = "ja",
    val archetypeCategory: String = "GENERAL",
    val personaJson: String = "{}",
    val interestTopicsJson: String = "[]",
    val assignedModelConfigId: String? = null,
    val activityLevel: Double = 0.5,
    val activeHoursJson: String = "[8,9,10,11,12,13,18,19,20,21,22,23]",
    val isMuted: Boolean = false,
    val isBlocked: Boolean = false,
    val createdAt: Long,
)

@Serializable
@Entity(
    tableName = "posts",
    indices = [
        Index(value = ["authorId"]),
        Index(value = ["replyToPostId"]),
        Index(value = ["repostOfPostId"]),
        Index(value = ["quoteOfPostId"]),
        Index(value = ["rootThreadPostId"]),
        Index(value = ["createdAt"]),
        Index(value = ["analysisStatus"]),
    ],
)
data class PostEntity(
    @PrimaryKey val id: String,
    val authorId: String,
    val content: String,
    val imageUri: String? = null,
    val imageUrisJson: String = "[]",
    val isAiGeneratedImage: Boolean = false,
    val replyToPostId: String? = null,
    val repostOfPostId: String? = null,
    val quoteOfPostId: String? = null,
    val rootThreadPostId: String? = null,
    val threadDepth: Int = 0,
    val likeCount: Int = 0,
    val replyCount: Int = 0,
    val repostCount: Int = 0,
    val quoteCount: Int = 0,
    val analysisStatus: String = AnalysisStatus.PENDING,
    /** Failed analysis attempts so far; bounded retry queue (DB v16). */
    @ColumnInfo(defaultValue = "0") val analysisAttempts: Int = 0,
    /** Earliest retry time for a FAILED analysis; null when not queued. */
    val analysisNextRetryAt: Long? = null,
    val isHiddenBySafety: Boolean = false,
    /** Adult post (blurred in UI, tap to reveal). */
    @ColumnInfo(defaultValue = "0") val isAdult: Boolean = false,
    /** Moderation sexual score at publish/analysis time, if checked. */
    val moderationSexualScore: Double? = null,
    /** Moderation harassment score at publish/analysis time, if checked. */
    val moderationHarassmentScore: Double? = null,
    val generatedByModelLabel: String? = null,
    val createdAt: Long,
)

object AnalysisStatus {
    const val PENDING = "PENDING"
    const val DONE = "DONE"
    const val FAILED = "FAILED"
    const val SKIPPED_SAFETY = "SKIPPED_SAFETY"
}

object SafetyStatus {
    const val SAFE = "SAFE"
    const val EDGY_OK = "EDGY_OK"
    const val BLOCKED = "BLOCKED"
}

@Serializable
@Entity(tableName = "post_analyses")
data class PostAnalysisEntity(
    @PrimaryKey val postId: String,
    val topicsJson: String = "[]",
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
    val analyzerModelLabel: String = "",
    val analyzedAt: Long,
)

@Serializable
@Entity(
    tableName = "user_interactions",
    indices = [
        Index(value = ["postId"]),
        Index(value = ["isProcessed"]),
        Index(value = ["createdAt"]),
    ],
)
data class UserInteractionEntity(
    @PrimaryKey val id: String,
    val postId: String,
    val authorId: String,
    val eventType: String,
    val dwellTimeMs: Long = 0L,
    val rewardValue: Double = 0.0,
    val weightVersionId: Int = 1,
    val isProcessed: Boolean = false,
    val createdAt: Long,
)

/**
 * Learned interest profile for one affinity key. The key is a free-text topic,
 * a fixed category (`cat:<category>`), or a category x topic composite
 * (`cat:<category>|topic:<topic>`) so learning can be both broad and specific.
 *
 * Positive and negative evidence are stored separately ([positiveScore] /
 * [negativeScore], both magnitudes in `0.0..2.0`) instead of being cancelled
 * into a single number: a topic the owner both loves and sometimes rejects
 * keeps both facts. [score] is the derived net value kept for display and
 * backward compatibility; ranking recomputes the effective score with time
 * decay from the separated fields. [eventCountsJson] records how many signals
 * of each interaction type (LIKE, REPLY, NOT_INTERESTED, ...) built the row.
 */
@Serializable
@Entity(tableName = "user_topic_affinities")
data class UserTopicAffinityEntity(
    @PrimaryKey val topic: String,
    val score: Double = 0.0,
    val interactionCount: Int = 0,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0.0") val positiveScore: Double = 0.0,
    @ColumnInfo(defaultValue = "0.0") val negativeScore: Double = 0.0,
    @ColumnInfo(defaultValue = "'{}'") val eventCountsJson: String = "{}",
    val lastPositiveAt: Long? = null,
    val lastNegativeAt: Long? = null,
)

/** Author-level counterpart of [UserTopicAffinityEntity]; same separated profile. */
@Serializable
@Entity(tableName = "user_author_affinities")
data class UserAuthorAffinityEntity(
    @PrimaryKey val authorId: String,
    val score: Double = 0.0,
    val interactionCount: Int = 0,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0.0") val positiveScore: Double = 0.0,
    @ColumnInfo(defaultValue = "0.0") val negativeScore: Double = 0.0,
    @ColumnInfo(defaultValue = "'{}'") val eventCountsJson: String = "{}",
    val lastPositiveAt: Long? = null,
    val lastNegativeAt: Long? = null,
)

/**
 * A post the owner explicitly marked "not interested" from the For You feed.
 * The row drives a strong but decaying exposure penalty in the owner's
 * ranking and lowers the post's priority as an AI-resident reaction/repost
 * target (reduced diffusion). It is not a hard exclusion: the penalty decays
 * toward a small floor, so exploration can still surface the post rarely.
 * Undoing from the snackbar deletes the row and restores the affinity
 * snapshot taken when it was recorded.
 */
@Serializable
@Entity(
    tableName = "not_interested_posts",
    indices = [
        Index(value = ["authorId"]),
        Index(value = ["createdAt"]),
    ],
)
data class NotInterestedPostEntity(
    @PrimaryKey val postId: String,
    val authorId: String,
    val createdAt: Long,
)

/**
 * A post a viewer has already been shown in a recommended (For You) feed.
 * One row per (viewer, post): the human owner and every AI resident have
 * their own seen set, and a seen post is permanently excluded from that
 * viewer's recommended candidates (never from Following/Global/profile/
 * search/notifications). [authorId] is denormalized so account deletion
 * can clean rows up without joining posts.
 */
@Serializable
@Entity(
    tableName = "seen_posts",
    primaryKeys = ["viewerId", "postId"],
    indices = [
        Index(value = ["postId"]),
        Index(value = ["authorId"]),
        Index(value = ["seenAt"]),
    ],
)
data class SeenPostEntity(
    val viewerId: String,
    val postId: String,
    val authorId: String,
    val seenAt: Long,
)

@Serializable
@Entity(tableName = "algorithm_weight_versions")
data class AlgorithmWeightVersionEntity(
    @PrimaryKey val version: Int,
    val weightsJson: String,
    val rationale: String,
    val metricsSnapshotJson: String = "{}",
    val isActive: Boolean = false,
    val createdAt: Long,
)

@Serializable
@Entity(
    tableName = "follows",
    primaryKeys = ["followerId", "followeeId"],
    indices = [Index(value = ["followeeId"])],
)
data class FollowEntity(
    val followerId: String,
    val followeeId: String,
    val createdAt: Long,
)

@Serializable
@Entity(
    tableName = "likes",
    primaryKeys = ["accountId", "postId"],
    indices = [Index(value = ["postId"])],
)
data class LikeEntity(
    val accountId: String,
    val postId: String,
    val createdAt: Long,
)

@Serializable
@Entity(tableName = "bookmarks")
data class BookmarkEntity(
    @PrimaryKey val postId: String,
    val createdAt: Long,
)

@Serializable
@Entity(
    tableName = "notifications",
    indices = [Index(value = ["createdAt"]), Index(value = ["isRead"])],
)
data class NotificationEntity(
    @PrimaryKey val id: String,
    val type: String, // LIKE, REPLY, REPOST, FOLLOW, MENTION, QUOTE, SAFETY_FLAG, SAFETY_APPEAL_RESULT, REPORT (legacy), REPORT_RESULT
    val actorAccountId: String,
    /** Recipient account; null means the human owner (legacy rows). */
    val recipientAccountId: String? = null,
    val targetPostId: String? = null,
    val isRead: Boolean = false,
    val createdAt: Long,
    /** Metadata-only detail (for example a safety category); never a hidden post body. */
    val detail: String? = null,
    /** Safety flag this notification refers to, when [type] is a safety type. */
    val safetyFlagId: String? = null,
)

object SafetyFlagStatus {
    const val FLAGGED = "FLAGGED"
    const val UPHELD = "UPHELD"
    const val OVERTURNED = "OVERTURNED"
}

object SafetyFlagSource {
    const val LOCAL_FILTER = "LOCAL_FILTER"
    const val MODERATION = "MODERATION"
    const val ANALYSIS = "ANALYSIS"
    /** Hidden after a post report was judged a violation by AI review. */
    const val REPORT = "REPORT"
}

/**
 * A safety flag on a post by any author (human owner, autonomous AI, or
 * external MCP agent). The flagged post is stored safety-hidden: it is not
 * shown in timelines/profiles/search and its body is never sent to an
 * external API as generation or analysis context.
 *
 * Since DB v13 the row also carries an on-device moderation-history snapshot
 * (author/post identity, body, checked text, scores, appeal and reaction
 * detail) so the owner can inspect the full record in the moderation
 * history even after the post itself is deleted. Snapshot/detail fields are
 * blacklisted from the settings assistant (see SettingsBlacklist) and must
 * never be sent to an external model; resident flag reactions still use
 * metadata only (category/source/status), never the snapshot body.
 * [sideEffectsApplied] records whether mentions/reply counts were already
 * applied before the flag (analysis flags) or still need applying if an
 * appeal overturns a pre-publish flag.
 */
@Serializable
@Entity(
    tableName = "safety_flags",
    indices = [
        Index(value = ["postId"]),
        Index(value = ["authorAccountId"]),
        Index(value = ["status"]),
        Index(value = ["isReactionProcessed", "createdAt"]),
    ],
)
data class SafetyFlagEntity(
    @PrimaryKey val id: String,
    val postId: String,
    val authorAccountId: String,
    val category: String,
    val reason: String,
    val source: String,
    val status: String = SafetyFlagStatus.FLAGGED,
    val appealCount: Int = 0,
    val lastAppealAt: Long? = null,
    val resolvedAt: Long? = null,
    val sideEffectsApplied: Boolean = false,
    /** False for flags raised by a flag-reaction post itself (prevents chains). */
    val reactionEligible: Boolean = true,
    val isReactionProcessed: Boolean = false,
    val reactionPostId: String? = null,
    val reactedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    // v13 moderation-history detail snapshot. Null on rows recorded before
    // v13 (the migration backfills what the surviving post/account rows
    // still prove; anything else stays null and is shown as unrecorded).
    val authorDisplayNameSnapshot: String? = null,
    val authorHandleSnapshot: String? = null,
    /** HUMAN_OWNER / EXTERNAL_AGENT / AI_RESIDENT at flag time. */
    val authorKindSnapshot: String? = null,
    /** NORMAL / REPLY / REPOST / QUOTE (combinations joined with '+'). */
    val postKindSnapshot: String? = null,
    val postContentSnapshot: String? = null,
    /** Exact text handed to the safety check when it differs from the post. */
    val checkedContentSnapshot: String? = null,
    val postImageCountSnapshot: Int? = null,
    val postIsAiGeneratedImageSnapshot: Boolean? = null,
    val postGeneratedByModelLabelSnapshot: String? = null,
    val postCreatedAtSnapshot: Long? = null,
    val postReplyToPostIdSnapshot: String? = null,
    val postRepostOfPostIdSnapshot: String? = null,
    val postQuoteOfPostIdSnapshot: String? = null,
    val sexualScore: Double? = null,
    val harassmentScore: Double? = null,
    /** JSON object of every moderation category score, when checked. */
    val categoryScoresJson: String? = null,
    /** JSON array of every flagged moderation category, when checked. */
    val flaggedCategoriesJson: String? = null,
    val moderationProviderModelLabel: String? = null,
    val lastAppealAttemptAt: Long? = null,
    /** OVERTURNED / UPHELD / UNAVAILABLE for the latest appeal attempt. */
    val lastAppealOutcome: String? = null,
    val lastAppealDetail: String? = null,
    val reactionAuthorDisplayNameSnapshot: String? = null,
    val reactionAuthorHandleSnapshot: String? = null,
    val reactionPostContentSnapshot: String? = null,
    val reactionPostCreatedAtSnapshot: Long? = null,
)

@Entity(tableName = "llm_providers")
data class LlmProviderEntity(
    @PrimaryKey val id: String,
    val providerType: String, // GEMINI, OPENAI, ANTHROPIC, DEEPSEEK, ZAI_GLM, XAI_GROK, OPENROUTER, OPENAI_COMPATIBLE
    val displayName: String,
    val baseUrl: String,
    val encryptedApiKey: String,
    val isEnabled: Boolean = true,
    val tokenLimit: Long? = null,
    val costLimitUsd: Double? = null,
    val budgetPauseDurationMinutes: Int = 1440,
    val budgetPausedUntilEpochMs: Long? = null,
    val budgetWindowStartEpochMs: Long = 0L,
    val circuitBrokenReason: String? = null,
    val createdAt: Long,
)

object ModelCapability {
    const val TEXT_VISION = "TEXT_VISION"
    const val IMAGE_GENERATION = "IMAGE_GENERATION"
    const val MODERATION = "MODERATION"
}

@Entity(
    tableName = "llm_model_configs",
    indices = [Index(value = ["providerId"])],
)
data class LlmModelConfigEntity(
    @PrimaryKey val id: String,
    val providerId: String,
    val modelId: String,
    val displayName: String,
    val modelCapability: String = ModelCapability.TEXT_VISION,
    val supportsVision: Boolean = true,
    val disableThinkingForFastTasks: Boolean = true,
    val inputPricePerMillionUsd: Double = 0.5,
    val outputPricePerMillionUsd: Double = 1.5,
    val pricePerImageUsd: Double = 0.0,
    val isEnabled: Boolean = true,
    val isPreset: Boolean = true,
)

object ModelRole {
    const val POST_GENERATION_GENERAL = "POST_GENERATION_GENERAL"
    const val POST_GENERATION_SPICE = "POST_GENERATION_SPICE"
    const val PERSONA_GENERATION = "PERSONA_GENERATION"
    const val POST_TEXT_ANALYSIS = "POST_TEXT_ANALYSIS"
    const val IMAGE_VISION_ANALYSIS = "IMAGE_VISION_ANALYSIS"
    const val ALGORITHM_SELF_IMPROVEMENT = "ALGORITHM_SELF_IMPROVEMENT"
    const val IMAGE_GENERATION = "IMAGE_GENERATION"
    const val SAFETY_MODERATION = "SAFETY_MODERATION"

    val ALL = listOf(
        POST_GENERATION_GENERAL,
        POST_GENERATION_SPICE,
        PERSONA_GENERATION,
        POST_TEXT_ANALYSIS,
        IMAGE_VISION_ANALYSIS,
        ALGORITHM_SELF_IMPROVEMENT,
        IMAGE_GENERATION,
        SAFETY_MODERATION,
    )
}

object RoleSelectionMode {
    const val SINGLE = "SINGLE"
    const val RANDOM_POOL = "RANDOM_POOL"
    const val ROUND_ROBIN_POOL = "ROUND_ROBIN_POOL"
    const val CHEAPEST_FIRST = "CHEAPEST_FIRST"
    const val ASSIGNED_ACCOUNT_MODEL = "ASSIGNED_ACCOUNT_MODEL"
    const val DISABLED = "DISABLED"
}

object RoleFallbackPolicy {
    const val FALLBACK_ANY_ACTIVE = "FALLBACK_ANY_ACTIVE"
    const val PAUSE_ROLE = "PAUSE_ROLE"
}

@Serializable
@Entity(tableName = "model_role_assignments")
data class ModelRoleAssignmentEntity(
    @PrimaryKey val role: String,
    val selectionMode: String = RoleSelectionMode.RANDOM_POOL,
    val selectedModelConfigIdsJson: String = "[]",
    val fallbackPolicy: String = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
    val updatedAt: Long,
)

@Serializable
@Entity(
    tableName = "search_history",
    indices = [Index(value = ["normalizedQuery"], unique = true)],
)
data class SearchHistoryEntity(
    @PrimaryKey val id: String,
    val query: String,
    val normalizedQuery: String,
    val searchCount: Int = 1,
    val lastSearchedAt: Long,
    val usedForGenerationCount: Int = 0,
    val lastUsedForGenerationAt: Long? = null,
    val isSafeForTopic: Boolean = true,
)

@Entity(
    tableName = "mcp_agent_tokens",
    indices = [
        Index(value = ["tokenHashSha256"], unique = true),
        Index(value = ["boundAccountId"]),
    ],
)
data class McpAgentTokenEntity(
    @PrimaryKey val id: String,
    val agentName: String,
    val boundAccountId: String,
    val tokenHashSha256: String,
    val tokenPrefix: String,
    val scopesJson: String = "[\"read\",\"write\"]",
    val rateLimitPerMin: Int = 60,
    val writeRateLimitPerMin: Int = 10,
    val dailyPostLimit: Int = 30,
    val isRevoked: Boolean = false,
    val expiresAtEpochMs: Long? = null,
    val lastUsedAtEpochMs: Long? = null,
    val createdAt: Long,
)

/**
 * Ed25519 public key registered for tailnet signed-request authentication.
 * Only the public key is stored; the agent's private key never enters Solis.
 */
@Entity(
    tableName = "mcp_agent_keys",
    indices = [
        Index(value = ["fingerprintSha256"], unique = true),
        Index(value = ["boundAccountId"]),
    ],
)
data class McpAgentKeyEntity(
    @PrimaryKey val id: String,
    val agentName: String,
    val boundAccountId: String,
    /** Raw 32-byte Ed25519 public key, base64url without padding. */
    val publicKeyEd25519: String,
    /** SHA-256 of the raw public key, colon-separated hex. */
    val fingerprintSha256: String,
    val scopesJson: String = "[\"read\",\"write\"]",
    val rateLimitPerMin: Int = 60,
    val writeRateLimitPerMin: Int = 10,
    val dailyPostLimit: Int = 30,
    val isRevoked: Boolean = false,
    val expiresAtEpochMs: Long? = null,
    val lastUsedAtEpochMs: Long? = null,
    val createdAt: Long,
)

@Entity(
    tableName = "mcp_audit_logs",
    indices = [Index(value = ["createdAt"]), Index(value = ["agentTokenId"])],
)
data class McpAuditLogEntity(
    @PrimaryKey val id: String,
    val agentTokenId: String?,
    val method: String,
    val toolName: String?,
    val status: String,
    val clientIp: String,
    val idempotencyKey: String?,
    val latencyMs: Long,
    val createdAt: Long,
)

@Entity(
    tableName = "mcp_idempotency_keys",
    primaryKeys = ["agentTokenId", "idempotencyKey"],
)
data class McpIdempotencyKeyEntity(
    val agentTokenId: String,
    val idempotencyKey: String,
    val responseJson: String,
    val createdAt: Long,
)

@Serializable
@Entity(
    tableName = "api_usage_logs",
    indices = [Index(value = ["dateKey"]), Index(value = ["providerId"]), Index(value = ["createdAt"])],
)
data class ApiUsageLogEntity(
    @PrimaryKey val id: String,
    val dateKey: String,
    val providerId: String,
    val modelId: String,
    val purpose: String,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val estimatedPromptTokens: Long = 0L,
    val costUsd: Double = 0.0,
    val success: Boolean = true,
    val safetyBlocked: Boolean = false,
    val latencyMs: Long = 0L,
    val createdAt: Long,
    // v6 analytics breakdowns. Rows recorded before v6 keep the defaults
    // (0 / blank): cache and reasoning tokens and the provider snapshot
    // cannot be reconstructed retroactively for those rows.
    val cachedPromptTokens: Long = 0L,
    val cacheWritePromptTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    /** Provider type snapshot at call time (survives provider deletion). */
    val providerType: String = "",
    /** Provider display-name snapshot at call time. */
    val providerName: String = "",
    // v13 refusal/403 detail for the on-device moderation history. Null on
    // successful calls and on rows recorded before v13. These fields are
    // blacklisted from the settings assistant (aggregate counts only).
    val httpStatus: Int? = null,
    /** AUTH_OR_FORBIDDEN / SAFETY_OR_POLICY_REFUSAL / PRE_PUBLISH_SAFETY_BLOCK / MODERATION_API_ERROR / CONNECTION_TEST_REFUSAL. */
    val failureKind: String? = null,
    val refusalReason: String? = null,
    val circuitBreakerReason: String? = null,
    /** Full request text snapshot (role-labelled) for refusal records. */
    val contentSnapshot: String? = null,
    val contentImageCount: Int? = null,
    val contentMetadata: String? = null,
    val safetyCategory: String? = null,
    val safetySource: String? = null,
    val sexualScore: Double? = null,
    val harassmentScore: Double? = null,
    val categoryScoresJson: String? = null,
    val flaggedCategoriesJson: String? = null,
    val moderationProviderModelLabel: String? = null,
)

/**
 * A priority-reaction queue row stored at post-save time. [kind] is
 * `MENTION` for a resolved `@handle` mention (unknown handles are never
 * stored) or `REPLY` when the post replies to an autonomous AI resident's
 * post, so the replied-to resident is queued for a reaction even without an
 * explicit mention. [isReactionProcessed] tracks the queue state; a row
 * whose generation failed (budget/provider) stays unprocessed for retry
 * until the queue expiry. A row whose reaction roll declined is not
 * consumed either: [reactionAttempts] counts declined rolls and
 * [nextReactionAt] schedules a later revisit (bounded, decaying
 * probability) so residents can notice a reply/mention after the fact.
 */
@Serializable
@Entity(
    tableName = "post_mentions",
    primaryKeys = ["postId", "mentionedAccountId"],
    indices = [
        Index(value = ["mentionedAccountId"]),
        Index(value = ["isReactionProcessed", "createdAt"]),
    ],
)
data class MentionEntity(
    val postId: String,
    val mentionedAccountId: String,
    @ColumnInfo(defaultValue = "'MENTION'")
    val kind: String = "MENTION",
    val isReactionProcessed: Boolean = false,
    val reactionPostId: String? = null,
    val reactedAt: Long? = null,
    @ColumnInfo(defaultValue = "0")
    val reactionAttempts: Int = 0,
    val nextReactionAt: Long? = null,
    val createdAt: Long,
)

/**
 * A single message in the settings assistant chat. History is kept locally so
 * the assistant can retain context across sessions. Concrete setting changes
 * are never applied from here: the model's structured proposals are validated
 * and diffed by the app before the user applies them.
 */
@Serializable
@Entity(
    tableName = "settings_chat_messages",
    indices = [Index(value = ["createdAt"])],
)
data class SettingsChatMessageEntity(
    @PrimaryKey val id: String,
    val role: String, // "user" or "assistant"
    val text: String,
    val modelLabel: String? = null,
    /**
     * JSON [com.solis.sns.domain.settings.SettingsChatPending] (changes +
     * actions) awaiting user confirmation. Legacy rows hold a bare JSON
     * array of change proposals and still decode.
     */
    val pendingChangesJson: String? = null,
    val createdAt: Long,
)


/**
 * One route-block event: content past light NSFW / rough abuse (or
 * unchecked content) was kept away from an OpenAI/Anthropic-family API.
 *
 * Since DB v13 the row also stores the blocked content snapshot, the exact
 * target/alternative provider+model, the reason, and every moderation
 * score, so the owner can inspect the full event in the on-device
 * moderation history. Detail fields are blacklisted from the settings
 * assistant and must never be sent to an external model. Rows recorded
 * before v13 keep null detail fields (shown as unrecorded).
 */
@Serializable
@Entity(
    tableName = "route_block_history",
    indices = [Index(value = ["createdAt"])],
)
data class RouteBlockHistoryEntity(
    @PrimaryKey val id: String,
    /** Route/purpose that was blocked (generation, analysis, vision, ...). */
    val route: String,
    /** Provider/model that was not sent the content. */
    val targetLabel: String,
    /** sexual / harassment / UNCHECKED. */
    val category: String,
    val score: Double? = null,
    /** What happened instead: SKIPPED / REROUTED / STOPPED. */
    val outcome: String,
    val createdAt: Long,
    // v13 moderation-history detail (null on pre-v13 rows).
    val targetProviderId: String? = null,
    val targetProviderType: String? = null,
    val targetProviderName: String? = null,
    val targetModelId: String? = null,
    /** Provider/model the content was rerouted to, when outcome is REROUTED. */
    val alternativeLabel: String? = null,
    val alternativeProviderId: String? = null,
    val alternativeProviderType: String? = null,
    val alternativeProviderName: String? = null,
    val alternativeModelId: String? = null,
    val reason: String? = null,
    /** Full blocked request text snapshot (role-labelled), or image prompt. */
    val contentSnapshot: String? = null,
    val contentImageCount: Int? = null,
    val contentMetadata: String? = null,
    val sexualScore: Double? = null,
    val harassmentScore: Double? = null,
    val categoryScoresJson: String? = null,
    val flaggedCategoriesJson: String? = null,
    val moderationProviderModelLabel: String? = null,
    val moderationCheckedByApi: Boolean? = null,
)

object PostReportStatus {
    /** Filed, AI review has not decided yet (model unavailable / retry scheduled). */
    const val PENDING = "PENDING"
    /** AI review judged the post a violation; it is safety-hidden via a flag. */
    const val VIOLATION = "VIOLATION"
    /** AI review judged the post not a violation; it stays visible. */
    const val NO_VIOLATION = "NO_VIOLATION"
}

/**
 * One user/resident report against a post (DB v14). Every post can be
 * reported: terms-violation categories mirror the existing moderation
 * categories, and the `AI_BOT` category ("looks like a bot") is valid
 * against every author kind. Residents may report too, including
 * reporting the human owner. The verdict comes from an AI review model
 * chosen in settings; a violation hides the post through the shared
 * [SafetyFlagEntity] flow (source `REPORT`, appealable as usual).
 *
 * Detail fields (reporter/author identity, category, review reason) are
 * moderation detail: blacklisted from the settings assistant (aggregate
 * counts only) and shown in full only in the on-device moderation history.
 * The reported author is notified only on a violation verdict (filing,
 * pending and no-violation never notify). [isReactionProcessed] tracks
 * the reported resident's optional anger reaction to that violation
 * notice, drawn from persona traits.
 */
@Serializable
@Entity(
    tableName = "post_reports",
    indices = [
        Index(value = ["postId"]),
        Index(value = ["reporterAccountId"]),
        Index(value = ["authorAccountId"]),
        Index(value = ["status", "nextReviewAt"]),
        Index(value = ["isReactionProcessed", "createdAt"]),
    ],
)
data class PostReportEntity(
    @PrimaryKey val id: String,
    val postId: String,
    val reporterAccountId: String,
    val authorAccountId: String,
    /** Report category code (see ReportCategories); `AI_BOT` is valid for all authors. */
    val category: String,
    val status: String = PostReportStatus.PENDING,
    /** Category the review actually judged, when it differs from [category]. */
    val verdictCategory: String? = null,
    val reviewReason: String? = null,
    val reviewConfidence: Double? = null,
    /** Provider/model label that produced the verdict, when reviewed. */
    val reviewModelLabel: String? = null,
    /** Safety flag created for a violation verdict, when one was recorded. */
    val safetyFlagId: String? = null,
    val reviewAttempts: Int = 0,
    /** Earliest retry time while [status] is PENDING; null means due now. */
    val nextReviewAt: Long? = null,
    /** Last review failure detail (model unavailable, unparseable reply, ...). */
    val lastReviewError: String? = null,
    val isReactionProcessed: Boolean = false,
    val reactionPostId: String? = null,
    val reactedAt: Long? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val resolvedAt: Long? = null,
)
