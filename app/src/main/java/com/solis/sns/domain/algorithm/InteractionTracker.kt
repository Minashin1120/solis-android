package com.solis.sns.domain.algorithm

import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.AlgorithmDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.NotInterestedPostEntity
import com.solis.sns.data.local.entity.UserAuthorAffinityEntity
import com.solis.sns.data.local.entity.UserInteractionEntity
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
import com.solis.sns.data.local.prefs.SolisSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

object InteractionEventType {
    const val LIKE = "LIKE"
    const val REPLY = "REPLY"
    const val REPOST = "REPOST"
    const val QUOTE = "QUOTE"
    const val BOOKMARK = "BOOKMARK"
    const val FOLLOW = "FOLLOW"
    const val DETAIL_OPEN = "DETAIL_OPEN"
    const val DWELL = "DWELL"
    const val SKIP = "SKIP"
    const val SEARCH = "SEARCH"
    const val UNLIKE = "UNLIKE"
    const val UNBOOKMARK = "UNBOOKMARK"
    const val UNFOLLOW = "UNFOLLOW"
    const val NOT_INTERESTED = "NOT_INTERESTED"
    const val MUTE = "MUTE"
    const val BLOCK = "BLOCK"
}

/**
 * Snapshot of the affinity rows one recorded interaction touched, taken
 * before the update. Lets a not-interested tap be undone exactly (rows
 * restored, interaction log entry and suppression row removed) instead of
 * approximating with an opposite signal.
 */
data class InteractionSnapshot(
    val interactionId: String,
    val postId: String,
    val authorId: String,
    val appliedAtMs: Long,
    val previousAuthorAffinity: UserAuthorAffinityEntity?,
    val previousTopicAffinities: Map<String, UserTopicAffinityEntity?>,
)

/**
 * Captures human owner interaction signals and immediately updates the
 * detailed interest profile (free topics, fixed categories, category x topic
 * composites, and authors; positive/negative evidence separated, per-event
 * counts kept) while queueing events for periodic LLM weight optimization.
 *
 * A NOT_INTERESTED signal additionally writes a [NotInterestedPostEntity]
 * suppression row that ranking and AI-resident diffusion consult.
 */
class InteractionTracker(
    private val algorithmDao: AlgorithmDao,
    private val postAnalysisDao: PostAnalysisDao,
    private val clock: Clock,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    suspend fun record(
        postId: String,
        authorId: String,
        eventType: String,
        settings: SolisSettings,
        dwellTimeMs: Long = 0L,
    ): InteractionSnapshot? {
        if (eventType == InteractionEventType.DWELL && !settings.dwellTimeLearningEnabled) {
            return null
        }
        val reward = InterestSignals.reward(eventType, dwellTimeMs)
        // Neutral glances (1.5s..5s dwell) carry no evidence; recording them
        // would only inflate the self-improvement signal count.
        if (reward == 0.0) return null
        val activeVersion = algorithmDao.getActiveWeightVersion()?.version ?: 1
        val now = clock.nowMs()
        val interactionId = UUID.randomUUID().toString()

        algorithmDao.insertInteraction(
            UserInteractionEntity(
                id = interactionId,
                postId = postId,
                authorId = authorId,
                eventType = eventType,
                dwellTimeMs = dwellTimeMs,
                rewardValue = reward,
                weightVersionId = activeVersion,
                isProcessed = false,
                createdAt = now,
            ),
        )

        if (eventType == InteractionEventType.NOT_INTERESTED && postId.isNotBlank()) {
            algorithmDao.upsertNotInterestedPost(
                NotInterestedPostEntity(postId = postId, authorId = authorId, createdAt = now),
            )
        }

        // Author profile. A single not-interested tap says more about this
        // post/topic than about the author as a whole, so the author learns
        // at reduced strength from it; mute/block/follow are author verdicts.
        var previousAuthor: UserAuthorAffinityEntity? = null
        if (authorId.isNotBlank()) {
            previousAuthor = algorithmDao.getAuthorAffinity(authorId)
            val authorStrength = when (eventType) {
                InteractionEventType.NOT_INTERESTED -> 0.55
                InteractionEventType.DWELL -> 0.5
                else -> 1.0
            }
            val updated = PersonalizationProfile.applySignal(
                profile = previousAuthor?.toProfile() ?: AffinityProfile(),
                eventType = eventType,
                reward = reward,
                nowMs = now,
                strength = authorStrength,
            )
            algorithmDao.upsertAuthorAffinity(updated.toAuthorEntity(authorId))
        }

        // Topic / category / composite profiles from the post analysis.
        val previousTopics = mutableMapOf<String, UserTopicAffinityEntity?>()
        if (postId.isNotBlank()) {
            val analysis = postAnalysisDao.getByPostId(postId)
            val topics = analysis?.topicsJson?.let {
                runCatching { json.decodeFromString<List<String>>(it) }.getOrDefault(emptyList())
            }.orEmpty()
            val categories = topics.mapNotNull { PostCategories.categoryOfTag(it) }
                .ifEmpty { PostCategories.classify(topics, "") }
            val dwellScale = if (eventType == InteractionEventType.DWELL) 0.6 else 1.0
            for (weighted in PersonalizationProfile.affinityKeysFor(topics, categories)) {
                val previous = algorithmDao.getTopicAffinity(weighted.key)
                previousTopics[weighted.key] = previous
                val updated = PersonalizationProfile.applySignal(
                    profile = previous?.toProfile() ?: AffinityProfile(),
                    eventType = eventType,
                    reward = reward,
                    nowMs = now,
                    strength = weighted.strength * dwellScale,
                )
                algorithmDao.upsertTopicAffinity(updated.toTopicEntity(weighted.key))
            }
        }

        return InteractionSnapshot(
            interactionId = interactionId,
            postId = postId,
            authorId = authorId,
            appliedAtMs = now,
            previousAuthorAffinity = previousAuthor,
            previousTopicAffinities = previousTopics,
        )
    }

    /**
     * Undoes a not-interested recording: removes the suppression row and the
     * interaction log entry, and restores each affinity row to its snapshot.
     * Rows that were touched again after the snapshot (newer updatedAt) are
     * left alone so undo never clobbers fresher learning.
     */
    suspend fun undoNotInterested(snapshot: InteractionSnapshot) {
        if (snapshot.postId.isNotBlank()) {
            algorithmDao.deleteNotInterestedPost(snapshot.postId)
        }
        algorithmDao.deleteInteraction(snapshot.interactionId)
        if (snapshot.authorId.isNotBlank()) {
            val current = algorithmDao.getAuthorAffinity(snapshot.authorId)
            if (current != null && current.updatedAt == snapshot.appliedAtMs) {
                val previous = snapshot.previousAuthorAffinity
                if (previous == null) {
                    algorithmDao.deleteAuthorAffinity(snapshot.authorId)
                } else {
                    algorithmDao.upsertAuthorAffinity(previous)
                }
            }
        }
        for ((key, previous) in snapshot.previousTopicAffinities) {
            val current = algorithmDao.getTopicAffinity(key) ?: continue
            if (current.updatedAt != snapshot.appliedAtMs) continue
            if (previous == null) {
                algorithmDao.deleteTopicAffinity(key)
            } else {
                algorithmDao.upsertTopicAffinity(previous)
            }
        }
    }

    /** Current explicit tuning rules, stored in the interest profile. */
    suspend fun explicitTuningState(): FeedTuningState? =
        FeedPromptTuning.stateFromProfile(algorithmDao.getAllTopicAffinities())

    /**
     * Writes explicit tuning into the interest profile: the accumulated
     * rules go to the reserved profile row, and each rule also writes
     * strong explicit evidence into the keyword/category/author affinity
     * rows it targets, so learned interest and explicit instruction are
     * one profile. Clearing removes the directive row; the evidence
     * already written stays as ordinary learned interest.
     */
    suspend fun applyExplicitTuning(state: FeedTuningState, accounts: List<AccountEntity>) {
        val now = clock.nowMs()
        if (state.rules.isEmpty()) {
            algorithmDao.deleteTopicAffinity(FeedPromptTuning.EXPLICIT_PROFILE_KEY)
            return
        }
        val accountsByHandle = accounts.associateBy { it.handle.removePrefix("@").lowercase() }
        for (rule in state.rules) {
            val positive = rule.mode == FeedTuningMode.BOOST || rule.mode == FeedTuningMode.ONLY
            val magnitude = 1.2 + 0.8 * rule.strength
            fun explicitProfile(previous: AffinityProfile): AffinityProfile {
                val base = PersonalizationProfile.decayed(previous, now)
                return base.copy(
                    positiveScore = if (positive) {
                        maxOf(base.positiveScore, magnitude)
                    } else {
                        base.positiveScore
                    },
                    negativeScore = if (positive) {
                        base.negativeScore
                    } else {
                        maxOf(base.negativeScore, magnitude)
                    },
                    interactionCount = base.interactionCount + 1,
                    eventCounts = base.eventCounts +
                        ("EXPLICIT_TUNING" to ((base.eventCounts["EXPLICIT_TUNING"] ?: 0) + 1)),
                    lastPositiveAt = if (positive) now else base.lastPositiveAt,
                    lastNegativeAt = if (positive) base.lastNegativeAt else now,
                    updatedAt = now,
                )
            }
            val topicKeys = rule.keywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() } +
                rule.categories.map { PostCategories.tag(it) }
            for (key in topicKeys.distinct()) {
                val previous = algorithmDao.getTopicAffinity(key)?.toProfile() ?: AffinityProfile()
                algorithmDao.upsertTopicAffinity(explicitProfile(previous).toTopicEntity(key))
            }
            for (handle in rule.authorHandles) {
                val account = accountsByHandle[handle.removePrefix("@").lowercase()] ?: continue
                val previous = algorithmDao.getAuthorAffinity(account.id)?.toProfile()
                    ?: AffinityProfile()
                algorithmDao.upsertAuthorAffinity(
                    explicitProfile(previous).toAuthorEntity(account.id),
                )
            }
        }
        algorithmDao.upsertTopicAffinity(FeedPromptTuning.explicitProfileRow(state, now))
    }

    suspend fun clearExplicitTuning() {
        algorithmDao.deleteTopicAffinity(FeedPromptTuning.EXPLICIT_PROFILE_KEY)
    }

    suspend fun boostSearchTopicSoftly(keyword: String) {
        val norm = keyword.trim().lowercase()
        if (norm.isEmpty()) return
        val now = clock.nowMs()
        val previous = algorithmDao.getTopicAffinity(norm)
        val updated = PersonalizationProfile.applySignal(
            profile = previous?.toProfile() ?: AffinityProfile(),
            eventType = InteractionEventType.SEARCH,
            reward = InterestSignals.reward(InteractionEventType.SEARCH),
            nowMs = now,
            strength = 1.0,
        )
        algorithmDao.upsertTopicAffinity(updated.toTopicEntity(norm))
    }

    private fun UserTopicAffinityEntity.toProfile(): AffinityProfile = AffinityProfile(
        // Rows written before separated scores existed (or imported from an
        // old backup) only have the net score; split it back out.
        positiveScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
            score.coerceAtLeast(0.0)
        } else {
            positiveScore
        },
        negativeScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
            (-score).coerceAtLeast(0.0)
        } else {
            negativeScore
        },
        interactionCount = interactionCount,
        eventCounts = decodeEventCounts(eventCountsJson),
        lastPositiveAt = lastPositiveAt,
        lastNegativeAt = lastNegativeAt,
        updatedAt = updatedAt,
    )

    private fun UserAuthorAffinityEntity.toProfile(): AffinityProfile = AffinityProfile(
        positiveScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
            score.coerceAtLeast(0.0)
        } else {
            positiveScore
        },
        negativeScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
            (-score).coerceAtLeast(0.0)
        } else {
            negativeScore
        },
        interactionCount = interactionCount,
        eventCounts = decodeEventCounts(eventCountsJson),
        lastPositiveAt = lastPositiveAt,
        lastNegativeAt = lastNegativeAt,
        updatedAt = updatedAt,
    )

    private fun AffinityProfile.toTopicEntity(topic: String): UserTopicAffinityEntity =
        UserTopicAffinityEntity(
            topic = topic,
            score = netScore,
            interactionCount = interactionCount,
            updatedAt = updatedAt,
            positiveScore = positiveScore,
            negativeScore = negativeScore,
            eventCountsJson = json.encodeToString(eventCounts),
            lastPositiveAt = lastPositiveAt,
            lastNegativeAt = lastNegativeAt,
        )

    private fun AffinityProfile.toAuthorEntity(authorId: String): UserAuthorAffinityEntity =
        UserAuthorAffinityEntity(
            authorId = authorId,
            score = netScore,
            interactionCount = interactionCount,
            updatedAt = updatedAt,
            positiveScore = positiveScore,
            negativeScore = negativeScore,
            eventCountsJson = json.encodeToString(eventCounts),
            lastPositiveAt = lastPositiveAt,
            lastNegativeAt = lastNegativeAt,
        )

    private fun decodeEventCounts(raw: String): Map<String, Int> =
        runCatching { json.decodeFromString<Map<String, Int>>(raw) }.getOrDefault(emptyMap())
}

/** Effective (decayed, confidence-shrunk) ranking score for a stored topic profile. */
fun UserTopicAffinityEntity.effectiveScore(nowMs: Long): Double =
    PersonalizationProfile.effectiveScore(
        AffinityProfile(
            positiveScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
                score.coerceAtLeast(0.0)
            } else {
                positiveScore
            },
            negativeScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
                (-score).coerceAtLeast(0.0)
            } else {
                negativeScore
            },
            interactionCount = interactionCount,
            updatedAt = updatedAt,
        ),
        nowMs,
    )

/** Effective (decayed, confidence-shrunk) ranking score for a stored author profile. */
fun UserAuthorAffinityEntity.effectiveScore(nowMs: Long): Double =
    PersonalizationProfile.effectiveScore(
        AffinityProfile(
            positiveScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
                score.coerceAtLeast(0.0)
            } else {
                positiveScore
            },
            negativeScore = if (positiveScore == 0.0 && negativeScore == 0.0) {
                (-score).coerceAtLeast(0.0)
            } else {
                negativeScore
            },
            interactionCount = interactionCount,
            updatedAt = updatedAt,
        ),
        nowMs,
    )
