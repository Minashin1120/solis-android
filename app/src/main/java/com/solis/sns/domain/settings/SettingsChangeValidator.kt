package com.solis.sns.domain.settings

import com.solis.sns.data.local.prefs.SolisSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** Result of validating one proposed change. */
sealed class ValidatedChange {
    /** A well-formed change, ready to be shown as a diff and applied. */
    data class Proposed(
        val descriptor: SettingDescriptor,
        val currentValue: SettingValue,
        val newValue: SettingValue,
        /** Non-null for dynamic (database-backed) settings. */
        val extendedApply: ExtendedApply? = null,
    ) : ValidatedChange() {
        val danger: SettingDanger get() = descriptor.danger
        val requiresExplicitConfirmation: Boolean get() = danger != SettingDanger.NORMAL
    }

    /** A change that failed type/range/option validation. */
    data class Rejected(val key: String, val reason: String) : ValidatedChange()
}

/**
 * Validates model-proposed setting changes before anything is shown or applied.
 * Never mutates state; the caller decides whether to apply [ValidatedChange.Proposed].
 */
object SettingsChangeValidator {

    /** True when any well-formed change touches a CONFIRM / DANGEROUS setting. */
    fun requiresConfirmation(changes: List<ValidatedChange.Proposed>): Boolean =
        changes.any { it.requiresExplicitConfirmation }

    /** Applies already-validated changes sequentially to a settings snapshot. */
    fun applyAll(
        current: SolisSettings,
        changes: List<ValidatedChange.Proposed>,
    ): SolisSettings = changes.fold(current) { settings, change ->
        change.descriptor.apply(settings, change.newValue)
    }

    fun validateAll(
        proposals: List<SettingsChangeProposal>,
        descriptors: List<SettingDescriptor>,
        current: SolisSettings,
        extended: List<ExtendedSettingDescriptor> = emptyList(),
    ): List<ValidatedChange> {
        val byKey = descriptors.associateBy { it.key }
        val extendedByKey = extended.associateBy { it.descriptor.key }
        return proposals.map { proposal ->
            val extendedDescriptor = extendedByKey[proposal.key]
            val descriptor = byKey[proposal.key]
            when {
                extendedDescriptor != null -> validateExtended(proposal, extendedDescriptor)
                descriptor != null -> validate(proposal, descriptor, current)
                else -> ValidatedChange.Rejected(
                    proposal.key.ifBlank { "(不明)" },
                    "設定キー「${proposal.key}」が見つかりません",
                )
            }
        }
    }

    /** Validates one dynamic (database-backed) setting change. */
    fun validateExtended(
        proposal: SettingsChangeProposal,
        extended: ExtendedSettingDescriptor,
    ): ValidatedChange {
        val descriptor = extended.descriptor
        val element = proposal.value
        if (element == null || element is JsonNull) {
            return ValidatedChange.Rejected(descriptor.key, "値が指定されていません")
        }
        val value = parseValue(descriptor, element)
            ?: return ValidatedChange.Rejected(descriptor.key, typeErrorMessage(descriptor.type))
        if (extended.requireTrue && value != SettingValue.Bool(true)) {
            return ValidatedChange.Rejected(descriptor.key, "実行する場合は true を指定してください")
        }
        val checked = validateValue(descriptor, descriptor.key, value, extended.currentValue)
        return if (checked is ValidatedChange.Proposed) {
            checked.copy(extendedApply = extended.apply)
        } else {
            checked
        }
    }

    private fun typeErrorMessage(type: SettingType): String = when (type) {
        SettingType.BOOLEAN -> "true/false を指定してください"
        SettingType.INT -> "整数値を指定してください"
        SettingType.DOUBLE -> "数値を指定してください"
        SettingType.ENUM, SettingType.STRING -> "文字列を指定してください"
        SettingType.STRING_LIST -> "文字列の配列を指定してください"
    }

    private fun parseValue(descriptor: SettingDescriptor, element: JsonElement): SettingValue? =
        when (descriptor.type) {
            SettingType.BOOLEAN -> parseBoolean(element)
            SettingType.INT -> parseInteger(element)
            SettingType.DOUBLE -> parseDouble(element)
            SettingType.ENUM -> parseString(element)
            SettingType.STRING -> parsePlainString(element)
            SettingType.STRING_LIST -> parseStringList(element)
        }

    fun validate(
        proposal: SettingsChangeProposal,
        descriptor: SettingDescriptor,
        current: SolisSettings,
    ): ValidatedChange {
        val key = proposal.key.ifBlank { descriptor.key }
        val element = proposal.value
        if (element == null || element is JsonNull) {
            return ValidatedChange.Rejected(key, "値が指定されていません")
        }

        val value = parseValue(descriptor, element)
            ?: return ValidatedChange.Rejected(key, typeErrorMessage(descriptor.type))

        return validateValue(descriptor, key, value, descriptor.read(current))
    }

    private fun validateValue(
        descriptor: SettingDescriptor,
        key: String,
        value: SettingValue,
        currentValue: SettingValue,
    ): ValidatedChange {
        descriptor.valueError?.invoke(value)?.let { reason ->
            return ValidatedChange.Rejected(key, reason)
        }
        return when (value) {
        is SettingValue.Bool -> ValidatedChange.Proposed(descriptor, currentValue, value)

        is SettingValue.IntVal -> {
            val range = descriptor.intRange
                ?: return ValidatedChange.Rejected(key, "この設定に範囲が定義されていません")
            if (value.value !in range) {
                return ValidatedChange.Rejected(
                    key,
                    "値 ${value.value} は許可範囲 ${range.first}〜${range.last} の外です",
                )
            }
            ValidatedChange.Proposed(descriptor, currentValue, value)
        }

        is SettingValue.DoubleVal -> {
            val range = descriptor.doubleRange
                ?: return ValidatedChange.Rejected(key, "この設定に範囲が定義されていません")
            if (value.value !in range) {
                return ValidatedChange.Rejected(
                    key,
                    "値 ${value.value} は許可範囲 ${range.start}〜${range.endInclusive} の外です",
                )
            }
            ValidatedChange.Proposed(descriptor, currentValue, value)
        }

        is SettingValue.EnumVal -> {
            if (descriptor.options.none { it.value == value.value }) {
                return ValidatedChange.Rejected(
                    key,
                    "選択肢「${value.value}」は無効です（${descriptor.options.joinToString { it.value }}）",
                )
            }
            ValidatedChange.Proposed(descriptor, currentValue, value)
        }

        is SettingValue.StringVal -> {
            val trimmed = value.value.trim()
            if (trimmed.isEmpty() || trimmed.length > 512) {
                return ValidatedChange.Rejected(key, "1〜512文字の文字列を指定してください")
            }
            ValidatedChange.Proposed(descriptor, currentValue, SettingValue.StringVal(trimmed))
        }

        is SettingValue.StringListVal -> {
            val allowed = descriptor.options.map { it.value }.toSet()
            val invalid = value.values.filter { it !in allowed }
            if (invalid.isNotEmpty()) {
                return ValidatedChange.Rejected(
                    key,
                    "この用途に選択できないモデルが含まれています: ${invalid.joinToString()}",
                )
            }
            ValidatedChange.Proposed(
                descriptor,
                currentValue,
                SettingValue.StringListVal(value.values.distinct()),
            )
        }
        }
    }

    private fun parseBoolean(el: JsonElement): SettingValue.Bool? {
        val p = el as? JsonPrimitive ?: return null
        p.booleanOrNull?.let { return SettingValue.Bool(it) }
        val s = p.contentOrNull?.lowercase()
        return when (s) {
            "true", "1", "on", "yes" -> SettingValue.Bool(true)
            "false", "0", "off", "no" -> SettingValue.Bool(false)
            else -> null
        }
    }

    private fun parseInteger(el: JsonElement): SettingValue.IntVal? {
        val p = el as? JsonPrimitive ?: return null
        p.intOrNull?.let { return SettingValue.IntVal(it) }
        // Accept integral doubles like 75.0
        val d = p.doubleOrNull ?: return null
        return if (d == d.toInt().toDouble()) SettingValue.IntVal(d.toInt()) else null
    }

    private fun parseDouble(el: JsonElement): SettingValue.DoubleVal? {
        val p = el as? JsonPrimitive ?: return null
        p.doubleOrNull?.let { return SettingValue.DoubleVal(it) }
        p.intOrNull?.let { return SettingValue.DoubleVal(it.toDouble()) }
        return null
    }

    private fun parseString(el: JsonElement): SettingValue.EnumVal? {
        val p = el as? JsonPrimitive ?: return null
        val s = p.contentOrNull ?: return null
        return SettingValue.EnumVal(s)
    }

    private fun parsePlainString(el: JsonElement): SettingValue.StringVal? {
        val p = el as? JsonPrimitive ?: return null
        if (!p.isString) return null
        val s = p.contentOrNull ?: return null
        return SettingValue.StringVal(s)
    }

    private fun parseStringList(el: JsonElement): SettingValue.StringListVal? {
        val array = el as? JsonArray ?: return null
        val values = array.map { item ->
            val p = item as? JsonPrimitive ?: return null
            if (!p.isString) return null
            p.contentOrNull ?: return null
        }
        return SettingValue.StringListVal(values)
    }
}
