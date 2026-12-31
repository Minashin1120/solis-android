package com.solis.sns.domain.algorithm

import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.AlgorithmDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.entity.UserAuthorAffinityEntity
import com.solis.sns.data.local.entity.UserInteractionEntity
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
import com.solis.sns.data.local.prefs.SolisSettings
import kotlinx.serialization.json.Json
import java.util.UUID

object InteractionEventType {
    const val LIKE = "LIKE"
    const val REPLY = "REPLY"
    const val REPOST = "REPOST"
    const val BOOKMARK = "BOOKMARK"
    const val DETAIL_OPEN = "DETAIL_OPEN"
    const val DWELL = "DWELL"
    const val SKIP = "SKIP"
    const val NOT_INTERESTED = "NOT_INTERESTED"
    const val MUTE = "MUTE"
    const val BLOCK = "BLOCK"
}

/**
 * Captures human owner interaction signals and performs immediate EMA updates on
 * topic and author affinities while queueing events for periodic LLM weight optimization.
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
    ) {
        if (eventType == InteractionEventType.DWELL && !settings.dwellTimeLearningEnabled) {
            return
        }
        val reward = computeReward(eventType, dwellTimeMs)
        val activeVersion = algorithmDao.getActiveWeightVersion()?.version ?: 1
        val now = clock.nowMs()

        algorithmDao.insertInteraction(
            UserInteractionEntity(
                id = UUID.randomUUID().toString(),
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

        // Immediate EMA affinity update for author
        val curAuthor = algorithmDao.getAuthorAffinity(authorId)
        val newAuthorScore = emaUpdate(curAuthor?.score ?: 0.0, reward)
        algorithmDao.upsertAuthorAffinity(
            UserAuthorAffinityEntity(
                authorId = authorId,
                score = newAuthorScore.coerceIn(-2.0, 2.0),
                interactionCount = (curAuthor?.interactionCount ?: 0) + 1,
                updatedAt = now,
            ),
        )

        // Immediate EMA affinity update for post topics
        val analysis = postAnalysisDao.getByPostId(postId)
        val topics = analysis?.topicsJson?.let {
            runCatching { json.decodeFromString<List<String>>(it) }.getOrDefault(emptyList())
        }.orEmpty()
        val categories = topics.mapNotNull { PostCategories.categoryOfTag(it) }
            .ifEmpty { PostCategories.classify(topics, "") }
        val affinityKeys = topics.filter { PostCategories.categoryOfTag(it) == null } +
            categories.map { PostCategories.tag(it) }
        for (topic in affinityKeys) {
            val norm = topic.trim().lowercase()
            if (norm.isEmpty()) continue
            val cur = algorithmDao.getTopicAffinity(norm)
            val updated = emaUpdate(cur?.score ?: 0.0, reward)
            algorithmDao.upsertTopicAffinity(
                UserTopicAffinityEntity(
                    topic = norm,
                    score = updated.coerceIn(-2.0, 2.0),
                    interactionCount = (cur?.interactionCount ?: 0) + 1,
                    updatedAt = now,
                ),
            )
        }
    }

    suspend fun boostSearchTopicSoftly(keyword: String) {
        val norm = keyword.trim().lowercase()
        if (norm.isEmpty()) return
        val cur = algorithmDao.getTopicAffinity(norm)
        val updated = emaUpdate(cur?.score ?: 0.0, 0.35)
        algorithmDao.upsertTopicAffinity(
            UserTopicAffinityEntity(
                topic = norm,
                score = updated.coerceIn(-2.0, 2.0),
                interactionCount = (cur?.interactionCount ?: 0) + 1,
                updatedAt = clock.nowMs(),
            ),
        )
    }

    private fun computeReward(eventType: String, dwellTimeMs: Long): Double = when (eventType) {
        InteractionEventType.LIKE -> 1.0
        InteractionEventType.REPLY -> 1.5
        InteractionEventType.REPOST -> 1.4
        InteractionEventType.BOOKMARK -> 1.3
        InteractionEventType.DETAIL_OPEN -> 0.45
        InteractionEventType.DWELL -> when {
            dwellTimeMs >= 15_000L -> 0.75
            dwellTimeMs >= 5_000L -> 0.35
            dwellTimeMs >= 1_500L -> 0.0
            else -> -0.25 // glanced and scrolled past: weak negative signal
        }
        InteractionEventType.SKIP -> -0.15
        InteractionEventType.NOT_INTERESTED -> -1.2
        InteractionEventType.MUTE -> -1.6
        InteractionEventType.BLOCK -> -2.0
        else -> 0.0
    }

    private fun emaUpdate(current: Double, signal: Double, alpha: Double = 0.25): Double =
        (1.0 - alpha) * current + alpha * signal
}
