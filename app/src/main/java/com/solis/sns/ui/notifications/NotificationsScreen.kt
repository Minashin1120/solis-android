package com.solis.sns.ui.notifications

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.dp
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.components.SolisAvatar
import com.solis.sns.ui.components.formatRelativeTimeJa

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    viewModel: SolisViewModel,
    onPostClick: (String) -> Unit,
    onProfileClick: (String) -> Unit,
) {
    val notifications by viewModel.ownerNotifications.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val accountsById = remember(accounts) { accounts.associateBy { it.id } }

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
                items(notifications, key = { it.id }) { notif ->
                    val actor = accountsById[notif.actorAccountId]
                    val actionText = when (notif.type) {
                        "LIKE" -> "があなたの投稿にいいねしました"
                        "REPLY" -> "があなたの投稿に返信しました"
                        "REPOST" -> "があなたの投稿をリポストしました"
                        "FOLLOW" -> "があなたをフォローしました"
                        "MENTION" -> "があなたをメンションしました"
                        else -> "がリアクションしました"
                    }
                    Row(
                        modifier = solisAnimateItem()
                            .fillMaxWidth()
                            .clickable {
                                if (!notif.targetPostId.isNullOrBlank()) {
                                    onPostClick(notif.targetPostId)
                                } else if (actor != null) {
                                    onProfileClick(actor.id)
                                }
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
                                text = "${actor?.displayName ?: "ユーザー"}$actionText",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = formatRelativeTimeJa(notif.createdAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                }
            }
        }
    }
}
