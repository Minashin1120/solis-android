package com.solis.sns.domain.safety

import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.RouteBlockHistoryEntity
import com.solis.sns.data.local.entity.PostReportEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SafetyFlagStatus

/**
 * Shared counting for the moderation history: [SafetyFlagEntity] rows are the
 * common record behind flag notifications, appeals, the algorithm-insight
 * safety-block count, and the settings moderation history.
 *
 * Provider refusals / 401 / 403 events, moderation-API errors, connection
 * test refusals, and older safety blocks are recorded as
 * [ApiUsageLogEntity] rows. Since DB v13 those rows carry the full refusal
 * detail (HTTP status, reason, circuit-breaker reason, request snapshot)
 * for the on-device moderation history; older rows only have date, purpose,
 * provider, and model. Unlinked rows are listed separately so the
 * historical count does not vanish. AI pre-publish attempts after the first
 * flag record are not listed again: the final flagged candidate is already
 * represented by its flag row, so counting both would double-count one
 * blocked generation.
 *
 * All detail in these records is blacklisted from the settings assistant
 * (see SettingsBlacklist): only aggregate counts ever leave the device.
 */
object SafetyBlockHistory {

    const val PRE_PUBLISH_SAFETY_BLOCK_PURPOSE = "PRE_PUBLISH_SAFETY_BLOCK"

    data class Summary(
        val flagCount: Int,
        val unlinkedUsageLogCount: Int,
        val routeBlockCount: Int = 0,
    ) {
        val totalCount: Int get() = flagCount + unlinkedUsageLogCount
    }

    /**
     * True for usage-log rows that belong in the moderation history:
     * safety blocks, provider safety/policy refusals, 401/403 auth
     * failures, moderation-API errors, and connection-test refusals.
     */
    fun isModerationHistoryLog(log: ApiUsageLogEntity): Boolean =
        log.safetyBlocked ||
            log.refusalReason != null ||
            log.circuitBreakerReason != null ||
            log.httpStatus == 401 ||
            log.httpStatus == 403 ||
            log.failureKind in setOf(
                "AUTH_OR_FORBIDDEN",
                "SAFETY_OR_POLICY_REFUSAL",
                "PRE_PUBLISH_SAFETY_BLOCK",
                "MODERATION_API_ERROR",
                "CONNECTION_TEST_REFUSAL",
            )

    /** Refusal/block usage logs that are not represented by a flag row. */
    fun unlinkedUsageLogs(
        flags: List<SafetyFlagEntity>,
        usageLogs: List<ApiUsageLogEntity>,
    ): List<ApiUsageLogEntity> {
        val earliestFlagAt = flags.minOfOrNull { it.createdAt }
        return usageLogs
            .filter { isModerationHistoryLog(it) }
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
        routeBlocks: List<RouteBlockHistoryEntity> = emptyList(),
    ): Summary = Summary(
        flagCount = flags.size,
        unlinkedUsageLogCount = unlinkedUsageLogs(flags, usageLogs).size,
        routeBlockCount = routeBlocks.size,
    )

    /**
     * Aggregate-only summary for the settings assistant. Counts and category /
     * source / status / outcome tallies only: never a post body, checked
     * text, reason text, score, author, post ID, blocked content, refusal
     * reason, or circuit-breaker reason, because this text is sent to an
     * external model API. Moderation detail is registered in
     * SettingsBlacklist and stays on-device.
     */
    fun assistantSummary(
        flags: List<SafetyFlagEntity>,
        usageLogs: List<ApiUsageLogEntity>,
        routeBlocks: List<RouteBlockHistoryEntity> = emptyList(),
        reports: List<PostReportEntity> = emptyList(),
    ): String {
        val summary = summarize(flags, usageLogs, routeBlocks)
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
            appendLine("# モデレーション履歴サマリー（集計のみ・詳細はブラックリスト）")
            appendLine(
                "- 本文・判定対象テキスト・理由・スコア・対象住民/投稿・遮断内容・" +
                    "拒否理由・サーキットブレーカー停止理由などの詳細はブラックリスト対象で、" +
                    "設定アシスタントには渡されない。以下は件数の集計のみ。",
            )
            appendLine("- 安全ブロック合計: ${summary.totalCount}件")
            appendLine("- フラグ記録（通知・異議申し立て・モデレーション履歴で共通）: ${summary.flagCount}件")
            appendLine("- 旧記録・API拒否/403などフラグ記録に紐づかない使用量ログ: ${summary.unlinkedUsageLogCount}件")
            appendLine("- 遮断履歴: ${summary.routeBlockCount}件")
            appendLine("- 状態別: ${tally(flags.map { it.status })}")
            appendLine("- カテゴリ別: ${tally(flags.map { it.category })}")
            appendLine("- 判定経路別: ${tally(flags.map { it.source })}")
            appendLine("- 遮断カテゴリ別: ${tally(routeBlocks.map { it.category })}")
            appendLine("- 遮断経路別: ${tally(routeBlocks.map { it.route })}")
            appendLine("- 遮断結果別: ${tally(routeBlocks.map { it.outcome })}")
            // Failure-kind tally over moderation-history usage logs only;
            // the kind code is an aggregate label, never the refusal reason.
            appendLine(
                "- API拒否/ブロック種別別: " + tally(
                    usageLogs.filter { isModerationHistoryLog(it) }
                        .mapNotNull { it.failureKind },
                ),
            )
            appendLine("- 異議申し立て可能なフラグ: $appealable" + "件 / 覆ったフラグ: $overturned" + "件")
            appendLine(
                "- 異議申し立て合計: ${flags.sumOf { it.appealCount }}回 / " +
                    "申し立てたフラグ: ${flags.count { it.appealCount > 0 }}件 / " +
                    "最終結果別: ${tally(flags.mapNotNull { it.lastAppealOutcome })}",
            )
            appendLine("- 通報記録: ${reports.size}件")
            appendLine("- 通報状態別: ${tally(reports.map { it.status })}")
            appendLine("- 通報カテゴリ別: ${tally(reports.map { it.category })}")
            appendLine(
                "- 通報判定カテゴリ別: ${tally(reports.mapNotNull { it.verdictCategory })}",
            )
            appendLine("- 詳細の閲覧は設定の「モデレーション履歴」（閲覧のみ・端末内表示）。異議申し立ては通知画面から行う。解除などの管理操作はない。")
        }.trimEnd()
    }
}
