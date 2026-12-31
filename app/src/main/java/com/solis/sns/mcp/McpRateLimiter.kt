package com.solis.sns.mcp

import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import java.util.concurrent.ConcurrentHashMap

data class RateLimitDecision(
    val allowed: Boolean,
    val reason: String? = null,
)

/**
 * Per-agent sliding-window rate limiter enforcing read/min, write/min, and daily post caps.
 */
class McpRateLimiter(
    private val clock: Clock,
) {
    private val allHits = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val writeHits = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val dailyPostHits = ConcurrentHashMap<String, ArrayDeque<Long>>()

    @Synchronized
    fun checkAndRecord(
        token: McpAgentTokenEntity,
        isWrite: Boolean,
        isPostCreation: Boolean,
    ): RateLimitDecision {
        val now = clock.nowMs()
        val oneMinuteAgo = now - 60_000L
        val oneDayAgo = now - 86_400_000L

        val allQueue = allHits.getOrPut(token.id) { ArrayDeque() }
        pruneOlderThan(allQueue, oneMinuteAgo)
        if (allQueue.size >= token.rateLimitPerMin) {
            return RateLimitDecision(false, "Rate limit exceeded (${token.rateLimitPerMin} req/min)")
        }

        if (isWrite) {
            val writeQueue = writeHits.getOrPut(token.id) { ArrayDeque() }
            pruneOlderThan(writeQueue, oneMinuteAgo)
            if (writeQueue.size >= token.writeRateLimitPerMin) {
                return RateLimitDecision(false, "Write rate limit exceeded (${token.writeRateLimitPerMin} writes/min)")
            }

            if (isPostCreation) {
                val postQueue = dailyPostHits.getOrPut(token.id) { ArrayDeque() }
                pruneOlderThan(postQueue, oneDayAgo)
                if (postQueue.size >= token.dailyPostLimit) {
                    return RateLimitDecision(false, "Daily post limit exceeded (${token.dailyPostLimit} posts/day)")
                }
                postQueue.addLast(now)
            }
            writeQueue.addLast(now)
        }

        allQueue.addLast(now)
        return RateLimitDecision(true)
    }

    private fun pruneOlderThan(queue: ArrayDeque<Long>, threshold: Long) {
        while (queue.isNotEmpty() && queue.first() < threshold) {
            queue.removeFirst()
        }
    }
}
