package com.solis.sns.domain.settings

import com.solis.sns.data.llm.LlmEffort
import com.solis.sns.data.llm.ProviderPresets
import com.solis.sns.data.local.prefs.ActivityPace
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.data.local.prefs.SearchTopicStrength
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.data.local.prefs.SpiceMode
import com.solis.sns.data.local.prefs.ThemeMode
import com.solis.sns.mcp.McpRelayProtocol

/** Kind of value a setting accepts. */
enum class SettingType { BOOLEAN, INT, DOUBLE, ENUM, STRING, STRING_LIST }

/** How carefully a change must be confirmed before it is applied. */
enum class SettingDanger { NORMAL, CONFIRM, DANGEROUS }

/** Grouping used by the settings screen and the model-facing document. */
enum class SettingCategory(val labelJa: String) {
    SIMULATION("AI稼働・シミュレーション"),
    CONTENT("投稿内容・文体・学習"),
    DISPLAY("表示・通知"),
    BUDGET("予算・API節約"),
    MCP("MCP外部連携"),
    ASSISTANT("設定アシスタント"),
    UPDATE("アプリ更新"),
    PROVIDERS("AIプロバイダー・モデル"),
    ALGORITHM("アルゴリズム"),
    MODERATION("モデレーション"),
    DATA("データ管理"),
    LEGAL("利用規約"),
}

/** A validated, typed setting value. */
sealed class SettingValue {
    data class Bool(val value: Boolean) : SettingValue()
    data class IntVal(val value: Int) : SettingValue()
    data class DoubleVal(val value: Double) : SettingValue()
    data class EnumVal(val value: String) : SettingValue()
    data class StringVal(val value: String) : SettingValue()
    data class StringListVal(val values: List<String>) : SettingValue()
}

data class SettingOption(val value: String, val labelJa: String)

/**
 * The single registry entry describing one editable setting. Both the settings
 * screen and the model-facing document derive their labels/descriptions from
 * this, so they can never drift apart.
 */
data class SettingDescriptor(
    val key: String,
    val category: SettingCategory,
    val nameJa: String,
    val descriptionJa: String,
    val type: SettingType,
    val danger: SettingDanger = SettingDanger.NORMAL,
    val options: List<SettingOption> = emptyList(),
    val intRange: IntRange? = null,
    val doubleRange: ClosedFloatingPointRange<Double>? = null,
    val suffixJa: String = "",
    val read: (SolisSettings) -> SettingValue,
    val apply: (SolisSettings, SettingValue) -> SolisSettings,
    /** SolisSettings field this descriptor covers (blacklist-coverage test). */
    val fieldName: String = key,
    /** Optional extra validation for typed values (e.g. URL format). */
    val valueError: ((SettingValue) -> String?)? = null,
) {
    fun format(settings: SolisSettings): String = formatValue(read(settings))

    fun formatValue(value: SettingValue): String = when (value) {
        is SettingValue.Bool -> if (value.value) "ON" else "OFF"
        is SettingValue.IntVal -> "${value.value}$suffixJa"
        is SettingValue.DoubleVal -> "${value.value}$suffixJa"
        is SettingValue.EnumVal -> options.firstOrNull { it.value == value.value }?.labelJa ?: value.value
        is SettingValue.StringVal -> value.value.ifBlank { "未設定" }
        is SettingValue.StringListVal ->
            if (value.values.isEmpty()) "未選択"
            else value.values.joinToString("、") { v ->
                options.firstOrNull { it.value == v }?.labelJa ?: v
            }
    }
}

/**
 * A settings entry that is too complex to be a single key (providers, routing,
 * MCP token/key management, algorithm history, ToS). It routes the user to a
 * dedicated detail screen rather than being model-editable.
 */
data class SettingNavItem(
    val key: String,
    val category: SettingCategory,
    val nameJa: String,
    val descriptionJa: String,
    /** Extra terms matched by settings search but not shown in the UI. */
    val searchKeywords: String = "",
)

/** Registry of every user-facing setting in the app. */
object SettingsRegistry {

    val descriptors: List<SettingDescriptor> = buildList {
        add(bool(
            key = "globalSimulationPaused",
            category = SettingCategory.SIMULATION,
            nameJa = "全AI活動を一時停止",
            descriptionJa = "定期実行と自動生成をすべて停止します（手動サイクルは可能）",
            get = { it.globalSimulationPaused },
            set = { s, v -> s.copy(globalSimulationPaused = v) },
        ))
        add(enum(
            key = "activityPace",
            category = SettingCategory.SIMULATION,
            nameJa = "活動ペース（投稿頻度）",
            descriptionJa = "AI住民の投稿頻度。ゆったり=60分に1人、標準=30分に3人、にぎやか=15分に4人、" +
                "かなり活発=15分に6人、最大=15分に8人が活動します（バックグラウンド実行は最短15分間隔のため、" +
                "高速側は1回の人数と投稿確率で増やします）。1回の人数は1日の全体APIコール上限でも制限されるため、" +
                "最速をフルに使うには上限の引き上げも必要です。上げるほどAPI消費が増えます",
            danger = SettingDanger.CONFIRM,
            options = enumOptions(ActivityPace.entries) {
                when (it) {
                    ActivityPace.RELAXED -> "ゆったり (60分・1人)"
                    ActivityPace.NORMAL -> "標準 (30分・3人)"
                    ActivityPace.LIVELY -> "にぎやか (15分・4人)"
                    ActivityPace.VERY_LIVELY -> "かなり活発 (15分・6人)"
                    ActivityPace.HYPER -> "最大 (15分・8人)"
                }
            },
            get = { it.activityPace.name },
            set = { s, v -> s.copy(activityPace = ActivityPace.valueOf(v)) },
        ))
        add(int(
            key = "maxAiResidents",
            category = SettingCategory.SIMULATION,
            nameJa = "AI住民の最大人数",
            descriptionJa = "端末内に生成されるAI住民の上限人数",
            range = 10..200,
            suffixJa = "人",
            get = { it.maxAiResidents },
            set = { s, v -> s.copy(maxAiResidents = v.coerceIn(10, 200)) },
        ))
        add(bool(
            key = "timeOfDaySyncEnabled",
            category = SettingCategory.SIMULATION,
            nameJa = "時間帯連動",
            descriptionJa = "端末時刻に合わせて各AI住民の活動時間帯を反映（深夜は静か）",
            get = { it.timeOfDaySyncEnabled },
            set = { s, v -> s.copy(timeOfDaySyncEnabled = v) },
        ))
        add(bool(
            key = "allowBackgroundOnMobileData",
            category = SettingCategory.SIMULATION,
            nameJa = "モバイル回線でもバックグラウンド実行",
            descriptionJa = "OFF（初期値）の場合は Wi-Fi 接続時のみ定期実行します",
            danger = SettingDanger.CONFIRM,
            get = { it.allowBackgroundOnMobileData },
            set = { s, v -> s.copy(allowBackgroundOnMobileData = v) },
        ))
        add(int(
            key = "humanPostZeroReactionBaseRate",
            category = SettingCategory.SIMULATION,
            nameJa = "人間投稿の無反応ベース率",
            descriptionJa = "あなたの投稿に誰も反応しない基本確率。低くすると反応が増えます",
            range = 20..90,
            suffixJa = "%",
            get = { (it.humanPostZeroReactionBaseRate * 100).toInt() },
            set = { s, v -> s.copy(humanPostZeroReactionBaseRate = (v.coerceIn(20, 90)) / 100.0) },
        ))
        add(int(
            key = "aiReactionCandidateCount",
            category = SettingCategory.SIMULATION,
            nameJa = "住民の反応候補件数",
            descriptionJa = "住民がいいね・リポスト・返信する対象を、閲覧フィード上位何件から抽選するか。多いほど下位の投稿にも反応が付きます",
            range = 1..20,
            suffixJa = "件",
            get = { it.aiReactionCandidateCount },
            set = { s, v -> s.copy(aiReactionCandidateCount = v.coerceIn(1, 20)) },
        ))
        add(int(
            key = "viralMaxRepliesPerPost",
            category = SettingCategory.SIMULATION,
            nameJa = "1投稿あたりバズ返信上限",
            descriptionJa = "1つの投稿に付く返信の上限数",
            range = 5..60,
            suffixJa = "件",
            get = { it.viralMaxRepliesPerPost },
            set = { s, v -> s.copy(viralMaxRepliesPerPost = v.coerceIn(5, 60)) },
        ))
        add(int(
            key = "viralMaxRepostsPerPost",
            category = SettingCategory.SIMULATION,
            nameJa = "1投稿あたりリポスト上限",
            descriptionJa = "1つの投稿がリポストされる上限数",
            range = 5..80,
            suffixJa = "件",
            get = { it.viralMaxRepostsPerPost },
            set = { s, v -> s.copy(viralMaxRepostsPerPost = v.coerceIn(5, 80)) },
        ))

        add(enum(
            key = "spiceMode",
            category = SettingCategory.CONTENT,
            nameJa = "スパイス住人の出現方式",
            descriptionJa = "クセ強キャラの出現割合。人口連動は人数に応じて自動調整",
            options = enumOptions(SpiceMode.entries) {
                when (it) {
                    SpiceMode.AUTO_POPULATION -> "人口連動 (10→15→20→25%)"
                    SpiceMode.OFF -> "OFF"
                    SpiceMode.LOW_10 -> "10%"
                    SpiceMode.STANDARD_18 -> "18%"
                    SpiceMode.CHAOS_30 -> "30%"
                    SpiceMode.CUSTOM -> "カスタム%"
                }
            },
            get = { it.spiceMode.name },
            set = { s, v -> s.copy(spiceMode = SpiceMode.valueOf(v)) },
        ))
        add(int(
            key = "customSpicePercent",
            category = SettingCategory.CONTENT,
            nameJa = "カスタムスパイス出現率",
            descriptionJa = "スパイス方式が「カスタム%」のときの出現率",
            range = 0..50,
            suffixJa = "%",
            get = { it.customSpicePercent },
            set = { s, v -> s.copy(customSpicePercent = v.coerceIn(0, 50)) },
        ))
        add(int(
            key = "aggressionPercent",
            category = SettingCategory.CONTENT,
            nameJa = "攻撃性",
            descriptionJa = "口調と煽り・ツッコミ・愚痴の頻度・強さ（効きの強さ）",
            range = 0..100,
            suffixJa = "%",
            get = { it.aggressionPercent },
            set = { s, v -> s.copy(aggressionPercent = v.coerceIn(0, 100)) },
        ))
        add(int(
            key = "rebuttalPercent",
            category = SettingCategory.CONTENT,
            nameJa = "反論反応",
            descriptionJa = "同意できない投稿へ返信・引用する頻度と反論寄り具合（攻撃性とは独立）",
            range = 0..100,
            suffixJa = "%",
            get = { it.rebuttalPercent },
            set = { s, v -> s.copy(rebuttalPercent = v.coerceIn(0, 100)) },
        ))
        add(int(
            key = "nsfwPercent",
            category = SettingCategory.CONTENT,
            nameJa = "NSFW",
            descriptionJa = "成人話題の抽選と反応の強さ。0で新規生成だけ止まり既存投稿は変わらない",
            range = 0..100,
            suffixJa = "%",
            get = { it.nsfwPercent },
            set = { s, v -> s.copy(nsfwPercent = v.coerceIn(0, 100)) },
        ))
        add(bool(
            key = "adultImageBlurEnabled",
            category = SettingCategory.CONTENT,
            nameJa = "成人向け画像のぼかし",
            descriptionJa = "成人向け投稿の画像をぼかして表示します。本文テキストは常に見えます。OFFでぼかしなし",
            get = { it.adultImageBlurEnabled },
            set = { s, v -> s.copy(adultImageBlurEnabled = v) },
        ))
        add(int(
            key = "abusiveResidentPercent",
            category = SettingCategory.CONTENT,
            nameJa = "罵倒寄り住民の割合",
            descriptionJa = "新規住民のうち罵倒寄りまで行く攻撃性上限を持つ割合",
            range = 0..100,
            suffixJa = "%",
            get = { it.abusiveResidentPercent },
            set = { s, v -> s.copy(abusiveResidentPercent = v.coerceIn(0, 100)) },
        ))
        add(int(
            key = "maxAggressionLevel",
            category = SettingCategory.CONTENT,
            nameJa = "攻撃性の最大水準",
            descriptionJa = "0=穏やか、1=皮肉、2=口喧嘩、3=かなり荒い罵倒まで",
            range = 0..3,
            suffixJa = "",
            get = { it.maxAggressionLevel },
            set = { s, v -> s.copy(maxAggressionLevel = v.coerceIn(0, 3)) },
        ))
        // Spice archetypes are individually toggleable; one descriptor per
        // archetype so the settings assistant can change them like any
        // other setting (blacklist-default-allow: see SettingsBlacklist).
        listOf(
            "SPICE_SHARP_TONGUE" to "毒舌・口が悪い系",
            "SPICE_COMPLAINER" to "クレーマー気質",
            "SPICE_SOCIAL_DEBATER" to "強硬社会派・フェミ論客",
            "SPICE_CONTRARIAN" to "逆張り・クソリプ風",
            "SPICE_CHILDISH_ADULT" to "キッズ風（幼いノリの成人）",
            "SPICE_OJISAN" to "おっさん構文・説教おじさん",
        ).forEach { (archetypeId, labelJa) ->
            add(bool(
                key = "spiceArchetype.$archetypeId",
                category = SettingCategory.CONTENT,
                nameJa = "スパイス属性「$labelJa」を許可",
                descriptionJa = "スパイス住人の属性「$labelJa」の出現を許可します",
                get = { archetypeId in it.enabledSpiceArchetypes },
                set = { s, v ->
                    s.copy(
                        enabledSpiceArchetypes =
                            if (v) s.enabledSpiceArchetypes + archetypeId
                            else s.enabledSpiceArchetypes - archetypeId,
                    )
                },
                fieldName = "enabledSpiceArchetypes",
            ))
        }
        add(int(
            key = "aiBrowseForYouPercent",
            category = SettingCategory.CONTENT,
            nameJa = "AIのおすすめ閲覧割合",
            descriptionJa = "AI住民が「おすすめ」を閲覧する割合。残りはフォローと検索へ自動配分",
            range = 20..90,
            suffixJa = "%",
            get = { it.aiBrowseForYouPercent },
            set = { s, v -> s.withBrowseForYouPercent(v) },
        ))
        add(int(
            key = "aiBrowseFollowingPercent",
            category = SettingCategory.CONTENT,
            nameJa = "AIのフォロー中閲覧割合",
            descriptionJa = "AI住民が「フォロー中」を閲覧する割合。残りは検索へ自動配分",
            range = 0..80,
            suffixJa = "%",
            get = { it.aiBrowseFollowingPercent },
            set = { s, v ->
                val following = v.coerceIn(0, (100 - s.aiBrowseForYouPercent).coerceAtLeast(0))
                s.copy(
                    aiBrowseFollowingPercent = following,
                    aiBrowseSearchPercent = 100 - s.aiBrowseForYouPercent - following,
                )
            },
        ))
        add(int(
            key = "aiBrowseSearchPercent",
            category = SettingCategory.CONTENT,
            nameJa = "AIの検索閲覧割合",
            descriptionJa = "AI住民が「検索」を閲覧する割合。残りはフォロー中へ自動配分",
            range = 0..80,
            suffixJa = "%",
            get = { it.aiBrowseSearchPercent },
            set = { s, v ->
                val search = v.coerceIn(0, (100 - s.aiBrowseForYouPercent).coerceAtLeast(0))
                s.copy(
                    aiBrowseSearchPercent = search,
                    aiBrowseFollowingPercent = 100 - s.aiBrowseForYouPercent - search,
                )
            },
        ))
        add(int(
            key = "maxThreadDepth",
            category = SettingCategory.CONTENT,
            nameJa = "スレッド減衰の基準深さ",
            descriptionJa = "上限ではなく確率減衰の基準深さ。深いスレッドほどAI返信確率が下がり、硬い深さ上限はない（画面表示と同じ）",
            range = 2..8,
            suffixJa = "段",
            get = { it.maxThreadDepth },
            set = { s, v -> s.copy(maxThreadDepth = v.coerceIn(2, 8)) },
        ))
        add(int(
            key = "maxVisionImagesPerPost",
            category = SettingCategory.CONTENT,
            nameJa = "Vision 1投稿あたり最大解析枚数",
            descriptionJa = "画像付き投稿でAIが解析する最大画像枚数",
            range = 1..4,
            suffixJa = "枚",
            get = { it.maxVisionImagesPerPost },
            set = { s, v -> s.copy(maxVisionImagesPerPost = v.coerceIn(1, 4)) },
        ))
        add(bool(
            key = "aiReadsHumanBio",
            category = SettingCategory.CONTENT,
            nameJa = "AIがあなたのBioを参照する",
            descriptionJa = "OFFにするとAIの文脈にあなたのプロフィールBioを含めません",
            get = { it.aiReadsHumanBio },
            set = { s, v -> s.copy(aiReadsHumanBio = v) },
        ))
        add(bool(
            key = "aiImagePostEnabled",
            category = SettingCategory.CONTENT,
            nameJa = "AIの画像付き投稿",
            descriptionJa = "初期値OFF。有効時はAI生成画像の透かし・メタデータを保持します",
            get = { it.aiImagePostEnabled },
            set = { s, v -> s.copy(aiImagePostEnabled = v) },
        ))
        add(int(
            key = "aiImagePostProbabilityPercent",
            category = SettingCategory.CONTENT,
            nameJa = "AI画像添付の確率",
            descriptionJa = "画像付き投稿が有効なとき、AI投稿に画像が付く確率",
            range = 5..50,
            suffixJa = "%",
            get = { it.aiImagePostProbabilityPercent },
            set = { s, v -> s.copy(aiImagePostProbabilityPercent = v.coerceIn(5, 50)) },
        ))
        add(bool(
            key = "searchHistoryDeferredGenEnabled",
            category = SettingCategory.CONTENT,
            nameJa = "検索履歴の遅延トピック反映",
            descriptionJa = "検索時の即時消費はせず、後のAI投稿にさりげなく反映します",
            get = { it.searchHistoryDeferredGenEnabled },
            set = { s, v -> s.copy(searchHistoryDeferredGenEnabled = v) },
        ))
        add(enum(
            key = "searchTopicStrength",
            category = SettingCategory.CONTENT,
            nameJa = "検索トピック反映の強さ",
            descriptionJa = "検索履歴をAI投稿へ反映する強さ",
            options = enumOptions(SearchTopicStrength.entries) {
                when (it) {
                    SearchTopicStrength.WEAK -> "弱（さりげなく）"
                    SearchTopicStrength.MEDIUM -> "中"
                    SearchTopicStrength.STRONG -> "強"
                }
            },
            get = { it.searchTopicStrength.name },
            set = { s, v -> s.copy(searchTopicStrength = SearchTopicStrength.valueOf(v)) },
        ))

        add(bool(
            key = "dwellTimeLearningEnabled",
            category = SettingCategory.ALGORITHM,
            nameJa = "滞在時間によるアルゴリズム学習",
            descriptionJa = "投稿をじっくり読んだ時間を好みに反映します",
            get = { it.dwellTimeLearningEnabled },
            set = { s, v -> s.copy(dwellTimeLearningEnabled = v) },
        ))
        add(int(
            key = "selfImproveMinInteractions",
            category = SettingCategory.ALGORITHM,
            nameJa = "自己改善の最小行動数",
            descriptionJa = "アルゴリズム自己改善を実行するのに必要な最小行動ログ数",
            range = 5..500,
            suffixJa = "件",
            get = { it.selfImproveMinInteractions },
            set = { s, v -> s.copy(selfImproveMinInteractions = v.coerceIn(5, 500)) },
        ))
        add(int(
            key = "selfImproveIntervalHours",
            category = SettingCategory.ALGORITHM,
            nameJa = "自己改善の間隔",
            descriptionJa = "アルゴリズム自己改善を実行する最小間隔",
            range = 1..168,
            suffixJa = "時間",
            get = { it.selfImproveIntervalHours },
            set = { s, v -> s.copy(selfImproveIntervalHours = v.coerceIn(1, 168)) },
        ))

        add(bool(
            key = "feedBackfillEnabled",
            category = SettingCategory.ALGORITHM,
            nameJa = "プロンプト調整の不足時補充",
            descriptionJa = "おすすめのプロンプト調整で条件に合う投稿が不足するときに補充します。通常の予算・安全チェック経路を通ります",
            danger = SettingDanger.CONFIRM,
            get = { it.feedBackfillEnabled },
            set = { s, v -> s.copy(feedBackfillEnabled = v) },
        ))
        add(int(
            key = "feedBackfillMaxPerAdjustment",
            category = SettingCategory.ALGORITHM,
            nameJa = "不足時補充の最大件数（1回の調整あたり）",
            descriptionJa = "プロンプト調整1回で補充する投稿の上限。増やすほどAPI消費が増えます",
            danger = SettingDanger.CONFIRM,
            range = 0..20,
            suffixJa = "件",
            get = { it.feedBackfillMaxPerAdjustment },
            set = { s, v -> s.copy(feedBackfillMaxPerAdjustment = v.coerceIn(0, 20)) },
        ))
        add(int(
            key = "feedBackfillLookbackHours",
            category = SettingCategory.ALGORITHM,
            nameJa = "不足時補充の投稿日時の遡り範囲",
            descriptionJa = "補充した投稿の日時を、現在から最大で何時間前までに散らすか",
            range = 1..720,
            suffixJa = "時間",
            get = { it.feedBackfillLookbackHours },
            set = { s, v -> s.copy(feedBackfillLookbackHours = v.coerceIn(1, 720)) },
        ))

        add(int(
            key = "dailyApiCallLimit",
            category = SettingCategory.BUDGET,
            nameJa = "1日の全体APIコール上限",
            descriptionJa = "0で無制限。引き上げるとAPI料金が増える可能性があります",
            danger = SettingDanger.CONFIRM,
            range = 0..1000,
            suffixJa = "回",
            get = { it.dailyApiCallLimit },
            set = { s, v -> s.copy(dailyApiCallLimit = v.coerceIn(0, 1000)) },
        ))
        add(int(
            key = "humanReservePercent",
            category = SettingCategory.BUDGET,
            nameJa = "人間操作の予約枠",
            descriptionJa = "あなたの手動操作のために確保する日次枠の割合",
            range = 0..50,
            suffixJa = "%",
            get = { it.humanReservePercent },
            set = { s, v -> s.copy(humanReservePercent = v.coerceIn(0, 50)) },
        ))

        // Reasoning effort (推論の強さ): one global level plus per-purpose
        // overrides. DEFAULT sends no effort parameter (provider default,
        // fast-task thinking reduction preserved); a per-purpose DEFAULT
        // inherits the global level. Unsupported models clamp or omit the
        // parameter per provider instead of failing.
        add(effortEnum(
            key = "llmEffortGlobal",
            nameJa = "推論の強さ（全体）",
            descriptionJa = "全LLM呼び出し共通の推論の強さ。既定はプロバイダ既定。上げるほど品質が上がる場合がありますが、トークン消費・料金・待ち時間が増えます。非対応モデルでは自動で丸めるか無効化されます",
            get = { it.llmEffortGlobal },
            set = { s, v -> s.copy(llmEffortGlobal = v) },
        ))
        add(effortEnum(
            key = "llmEffortGeneration",
            nameJa = "推論の強さ（投稿・ペルソナ生成）",
            descriptionJa = "AI住民の投稿生成とペルソナ生成の推論の強さ。既定は全体設定に従います",
            get = { it.llmEffortGeneration },
            set = { s, v -> s.copy(llmEffortGeneration = v) },
        ))
        add(effortEnum(
            key = "llmEffortAnalysis",
            nameJa = "推論の強さ（投稿分析）",
            descriptionJa = "投稿テキスト・画像分析の推論の強さ。既定は全体設定に従います",
            get = { it.llmEffortAnalysis },
            set = { s, v -> s.copy(llmEffortAnalysis = v) },
        ))
        add(effortEnum(
            key = "llmEffortSelfImprovement",
            nameJa = "推論の強さ（自己改善）",
            descriptionJa = "アルゴリズム自己改善の重み診断の推論の強さ。既定は全体設定に従います",
            get = { it.llmEffortSelfImprovement },
            set = { s, v -> s.copy(llmEffortSelfImprovement = v) },
        ))
        add(effortEnum(
            key = "llmEffortSettingsChat",
            nameJa = "推論の強さ（設定アシスタント）",
            descriptionJa = "この設定アシスタント自身の推論の強さ。既定は全体設定に従います",
            get = { it.llmEffortSettingsChat },
            set = { s, v -> s.copy(llmEffortSettingsChat = v) },
        ))

        add(bool(
            key = "snsOsNotificationsEnabled",
            category = SettingCategory.DISPLAY,
            nameJa = "SNS OS通知",
            descriptionJa = "返信・いいね・リポスト・フォロー・メンションの通知",
            get = { it.snsOsNotificationsEnabled },
            set = { s, v -> s.copy(snsOsNotificationsEnabled = v) },
        ))
        add(enum(
            key = "themeMode",
            category = SettingCategory.DISPLAY,
            nameJa = "テーマ",
            descriptionJa = "アプリの外観テーマ",
            options = enumOptions(ThemeMode.entries) {
                when (it) {
                    ThemeMode.SYSTEM -> "端末連動"
                    ThemeMode.LIGHT -> "ライト"
                    ThemeMode.DARK -> "ダーク"
                }
            },
            get = { it.themeMode.name },
            set = { s, v -> s.copy(themeMode = ThemeMode.valueOf(v)) },
        ))
        add(bool(
            key = "uiRefreshMode",
            category = SettingCategory.DISPLAY,
            nameJa = "UI刷新モード",
            descriptionJa = "初期値OFF。ONにするとホームのタイムライン・投稿カード・下部ナビゲーション・トップバー・テーマ色を、カード型で余白のあるモダンな見た目に切り替えます（機能・操作・データは変わりません）。OFFで従来UIに戻ります",
            get = { it.uiRefreshMode },
            set = { s, v -> s.copy(uiRefreshMode = v) },
        ))
        add(bool(
            key = "debugMode",
            category = SettingCategory.DISPLAY,
            nameJa = "デバッグモード（アルゴリズム可視化）",
            descriptionJa = "使用モデル・スコア・外部MCPバッジ・ペルソナ情報を表示",
            get = { it.debugMode },
            set = { s, v -> s.copy(debugMode = v) },
        ))
        add(bool(
            key = "showBookmarkersInEngagement",
            category = SettingCategory.DISPLAY,
            nameJa = "ブックマークした人の表示",
            descriptionJa = "初期値OFF。ONにすると投稿詳細のエンゲージメント一覧にブックマークした人が表示され、AI住民の文脈にも含まれます。OFFの間ブックマークは非公開です",
            get = { it.showBookmarkersInEngagement },
            set = { s, v -> s.copy(showBookmarkersInEngagement = v) },
        ))

        add(bool(
            key = "mcpServerEnabled",
            category = SettingCategory.MCP,
            nameJa = "MCPサーバーを有効化",
            descriptionJa = "外部AIエージェント（Muse等）が端末に接続できるネットワークサーバーを起動します",
            danger = SettingDanger.DANGEROUS,
            get = { it.mcpServerEnabled },
            set = { s, v -> s.copy(mcpServerEnabled = v) },
        ))
        add(enum(
            key = "mcpBindMode",
            category = SettingCategory.MCP,
            nameJa = "MCPバインド先",
            descriptionJa = "MCPサーバーを公開するネットワーク範囲。広いほど外部からの接続可能性が高まります",
            danger = SettingDanger.CONFIRM,
            options = enumOptions(McpBindMode.entries) {
                when (it) {
                    McpBindMode.LOCALHOST_ONLY -> "この端末のみ"
                    McpBindMode.VPN_ONLY -> "Tailnet/VPN内"
                    McpBindMode.LAN_WIFI -> "同じWi-Fi内"
                    McpBindMode.TAILNET_SIGNED -> "Tailnet署名認証"
                    McpBindMode.RELAY -> "リレー中継 (WSS)"
                }
            },
            get = { it.mcpBindMode.name },
            set = { s, v -> s.copy(mcpBindMode = McpBindMode.valueOf(v)) },
        ))
        add(SettingDescriptor(
            key = "mcpRelayUrl",
            category = SettingCategory.MCP,
            nameJa = "MCPリレー URL",
            descriptionJa = "MCPリレー方式で接続するリレーサーバーのURL。wss://必須で、userinfo・クエリ・フラグメントは使えません。スマホ用リレーシークレットは別に暗号化して保存し、設定アシスタントには含めません（保存有無の真偽値のみ）。エクスポートでは「秘密情報」カテゴリを選択した暗号化バックアップにのみ含まれます（URLのホスト変更時はクリアされます）",
            type = SettingType.STRING,
            danger = SettingDanger.CONFIRM,
            read = { SettingValue.StringVal(it.mcpRelayUrl) },
            apply = { s, v -> s.copy(mcpRelayUrl = (v as SettingValue.StringVal).value.trim()) },
            valueError = { v ->
                if (v is SettingValue.StringVal) McpRelayProtocol.validateRelayUrl(v.value) else null
            },
        ))
        add(int(
            key = "mcpPort",
            category = SettingCategory.MCP,
            nameJa = "MCPポート番号",
            descriptionJa = "MCPサーバーが待ち受けるTCPポート",
            danger = SettingDanger.CONFIRM,
            range = 1024..65535,
            get = { it.mcpPort },
            set = { s, v -> s.copy(mcpPort = v.coerceIn(1024, 65535)) },
        ))
        add(bool(
            key = "settingsChatBudgetSeparated",
            category = SettingCategory.ASSISTANT,
            nameJa = "設定アシスタント専用予算を分離",
            descriptionJa = "OFFのときはSNS生成と同じ全体枠を使用。ONにすると専用の日次上限（1以上）で独立して止まります",
            danger = SettingDanger.CONFIRM,
            get = { it.settingsChatBudgetSeparated },
            set = { s, v ->
                val finiteLimit = if (s.settingsChatDailyCallLimit <= 0) {
                    SolisSettings.DEFAULT_SETTINGS_CHAT_DAILY_CALL_LIMIT
                } else {
                    s.settingsChatDailyCallLimit.coerceIn(1, 1000)
                }
                s.copy(
                    settingsChatBudgetSeparated = v,
                    settingsChatDailyCallLimit = finiteLimit,
                )
            },
        ))
        add(bool(
            key = "appUpdateAutoCheckEnabled",
            category = SettingCategory.UPDATE,
            nameJa = "アプリ更新を自動確認",
            descriptionJa = "アプリの起動時にGitHub Releasesの最新版を確認し、バックグラウンドから戻ったときも前回成功から1時間以上経っていれば再確認します。失敗した場合は間隔を空けて自動で再試行します。新しいバージョンが見つかるとダイアログで知らせます（同じバージョンは一度だけ）。ダウンロードとインストールは自動では行いません",
            get = { it.appUpdateAutoCheckEnabled },
            set = { s, v -> s.copy(appUpdateAutoCheckEnabled = v) },
        ))
        add(int(
            key = "settingsChatDailyCallLimit",
            category = SettingCategory.ASSISTANT,
            nameJa = "設定アシスタント専用の日次上限",
            descriptionJa = "専用予算を分離したときの1日の上限回数（1以上。0は不可）",
            danger = SettingDanger.CONFIRM,
            range = 1..1000,
            suffixJa = "回",
            get = { it.settingsChatDailyCallLimit },
            set = { s, v -> s.copy(settingsChatDailyCallLimit = v.coerceIn(1, 1000)) },
        ))
    }

    val navItems: List<SettingNavItem> = listOf(
        SettingNavItem(
            key = "providers",
            category = SettingCategory.PROVIDERS,
            nameJa = "AI プロバイダー・モデル・予算",
            descriptionJa = "プロバイダー・モデル・予算（APIキー等の機密を除き設定アシスタントからも参照・変更可）",
            // Registerable presets (including unregistered ones such as
            // Ideogram) must be findable from settings search.
            searchKeywords = ProviderPresets.presets.joinToString(" ") { preset ->
                (listOf(preset.displayName, preset.providerType) +
                    preset.models.flatMap { listOf(it.displayName, it.modelId) })
                    .joinToString(" ")
            },
        ),
        SettingNavItem(
            key = "modelRouting",
            category = SettingCategory.PROVIDERS,
            nameJa = "用途別モデル割り当て (8ロール)",
            descriptionJa = "投稿・スパイス・ペルソナ・分析・Vision・自己改善・画像・安全チェック（設定アシスタントからも変更可）",
        ),
        SettingNavItem(
            key = "ecosystem",
            category = SettingCategory.CONTENT,
            nameJa = "スパイス属性の個別ON/OFF",
            descriptionJa = "6種のスパイス属性を個別に有効/無効化（設定アシスタントからも変更可）",
        ),
        SettingNavItem(
            key = "mcp",
            category = SettingCategory.MCP,
            nameJa = "MCP エージェント管理",
            descriptionJa = "エージェントトークン・公開鍵の登録/失効（トークン・鍵等の機密は設定アシスタントに渡さない）",
        ),
        SettingNavItem(
            key = "apiCostAnalytics",
            category = SettingCategory.BUDGET,
            nameJa = "API費用アナリティクス",
            descriptionJa = "プロバイダ別・モデル別・用途別・日別のトークンと推定費用のグラフ",
        ),
        SettingNavItem(
            key = "algorithm",
            category = SettingCategory.ALGORITHM,
            nameJa = "アルゴリズム解析・バージョン管理",
            descriptionJa = "学習済み重みの確認・変更・ロールバック・使用統計（設定アシスタントからも参照・変更可）",
        ),
        SettingNavItem(
            key = "moderation",
            category = SettingCategory.MODERATION,
            nameJa = "モデレーション履歴",
            descriptionJa = "通報審査で使うモデルの選択と、安全フラグ・通報・遮断・API拒否/403履歴の閲覧専用一覧。本文・理由・スコア・対象・遮断内容・拒否/停止理由まで端末内でのみ細かく表示し、外部APIへ送らない（設定アシスタントには集計のみで詳細はブラックリスト）。解除などの管理操作はなく、異議申し立ては通知画面から行う",
        ),
        SettingNavItem(
            key = "terms",
            category = SettingCategory.LEGAL,
            nameJa = "利用規約・プロバイダーポリシー",
            descriptionJa = "Solis利用規約と各LLM規約への準拠方針",
        ),
    )

    fun byKey(key: String): SettingDescriptor? = descriptors.firstOrNull { it.key == key }

    /** Returns a list of integrity problems. An empty list means the registry is valid. */
    fun validateIntegrity(): List<String> {
        val problems = mutableListOf<String>()
        val keys = mutableSetOf<String>()
        for (d in descriptors) {
            if (!keys.add(d.key)) problems.add("設定キーが重複しています: ${d.key}")
            when (d.type) {
                SettingType.ENUM, SettingType.STRING_LIST ->
                    if (d.options.isEmpty()) problems.add("列挙型に選択肢がありません: ${d.key}")
                SettingType.INT -> if (d.intRange == null) problems.add("数値型に範囲がありません: ${d.key}")
                SettingType.DOUBLE -> if (d.doubleRange == null) problems.add("小数型に範囲がありません: ${d.key}")
                else -> Unit
            }
        }
        for (n in navItems) {
            if (!keys.add(n.key)) problems.add("キーが重複しています: ${n.key}")
        }
        return problems
    }

    /** Case-insensitive search over name, description, key, and category label. */
    fun filterSettings(query: String): List<SettingDescriptor> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return descriptors
        return descriptors.filter { d ->
            d.nameJa.lowercase().contains(q) ||
                d.descriptionJa.lowercase().contains(q) ||
                d.key.lowercase().contains(q) ||
                d.category.labelJa.lowercase().contains(q)
        }
    }

    fun filterNavItems(query: String): List<SettingNavItem> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return navItems
        return navItems.filter { n ->
            n.nameJa.lowercase().contains(q) ||
                n.descriptionJa.lowercase().contains(q) ||
                n.key.lowercase().contains(q) ||
                n.searchKeywords.lowercase().contains(q) ||
                n.category.labelJa.lowercase().contains(q)
        }
    }

    private fun SolisSettings.withBrowseForYouPercent(raw: Int): SolisSettings {
        val fy = raw.coerceIn(20, 90)
        val rem = 100 - fy
        val fl = (rem * 0.6).toInt()
        val se = rem - fl
        return copy(aiBrowseForYouPercent = fy, aiBrowseFollowingPercent = fl, aiBrowseSearchPercent = se)
    }

    private fun bool(
        key: String,
        category: SettingCategory,
        nameJa: String,
        descriptionJa: String,
        danger: SettingDanger = SettingDanger.NORMAL,
        get: (SolisSettings) -> Boolean,
        set: (SolisSettings, Boolean) -> SolisSettings,
        fieldName: String = key,
    ) = SettingDescriptor(
        key = key,
        category = category,
        nameJa = nameJa,
        descriptionJa = descriptionJa,
        type = SettingType.BOOLEAN,
        danger = danger,
        read = { SettingValue.Bool(get(it)) },
        apply = { s, v -> set(s, (v as SettingValue.Bool).value) },
        fieldName = fieldName,
    )

    private fun int(
        key: String,
        category: SettingCategory,
        nameJa: String,
        descriptionJa: String,
        danger: SettingDanger = SettingDanger.NORMAL,
        range: IntRange,
        suffixJa: String = "",
        get: (SolisSettings) -> Int,
        set: (SolisSettings, Int) -> SolisSettings,
    ) = SettingDescriptor(
        key = key,
        category = category,
        nameJa = nameJa,
        descriptionJa = descriptionJa,
        type = SettingType.INT,
        danger = danger,
        intRange = range,
        suffixJa = suffixJa,
        read = { SettingValue.IntVal(get(it)) },
        apply = { s, v -> set(s, (v as SettingValue.IntVal).value) },
    )

    private fun enum(
        key: String,
        category: SettingCategory,
        nameJa: String,
        descriptionJa: String,
        danger: SettingDanger = SettingDanger.NORMAL,
        options: List<SettingOption>,
        get: (SolisSettings) -> String,
        set: (SolisSettings, String) -> SolisSettings,
    ) = SettingDescriptor(
        key = key,
        category = category,
        nameJa = nameJa,
        descriptionJa = descriptionJa,
        type = SettingType.ENUM,
        danger = danger,
        options = options,
        read = { SettingValue.EnumVal(get(it)) },
        apply = { s, v -> set(s, (v as SettingValue.EnumVal).value) },
    )

    private fun effortEnum(
        key: String,
        nameJa: String,
        descriptionJa: String,
        get: (SolisSettings) -> LlmEffort,
        set: (SolisSettings, LlmEffort) -> SolisSettings,
    ) = enum(
        key = key,
        category = SettingCategory.PROVIDERS,
        nameJa = nameJa,
        descriptionJa = descriptionJa,
        options = enumOptions(LlmEffort.entries) {
            when (it) {
                LlmEffort.DEFAULT -> "既定"
                LlmEffort.LOW -> "低"
                LlmEffort.MEDIUM -> "中"
                LlmEffort.HIGH -> "高"
                LlmEffort.XHIGH -> "特高"
                LlmEffort.MAX -> "最大"
            }
        },
        get = { get(it).name },
        set = { s, v -> set(s, LlmEffort.valueOf(v)) },
    )

    private fun <E : Enum<E>> enumOptions(entries: List<E>, label: (E) -> String): List<SettingOption> =
        entries.map { SettingOption(it.name, label(it)) }
}

/**
 * Blacklist-default-allow policy for the settings assistant.
 *
 * Every setting and every piece of information shown on the settings /
 * detail screens is referenceable and changeable from the settings chat
 * by default. Only the entries registered here are excluded, each with a
 * reason: secrets (API keys, tokens, private keys, instance IDs) and
 * content that could get the user's provider account banned if sent to an
 * external model. All moderation detail (safety-flag bodies/reasons/scores/
 * targets, route-block content, refusal and circuit-breaker reasons) is
 * registered field-by-field below and reaches the assistant as aggregate
 * counts only, never as content.
 *
 * Adding a new setting therefore needs no assistant-side registration: a
 * registry descriptor (or an extended descriptor built from the snapshot)
 * makes it visible automatically. Excluding something requires adding it
 * here, and the coverage tests fail when a settings/entity field is
 * neither covered nor blacklisted, so new fields cannot silently leak
 * into -- or silently vanish from -- the assistant's view.
 */
object SettingsBlacklist {

    /** SolisSettings fields excluded from assistant reference/change, with reasons. */
    val solisSettingsFields: Map<String, String> = mapOf(
        "acceptedTosVersion" to "法的同意の記録。チャットから変更させない",
        "confirmedAge18Plus" to "年齢確認の記録。チャットから変更させない",
        "onboardingCompleted" to "初期設定の完了記録。チャットから変更させない",
        "lastSimulationEpochMs" to "内部実行状態（設定ではない）",
        "lastSelfImproveEpochMs" to "内部実行状態（設定ではない）",
        "appUpdateLastNotifiedVersion" to "更新通知の内部状態（設定ではない）",
        "feedTuningJson" to "プロンプト調整の内部状態（操作はタイムライン側。設定アシスタントからは変更させない）",
    )

    /** Provider entity fields never shown to the assistant. */
    val providerFields: Map<String, String> = mapOf(
        "encryptedApiKey" to "APIキー本体（機密）。設定有無の真偽値のみ渡す",
        "circuitBrokenReason" to "プロバイダー拒否理由の詳細はBANリスク内容のため渡さない（停止中かどうかだけ）",
        "budgetPausedUntilEpochMs" to "制限状態サマリーで再開時刻として集計表示する",
        "budgetWindowStartEpochMs" to "内部予算状態",
        "createdAt" to "内部記録",
    )

    /** Model config fields never shown to the assistant. */
    val modelFields: Map<String, String> = mapOf(
        "isPreset" to "内部区分（プリセットかどうかは表示名で分かる）",
    )

    /** Role assignment fields never shown to the assistant. */
    val roleAssignmentFields: Map<String, String> = mapOf(
        "updatedAt" to "内部記録",
    )

    /** MCP token fields never shown to the assistant. */
    val mcpTokenFields: Map<String, String> = mapOf(
        "tokenHashSha256" to "トークンハッシュ（機密）",
        "tokenPrefix" to "トークンの一部（機密）",
        "boundAccountId" to "内部ID（ハンドルで表示する）",
        "lastUsedAtEpochMs" to "内部記録",
        "createdAt" to "内部記録",
    )

    /** MCP agent-key fields never shown to the assistant. */
    val mcpAgentKeyFields: Map<String, String> = mapOf(
        "publicKeyEd25519" to "公開鍵そのものはチャットに渡さない（登録/失効は詳細画面）",
        "fingerprintSha256" to "鍵フィンガープリントはチャットに渡さない",
        "boundAccountId" to "内部ID（ハンドルで表示する）",
        "lastUsedAtEpochMs" to "内部記録",
        "createdAt" to "内部記録",
    )

    /** MCP audit-log fields never shown to the assistant. */
    val mcpAuditFields: Map<String, String> = mapOf(
        "id" to "内部ID",
        "agentTokenId" to "内部ID",
        "clientIp" to "接続元IPは渡さない",
        "idempotencyKey" to "冪等キーは渡さない",
        "createdAt" to "内部記録",
    )

    /** SafetyFlagEntity: every field is moderation detail; aggregate counts only. */
    val safetyFlagFields: Map<String, String> = mapOf(
        "id" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postId" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "authorAccountId" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "category" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reason" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "source" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "status" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "appealCount" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "lastAppealAt" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "resolvedAt" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "sideEffectsApplied" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reactionEligible" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "isReactionProcessed" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reactionPostId" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reactedAt" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "createdAt" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "updatedAt" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "authorDisplayNameSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "authorHandleSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "authorKindSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postKindSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postContentSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "checkedContentSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postImageCountSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postIsAiGeneratedImageSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postGeneratedByModelLabelSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postCreatedAtSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postReplyToPostIdSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postRepostOfPostIdSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "postQuoteOfPostIdSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "sexualScore" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "harassmentScore" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "categoryScoresJson" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "flaggedCategoriesJson" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "moderationProviderModelLabel" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "lastAppealAttemptAt" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "lastAppealOutcome" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "lastAppealDetail" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reactionAuthorDisplayNameSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reactionAuthorHandleSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reactionPostContentSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
        "reactionPostCreatedAtSnapshot" to "モデレーション詳細（本文・理由・スコア・対象住民/投稿・異議/反応詳細）はブラックリスト。集計のみ渡す",
    )
    /** PostReportEntity: every field is moderation detail; aggregate counts only. */
    val postReportFields: Map<String, String> = mapOf(
        "id" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "postId" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "reporterAccountId" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "authorAccountId" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "category" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "status" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "verdictCategory" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "reviewReason" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "reviewConfidence" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "reviewModelLabel" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "safetyFlagId" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "reviewAttempts" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "nextReviewAt" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "lastReviewError" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "isReactionProcessed" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "reactionPostId" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "reactedAt" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "createdAt" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "updatedAt" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
        "resolvedAt" to "通報詳細（通報者・対象住民/投稿・カテゴリ・審査理由・判定モデル・反応詳細）はブラックリスト。集計のみ渡す",
    )
    /** RouteBlockHistoryEntity: every field is moderation detail; aggregate counts only. */
    val routeBlockHistoryFields: Map<String, String> = mapOf(
        "id" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "route" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "targetLabel" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "category" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "score" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "outcome" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "createdAt" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "targetProviderId" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "targetProviderType" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "targetProviderName" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "targetModelId" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "alternativeLabel" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "alternativeProviderId" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "alternativeProviderType" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "alternativeProviderName" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "alternativeModelId" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "reason" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "contentSnapshot" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "contentImageCount" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "contentMetadata" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "sexualScore" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "harassmentScore" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "categoryScoresJson" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "flaggedCategoriesJson" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "moderationProviderModelLabel" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
        "moderationCheckedByApi" to "遮断詳細（遮断内容・理由・スコア・対象/代替先）はブラックリスト。集計のみ渡す",
    )
    /** ApiUsageLogEntity: every field is moderation detail; aggregate counts only. */
    val apiUsageLogFields: Map<String, String> = mapOf(
        "id" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "dateKey" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "providerId" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "modelId" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "purpose" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "promptTokens" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "completionTokens" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "estimatedPromptTokens" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "costUsd" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "success" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "safetyBlocked" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "latencyMs" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "createdAt" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "cachedPromptTokens" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "cacheWritePromptTokens" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "reasoningTokens" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "providerType" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "providerName" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "httpStatus" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "failureKind" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "refusalReason" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "circuitBreakerReason" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "contentSnapshot" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "contentImageCount" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "contentMetadata" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "safetyCategory" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "safetySource" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "sexualScore" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "harassmentScore" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "categoryScoresJson" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "flaggedCategoriesJson" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
        "moderationProviderModelLabel" to "API拒否/403詳細（拒否理由・停止理由・送信内容・スコア）はブラックリスト。集計のみ渡す",
    )
    /** Algorithm weight-version fields never shown to the assistant. */
    val weightVersionFields: Map<String, String> = mapOf(
        "metricsSnapshotJson" to "内部メトリクス（要約は履歴理由で表示する）",
        "createdAt" to "内部記録",
    )
}
