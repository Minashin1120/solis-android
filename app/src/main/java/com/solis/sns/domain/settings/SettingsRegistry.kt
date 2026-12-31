package com.solis.sns.domain.settings

import com.solis.sns.data.llm.LlmEffort
import com.solis.sns.data.local.prefs.ActivityPace
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.data.local.prefs.SearchTopicStrength
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.data.local.prefs.SpiceMode
import com.solis.sns.data.local.prefs.ThemeMode

/** Kind of value a setting accepts. */
enum class SettingType { BOOLEAN, INT, DOUBLE, ENUM }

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
) {
    fun format(settings: SolisSettings): String = formatValue(read(settings))

    fun formatValue(value: SettingValue): String = when (value) {
        is SettingValue.Bool -> if (value.value) "ON" else "OFF"
        is SettingValue.IntVal -> "${value.value}$suffixJa"
        is SettingValue.DoubleVal -> "${value.value}$suffixJa"
        is SettingValue.EnumVal -> options.firstOrNull { it.value == value.value }?.labelJa ?: value.value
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
            nameJa = "活動ペース",
            descriptionJa = "AI住民の活動間隔。ゆったりほどAPI消費と投稿量が減ります",
            options = enumOptions(ActivityPace.entries) {
                when (it) {
                    ActivityPace.RELAXED -> "ゆったり (60分)"
                    ActivityPace.NORMAL -> "標準 (30分)"
                    ActivityPace.LIVELY -> "にぎやか (15分)"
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
            key = "maxThreadDepth",
            category = SettingCategory.CONTENT,
            nameJa = "スレッド返信深さ上限",
            descriptionJa = "返信が連鎖する最大の深さ",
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
            key = "debugMode",
            category = SettingCategory.DISPLAY,
            nameJa = "デバッグモード（アルゴリズム可視化）",
            descriptionJa = "使用モデル・スコア・外部MCPバッジ・ペルソナ情報を表示",
            get = { it.debugMode },
            set = { s, v -> s.copy(debugMode = v) },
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
                }
            },
            get = { it.mcpBindMode.name },
            set = { s, v -> s.copy(mcpBindMode = McpBindMode.valueOf(v)) },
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
            descriptionJa = "アプリの起動時（プロセス開始時）に毎回GitHub Releasesの最新版を確認します。バックグラウンドから戻るだけでは確認しません。ダウンロードとインストールは自動では行いません",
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
            descriptionJa = "APIキー登録・個別停止・予算上限・1ストライク保護",
        ),
        SettingNavItem(
            key = "modelRouting",
            category = SettingCategory.PROVIDERS,
            nameJa = "用途別モデル割り当て (8ロール)",
            descriptionJa = "投稿・スパイス・ペルソナ・分析・Vision・自己改善・画像・安全チェック",
        ),
        SettingNavItem(
            key = "ecosystem",
            category = SettingCategory.CONTENT,
            nameJa = "スパイス属性の個別ON/OFF",
            descriptionJa = "6種のスパイス属性を個別に有効/無効化",
        ),
        SettingNavItem(
            key = "mcp",
            category = SettingCategory.MCP,
            nameJa = "MCP エージェント管理",
            descriptionJa = "エージェントトークン・公開鍵の登録/失効",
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
            descriptionJa = "学習済み重みの確認・ロールバック・使用統計",
        ),
        SettingNavItem(
            key = "moderation",
            category = SettingCategory.MODERATION,
            nameJa = "モデレーション履歴",
            descriptionJa = "安全フラグ・ブロック履歴の閲覧専用一覧（いつ・誰の・どの投稿/生成が・どの理由カテゴリで止まったか）。本文は端末内表示のみで外部APIへ送らない。解除などの管理操作はなく、異議申し立ては通知画面から行う",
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
                SettingType.ENUM -> if (d.options.isEmpty()) problems.add("列挙型に選択肢がありません: ${d.key}")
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
    ) = SettingDescriptor(
        key = key,
        category = category,
        nameJa = nameJa,
        descriptionJa = descriptionJa,
        type = SettingType.BOOLEAN,
        danger = danger,
        read = { SettingValue.Bool(get(it)) },
        apply = { s, v -> set(s, (v as SettingValue.Bool).value) },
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
