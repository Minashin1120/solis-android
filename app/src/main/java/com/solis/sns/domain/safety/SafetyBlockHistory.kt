package com.solis.sns.domain.safety

import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SafetyFlagStatus

/**
 * Shared counting for the moderation history: [SafetyFlagEntity] rows are the
 * common record behind flag notifications, appeals, the algorithm-insight
 * safety-block count, and the settings moderation history.
 *
 * Older safety blocks were recorded only as `api_usage_logs.safetyBlocked`
 * rows (date, purpose, provider, model — no author, category, reason, or
 * body), and provider safety refusals still only produce such a log row.
 * Those unlinked rows are listed separately so the historical count does not
 * vanish. AI pre-publish attempts after the first flag record are not listed
 * again: the final flagged candidate is already represented by its flag row,
 * so counting both would double-count one blocked generation.
 */
object SafetyBlockHistory {

    const val PRE_PUBLISH_SAFETY_BLOCK_PURPOSE = "PRE_PUBLISH_SAFETY_BLOCK"

    data class Summary(
        val flagCount: Int,
        val unlinkedUsageLogCount: Int,
    ) {
        val totalCount: Int get() = flagCount + unlinkedUsageLogCount
    }

    /** Safety-blocked usage logs that are not represented by a flag row. */
    fun unlinkedUsageLogs(
        flags: List<SafetyFlagEntity>,
        usageLogs: List<ApiUsageLogEntity>,
    ): List<ApiUsageLogEntity> {
        val earliestFlagAt = flags.minOfOrNull { it.createdAt }
        return usageLogs
            .filter { it.safetyBlocked }
            .filterNot { log ->
                earliestFlagAt != null &&
                    log.purpose == PRE_PUBLISH_SAFETY_BLOCK_PURPOSE &&
                    log.createdAt >= earliestFlagAt
            }
            .sortedByDescending { it.createdAt }
    }

    fun summarize(
        flags: List<SafetyFlagEntity>,
        usageLogs: List<ApiUsageLogEntity>,
    ): Summary = Summary(
        flagCount = flags.size,
        unlinkedUsageLogCount = unlinkedUsageLogs(flags, usageLogs).size,
    )

    /**
     * Aggregate-only summary for the settings assistant. Counts and category /
     * source / status tallies only: never a post body, reason text, author, or
     * post ID, because this text is sent to an external model API.
     */
    fun assistantSummary(
        flags: List<SafetyFlagEntity>,
        usageLogs: List<ApiUsageLogEntity>,
    ): String {
        val summary = summarize(flags, usageLogs)
        fun tally(values: List<String>): String =
            if (values.isEmpty()) {
                "なし"
            } else {
                values.groupingBy { it }.eachCount().entries
                    .sortedByDescending { it.value }
                    .joinToString("、") { "${it.key} ${it.value}件" }
            }
        val appealable = flags.count { SafetyAppealPolicy.canAppeal(it) }
        val overturned = flags.count { it.status == SafetyFlagStatus.OVERTURNED }
        return buildString {
            appendLine("# モデレーション履歴サマリー（集計のみ・本文なし）")
            appendLine("- 安全ブロック合計: ${summary.totalCount}件")
            appendLine("- フラグ記録（通知・異議申し立て・モデレーション履歴で共通）: ${summary.flagCount}件")
            appendLine("- 旧記録・API安全拒否などフラグ記録に紐づかない使用量ログ: ${summary.unlinkedUsageLogCount}件（日時・用途・プロバイダ・モデルのみで、対象・理由・本文は記録されていない）")
            appendLine("- 状態別: ${tally(flags.map { it.status })}")
            appendLine("- カテゴリ別: ${tally(flags.map { it.category })}")
            appendLine("- 判定経路別: ${tally(flags.map { it.source })}")
            appendLine("- 異議申し立て可能なフラグ: ${appealable}件 / 覆ったフラグ: ${overturned}件")
            appendLine("- 詳細の閲覧は設定の「モデレーション履歴」（閲覧のみ）。異議申し立ては通知画面から行う。解除などの管理操作はない。")
        }.trimEnd()
    }
}
