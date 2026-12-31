package com.solis.sns.domain.settings

import com.solis.sns.data.local.prefs.SolisSettings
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
    ): List<ValidatedChange> {
        val byKey = descriptors.associateBy { it.key }
        return proposals.map { proposal ->
            val descriptor = byKey[proposal.key]
            if (descriptor == null) {
                ValidatedChange.Rejected(proposal.key.ifBlank { "(不明)" }, "設定キー「${proposal.key}」が見つかりません")
            } else {
                validate(proposal, descriptor, current)
            }
        }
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

        val value: SettingValue = when (descriptor.type) {
            SettingType.BOOLEAN -> parseBoolean(element)
                ?: return ValidatedChange.Rejected(key, "true/false を指定してください")
            SettingType.INT -> parseInteger(element)
                ?: return ValidatedChange.Rejected(key, "整数値を指定してください")
            SettingType.DOUBLE -> parseDouble(element)
                ?: return ValidatedChange.Rejected(key, "数値を指定してください")
            SettingType.ENUM -> parseString(element)
                ?: return ValidatedChange.Rejected(key, "文字列を指定してください")
        }

        return validateValue(descriptor, key, value, current)
    }

    private fun validateValue(
        descriptor: SettingDescriptor,
        key: String,
        value: SettingValue,
        current: SolisSettings,
    ): ValidatedChange {
        return when (value) {
        is SettingValue.Bool -> ValidatedChange.Proposed(descriptor, descriptor.read(current), value)

        is SettingValue.IntVal -> {
            val range = descriptor.intRange
                ?: return ValidatedChange.Rejected(key, "この設定に範囲が定義されていません")
            if (value.value !in range) {
                return ValidatedChange.Rejected(
                    key,
                    "値 ${value.value} は許可範囲 ${range.first}〜${range.last} の外です",
                )
            }
            ValidatedChange.Proposed(descriptor, descriptor.read(current), value)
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
            ValidatedChange.Proposed(descriptor, descriptor.read(current), value)
        }

        is SettingValue.EnumVal -> {
            if (descriptor.options.none { it.value == value.value }) {
                return ValidatedChange.Rejected(
                    key,
                    "選択肢「${value.value}」は無効です（${descriptor.options.joinToString { it.value }}）",
                )
            }
            ValidatedChange.Proposed(descriptor, descriptor.read(current), value)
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
}
