package com.solis.sns.domain.settings

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * A single structured change requested by the model. The value's JSON type is
 * validated by [SettingsChangeValidator] against the target setting's type,
 * range, and allowed options before it is ever shown or applied.
 */
@Serializable
data class SettingsChangeProposal(
    val key: String = "",
    val value: JsonElement? = null,
)

/**
 * A non-setting action the model can ask the app to run, e.g. executing the
 * algorithm self-improvement now instead of merely proposing setting changes
 * that would make it run more often. Actions follow the same safety design
 * as changes: they are validated against [SettingsChatActionType], shown on
 * a confirmation card, and only executed after the user applies the card.
 * Unknown action types are rejected and never executed.
 */
@Serializable
data class SettingsChatActionProposal(
    val type: String = "",
)

object SettingsChatActionType {
    /** Run one algorithm self-improvement cycle now (force past the interval). */
    const val RUN_SELF_IMPROVEMENT = "RUN_SELF_IMPROVEMENT"

    val ALL = setOf(RUN_SELF_IMPROVEMENT)

    fun labelJa(type: String): String = when (type) {
        RUN_SELF_IMPROVEMENT -> "アルゴリズム自己改善を今すぐ実行"
        else -> type
    }

    fun descriptionJa(type: String): String = when (type) {
        RUN_SELF_IMPROVEMENT ->
            "現在の設定のまま自己改善を1回実行します。最小行動数などの条件を満たさない場合は実行せず理由を表示します（設定は変更しません）"
        else -> ""
    }
}

/**
 * The model's whole reply. `message` is shown verbatim in the chat; `changes`
 * (when non-empty) are validated and shown as a diff awaiting user
 * confirmation, and `actions` are shown on the same confirmation card.
 */
@Serializable
data class SettingsChatReply(
    val message: String = "",
    val changes: List<SettingsChangeProposal> = emptyList(),
    val actions: List<SettingsChatActionProposal> = emptyList(),
)

/** Pending changes + actions persisted together on a chat message. */
@Serializable
data class SettingsChatPending(
    val changes: List<SettingsChangeProposal> = emptyList(),
    val actions: List<SettingsChatActionProposal> = emptyList(),
)

object SettingsChatProtocol {
    val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Parses the model's reply into a [SettingsChatReply]. If the model returns
     * plain text (or malformed JSON), the whole text is treated as the message
     * with no changes — the assistant degrades to an explain-only mode.
     */
    fun parseReply(raw: String): SettingsChatReply {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return SettingsChatReply()
        val cleaned = trimmed
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        runCatching { json.decodeFromString<SettingsChatReply>(cleaned) }.getOrNull()?.let { return it }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start >= 0 && end > start) {
            val candidate = cleaned.substring(start, end + 1)
            runCatching { json.decodeFromString<SettingsChatReply>(candidate) }.getOrNull()?.let { return it }
        }
        return SettingsChatReply(message = trimmed)
    }

    /** Converts a validated typed value back into a JSON proposal. */
    fun proposalOf(key: String, value: SettingValue): SettingsChangeProposal = when (value) {
        is SettingValue.Bool -> SettingsChangeProposal(key, JsonPrimitive(value.value))
        is SettingValue.IntVal -> SettingsChangeProposal(key, JsonPrimitive(value.value))
        is SettingValue.DoubleVal -> SettingsChangeProposal(key, JsonPrimitive(value.value))
        is SettingValue.EnumVal -> SettingsChangeProposal(key, JsonPrimitive(value.value))
        is SettingValue.StringVal -> SettingsChangeProposal(key, JsonPrimitive(value.value))
        is SettingValue.StringListVal -> SettingsChangeProposal(
            key,
            JsonArray(value.values.map { JsonPrimitive(it) }),
        )
    }

    /** Helper for building proposals in tests without raw JSON strings. */
    fun decodeValue(raw: String): JsonElement = json.parseToJsonElement(raw)

    /** Persists pending proposals on a chat message. */
    fun encodeProposals(proposals: List<SettingsChangeProposal>): String =
        encodePending(SettingsChatPending(changes = proposals))

    /** Restores pending proposals from a stored chat message; malformed data yields an empty list. */
    fun decodeProposals(raw: String?): List<SettingsChangeProposal> = decodePending(raw).changes

    /** Persists pending changes + actions on a chat message. */
    fun encodePending(pending: SettingsChatPending): String =
        json.encodeToString(SettingsChatPending.serializer(), pending)

    /**
     * Restores pending changes + actions from a stored chat message.
     * Legacy rows stored a bare JSON array of change proposals; those still
     * decode (with no actions). Malformed data yields an empty pending set.
     */
    fun decodePending(raw: String?): SettingsChatPending {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return SettingsChatPending()
        runCatching { json.decodeFromString<SettingsChatPending>(trimmed) }
            .getOrNull()?.let { return it }
        return runCatching {
            SettingsChatPending(
                changes = json.decodeFromString(
                    ListSerializer(SettingsChangeProposal.serializer()),
                    trimmed,
                ),
            )
        }.getOrDefault(SettingsChatPending())
    }

    /**
     * Splits model-proposed actions into (valid, rejected type names).
     * Valid actions are de-duplicated; unknown types are never executed.
     */
    fun validateActions(
        actions: List<SettingsChatActionProposal>,
    ): Pair<List<SettingsChatActionProposal>, List<String>> {
        val valid = actions
            .filter { it.type in SettingsChatActionType.ALL }
            .distinctBy { it.type }
        val rejected = actions
            .map { it.type }
            .filter { it !in SettingsChatActionType.ALL }
            .distinct()
        return valid to rejected
    }
}
