package com.solis.sns.domain.simulation

import com.solis.sns.domain.algorithm.PostCategories
import kotlin.math.pow

/**
 * Anti-echo-chamber topic control for generation context.
 *
 * Without this, trend injection is a self-reinforcing loop: a topic that
 * happened to be frequent is handed to every generation as "the current
 * trend", producing more posts about it, which keeps it on top forever —
 * across resets of everything except the accumulated analyses. Trends are
 * therefore computed from recent posts only, decayed by age, and a topic
 * that already dominates the recent timeline is treated as saturated:
 * it is dropped from the trend list and actively avoided in new original
 * posts until its share falls again.
 */
object TopicDiversity {

    /** Topics of one post plus when the post was created. */
    data class TopicSample(val topics: List<String>, val createdAtMs: Long)

    const val TREND_HALF_LIFE_HOURS = 6.0
    const val TREND_MIN_POSTS = 3

    /** Above this share of recent posts, a topic is saturated, not trending. */
    const val SATURATED_SHARE = 0.35
    const val AVOID_MIN_POSTS = 4
    const val AVOID_SHARE = 0.30

    private fun freeTopics(topics: List<String>): List<String> =
        topics.filter { PostCategories.categoryOfTag(it) == null }
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()

    private fun counts(samples: List<TopicSample>): Map<String, Int> =
        samples.flatMap { freeTopics(it.topics) }.groupingBy { it }.eachCount()

    /**
     * Recent, age-decayed trends. Category tags never trend (they are too
     * broad to be a topic), saturated topics are excluded, and a topic needs
     * at least [TREND_MIN_POSTS] recent posts to count as a trend at all.
     */
    fun topTrends(samples: List<TopicSample>, nowMs: Long, limit: Int = 5): List<String> {
        if (samples.isEmpty()) return emptyList()
        val rawCounts = counts(samples)
        val weighted = mutableMapOf<String, Double>()
        for (sample in samples) {
            val ageHours = ((nowMs - sample.createdAtMs).coerceAtLeast(0L)) / 3_600_000.0
            val weight = 0.5.pow(ageHours / TREND_HALF_LIFE_HOURS)
            for (topic in freeTopics(sample.topics)) {
                weighted[topic] = (weighted[topic] ?: 0.0) + weight
            }
        }
        return weighted.entries
            .filter { (topic, _) ->
                val count = rawCounts[topic] ?: 0
                count >= TREND_MIN_POSTS &&
                    count.toDouble() / samples.size <= SATURATED_SHARE
            }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    /**
     * Topics repeated so often in the immediate generation context (own
     * recent posts + surrounding timeline) that a new original post should
     * pick something else. Generic category words are never avoided.
     */
    fun saturatedTopics(samples: List<TopicSample>, limit: Int = 3): List<String> {
        if (samples.isEmpty()) return emptyList()
        return counts(samples).entries
            .filter { (topic, count) ->
                topic !in PostCategories.ALL &&
                    count >= AVOID_MIN_POSTS &&
                    count.toDouble() / samples.size >= AVOID_SHARE
            }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }
}
