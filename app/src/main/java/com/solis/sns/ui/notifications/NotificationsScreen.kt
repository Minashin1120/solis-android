package com.solis.sns.ui.notifications

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SafetyFlagStatus
import com.solis.sns.domain.notification.NotificationPresentation
import com.solis.sns.domain.safety.SafetyAppealPolicy
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.components.SolisAvatar
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.components.formatRelativeTimeJa
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.theme.LocalSolisSemanticColors
import com.solis.sns.ui.theme.LocalSolisUiTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    viewModel: SolisViewModel,
    onPostClick: (String) -> Unit,
    onProfileClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
    onQuoteClick: (String) -> Unit = {},
) {
    val notifications by viewModel.ownerNotifications.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val posts by viewModel.posts.collectAsState()
    val analyses by viewModel.analyses.collectAsState()
    val likes by viewModel.likes.collectAsState()
    val bookmarks by viewModel.bookmarks.collectAsState()
    val owner by viewModel.ownerAccount.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val safetyFlags by viewModel.safetyFlags.collectAsState()
    val appealingFlagIds by viewModel.appealingFlagIds.collectAsState()

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val postsById = remember(posts) { posts.associateBy { it.id } }
    val analysesByPostId = remember(analyses) { analyses.associateBy { it.postId } }
    val likedPostIds = remember(likes, owner) {
        val ownerId = owner?.id ?: return@remember emptySet()
        likes.filter { it.accountId == ownerId }.map { it.postId }.toSet()
    }
    val bookmarkedIds = remember(bookmarks) { bookmarks.map { it.postId }.toSet() }
    val safetyFlagsById = remember(safetyFlags) { safetyFlags.associateBy { it.id } }

    LaunchedEffect(Unit) {
        viewModel.markNotificationsRead()
    }

    val uiTokens = LocalSolisUiTokens.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("通知", fontWeight = uiTokens.topBarTitleWeight) },
                actions = {
                    if (notifications.isNotEmpty()) {
                        TextButton(onClick = { viewModel.markNotificationsRead() }) {
                            Text("すべて既読")
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (notifications.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsNone,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(40.dp),
                    )
                    Text(
                        text = "まだ通知はありません",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    top = if (uiTokens.refresh) 6.dp else 0.dp,
                    bottom = 84.dp,
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(notifications, key = { it.id }, contentType = { "notification" }) { notif ->
                    val actor = accountsById[notif.actorAccountId]
                    val actorName = actor?.displayName ?: "ユーザー"
                    val displayPost = NotificationPresentation.displayPost(notif, postsById)
                    val postAuthor = displayPost?.let { accountsById[it.authorId] }

                    if (NotificationPresentation.isSafetyNotification(notif.type)) {
                        val flag = notif.safetyFlagId?.let { safetyFlagsById[it] }
                            ?: safetyFlags.firstOrNull { it.postId == notif.targetPostId }
                        val targetPost = notif.targetPostId?.let { postsById[it] }
                        NotificationCardShell(modifier = solisAnimateItem()) {
                            NotificationTypeLabel(type = notif.type, actorName = actorName)
                            Spacer(Modifier.height(6.dp))
                            SafetyNotificationCard(
                                notification = notif,
                                actor = actor,
                                flag = flag,
                                isAppealing = flag != null && flag.id in appealingFlagIds,
                                onAppeal = { flag?.let { viewModel.appealSafetyFlag(it.id) } },
                                onOpenPost = if (targetPost != null && !targetPost.isHiddenBySafety) {
                                    ({ onPostClick(targetPost.id) })
                                } else {
                                    null
                                },
                                onProfileClick = actor?.let { a -> ({ onProfileClick(a.id) }) },
                            )
                        }
                        if (uiTokens.useCardDividers) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                        }
                    } else if (displayPost != null && postAuthor != null) {
                        // Same post card UI as the timeline, with the notification
                        // type header embedded neatly inside the card frame.
                        PostCard(
                            post = displayPost,
                            author = postAuthor,
                            analysis = analysesByPostId[displayPost.id],
                            isLiked = displayPost.id in likedPostIds,
                            isBookmarked = displayPost.id in bookmarkedIds,
                            debugMode = settings.debugMode,
                            onPostClick = { onPostClick(displayPost.id) },
                            onAuthorClick = { onProfileClick(postAuthor.id) },
                            onLikeClick = { viewModel.toggleLike(displayPost) },
                            onReplyClick = { onReplyClick(displayPost.id) },
                            onRepostClick = { viewModel.repostAsHuman(displayPost) },
                            quotedPost = displayPost.quoteOfPostId?.let { postsById[it] },
                            quotedAuthor = displayPost.quoteOfPostId?.let { postsById[it] }?.let { accountsById[it.authorId] },
                            onQuoteClick = { onQuoteClick(displayPost.id) },
                            onQuotedPostClick = { displayPost.quoteOfPostId?.let(onPostClick) },
                            onBookmarkClick = { viewModel.toggleBookmark(displayPost) },
                            onReportClick = { viewModel.openReport(displayPost, postAuthor) },
                            mentionAccounts = accounts,
                            onMentionClick = onProfileClick,
                            headerBanner = {
                                NotificationTypeLabel(
                                    type = notif.type,
                                    actorName = actorName,
                                    indented = true,
                                )
                            },
                            modifier = solisAnimateItem(),
                        )
                    } else {
                        // Follow, or the target post is gone / safety-hidden:
                        // plain actor row, tap goes to the actor profile.
                        NotificationCardShell(
                            modifier = solisAnimateItem(),
                            onClick = actor?.let { a -> ({ onProfileClick(a.id) }) },
                        ) {
                            NotificationTypeLabel(type = notif.type, actorName = actorName)
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (actor != null) {
                                    SolisAvatar(account = actor, size = 38.dp)
                                    Spacer(Modifier.width(12.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = NotificationPresentation.fallbackText(notif.type, actorName),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    val reportDetail = notif.detail
                                    if ((NotificationPresentation.isReportNotification(notif.type) ||
                                            notif.type == "ANALYSIS_QUEUED") &&
                                        !reportDetail.isNullOrBlank()
                                    ) {
                                        Text(
                                            text = reportDetail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    val actorBio = actor?.bio
                                    if (notif.type == "FOLLOW" && !actorBio.isNullOrBlank()) {
                                        Text(
                                            text = actorBio,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                        )
                                    }
                                    Text(
                                        text = formatRelativeTimeJa(notif.createdAt),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (uiTokens.useCardDividers) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationCardShell(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    val cardShape = RoundedCornerShape(uiTokens.postCardCornerRadius)
    if (uiTokens.refresh) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(
                    horizontal = uiTokens.timelineHorizontalMargin,
                    vertical = uiTokens.postCardVerticalMargin,
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, semantic.cardBorder, cardShape)
                    .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
                    .padding(
                        horizontal = uiTokens.postCardHorizontalPadding,
                        vertical = uiTokens.postCardVerticalPadding,
                    ),
            ) {
                content()
            }
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun NotificationTypeLabel(
    type: String,
    actorName: String,
    indented: Boolean = false,
) {
    val semantic = LocalSolisSemanticColors.current
    val icon: ImageVector = when (type) {
        "LIKE" -> Icons.Filled.Favorite
        "REPOST", "QUOTE" -> Icons.Outlined.Repeat
        "FOLLOW" -> Icons.Outlined.PersonAdd
        "SAFETY_FLAG", "REPORT" -> Icons.Filled.Flag
        "SAFETY_APPEAL_RESULT", "REPORT_RESULT" -> Icons.Filled.Gavel
        else -> Icons.Outlined.ChatBubbleOutline
    }
    val tint = when {
        type == "LIKE" -> semantic.likeActive
        type == "REPOST" || type == "QUOTE" -> semantic.repostActive
        NotificationPresentation.isSafetyNotification(type) ||
            NotificationPresentation.isReportNotification(type) ->
            MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = if (indented) 36.dp else 0.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = NotificationPresentation.label(type, actorName),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Safety-flag notification in the same card-like layout as post
 * notifications (avatar, name, handle, time), but metadata only: the flagged
 * post body is never shown here. The appeal button is the only management
 * action; the settings moderation history is view-only.
 */
@Composable
private fun SafetyNotificationCard(
    notification: NotificationEntity,
    actor: AccountEntity?,
    flag: SafetyFlagEntity?,
    isAppealing: Boolean,
    onAppeal: () -> Unit,
    onOpenPost: (() -> Unit)?,
    onProfileClick: (() -> Unit)?,
) {
    Row(modifier = Modifier.fillMaxWidth()) {
        if (actor != null) {
            Box(
                modifier = Modifier.clickable(enabled = onProfileClick != null) {
                    onProfileClick?.invoke()
                },
            ) {
                SolisAvatar(account = actor, size = 38.dp)
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = actor?.displayName ?: "ユーザー",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (actor != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "@${actor.handle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "· ${formatRelativeTimeJa(notification.createdAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = NotificationPresentation.fallbackText(
                    notification.type,
                    actor?.displayName ?: "ユーザー",
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (flag != null) {
                val isOverturned = flag.status == SafetyFlagStatus.OVERTURNED
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isOverturned) {
                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f)
                    } else {
                        MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                    },
                    contentColor = if (isOverturned) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                ) {
                    Text(
                        text = "${safetyFlagStatusLabel(flag.status)} · 異議申し立て ${flag.appealCount}/${SafetyAppealPolicy.MAX_APPEALS}回",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(
                    text = "カテゴリ: ${flag.category} / 判定経路: ${flag.source}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "理由: ${flag.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                notification.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "フラグ記録が見つかりません（投稿が削除された可能性があります）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if ((flag != null && SafetyAppealPolicy.canAppeal(flag)) || onOpenPost != null) {
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (flag != null && SafetyAppealPolicy.canAppeal(flag)) {
                        Button(
                            onClick = onAppeal,
                            enabled = !isAppealing,
                        ) {
                            Text(if (isAppealing) "再審査中..." else "異議申し立て")
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    if (onOpenPost != null) {
                        TextButton(onClick = onOpenPost) {
                            Text("投稿を見る")
                        }
                    }
                }
            }
        }
    }
}

private fun safetyFlagStatusLabel(status: String): String = when (status) {
    SafetyFlagStatus.FLAGGED -> "フラグ中（非表示）"
    SafetyFlagStatus.UPHELD -> "再審査でも維持（非表示）"
    SafetyFlagStatus.OVERTURNED -> "覆った（表示中）"
    else -> status
}
