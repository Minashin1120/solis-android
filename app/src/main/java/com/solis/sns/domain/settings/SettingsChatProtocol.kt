package com.solis.sns.domain.settings

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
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
 * The model's whole reply. `message` is shown verbatim in the chat; `changes`
 * (when non-empty) are validated and shown as a diff awaiting user confirmation.
 */
@Serializable
data class SettingsChatReply(
    val message: String = "",
    val changes: List<SettingsChangeProposal> = emptyList(),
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
    }

    /** Helper for building proposals in tests without raw JSON strings. */
    fun decodeValue(raw: String): JsonElement = json.parseToJsonElement(raw)

    /** Persists pending proposals on a chat message. */
    fun encodeProposals(proposals: List<SettingsChangeProposal>): String =
        json.encodeToString(ListSerializer(SettingsChangeProposal.serializer()), proposals)

    /** Restores pending proposals from a stored chat message; malformed data yields an empty list. */
    fun decodeProposals(raw: String?): List<SettingsChangeProposal> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(SettingsChangeProposal.serializer()), trimmed)
        }.getOrDefault(emptyList())
    }
}
