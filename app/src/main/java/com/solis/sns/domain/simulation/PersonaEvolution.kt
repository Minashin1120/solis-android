package com.solis.sns.domain.simulation

import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.domain.algorithm.FeedTuningMode
import com.solis.sns.domain.algorithm.FeedTuningState
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.random.Random

/** One interest entry in a resident persona, with how fresh it is. */
@Serializable
data class PersonaInterestNote(
    val topic: String,
    /** "like" or "dislike". */
    val kind: String = "like",
    /** "new" (recently picked up), "old" (long-standing), "fading" (losing interest). */
    val freshness: String = "new",
    /** Concrete persona wording, e.g. 最近Xにハマり始めた（新しめの興味）. */
    val note: String = "",
    val updatedAtMs: Long = 0L,
)

/**
 * Resident personas evolve over time instead of staying fixed:
 * - Owner prompt tuning is mixed into personas afterwards as new
 *   interests (boost) or dislikes (suppress), per resident with some
 *   randomness so residents do not homogenize.
 * - Rarely, on its own, a resident picks up a trending topic, loses
 *   interest in an old one, or develops a dislike.
 * Interest notes live in personaJson.interestNotes with explicit
 * freshness wording; interestTopicsJson (browsing interests) is kept
 * in sync: likes in, dislikes/fading out.
 */
class PersonaEvolution(
    private val accountDao: AccountDao,
    private val random: Random = Random.Default,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun notesOf(account: AccountEntity): List<PersonaInterestNote> {
        val root = runCatching { json.parseToJsonElement(account.personaJson).jsonObject }
            .getOrNull() ?: return emptyList()
        val array = root["interestNotes"] as? JsonArray ?: return emptyList()
        return array.mapNotNull {
            runCatching { json.decodeFromString<PersonaInterestNote>(it.toString()) }.getOrNull()
        }
    }

    fun notInterestedIds(account: AccountEntity): Set<String> {
        val root = runCatching { json.parseToJsonElement(account.personaJson).jsonObject }
            .getOrNull() ?: return emptySet()
        val array = root["notInterestedPostIds"] as? JsonArray ?: return emptySet()
        return array.mapNotNull {
            (it as? JsonPrimitive)?.content
        }.toSet()
    }

    /**
     * A resident presses "not interested" on a post: the post sinks in
     * that resident's own feed afterwards, and its topic is written
     * into the persona as a new dislike.
     */
    suspend fun markNotInterested(
        account: AccountEntity,
        postId: String,
        topics: List<String>,
        nowMs: Long,
    ) {
        val ids = (notInterestedIds(account) + postId).toList().takeLast(200)
        var notes = aged(seedNotes(account, nowMs), nowMs)
        val topic = topics.firstOrNull { it.isNotBlank() }
        if (topic != null && notes.none {
                it.topic.equals(topic, ignoreCase = true) && it.kind == "dislike"
            }
        ) {
            notes = notes.filterNot { it.topic.equals(topic, ignoreCase = true) } +
                PersonaInterestNote(
                    topic = topic,
                    kind = "dislike",
                    freshness = "new",
                    note = "最近${topic}が苦手になってきた（新しめの嫌い）",
                    updatedAtMs = nowMs,
                )
        }
        save(account, notes.takeLast(MAX_NOTES), ids)
    }

    private suspend fun save(
        account: AccountEntity,
        notes: List<PersonaInterestNote>,
        notInterestedIds: List<String>? = null,
    ) {
        val root = runCatching { json.parseToJsonElement(account.personaJson).jsonObject }
            .getOrNull() ?: JsonObject(emptyMap())
        val merged = buildJsonObject {
            root.forEach { (k, v) ->
                if (k != "interestNotes" && k != "interests" &&
                    (notInterestedIds == null || k != "notInterestedPostIds")
                ) {
                    put(k, v)
                }
            }
            if (notInterestedIds != null) {
                put(
                    "notInterestedPostIds",
                    JsonArray(notInterestedIds.map { JsonPrimitive(it) }),
                )
            }
            put("interestNotes", json.parseToJsonElement(json.encodeToString(notes)))
            put(
                "interests",
                JsonArray(
                    notes.filter { it.kind == "like" && it.freshness != "fading" }
                        .map { JsonPrimitive(it.topic) },
                ),
            )
        }
        val browsingInterests = notes
            .filter { it.kind == "like" && it.freshness != "fading" }
            .map { it.topic }
            .distinct()
            .take(10)
        // Traits drift gradually with persona evolution / events.
        val evolvedTraits = ResidentTraits.fromAccount(account)?.let {
            ResidentTraits.evolve(it, heat = 0.2, random = random)
        }
        accountDao.upsert(
            account.copy(
                personaJson = if (evolvedTraits != null) {
                    ResidentTraits.mergeIntoPersonaJson(merged.toString(), evolvedTraits)
                } else {
                    merged.toString()
                },
                interestTopicsJson = json.encodeToString(browsingInterests),
            ),
        )
    }

    private fun seedNotes(account: AccountEntity, nowMs: Long): List<PersonaInterestNote> {
        val existing = notesOf(account)
        if (existing.isNotEmpty()) return existing
        val topics = runCatching {
            json.decodeFromString<List<String>>(account.interestTopicsJson)
        }.getOrDefault(emptyList())
        return topics.map {
            PersonaInterestNote(
                topic = it,
                kind = "like",
                freshness = "old",
                note = "前から${it}が好き（古めの興味）",
                updatedAtMs = account.createdAt,
            )
        }
    }

    private fun aged(notes: List<PersonaInterestNote>, nowMs: Long): List<PersonaInterestNote> =
        notes.mapNotNull { note ->
            val ageDays = (nowMs - note.updatedAtMs) / 86_400_000L
            when {
                note.freshness == "fading" && ageDays > 14 -> null
                note.freshness == "new" && ageDays > 30 -> note.copy(
                    freshness = "old",
                    note = if (note.kind == "like") {
                        "前から${note.topic}が好き（古めの興味）"
                    } else {
                        "前から${note.topic}が苦手（古めの嫌い）"
                    },
                )
                else -> note
            }
        }

    /**
     * Mixes an applied owner tuning into resident personas afterwards.
     * Boosted topics become new interests, suppressed topics become
     * dislikes. Each resident is affected with probability scaled by
     * rule strength, so the whole town does not move in lockstep.
     */
    suspend fun applyTuning(
        state: FeedTuningState,
        accounts: List<AccountEntity>,
        nowMs: Long,
    ) {
        val rules = state.activeRules(nowMs)
        if (rules.isEmpty()) return
        val residents = accounts.filter { !it.isHumanOwner && !it.isExternalAgent }
        for (resident in residents) {
            var notes = aged(seedNotes(resident, nowMs), nowMs)
            var changed = false
            for (rule in rules) {
                val topics = (rule.keywords + rule.categories).distinct()
                val probability = 0.35 + 0.55 * rule.strength
                for (topic in topics) {
                    if (random.nextDouble() >= probability) continue
                    val like = rule.mode == FeedTuningMode.BOOST ||
                        rule.mode == FeedTuningMode.ONLY
                    val kind = if (like) "like" else "dislike"
                    val existing = notes.firstOrNull {
                        it.topic.equals(topic, ignoreCase = true)
                    }
                    if (existing != null && existing.kind == kind &&
                        existing.freshness == "new"
                    ) {
                        continue
                    }
                    notes = notes.filterNot { it.topic.equals(topic, ignoreCase = true) } +
                        PersonaInterestNote(
                            topic = topic,
                            kind = kind,
                            freshness = "new",
                            note = if (like) {
                                "最近${topic}にハマり始めた（新しめの興味）"
                            } else {
                                "最近${topic}が苦手になってきた（新しめの嫌い）"
                            },
                            updatedAtMs = nowMs,
                        )
                    changed = true
                }
            }
            if (changed) save(resident, notes.takeLast(MAX_NOTES))
        }
    }

    /**
     * Rare spontaneous evolution for one resident: pick up a trending
     * topic, fade an old interest, or develop a dislike. Called with a
     * low probability per cycle; returns true when the persona changed.
     */
    suspend fun maybeEvolve(
        account: AccountEntity,
        trendTopics: List<String>,
        nowMs: Long,
    ): Boolean {
        if (account.isHumanOwner || account.isExternalAgent) return false
        var notes = aged(seedNotes(account, nowMs), nowMs)
        val roll = random.nextDouble()
        val changed = when {
            roll < 0.45 -> {
                val candidate = trendTopics.firstOrNull { topic ->
                    notes.none { it.topic.equals(topic, ignoreCase = true) }
                } ?: return false
                notes = notes + PersonaInterestNote(
                    topic = candidate,
                    kind = "like",
                    freshness = "new",
                    note = "最近${candidate}にハマり始めた（新しめの興味）",
                    updatedAtMs = nowMs,
                )
                true
            }
            roll < 0.75 -> {
                val oldLikes = notes.filter { it.kind == "like" && it.freshness == "old" }
                if (oldLikes.isEmpty()) return false
                val target = oldLikes[random.nextInt(oldLikes.size)]
                notes = notes.map {
                    if (it.topic == target.topic) {
                        it.copy(
                            freshness = "fading",
                            note = "${it.topic}への興味が薄れてきた（飽き気味）",
                            updatedAtMs = nowMs,
                        )
                    } else {
                        it
                    }
                }
                true
            }
            else -> {
                val candidate = trendTopics.firstOrNull { topic ->
                    notes.none { it.topic.equals(topic, ignoreCase = true) }
                } ?: return false
                notes = notes + PersonaInterestNote(
                    topic = candidate,
                    kind = "dislike",
                    freshness = "new",
                    note = "最近${candidate}が苦手になってきた（新しめの嫌い）",
                    updatedAtMs = nowMs,
                )
                true
            }
        }
        if (changed) save(account, notes.takeLast(MAX_NOTES))
        return changed
    }

    companion object {
        const val MAX_NOTES = 14
        /** Per acting resident per cycle. */
        const val SPONTANEOUS_PROBABILITY = 0.02
    }
}
