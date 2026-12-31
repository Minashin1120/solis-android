package com.solis.sns.domain.mention

import com.solis.sns.data.local.entity.AccountEntity
import kotlin.math.pow

/** A single `@handle` occurrence in post text. [range] covers the `@` and handle. */
data class MentionOccurrence(
    val handle: String,
    val range: IntRange,
)

/** An in-progress `@query` at the cursor, used for compose autocomplete. */
data class MentionQuery(
    val query: String,
    val range: IntRange,
)

/**
 * Mention parsing and reaction policy.
 *
 * Handles are ASCII letters, digits and underscores (matching account creation).
 * A mention must not be preceded by a word character or another `@`, so email
 * addresses and `@@handle` are not treated as mentions. The full-width `＠`
 * typed by Japanese IMEs is accepted as well.
 */
object MentionParser {
    const val MAX_MENTIONS_PER_POST = 5

    private val mentionRegex = Regex("""(?<![A-Za-z0-9_@＠])[@＠]([A-Za-z0-9_]{1,20})""")
    private val activeQueryRegex = Regex("""(?<![A-Za-z0-9_@＠])[@＠]([A-Za-z0-9_]{0,20})$""")

    fun findOccurrences(content: String): List<MentionOccurrence> =
        mentionRegex.findAll(content).mapNotNull { match ->
            // Handles never end with an underscore; trailing ones are punctuation.
            val raw = match.groupValues[1]
            val handle = raw.trimEnd('_')
            if (handle.isEmpty()) {
                null
            } else {
                MentionOccurrence(
                    handle = handle.lowercase(),
                    range = match.range.first..(match.range.first + handle.length),
                )
            }
        }.toList()

    /**
     * Resolves occurrences to existing accounts, in text order, de-duplicated,
     * excluding the author, capped at [MAX_MENTIONS_PER_POST]. Unknown handles
     * stay plain text and are not returned.
     */
    fun resolveMentionedAccounts(
        content: String,
        authorId: String,
        accounts: List<AccountEntity>,
    ): List<AccountEntity> {
        val byHandle = accounts.associateBy { it.handle.lowercase() }
        val seen = mutableSetOf<String>()
        val resolved = mutableListOf<AccountEntity>()
        for (occurrence in findOccurrences(content)) {
            val account = byHandle[occurrence.handle] ?: continue
            if (account.id == authorId || !seen.add(account.id)) continue
            resolved.add(account)
            if (resolved.size >= MAX_MENTIONS_PER_POST) break
        }
        return resolved
    }

    /** Occurrences that resolve to an account, for linkifying post text. */
    fun resolvedOccurrences(
        content: String,
        authorId: String,
        accounts: List<AccountEntity>,
    ): List<Pair<MentionOccurrence, AccountEntity>> {
        val byHandle = accounts.associateBy { it.handle.lowercase() }
        val allowedIds = resolveMentionedAccounts(content, authorId, accounts).map { it.id }.toSet()
        return findOccurrences(content).mapNotNull { occurrence ->
            val account = byHandle[occurrence.handle] ?: return@mapNotNull null
            if (account.id in allowedIds) occurrence to account else null
        }
    }

    /** Returns the `@query` being typed immediately before [cursor], if any. */
    fun activeQuery(text: String, cursor: Int): MentionQuery? {
        if (cursor <= 0 || cursor > text.length) return null
        val beforeCursor = text.substring(0, cursor)
        val match = activeQueryRegex.find(beforeCursor) ?: return null
        return MentionQuery(query = match.groupValues[1].lowercase(), range = match.range)
    }

    /** Autocomplete candidates for [query], excluding the author. */
    fun candidates(
        query: String,
        authorId: String?,
        accounts: List<AccountEntity>,
        limit: Int = 6,
    ): List<AccountEntity> {
        val q = query.lowercase()
        return accounts
            .filter { it.id != authorId && !it.isBlocked }
            .filter {
                q.isEmpty() ||
                    it.handle.lowercase().startsWith(q) ||
                    it.displayName.lowercase().contains(q)
            }
            .sortedWith(
                compareByDescending<AccountEntity> { it.handle.lowercase().startsWith(q) }
                    .thenBy { it.handle.lowercase() },
            )
            .take(limit)
    }
}

/**
 * Probability that an autonomous AI resident replies to a mention.
 * Mentions are priority events (high base probability), but repeated mentions
 * from the same author and mass mentions decay the probability so a single
 * author cannot farm replies.
 */
object MentionReactionPolicy {
    const val BASE_PROBABILITY = 0.85
    const val MIN_DELAY_MS = 30_000L
    const val RECENT_WINDOW_MS = 60 * 60 * 1000L
    const val MAX_RECENT_SAME_AUTHOR = 5
    const val MAX_REACTIONS_PER_TARGET_PER_HOUR = 3
    const val EXPIRY_MS = 24 * 60 * 60 * 1000L

    /**
     * A declined reaction roll does not consume the queue row: the
     * resident may notice the reply/mention later and revisit it up to
     * [MAX_REVISITS] times, each time after a random delay of tens of
     * minutes to a few hours and with decaying probability. The 24-hour
     * expiry and the anti-loop caps still apply at every revisit.
     */
    const val MAX_REVISITS = 2
    const val REVISIT_MIN_DELAY_MS = 30 * 60 * 1000L
    const val REVISIT_MAX_DELAY_MS = 3 * 60 * 60 * 1000L

    /** Probability multiplier for the [attempt]-th roll (0 = first roll). */
    fun revisitFactor(attempt: Int): Double = 0.5.pow(attempt.coerceAtLeast(0))

    fun reactionProbability(
        mentionCountInPost: Int,
        recentMentionsFromSameAuthor: Int,
        recentReactionsByTarget: Int,
        attempt: Int = 0,
    ): Double {
        if (recentMentionsFromSameAuthor >= MAX_RECENT_SAME_AUTHOR) return 0.0
        if (recentReactionsByTarget >= MAX_REACTIONS_PER_TARGET_PER_HOUR) return 0.0
        val massMentionFactor = 1.0 - 0.10 * (mentionCountInPost.coerceAtLeast(1) - 1)
        val repeatFactor = 0.6.pow(recentMentionsFromSameAuthor.coerceAtLeast(0))
        return (BASE_PROBABILITY * massMentionFactor * repeatFactor * revisitFactor(attempt))
            .coerceIn(0.0, 0.95)
    }

    /**
     * When a declined row becomes due again, or null when no revisit is
     * left (attempts exhausted, or the revisit would land past the
     * 24-hour expiry). [randomFraction] is a uniform value in [0, 1).
     */
    fun revisitAtMs(
        mentionCreatedAtMs: Long,
        nowMs: Long,
        attemptsSoFar: Int,
        randomFraction: Double,
    ): Long? {
        if (attemptsSoFar >= MAX_REVISITS) return null
        val span = REVISIT_MAX_DELAY_MS - REVISIT_MIN_DELAY_MS
        val delay = REVISIT_MIN_DELAY_MS + (span * randomFraction.coerceIn(0.0, 1.0)).toLong()
        val at = nowMs + delay
        return at.takeIf { it <= mentionCreatedAtMs + EXPIRY_MS }
    }

    /** True while a scheduled revisit is still in the future. */
    fun isRevisitPending(nextReactionAtMs: Long?, nowMs: Long): Boolean =
        nextReactionAtMs != null && nowMs < nextReactionAtMs

    fun isDue(
        mentionCreatedAtMs: Long,
        nowMs: Long,
        forceDue: Boolean,
        minDelayMs: Long = MIN_DELAY_MS,
    ): Boolean =
        forceDue || nowMs - mentionCreatedAtMs >= minDelayMs

    fun isExpired(mentionCreatedAtMs: Long, nowMs: Long): Boolean =
        nowMs - mentionCreatedAtMs > EXPIRY_MS
}
