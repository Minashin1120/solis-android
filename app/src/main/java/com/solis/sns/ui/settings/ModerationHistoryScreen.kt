package com.solis.sns.ui.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SafetyFlagStatus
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

/**
 * View-only moderation history. Flag rows are the same records used by flag
 * notifications and appeals; tapping a row expands its detail. There are no
 * management actions here (no unhide/delete): appeals live on the
 * notifications tab. A flagged post body is shown only on this device for
 * the owner's own confirmation and is never sent to an external API.
 *
 * Safety blocks from before flag records existed survive only as
 * `api_usage_logs.safetyBlocked` rows (date, purpose, provider, model). They
 * are listed separately as legacy/API-refusal records; their author, reason
 * category, and body were never recorded and cannot be reconstructed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModerationHistoryScreen(
    viewModel: SolisViewModel,
    onBack: () -> Unit,
) {
    val flags by viewModel.safetyFlags.collectAsState()
    val routeBlocks by viewModel.routeBlockHistory.collectAsState()
    val usageLogs by viewModel.apiUsageLogs.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val posts by viewModel.posts.collectAsState()

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val postsById = remember(posts) { posts.associateBy { it.id } }
    val unlinkedLogs = remember(flags, usageLogs) {
        SafetyBlockHistory.unlinkedUsageLogs(flags, usageLogs)
    }
    val summary = remember(flags, usageLogs) {
        SafetyBlockHistory.summarize(flags, usageLogs)
    }
    var expandedFlagId by remember { mutableStateOf<String?>(null) }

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
                            "フラグ記録 ${summary.flagCount}件 / " +
                                "旧記録・API安全拒否 ${summary.unlinkedUsageLogCount}件",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "閲覧のみです。解除などの管理操作はありません。" +
                                "異議申し立ては通知画面から行ってください。" +
                                "本文表示は本人の確認用として端末内のみで、外部APIへは送られません。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (flags.isEmpty() && unlinkedLogs.isEmpty() && routeBlocks.isEmpty()) {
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
                        expanded = expandedFlagId == flag.id,
                        onToggle = {
                            expandedFlagId = if (expandedFlagId == flag.id) null else flag.id
                        },
                    )
                }
            }

            if (routeBlocks.isNotEmpty()) {
                item {
                    Text("遮断履歴（${routeBlocks.size}件）", style = MaterialTheme.typography.titleSmall)
                }
                items(routeBlocks, key = { it.id }, contentType = { "routeBlock" }) { entry ->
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
                                "${entry.route} → ${entry.targetLabel}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "理由: ${entry.category}" +
                                    (entry.score?.let { " (score ${"%.2f".format(it)})" } ?: "") +
                                    " / 結果: ${entry.outcome}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                DateFormat.getDateTimeInstance().format(Date(entry.createdAt)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (unlinkedLogs.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "旧記録・API安全拒否（${unlinkedLogs.size}件）",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            "フラグ記録が残る前のブロックや、プロバイダーの安全拒否です。" +
                                "日時・用途・プロバイダ・モデルだけが記録されており、" +
                                "誰の・どの投稿か、理由カテゴリ、本文は残っていないため遡れません。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(unlinkedLogs, key = { it.id }, contentType = { "legacySafetyLog" }) { log ->
                    LegacySafetyLogCard(log = log)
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
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() },
    ) {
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
                        text = author?.let { "${it.displayName} (@${it.handle})" }
                            ?: "削除されたアカウント",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "${authorKindLabel(author)} / ${formatDateTime(flag.createdAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) {
                        Icons.Filled.KeyboardArrowDown
                    } else {
                        Icons.AutoMirrored.Filled.KeyboardArrowRight
                    },
                    contentDescription = if (expanded) "詳細を閉じる" else "詳細を開く",
                )
            }
            Text(
                text = "カテゴリ: ${flag.category} / 判定経路: ${flag.source} / " +
                    "状態: ${flagStatusLabel(flag.status)}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "理由: ${flag.reason}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (expanded) {
                Text(
                    text = "異議申し立て: ${flag.appealCount}/${SafetyAppealPolicy.MAX_APPEALS}回" +
                        (flag.lastAppealAt?.let { "（最終 ${formatDateTime(it)}）" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (post == null) {
                    Text(
                        text = "対象投稿は削除されているため、本文は表示できません。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        text = "対象: ${postKindLabel(post)} / 投稿ID: ${post.id}" +
                            (post.generatedByModelLabel?.let { " / 生成モデル: $it" } ?: "") +
                            " / 画像: ${imageCount(post)}枚",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "本文（端末内表示のみ）:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = post.content.ifBlank { "（本文なし・画像のみの投稿）" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (flag.reactionPostId != null) {
                    Text(
                        text = "住民の反応投稿ID: ${flag.reactionPostId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun LegacySafetyLogCard(log: ApiUsageLogEntity) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = formatDateTime(log.createdAt),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "用途: ${log.purpose}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "プロバイダ: ${log.providerName.ifBlank { log.providerType.ifBlank { log.providerId } }}" +
                    " / モデル: ${log.modelId}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "対象・理由カテゴリ・本文の記録なし（遡れません）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun authorKindLabel(author: AccountEntity?): String = when {
    author == null -> "不明"
    author.isHumanOwner -> "人間オーナー"
    author.isExternalAgent -> "外部MCPエージェント"
    else -> "AI住民"
}

private fun postKindLabel(post: PostEntity): String = when {
    post.repostOfPostId != null -> "リポスト"
    post.replyToPostId != null -> "返信"
    else -> "通常投稿"
}

private fun flagStatusLabel(status: String): String = when (status) {
    SafetyFlagStatus.FLAGGED -> "フラグ中（非表示）"
    SafetyFlagStatus.UPHELD -> "再審査でも維持（非表示）"
    SafetyFlagStatus.OVERTURNED -> "覆った（表示中）"
    else -> status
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
