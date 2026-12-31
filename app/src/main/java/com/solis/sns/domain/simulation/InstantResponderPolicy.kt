package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.AccountEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.ceil

/**
 * Rare "instant responder" resident trait.
 *
 * The trait and the resident's active hours are decided once, when the
 * persona is generated, and stored in `personaJson` / `activeHoursJson`.
 * They are not re-rolled per reaction: an instant responder is simply a
 * resident who is often online during their fixed active hours and tends
 * to reply to the owner within roughly ten seconds. Outside those hours
 * they never instant-respond (the normal delayed paths still apply).
 *
 * Scarcity is enforced twice: a low spawn probability at generation time
 * and a population-scaled hard cap, so a timeline never fills up with
 * instant responders. At most [MAX_SIMULTANEOUS] of them reacts to a
 * single owner post, with a per-account cooldown, and every reaction
 * still goes through the normal budget / safety generation pipeline.
 */
object InstantResponderPolicy {
    /** Probability that a newly generated resident gets the trait. */
    const val SPAWN_PROBABILITY = 0.06

    /** Absolute ceiling on instant responders, however large the population. */
    const val MAX_INSTANT_RESPONDERS = 3

    /** At most this many instant responders react to one owner post. */
    const val MAX_SIMULTANEOUS = 1

    /** Chance the selected instant responder actually replies to an owner post. */
    const val OWNER_POST_REACTION_PROBABILITY = 0.70

    /** Scheduling delay before generation starts; generation adds its own latency. */
    const val MIN_DELAY_MS = 6_000L
    const val MAX_DELAY_MS = 10_000L

    /** Minimum gap between two instant reactions by the same resident. */
    const val COOLDOWN_MS = 15 * 60 * 1000L

    private val json = Json { ignoreUnknownKeys = true }

    /** Population-scaled cap: roughly a tenth of residents, at least one, at most [MAX_INSTANT_RESPONDERS]. */
    fun capForPopulation(currentPopulation: Int): Int =
        ceil((currentPopulation + 1) * 0.10).toInt()
            .coerceIn(1, MAX_INSTANT_RESPONDERS)

    fun shouldSpawn(
        randomValue: Double,
        currentPopulation: Int,
        existingInstantResponders: Int,
    ): Boolean {
        if (existingInstantResponders >= capForPopulation(currentPopulation)) return false
        return randomValue < SPAWN_PROBABILITY
    }

    fun isInstantResponder(account: AccountEntity): Boolean {
        if (account.isHumanOwner || account.isExternalAgent) return false
        val persona = runCatching { json.parseToJsonElement(account.personaJson) }.getOrNull()
            as? JsonObject ?: return false
        return persona["instantResponder"]?.jsonPrimitive?.booleanOrNull == true
    }

    /** Fixed per-account delay in [MIN_DELAY_MS]..[MAX_DELAY_MS], stable across restarts. */
    fun delayMsFor(accountId: String): Long {
        val span = (MAX_DELAY_MS - MIN_DELAY_MS).toInt()
        return MIN_DELAY_MS + Math.floorMod(accountId.hashCode(), span + 1)
    }

    /**
     * True when [hour] is inside the resident's fixed active hours.
     * An empty or unreadable list means "not active" for instant purposes,
     * so a broken persona never turns into a 24-hour instant responder.
     */
    fun isActiveAtHour(account: AccountEntity, hour: Int): Boolean {
        val hours = runCatching {
            json.decodeFromString<List<Int>>(account.activeHoursJson)
        }.getOrNull() ?: return false
        return hour in hours
    }

    /**
     * Picks at most [MAX_SIMULTANEOUS] instant responders eligible right now:
     * trait holders who are inside their active hours, not muted/blocked,
     * not excluded (e.g. already handling a mention on the same post), and
     * past their cooldown. Least-recently-reacted first, so the same
     * resident does not monopolize every owner post.
     */
    fun selectResponders(
        accounts: List<AccountEntity>,
        hour: Int,
        nowMs: Long,
        lastReactionAtByAccount: Map<String, Long> = emptyMap(),
        excludeAccountIds: Set<String> = emptySet(),
    ): List<AccountEntity> =
        accounts
            .filter { account ->
                account.id !in excludeAccountIds &&
                    !account.isMuted && !account.isBlocked &&
                    isInstantResponder(account) &&
                    isActiveAtHour(account, hour) &&
                    (lastReactionAtByAccount[account.id]?.let { nowMs - it >= COOLDOWN_MS } ?: true)
            }
            .sortedWith(
                compareBy<AccountEntity> { lastReactionAtByAccount[it.id] ?: Long.MIN_VALUE }
                    .thenBy { delayMsFor(it.id) },
            )
            .take(MAX_SIMULTANEOUS)
}
