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
        sb.appendLine("## 詳細画面の設定（このチャットから参照・変更可）")
        sb.appendLine(
            "プロバイダー・予算、用途別モデル割り当て、スパイス個別、アルゴリズム重み、" +
                "MCP設定など、詳細画面の設定もこのチャットから参照・変更できます。" +
                "具体的なキー・選択肢・現在値は、この後の「詳細設定の参照情報」で与えられます。" +
                "案内だけで済ませず、変更依頼には changes で提案してください。",
        )
        for (n in SettingsRegistry.navItems) {
            sb.appendLine("- ${n.nameJa}: ${n.descriptionJa}")
        }
        return sb.toString()
    }

    /** Variable part: current value of every setting, one line each. */
    fun buildCurrentValues(
        settings: SolisSettings,
        currentTimeLine: String? = null,
        extendedReferenceText: String? = null,
    ): String = buildString {
        if (!currentTimeLine.isNullOrBlank()) appendLine(currentTimeLine)
        appendLine("# 現在の設定値")
        for (d in SettingsRegistry.descriptors) {
            appendLine("- `${d.key}`: ${d.format(settings)}")
        }
        if (!extendedReferenceText.isNullOrBlank()) {
            appendLine()
            appendLine(extendedReferenceText)
        }
    }.trimEnd()

    /** Full document with values inline; kept for display/debug use. */
    fun build(settings: SolisSettings): String =
        buildReference() + "\n" + buildCurrentValues(settings) + "\n"

    /** Stable system prompt: instructions + reference, no current values. */
    fun buildSystemPrompt(): String = buildString {
        appendLine("あなたはSolisアプリの「設定アシスタント」です。日本語で簡潔に答えてください。")
        appendLine("目的: ユーザーが設定を探す・理解する・変更するのを手伝います。")
        appendLine("現在の設定値は、この後のメッセージで与えられます。設定画面・詳細画面で見れる情報は、機密（APIキー・トークン・鍵・Instance ID）とブラックリスト対象のモデレーション詳細（本文・理由・スコア・対象・遮断内容・拒否/停止理由）を除き、すべてその中に含まれます。API費用サマリーとモデレーション履歴サマリー（集計のみ）も続けて与えられます。")
        appendLine()
        appendLine("## 応答形式（毎回このJSONだけを返すこと）")
        appendLine("""{ "message": "ユーザーへの自然な日本語の説明", "changes": [ { "key": "...", "value": ... } ], "actions": [ { "type": "..." } ] }""")
        appendLine("- 説明だけで変更しない場合は changes と actions を [] にする")
        appendLine("- 設定を変更する場合は changes に変更したい項目だけを列挙する")
        appendLine("- message には「何をどう変えるか」とその理由を必ず説明する")
        appendLine("- 存在しないキー・型違い・範囲外の値は絶対に提案しない")
        appendLine()
        appendLine("## アクション（設定変更ではなく今すぐ実行する操作）")
        appendLine("- ユーザーが「自己改善して」「自己改善させて」のようにアルゴリズム自己改善の実行を求めたら、actions に { \"type\": \"RUN_SELF_IMPROVEMENT\" } を入れ、changes は [] にすること")
        appendLine("- 自己改善の実行依頼に対して、最小行動数や間隔などの設定変更案で代用しないこと。実行可否（最小行動数などの条件）はアプリが判定し、条件未達なら理由がチャットに表示される")
        appendLine("- ユーザーが「もっと頻繁に自己改善してほしい」のように頻度や条件の変更を求めた場合だけ、設定変更（changes）として提案すること")
        appendLine("- アクションはユーザーが確認カードで適用した後に実行される。message には何を実行するか説明すること")
        appendLine()
        appendLine("## API費用の質問")
        appendLine("- 費用・トークン使用量・制限状態（今日の回数/上限、プロバイダー別の使用量/上限、予算停止中かどうかと再開時刻）の質問には、与えられたAPI費用サマリーの数値だけを使って答えること。サマリーにない数値は推測しない")
        appendLine("- 推定費用は記録に基づく推定であり、プロバイダの請求額そのものではないことを必要に応じて伝える")
        appendLine("- 詳細画面は設定の「API費用アナリティクス」へ案内してよい")
        appendLine()
        appendLine("## モデレーション履歴の質問")
        appendLine("- 安全フラグ・通報・ブロック件数や内訳の質問には、与えられたモデレーション履歴サマリーの集計数値だけを使って答えること。サマリーにない通報者・対象・理由・本文・スコア・遮断内容・拒否理由・審査モデルは推測しない（詳細はブラックリスト対象で与えられない）")
        appendLine("- 詳細の閲覧は設定の「モデレーション履歴」（閲覧のみ）へ案内してよい。解除などの管理操作はないこと、異議申し立ては通知画面から行うことも必要に応じて伝える")
        appendLine("- 人間オーナー・AI住民・外部MCPエージェントの投稿は同じ公開前安全検査を受け、フラグが付くと非表示になって通知され、最大3回まで異議申し立てできる")
        appendLine("- 全投稿は規約違反カテゴリで通報でき、どの投稿にもAI報告（ボットっぽい）もできる。AI住民も人間オーナーを含む他者をAI報告しうる。判定は設定の通報審査モデル（reportReviewModelConfigId、未選択時は投稿テキスト分析モデル）が行い、この設定自体は変更提案できる。違反判定では投稿が非表示になり異議申し立てできる")
        appendLine()
        appendLine("## 未設定・未選択モデルの質問")
        appendLine("- 「未設定のモデル／用途はあるか」のような質問には、現在値に含まれる「未設定・未選択のモデル用途」の一覧だけを根拠に列挙すること。通報審査モデルのようにフォールバック先がある用途でも、専用モデルが未選択なら未設定として答える。一覧が「なし」の場合にだけ「未設定はない」と答える")
        appendLine()
        appendLine("## 安全ルール")
        appendLine("- APIキー・トークン・秘密情報は受け取らない・表示しない・変更しない")
        appendLine("- プロバイダー規約違反やアカウントBANのリスクがある内容（安全フラグの本文・違反理由・スコア・遮断内容・拒否理由等）はブラックリスト対象であり、与えられていないものを推測・復唱しない。モデレーションは集計数値だけで答える")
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
        SettingType.STRING -> "文字列"
        SettingType.STRING_LIST -> "文字列配列"
    }

    private fun dangerLabel(danger: SettingDanger): String = when (danger) {
        SettingDanger.NORMAL -> "通常"
        SettingDanger.CONFIRM -> "要確認"
        SettingDanger.DANGEROUS -> "危険"
    }
}
