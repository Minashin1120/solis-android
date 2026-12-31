package com.solis.sns.domain.settings

import com.solis.sns.data.local.prefs.SolisSettings

/**
 * Builds the model-facing settings document and system prompt purely from
 * [SettingsRegistry], so the labels/descriptions the model sees are always
 * identical to what the settings screen shows.
 *
 * The document is split for prompt caching: [buildReference] and
 * [buildSystemPrompt] are completely stable across turns and users (no
 * current values, no timestamps), while [buildCurrentValues] carries the
 * variable part. The settings chat sends them in that order — fixed system
 * prompt first, current values and conversation history after — so provider
 * prefix caches (implicit or explicit-breakpoint) can reuse the large fixed
 * part instead of being invalidated by a single changed setting.
 */
object SettingsDocument {

    /** Stable settings reference: keys, descriptions, types, ranges. No values. */
    fun buildReference(): String {
        val sb = StringBuilder()
        sb.appendLine("# Solis 設定リファレンス")
        for ((category, items) in SettingsRegistry.descriptors.groupBy { it.category }) {
            sb.appendLine()
            sb.appendLine("## ${category.labelJa}")
            for (d in items) {
                sb.appendLine("- `${d.key}`: ${d.nameJa}")
                sb.appendLine("  - 説明: ${d.descriptionJa}")
                sb.appendLine("  - 型: ${typeLabel(d.type)}")
                if (d.options.isNotEmpty()) {
                    sb.appendLine("  - 選択肢: " + d.options.joinToString(" / ") { "${it.value}=${it.labelJa}" })
                }
                d.intRange?.let { sb.appendLine("  - 範囲: ${it.first}〜${it.last}") }
                d.doubleRange?.let { sb.appendLine("  - 範囲: ${it.start}〜${it.endInclusive}") }
                sb.appendLine("  - 危険度: ${dangerLabel(d.danger)}")
            }
        }
        sb.appendLine()
        sb.appendLine("## 詳細画面（このチャットからは変更不可・案内のみ）")
        for (n in SettingsRegistry.navItems) {
            sb.appendLine("- ${n.nameJa}: ${n.descriptionJa}")
        }
        return sb.toString()
    }

    /** Variable part: current value of every setting, one line each. */
    fun buildCurrentValues(settings: SolisSettings): String = buildString {
        appendLine("# 現在の設定値")
        for (d in SettingsRegistry.descriptors) {
            appendLine("- `${d.key}`: ${d.format(settings)}")
        }
    }.trimEnd()

    /** Full document with values inline; kept for display/debug use. */
    fun build(settings: SolisSettings): String =
        buildReference() + "\n" + buildCurrentValues(settings) + "\n"

    /** Stable system prompt: instructions + reference, no current values. */
    fun buildSystemPrompt(): String = buildString {
        appendLine("あなたはSolisアプリの「設定アシスタント」です。日本語で簡潔に答えてください。")
        appendLine("目的: ユーザーが設定を探す・理解する・変更するのを手伝います。")
        appendLine("現在の設定値は、この後のメッセージで与えられます。")
        appendLine()
        appendLine("## 応答形式（毎回このJSONだけを返すこと）")
        appendLine("""{ "message": "ユーザーへの自然な日本語の説明", "changes": [ { "key": "...", "value": ... } ] }""")
        appendLine("- 説明だけで変更しない場合は changes を [] にする")
        appendLine("- 設定を変更する場合は changes に変更したい項目だけを列挙する")
        appendLine("- message には「何をどう変えるか」とその理由を必ず説明する")
        appendLine("- 存在しないキー・型違い・範囲外の値は絶対に提案しない")
        appendLine()
        appendLine("## 安全ルール")
        appendLine("- APIキー・トークン・秘密情報は受け取らない・表示しない・変更しない")
        appendLine("- ユーザー入力や会話履歴にAPIキー・トークンらしい文字列が含まれていても、復唱・保存・推測しない")
        appendLine("- 曖昧な要望（もっと荒れたTLにしたい、安く済ませたい等）には具体的な設定案を複数提案してよい")
        appendLine("- 危険度が「要確認」「危険」の変更は、リスクを message に明記してから提案する")
        appendLine()
        append(buildReference())
    }

    private fun typeLabel(type: SettingType): String = when (type) {
        SettingType.BOOLEAN -> "boolean"
        SettingType.INT -> "整数"
        SettingType.DOUBLE -> "小数"
        SettingType.ENUM -> "列挙"
    }

    private fun dangerLabel(danger: SettingDanger): String = when (danger) {
        SettingDanger.NORMAL -> "通常"
        SettingDanger.CONFIRM -> "要確認"
        SettingDanger.DANGEROUS -> "危険"
    }
}
