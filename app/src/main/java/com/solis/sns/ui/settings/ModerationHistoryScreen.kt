package com.solis.sns.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.PostReportEntity
import com.solis.sns.data.local.entity.PostReportStatus
import com.solis.sns.data.local.entity.RouteBlockHistoryEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SafetyFlagStatus
import com.solis.sns.domain.safety.ReportCategories
import com.solis.sns.domain.safety.SafetyAppealPolicy
import com.solis.sns.domain.safety.SafetyBlockHistory
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.SolisAvatar
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisUiTokens
import kotlinx.serialization.json.Json
import java.text.DateFormat
import java.util.Date

private val moderationJson = Json { ignoreUnknownKeys = true }

private const val UNRECORDED = "記録なし（旧記録）"

/**
 * View-only moderation history with full on-device detail: safety flags
 * (body/checked-text snapshots, scores, appeal and reaction detail), post
 * reports (reporter/author, category, AI-review verdict and model), route
 * blocks (blocked content snapshot, target/alternative, reason, scores),
 * and API refusals / 401 / 403 records (HTTP status, refusal reason,
 * circuit-breaker reason, request snapshot). Nothing is blurred or hidden
 * behind expansion; pre-v13 rows show unrecorded fields as such.
 *
 * There are no management actions here (no unhide/delete): appeals live on
 * the notifications tab. Detail is shown only on this device for the
 * owner's own confirmation, is blacklisted from the settings assistant
 * (aggregate counts only), and is never sent to an external API.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModerationHistoryScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    val flags by viewModel.safetyFlags.collectAsState()
    val reports by viewModel.postReports.collectAsState()
    val routeBlocks by viewModel.routeBlockHistory.collectAsState()
    val usageLogs by viewModel.apiUsageLogs.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val posts by viewModel.posts.collectAsState()

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val postsById = remember(posts) { posts.associateBy { it.id } }
    val unlinkedLogs = remember(flags, usageLogs) {
        SafetyBlockHistory.unlinkedUsageLogs(flags, usageLogs)
    }
    val summary = remember(flags, usageLogs, routeBlocks) {
        SafetyBlockHistory.summarize(flags, usageLogs, routeBlocks)
    }

    val uiTokens = LocalSolisUiTokens.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("モデレーション履歴", fontWeight = uiTokens.topBarTitleWeight) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Spacer(Modifier.height(6.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "安全フィルタ・規約ブロック件数: ${summary.totalCount}件",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "フラグ記録 ${summary.flagCount}件 / 通報記録 ${reports.size}件 / " +
                                "遮断履歴 ${summary.routeBlockCount}件 / " +
                                "旧記録・API拒否/403 ${summary.unlinkedUsageLogCount}件",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "本文・理由・スコア・対象・遮断内容・拒否/停止理由まで、" +
                                "ぼかしや展開なしで全部表示します。閲覧のみで解除などの" +
                                "管理操作はなく、異議申し立ては通知画面から行ってください。" +
                                "詳細表示は本人の確認用として端末内のみで、外部APIへは送られず、" +
                                "設定アシスタントにも集計のみで詳細はブラックリスト対象です。" +
                                "旧記録で残っていない項目は「記録なし」と表示します。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (flags.isEmpty() && reports.isEmpty() && unlinkedLogs.isEmpty() && routeBlocks.isEmpty()) {
                item {
                    Text(
                        "安全ブロックの記録はまだありません。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (flags.isNotEmpty()) {
                item {
                    Text("フラグ記録（${flags.size}件）", style = MaterialTheme.typography.titleSmall)
                }
                items(flags, key = { it.id }, contentType = { "safetyFlag" }) { flag ->
                    SafetyFlagHistoryCard(
                        flag = flag,
                        author = accountsById[flag.authorAccountId],
                        post = postsById[flag.postId],
                        reactionPost = flag.reactionPostId?.let { postsById[it] },
                        reactionAuthor = flag.reactionPostId
                            ?.let { postsById[it] }
                            ?.let { accountsById[it.authorId] },
                    )
                }
            }

            if (reports.isNotEmpty()) {
                item {
                    Text("通報記録（${reports.size}件）", style = MaterialTheme.typography.titleSmall)
                }
                items(reports, key = { it.id }, contentType = { "postReport" }) { report ->
                    PostReportHistoryCard(
                        report = report,
                        reporter = accountsById[report.reporterAccountId],
                        author = accountsById[report.authorAccountId],
                        post = postsById[report.postId],
                        reactionPost = report.reactionPostId?.let { postsById[it] },
                    )
                }
            }

            if (routeBlocks.isNotEmpty()) {
                item {
                    Text("遮断履歴（${routeBlocks.size}件）", style = MaterialTheme.typography.titleSmall)
                }
                items(routeBlocks, key = { it.id }, contentType = { "routeBlock" }) { entry ->
                    RouteBlockHistoryCard(entry)
                }
            }

            if (unlinkedLogs.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "旧記録・API拒否/403（${unlinkedLogs.size}件）",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "フラグ記録に紐づかない安全ブロック、プロバイダーの安全/ポリシー拒否、" +
                                "401/403、モデレーションAPIエラー、接続テスト拒否です。" +
                                "記録されている項目は全部表示し、旧記録で残っていない項目は" +
                                "「記録なし」と明記します（遡って復元できません）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(unlinkedLogs, key = { it.id }, contentType = { "legacySafetyLog" }) { log ->
                    RefusalHistoryCard(log)
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun SafetyFlagHistoryCard(
    flag: SafetyFlagEntity,
    author: AccountEntity?,
    post: PostEntity?,
    reactionPost: PostEntity?,
    reactionAuthor: AccountEntity?,
) {
    val authorName = flag.authorDisplayNameSnapshot ?: author?.displayName
    val authorHandle = flag.authorHandleSnapshot ?: author?.handle
    val body = flag.postContentSnapshot ?: post?.content
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (author != null) {
                        SolisAvatar(account = author, size = 34.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (authorName != null) {
                                "$authorName (@${authorHandle ?: "不明"})"
                            } else {
                                "削除されたアカウント"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${authorKindLabel(flag.authorKindSnapshot, author)} / " +
                                formatDateTime(flag.createdAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Detail("フラグID", flag.id)
                Detail("記録日時", formatDateTime(flag.createdAt))
                Detail("更新日時", formatDateTime(flag.updatedAt))
                Detail("著者アカウントID", flag.authorAccountId)
                Detail(
                    "著者（記録時）",
                    if (authorName != null) {
                        "$authorName (@${authorHandle ?: "不明"})"
                    } else {
                        UNRECORDED
                    },
                )
                Detail(
                    "著者（現在）",
                    author?.let { "${it.displayName} (@${it.handle})" } ?: "削除済み/不明",
                )
                Detail("著者種別", authorKindLabel(flag.authorKindSnapshot, author))
                Detail("投稿ID", flag.postId)
                Detail(
                    "投稿の現在状態",
                    if (post != null) "存在する（安全非表示=${post.isHiddenBySafety}）" else "削除済み",
                )
                Detail(
                    "投稿種別",
                    postKindLabel(flag.postKindSnapshot ?: post?.let { postKindSnapshot(it) }),
                )
                Detail(
                    "投稿日時",
                    (flag.postCreatedAtSnapshot ?: post?.createdAt)
                        ?.let { formatDateTime(it) } ?: UNRECORDED,
                )
                Detail(
                    "生成モデル",
                    flag.postGeneratedByModelLabelSnapshot
                        ?: post?.generatedByModelLabel
                        ?: "記録なし（人間/MCP投稿、または旧記録）",
                )
                Detail(
                    "画像枚数",
                    (flag.postImageCountSnapshot ?: post?.let { imageCount(it) })
                        ?.let { "${it}枚" } ?: UNRECORDED,
                )
                Detail(
                    "AI生成画像",
                    (flag.postIsAiGeneratedImageSnapshot ?: post?.isAiGeneratedImage)
                        ?.let { if (it) "はい" else "いいえ" } ?: UNRECORDED,
                )
                Detail(
                    "返信先投稿ID",
                    flag.postReplyToPostIdSnapshot ?: post?.replyToPostId ?: "なし",
                )
                Detail(
                    "リポスト元投稿ID",
                    flag.postRepostOfPostIdSnapshot ?: post?.repostOfPostId ?: "なし",
                )
                Detail(
                    "引用元投稿ID",
                    flag.postQuoteOfPostIdSnapshot ?: post?.quoteOfPostId ?: "なし",
                )
                Detail("カテゴリ", flag.category)
                Detail("判定経路", flag.source)
                Detail("理由", flag.reason)
                Detail("状態", "${flagStatusLabel(flag.status)}（${flag.status}）")
                ScoreDetails(
                    sexualScore = flag.sexualScore ?: post?.moderationSexualScore,
                    harassmentScore = flag.harassmentScore ?: post?.moderationHarassmentScore,
                    categoryScoresJson = flag.categoryScoresJson,
                    flaggedCategoriesJson = flag.flaggedCategoriesJson,
                    moderationProviderModelLabel = flag.moderationProviderModelLabel,
                )
                Detail(
                    "異議申し立て",
                    "${flag.appealCount}/${SafetyAppealPolicy.MAX_APPEALS}回" +
                        "（申し立て可能=${SafetyAppealPolicy.canAppeal(flag)}）",
                )
                Detail("最終異議申し立て日時", flag.lastAppealAt?.let { formatDateTime(it) } ?: "なし")
                Detail("解決日時", flag.resolvedAt?.let { formatDateTime(it) } ?: "なし")
                Detail(
                    "最終異議申し立て試行日時",
                    flag.lastAppealAttemptAt?.let { formatDateTime(it) } ?: UNRECORDED,
                )
                Detail("最終異議申し立て結果", flag.lastAppealOutcome ?: UNRECORDED)
                Detail("最終異議申し立て詳細", flag.lastAppealDetail ?: UNRECORDED)
                Detail("副作用適用済み", flag.sideEffectsApplied.toString())
                Detail("住民反応の対象", flag.reactionEligible.toString())
                Detail("住民反応処理済み", flag.isReactionProcessed.toString())
                Detail("住民反応日時", flag.reactedAt?.let { formatDateTime(it) } ?: "なし")
                Detail("住民の反応投稿ID", flag.reactionPostId ?: "なし")
                if (flag.reactionPostId != null) {
                    val reactionName = flag.reactionAuthorDisplayNameSnapshot
                        ?: reactionAuthor?.displayName
                    val reactionHandle = flag.reactionAuthorHandleSnapshot
                        ?: reactionAuthor?.handle
                    Detail(
                        "反応した住民",
                        if (reactionName != null) {
                            "$reactionName (@${reactionHandle ?: "不明"})"
                        } else {
                            UNRECORDED
                        },
                    )
                    Detail(
                        "反応投稿日時",
                        (flag.reactionPostCreatedAtSnapshot ?: reactionPost?.createdAt)
                            ?.let { formatDateTime(it) } ?: UNRECORDED,
                    )
                    BodyBlock(
                        label = "反応投稿本文（端末内表示のみ）",
                        body = flag.reactionPostContentSnapshot ?: reactionPost?.content,
                    )
                }
                BodyBlock(label = "本文（端末内表示のみ）", body = body)
                val checked = flag.checkedContentSnapshot
                if (checked != null && checked != body) {
                    BodyBlock(label = "判定対象テキスト（端末内表示のみ）", body = checked)
                } else if (checked == null) {
                    Detail("判定対象テキスト", "$UNRECORDED（本文と同一かは不明）")
                }
            }
        }
    }
}


@Composable
private fun PostReportHistoryCard(
    report: PostReportEntity,
    reporter: AccountEntity?,
    author: AccountEntity?,
    post: PostEntity?,
    reactionPost: PostEntity?,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "通報: ${ReportCategories.labelJa(report.category)}" +
                        "（${report.category}）/ ${reportStatusLabel(report.status)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Detail("通報ID", report.id)
                Detail("通報日時", formatDateTime(report.createdAt))
                Detail("更新日時", formatDateTime(report.updatedAt))
                Detail(
                    "通報者",
                    reporter?.let { "${it.displayName} (@${it.handle})" }
                        ?: "削除済み/不明（${report.reporterAccountId}）",
                )
                Detail(
                    "対象著者",
                    author?.let { "${it.displayName} (@${it.handle})" }
                        ?: "削除済み/不明（${report.authorAccountId}）",
                )
                Detail("対象投稿ID", report.postId)
                Detail(
                    "対象投稿の現在状態",
                    if (post != null) {
                        "存在する（安全非表示=${post.isHiddenBySafety}）"
                    } else {
                        "削除済み"
                    },
                )
                Detail("対象投稿本文", post?.content ?: "削除済み/不明")
                Detail("状態", "${reportStatusLabel(report.status)}（${report.status}）")
                Detail(
                    "判定カテゴリ",
                    report.verdictCategory?.let {
                        "${ReportCategories.labelJa(it)}（$it）"
                    } ?: "未判定",
                )
                Detail("審査理由", report.reviewReason ?: "未判定")
                Detail(
                    "審査確信度",
                    report.reviewConfidence?.let { "%.2f".format(it) } ?: "未判定",
                )
                Detail("審査モデル", report.reviewModelLabel ?: "未判定")
                Detail("安全フラグID", report.safetyFlagId ?: "なし")
                Detail("審査試行回数", report.reviewAttempts.toString())
                Detail(
                    "次回審査再試行日時",
                    report.nextReviewAt?.let { formatDateTime(it) } ?: "なし",
                )
                Detail("直近の審査エラー", report.lastReviewError ?: "なし")
                Detail("解決日時", report.resolvedAt?.let { formatDateTime(it) } ?: "なし")
                Detail("住民反応処理済み", report.isReactionProcessed.toString())
                Detail("住民反応日時", report.reactedAt?.let { formatDateTime(it) } ?: "なし")
                Detail("住民の反応投稿ID", report.reactionPostId ?: "なし")
                if (reactionPost != null) {
                    Detail("住民の反応投稿本文", reactionPost.content)
                }
            }
        }
    }
}

private fun reportStatusLabel(status: String): String = when (status) {
    PostReportStatus.PENDING -> "審査待ち"
    PostReportStatus.VIOLATION -> "違反（非表示）"
    PostReportStatus.NO_VIOLATION -> "違反なし"
    else -> status
}

@Composable
private fun RouteBlockHistoryCard(entry: RouteBlockHistoryEntity) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "${entry.route} → ${entry.targetLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Detail("遮断ID", entry.id)
                Detail("日時", formatDateTime(entry.createdAt))
                Detail("経路", entry.route)
                Detail("結果", "${routeOutcomeLabel(entry.outcome)}（${entry.outcome}）")
                Detail("カテゴリ", entry.category)
                Detail("遮断スコア", entry.score?.let { formatScore(it) } ?: "なし/記録なし")
                Detail("理由", entry.reason ?: UNRECORDED)
                Detail("対象（表示名）", entry.targetLabel)
                Detail("対象プロバイダーID", entry.targetProviderId ?: UNRECORDED)
                Detail("対象プロバイダー種別", entry.targetProviderType ?: UNRECORDED)
                Detail("対象プロバイダー名", entry.targetProviderName ?: UNRECORDED)
                Detail("対象モデル", entry.targetModelId ?: UNRECORDED)
                Detail("代替先（表示名）", entry.alternativeLabel ?: "なし")
                Detail("代替プロバイダーID", entry.alternativeProviderId ?: "なし")
                Detail("代替プロバイダー種別", entry.alternativeProviderType ?: "なし")
                Detail("代替プロバイダー名", entry.alternativeProviderName ?: "なし")
                Detail("代替モデル", entry.alternativeModelId ?: "なし")
                ScoreDetails(
                    sexualScore = entry.sexualScore,
                    harassmentScore = entry.harassmentScore,
                    categoryScoresJson = entry.categoryScoresJson,
                    flaggedCategoriesJson = entry.flaggedCategoriesJson,
                    moderationProviderModelLabel = entry.moderationProviderModelLabel,
                )
                Detail(
                    "モデレーション実行",
                    entry.moderationCheckedByApi?.toString() ?: UNRECORDED,
                )
                Detail(
                    "遮断対象の画像枚数",
                    entry.contentImageCount?.let { "${it}枚" } ?: UNRECORDED,
                )
                Detail("遮断対象メタデータ", entry.contentMetadata ?: UNRECORDED)
                BodyBlock(label = "遮断対象コンテンツ本文（端末内表示のみ）", body = entry.contentSnapshot)
            }
        }
    }
}

@Composable
private fun RefusalHistoryCard(log: ApiUsageLogEntity) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    formatDateTime(log.createdAt),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Detail("記録ID", log.id)
                Detail("日時", formatDateTime(log.createdAt))
                Detail("用途", log.purpose)
                Detail("プロバイダーID", log.providerId)
                Detail("プロバイダー種別", log.providerType.ifBlank { UNRECORDED })
                Detail(
                    "プロバイダー名",
                    log.providerName.ifBlank { log.providerType.ifBlank { log.providerId } },
                )
                Detail("モデル", log.modelId)
                Detail("成功", log.success.toString())
                Detail("安全ブロック", log.safetyBlocked.toString())
                Detail("失敗種別", log.failureKind ?: UNRECORDED)
                Detail("HTTPステータス", log.httpStatus?.toString() ?: UNRECORDED)
                Detail("拒否理由", log.refusalReason ?: UNRECORDED)
                Detail("サーキットブレーカー停止理由", log.circuitBreakerReason ?: UNRECORDED)
                Detail("安全カテゴリ", log.safetyCategory ?: UNRECORDED)
                Detail("判定経路", log.safetySource ?: UNRECORDED)
                ScoreDetails(
                    sexualScore = log.sexualScore,
                    harassmentScore = log.harassmentScore,
                    categoryScoresJson = log.categoryScoresJson,
                    flaggedCategoriesJson = log.flaggedCategoriesJson,
                    moderationProviderModelLabel = log.moderationProviderModelLabel,
                )
                Detail(
                    "送信内容の画像枚数",
                    log.contentImageCount?.let { "${it}枚" } ?: UNRECORDED,
                )
                Detail("送信内容メタデータ", log.contentMetadata ?: UNRECORDED)
                BodyBlock(label = "送信内容本文（端末内表示のみ）", body = log.contentSnapshot)
            }
        }
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Text(
        text = "$label: $value",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun BodyBlock(label: String, body: String?) {
    Text(
        text = "$label:",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = when {
            body == null -> UNRECORDED
            body.isBlank() -> "（本文なし・画像のみ）"
            else -> body
        },
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun ScoreDetails(
    sexualScore: Double?,
    harassmentScore: Double?,
    categoryScoresJson: String?,
    flaggedCategoriesJson: String?,
    moderationProviderModelLabel: String?,
) {
    Detail("sexualスコア", sexualScore?.let { formatScore(it) } ?: UNRECORDED)
    Detail("harassmentスコア", harassmentScore?.let { formatScore(it) } ?: UNRECORDED)
    val scores = parseCategoryScores(categoryScoresJson)
    Detail(
        "全カテゴリスコア",
        if (scores.isEmpty()) {
            UNRECORDED
        } else {
            scores.entries.sortedBy { it.key }
                .joinToString(", ") { "${it.key}=${formatScore(it.value)}" }
        },
    )
    val flagged = parseStringList(flaggedCategoriesJson)
    Detail(
        "検出カテゴリ（全部）",
        if (flagged.isEmpty()) UNRECORDED else flagged.joinToString(", "),
    )
    Detail("判定モデル", moderationProviderModelLabel ?: UNRECORDED)
}

private fun parseCategoryScores(jsonText: String?): Map<String, Double> =
    jsonText?.let {
        runCatching { moderationJson.decodeFromString<Map<String, Double>>(it) }
            .getOrDefault(emptyMap())
    } ?: emptyMap()

private fun parseStringList(jsonText: String?): List<String> =
    jsonText?.let {
        runCatching { moderationJson.decodeFromString<List<String>>(it) }
            .getOrDefault(emptyList())
    } ?: emptyList()

private fun formatScore(score: Double): String = "%.4f".format(score)

private fun authorKindLabel(kindSnapshot: String?, author: AccountEntity?): String =
    when (kindSnapshot) {
        "HUMAN_OWNER" -> "人間オーナー"
        "EXTERNAL_AGENT" -> "外部MCPエージェント"
        "AI_RESIDENT" -> "AI住民"
        else -> when {
            author == null -> "不明"
            author.isHumanOwner -> "人間オーナー"
            author.isExternalAgent -> "外部MCPエージェント"
            else -> "AI住民"
        }
    }

private fun postKindSnapshot(post: PostEntity): String {
    val kinds = buildList {
        if (post.repostOfPostId != null) add("REPOST")
        if (post.replyToPostId != null) add("REPLY")
        if (post.quoteOfPostId != null) add("QUOTE")
    }
    return if (kinds.isEmpty()) "NORMAL" else kinds.joinToString("+")
}

private fun postKindLabel(kind: String?): String = when (kind) {
    null -> UNRECORDED
    "NORMAL" -> "通常投稿"
    else -> kind.split("+").joinToString("+") {
        when (it) {
            "REPOST" -> "リポスト"
            "REPLY" -> "返信"
            "QUOTE" -> "引用"
            else -> it
        }
    } + "（$kind）"
}

private fun flagStatusLabel(status: String): String = when (status) {
    SafetyFlagStatus.FLAGGED -> "フラグ中（非表示）"
    SafetyFlagStatus.UPHELD -> "再審査でも維持（非表示）"
    SafetyFlagStatus.OVERTURNED -> "覆った（表示中）"
    else -> status
}

private fun routeOutcomeLabel(outcome: String): String = when (outcome) {
    "SKIPPED" -> "生成スキップ"
    "REROUTED" -> "代替へ振替"
    "STOPPED" -> "停止"
    else -> outcome
}

private fun imageCount(post: PostEntity): Int {
    val paths = runCatching { moderationJson.decodeFromString<List<String>>(post.imageUrisJson) }
        .getOrDefault(emptyList())
        .filter { it.isNotBlank() }
    return if (paths.isNotEmpty()) {
        paths.size
    } else if (!post.imageUri.isNullOrBlank()) {
        1
    } else {
        0
    }
}

private fun formatDateTime(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMs))
