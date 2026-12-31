package com.solis.sns.ui.notifications

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.solis.sns.ui.components.formatRelativeTimeJa
import com.solis.sns.ui.solisAnimateItem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    viewModel: SolisViewModel,
    onPostClick: (String) -> Unit,
    onProfileClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("通知") },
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
                Text(
                    text = "まだ通知はありません",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(notifications, key = { it.id }, contentType = { "notification" }) { notif ->
                    val actor = accountsById[notif.actorAccountId]
                    val actorName = actor?.displayName ?: "ユーザー"
                    val displayPost = NotificationPresentation.displayPost(notif, postsById)
                    val postAuthor = displayPost?.let { accountsById[it.authorId] }

                    Column(modifier = solisAnimateItem()) {
                        NotificationTypeLabel(type = notif.type, actorName = actorName)
                        if (NotificationPresentation.isSafetyNotification(notif.type)) {
                            val flag = notif.safetyFlagId?.let { safetyFlagsById[it] }
                                ?: safetyFlags.firstOrNull { it.postId == notif.targetPostId }
                            val targetPost = notif.targetPostId?.let { postsById[it] }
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
                        } else if (displayPost != null && postAuthor != null) {
                            // Same post card UI as the timeline: avatar, name,
                            // handle, time, body and the action row.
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
                                onBookmarkClick = { viewModel.toggleBookmark(displayPost) },
                                mentionAccounts = accounts,
                                onMentionClick = onProfileClick,
                            )
                        } else {
                            // Follow, or the target post is gone / safety-hidden:
                            // plain actor row, tap goes to the actor profile.
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = actor != null) {
                                        actor?.let { onProfileClick(it.id) }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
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
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                }
            }
        }
    }
}

@Composable
private fun NotificationTypeLabel(type: String, actorName: String) {
    val icon: ImageVector = when (type) {
        "LIKE" -> Icons.Filled.Favorite
        "REPOST" -> Icons.Outlined.Repeat
        "FOLLOW" -> Icons.Outlined.PersonAdd
        "SAFETY_FLAG" -> Icons.Filled.Flag
        "SAFETY_APPEAL_RESULT" -> Icons.Filled.Gavel
        else -> Icons.Outlined.ChatBubbleOutline
    }
    val tint = if (type == "LIKE") {
        Color(0xFFF91880)
    } else if (NotificationPresentation.isSafetyNotification(type)) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(start = 52.dp, top = 10.dp),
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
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
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = actor?.displayName ?: "ユーザー",
                    style = MaterialTheme.typography.bodyMedium,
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
                    text = formatRelativeTimeJa(notification.createdAt),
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
                Text(
                    text = "状態: ${safetyFlagStatusLabel(flag.status)} / " +
                        "異議申し立て ${flag.appealCount}/${SafetyAppealPolicy.MAX_APPEALS}回",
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

private fun safetyFlagStatusLabel(status: String): String = when (status) {
    SafetyFlagStatus.FLAGGED -> "フラグ中（非表示）"
    SafetyFlagStatus.UPHELD -> "再審査でも維持（非表示）"
    SafetyFlagStatus.OVERTURNED -> "覆った（表示中）"
    else -> status
}
