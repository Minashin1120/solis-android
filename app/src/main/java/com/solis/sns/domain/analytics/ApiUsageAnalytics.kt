package com.solis.sns.domain.analytics

import com.solis.sns.data.local.entity.ApiUsageLogEntity

/** Aggregated usage for one bucket (provider, model, purpose, or day). */
data class ApiUsageBucket(
    val key: String,
    val label: String,
    val calls: Int,
    val successCalls: Int,
    val promptTokens: Long,
    val completionTokens: Long,
    val cachedPromptTokens: Long,
    val cacheWritePromptTokens: Long,
    val reasoningTokens: Long,
    val costUsd: Double,
) {
    val totalTokens: Long get() = promptTokens + completionTokens
}

data class ApiUsageAnalyticsResult(
    val totalCalls: Int,
    val successCalls: Int,
    val failedCalls: Int,
    val safetyBlockedCalls: Int,
    val promptTokens: Long,
    val completionTokens: Long,
    val cachedPromptTokens: Long,
    val cacheWritePromptTokens: Long,
    val reasoningTokens: Long,
    val totalCostUsd: Double,
    val byProvider: List<ApiUsageBucket>,
    val byModel: List<ApiUsageBucket>,
    val byPurpose: List<ApiUsageBucket>,
    /** Ascending by dateKey, limited to the most recent [ApiUsageAnalytics.MAX_DAYS] days present. */
    val byDay: List<ApiUsageBucket>,
    /** Earliest recorded dateKey, or null when there are no logs. */
    val firstDateKey: String?,
    val lastDateKey: String?,
) {
    val totalTokens: Long get() = promptTokens + completionTokens
}

/**
 * Pure aggregation over [ApiUsageLogEntity] rows for the API cost analytics
 * screen and the settings-assistant cost summary. Cost is the recorded
 * estimate (exact provider-reported cost when available, otherwise the
 * per-model price table), never a billing statement.
 *
 * Breakdowns that were not recorded historically (cache / reasoning tokens,
 * provider name/type snapshots) read as zero / fall back to the provider id
 * for old rows; they cannot be reconstructed retroactively.
 */
object ApiUsageAnalytics {
    const val MAX_DAYS = 30

    fun aggregate(
        logs: List<ApiUsageLogEntity>,
        providerNames: Map<String, String> = emptyMap(),
    ): ApiUsageAnalyticsResult {
        fun bucket(key: String, label: String, rows: List<ApiUsageLogEntity>) = ApiUsageBucket(
            key = key,
            label = label,
            calls = rows.size,
            successCalls = rows.count { it.success },
            promptTokens = rows.sumOf { it.promptTokens },
            completionTokens = rows.sumOf { it.completionTokens },
            cachedPromptTokens = rows.sumOf { it.cachedPromptTokens },
            cacheWritePromptTokens = rows.sumOf { it.cacheWritePromptTokens },
            reasoningTokens = rows.sumOf { it.reasoningTokens },
            costUsd = rows.sumOf { it.costUsd },
        )

        fun grouped(
            keyOf: (ApiUsageLogEntity) -> String,
            labelOf: (ApiUsageLogEntity) -> String,
        ): List<ApiUsageBucket> = logs.groupBy(keyOf)
            .map { (key, rows) -> bucket(key, labelOf(rows.first()), rows) }
            .sortedWith(compareByDescending<ApiUsageBucket> { it.costUsd }.thenBy { it.label })

        val byDayAll = logs.groupBy { it.dateKey }
            .map { (key, rows) -> bucket(key, key, rows) }
            .sortedBy { it.key }

        return ApiUsageAnalyticsResult(
            totalCalls = logs.size,
            successCalls = logs.count { it.success },
            failedCalls = logs.count { !it.success },
            safetyBlockedCalls = logs.count { it.safetyBlocked },
            promptTokens = logs.sumOf { it.promptTokens },
            completionTokens = logs.sumOf { it.completionTokens },
            cachedPromptTokens = logs.sumOf { it.cachedPromptTokens },
            cacheWritePromptTokens = logs.sumOf { it.cacheWritePromptTokens },
            reasoningTokens = logs.sumOf { it.reasoningTokens },
            totalCostUsd = logs.sumOf { it.costUsd },
            byProvider = grouped(
                keyOf = { it.providerId },
                labelOf = { row ->
                    row.providerName.ifBlank {
                        providerNames[row.providerId] ?: row.providerId
                    }
                },
            ),
            byModel = grouped(
                keyOf = { "${it.providerId}/${it.modelId}" },
                labelOf = { row ->
                    val provider = row.providerName.ifBlank {
                        providerNames[row.providerId] ?: row.providerId
                    }
                    "$provider/${row.modelId}"
                },
            ),
            byPurpose = grouped(
                keyOf = { purposeBucket(it.purpose) },
                labelOf = { purposeLabelJa(purposeBucket(it.purpose)) },
            ),
            byDay = byDayAll.takeLast(MAX_DAYS),
            firstDateKey = byDayAll.firstOrNull()?.key,
            lastDateKey = byDayAll.lastOrNull()?.key,
        )
    }

    /** Collapses detailed block reasons (PRE_PUBLISH_QUALITY_BLOCK:...) into one bucket. */
    fun purposeBucket(purpose: String): String = purpose.substringBefore(':')

    fun purposeLabelJa(purpose: String): String = when (purposeBucket(purpose)) {
        "POST_GENERATION_GENERAL" -> "投稿生成（通常）"
        "POST_GENERATION_SPICE" -> "投稿生成（スパイス）"
        "PERSONA_GENERATION" -> "ペルソナ生成"
        "POST_TEXT_ANALYSIS" -> "投稿テキスト分析"
        "IMAGE_VISION_ANALYSIS" -> "画像Vision分析"
        "ALGORITHM_SELF_IMPROVEMENT" -> "アルゴリズム自己改善"
        "IMAGE_GENERATION" -> "画像生成"
        "SAFETY_MODERATION" -> "安全モデレーション"
        "SETTINGS_CHAT" -> "設定アシスタント"
        "REPORT_REVIEW" -> "通報審査"
        "CONNECTION_TEST" -> "接続テスト"
        "FEED_PROMPT_TUNING" -> "プロンプト調整"
        "PRE_PUBLISH_SAFETY_BLOCK" -> "公開前安全ブロック"
        "PRE_PUBLISH_QUALITY_BLOCK" -> "公開前品質ブロック"
        "PRE_PUBLISH_TOPIC_SATURATION_BLOCK" -> "公開前トピック飽和ブロック"
        else -> purposeBucket(purpose)
    }

    /**
     * Compact summary handed to the settings-assistant model so it can answer
     * cost questions. Contains aggregates only — no API keys, no prompts.
     */
    fun summaryTextForAssistant(
        result: ApiUsageAnalyticsResult,
        todayDateKey: String,
        limitStatus: ApiLimitStatus? = null,
    ): String {
        if (result.totalCalls == 0) {
            return buildString {
                appendLine("# API費用サマリー（端末内記録）")
                appendLine("記録がまだありません。")
                if (limitStatus != null) {
                    appendLine("- 制限状態:")
                    ApiLimitStatusBuilder.summaryLines(limitStatus).forEach {
                        appendLine("  - $it")
                    }
                }
            }.trimEnd()
        }
        val today = result.byDay.firstOrNull { it.key == todayDateKey }
        return buildString {
            appendLine("# API費用サマリー（端末内記録・推定費用。請求額そのものではない）")
            appendLine(
                "- 記録期間: ${result.firstDateKey} 〜 ${result.lastDateKey} / " +
                    "総コール ${result.totalCalls}回（成功${result.successCalls}・" +
                    "失敗${result.failedCalls}・安全ブロック${result.safetyBlockedCalls}）",
            )
            appendLine(
                "- 推定費用合計: $${"%.4f".format(result.totalCostUsd)} / " +
                    "入力 ${result.promptTokens} tokens・出力 ${result.completionTokens} tokens・" +
                    "キャッシュ読取 ${result.cachedPromptTokens}・" +
                    "キャッシュ書込 ${result.cacheWritePromptTokens}・推論 ${result.reasoningTokens}",
            )
            if (today != null) {
                appendLine(
                    "- 本日($todayDateKey): ${today.calls}回 / $${"%.4f".format(today.costUsd)} / " +
                        "${today.totalTokens} tokens",
                )
            } else {
                appendLine("- 本日($todayDateKey): 記録なし")
            }
            if (limitStatus != null) {
                appendLine("- 制限状態:")
                ApiLimitStatusBuilder.summaryLines(limitStatus).forEach {
                    appendLine("  - $it")
                }
            }
            // Truncated breakdowns must say so: a silent top-8 reads as the
            // full list and the assistant would deny the rest exists.
            fun StringBuilder.appendBuckets(title: String, buckets: List<ApiUsageBucket>) {
                appendLine("- $title（費用順）:")
                buckets.take(8).forEach {
                    appendLine(
                        "  - ${it.label}: ${it.calls}回 / " +
                            "$${"%.4f".format(it.costUsd)} / ${it.totalTokens} tokens",
                    )
                }
                if (buckets.size > 8) {
                    appendLine("  - ほか${buckets.size - 8}件は省略")
                }
            }
            appendBuckets("プロバイダ別", result.byProvider)
            appendBuckets("用途別", result.byPurpose)
            appendBuckets("モデル別", result.byModel)
            appendLine(
                "- 日別（直近${result.byDay.size}日分を集計" +
                    if (result.byDay.size >= MAX_DAYS) {
                        "。日別集計は記録のある直近${MAX_DAYS}日までで、それより前は省略）:"
                    } else {
                        "）:"
                    },
            )
            val shownDays = result.byDay.takeLast(14)
            shownDays.forEach {
                appendLine(
                    "  - ${it.key}: ${it.calls}回 / $${"%.4f".format(it.costUsd)} / " +
                        "${it.totalTokens} tokens",
                )
            }
            if (result.byDay.size > shownDays.size) {
                appendLine("  - ほか${result.byDay.size - shownDays.size}日分は省略")
            }
            appendLine(
                "- 注記: キャッシュ/推論トークンとプロバイダ名は記録開始以降の分のみ。" +
                    "過去分は遡って復元できない。詳細は設定の「API費用アナリティクス」画面で確認できる",
            )
        }.trimEnd()
    }
}
