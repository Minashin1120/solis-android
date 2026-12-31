package com.solis.sns.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.solis.sns.domain.profile.ProfileCollectionFilter
import com.solis.sns.domain.profile.ProfilePostFilter
import com.solis.sns.domain.profile.ProfilePostTab
import com.solis.sns.domain.simulation.InstantResponderPolicy
import com.solis.sns.ui.SolisTabIndicator
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.DebugPill
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.components.SolisAvatar

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    viewModel: SolisViewModel,
    accountId: String?, // null = owner's own profile
    showBackButton: Boolean,
    onBack: () -> Unit,
    onPostClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
    onProfileClick: (String) -> Unit,
) {
    val settings by viewModel.settings.collectAsState()
    val owner by viewModel.ownerAccount.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val posts by viewModel.posts.collectAsState()
    val analyses by viewModel.analyses.collectAsState()
    val follows by viewModel.follows.collectAsState()
    val likes by viewModel.likes.collectAsState()
    val bookmarks by viewModel.bookmarks.collectAsState()

    val targetAccount = remember(accountId, owner, accounts) {
        if (accountId == null) owner else accounts.firstOrNull { it.id == accountId }
    }
    val isOwnerProfile = targetAccount?.isHumanOwner == true

    val followingCount = remember(follows, targetAccount) {
        follows.count { it.followerId == targetAccount?.id }
    }
    val followersCount = remember(follows, targetAccount) {
        follows.count { it.followeeId == targetAccount?.id }
    }
    val isFollowing = remember(follows, owner, targetAccount) {
        val oId = owner?.id ?: return@remember false
        val tId = targetAccount?.id ?: return@remember false
        follows.any { it.followerId == oId && it.followeeId == tId }
    }
    val accountEntries = remember(posts, targetAccount) {
        val id = targetAccount?.id ?: return@remember emptyList()
        posts.filter { it.authorId == id && !it.isHiddenBySafety }
    }
    val postsById = remember(posts) { posts.associateBy { it.id } }
    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val analysesByPostId = remember(analyses) { analyses.associateBy { it.postId } }
    val likedIds = remember(likes, owner) {
        val id = owner?.id ?: return@remember emptySet()
        likes.filter { it.accountId == id }.map { it.postId }.toSet()
    }
    val bookmarkedIds = remember(bookmarks) { bookmarks.map { it.postId }.toSet() }

    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var selectedTab by remember(accountId) { mutableStateOf(ProfilePostTab.POSTS) }
    val visibleEntries = remember(posts, targetAccount, selectedTab, likes, bookmarks, isOwnerProfile) {
        val id = targetAccount?.id ?: return@remember emptyList()
        when (selectedTab) {
            // Likes/bookmarks are the owner's private collections; they are
            // only ever resolved on the owner's own profile.
            ProfilePostTab.LIKES ->
                if (isOwnerProfile) ProfileCollectionFilter.likedPosts(posts, likes, id) else emptyList()
            ProfilePostTab.BOOKMARKS ->
                if (isOwnerProfile) ProfileCollectionFilter.bookmarkedPosts(posts, bookmarks) else emptyList()
            else -> ProfilePostFilter.postsForTab(posts, id, selectedTab)
        }
    }
    val profileTabs = remember(isOwnerProfile) {
        if (isOwnerProfile) {
            listOf(
                ProfilePostTab.POSTS to "投稿",
                ProfilePostTab.REPLIES to "返信",
                ProfilePostTab.LIKES to "いいね",
                ProfilePostTab.BOOKMARKS to "ブックマーク",
            )
        } else {
            listOf(
                ProfilePostTab.POSTS to "投稿",
                ProfilePostTab.REPLIES to "返信",
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(targetAccount?.displayName ?: "プロフィール") },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (targetAccount == null) {
            Column(modifier = Modifier.padding(padding).padding(24.dp)) {
                Text("アカウントが見つかりません")
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SolisAvatar(account = targetAccount, size = 64.dp)
                            if (isOwnerProfile) {
                                OutlinedButton(onClick = { showEditDialog = true }) {
                                    Text("プロフィール編集")
                                }
                            } else {
                                Button(onClick = { viewModel.toggleFollow(targetAccount.id) }) {
                                    Text(if (isFollowing) "フォロー中" else "フォロー")
                                }
                            }
                        }

                        Column {
                            Text(targetAccount.displayName, style = MaterialTheme.typography.headlineSmall)
                            Text(
                                "@${targetAccount.handle}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (targetAccount.bio.isNotBlank()) {
                            Text(targetAccount.bio, style = MaterialTheme.typography.bodyLarge)
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Text("$followingCount フォロー中", style = MaterialTheme.typography.bodySmall)
                            Text("$followersCount フォロワー", style = MaterialTheme.typography.bodySmall)
                            Text("${accountEntries.size} 投稿", style = MaterialTheme.typography.bodySmall)
                        }

                        if (!isOwnerProfile) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { viewModel.toggleMute(targetAccount.id, targetAccount.isMuted) }) {
                                    Text(if (targetAccount.isMuted) "ミュート解除" else "ミュート")
                                }
                                OutlinedButton(onClick = { viewModel.toggleBlock(targetAccount.id, targetAccount.isBlocked) }) {
                                    Text(if (targetAccount.isBlocked) "ブロック解除" else "ブロック")
                                }
                                OutlinedButton(
                                    onClick = { showDeleteConfirm = true },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                ) {
                                    Text("このアカウントを完全削除")
                                }
                            }
                        }

                        if (settings.debugMode && !isOwnerProfile) {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        DebugPill(if (targetAccount.isExternalAgent) "外部MCPエージェント" else "自律AI住人")
                                        DebugPill(targetAccount.archetypeCategory)
                                        if (InstantResponderPolicy.isInstantResponder(targetAccount)) {
                                            DebugPill("即レス")
                                        }
                                        targetAccount.assignedModelConfigId?.let { DebugPill(it) }
                                    }
                                    Text(
                                        text = "興味トピック: ${targetAccount.interestTopicsJson}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "活動時間帯: ${targetAccount.activeHoursJson}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                }

                item {
                    val selectedTabIndex = profileTabs.indexOfFirst { it.first == selectedTab }
                        .coerceAtLeast(0)
                    TabRow(
                        selectedTabIndex = selectedTabIndex,
                        indicator = { tabPositions ->
                            SolisTabIndicator(tabPositions, selectedTabIndex)
                        },
                    ) {
                        profileTabs.forEach { (tab, label) ->
                            Tab(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                text = { Text(label) },
                            )
                        }
                    }
                }

                if (visibleEntries.isEmpty()) {
                    item {
                        Text(
                            text = when (selectedTab) {
                                ProfilePostTab.POSTS -> "まだ投稿がありません"
                                ProfilePostTab.REPLIES -> "まだ返信がありません"
                                ProfilePostTab.LIKES -> "まだいいねした投稿がありません"
                                ProfilePostTab.BOOKMARKS -> "まだブックマークした投稿がありません"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }

                items(visibleEntries, key = { it.id }) { entry ->
                    val originalPost = entry.repostOfPostId?.let { postsById[it] }
                    val displayPost = originalPost ?: entry
                    val displayAuthor = accountsById[displayPost.authorId] ?: targetAccount
                    PostCard(
                        post = displayPost,
                        author = displayAuthor,
                        repostedBy = if (originalPost != null) {
                            accountsById[entry.authorId] ?: targetAccount
                        } else {
                            null
                        },
                        analysis = analysesByPostId[displayPost.id],
                        isLiked = displayPost.id in likedIds,
                        isBookmarked = displayPost.id in bookmarkedIds,
                        debugMode = settings.debugMode,
                        onPostClick = { onPostClick(displayPost.id) },
                        onAuthorClick = { onProfileClick(displayAuthor.id) },
                        onLikeClick = { viewModel.toggleLike(displayPost) },
                        onReplyClick = { onReplyClick(displayPost.id) },
                        onRepostClick = { viewModel.repostAsHuman(displayPost) },
                        onBookmarkClick = { viewModel.toggleBookmark(displayPost) },
                        mentionAccounts = accounts,
                        onMentionClick = onProfileClick,
                        modifier = solisAnimateItem(),
                    )
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }

    if (showEditDialog && targetAccount != null && isOwnerProfile) {
        var nameInput by remember { mutableStateOf(targetAccount.displayName) }
        var bioInput by remember { mutableStateOf(targetAccount.bio) }
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text("プロフィールを編集") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("表示名") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = bioInput,
                        onValueChange = { bioInput = it },
                        label = { Text("自己紹介") },
                        maxLines = 4,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createOrUpdateOwnerAccount(nameInput, targetAccount.handle, bioInput) {
                        showEditDialog = false
                    }
                }) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) { Text("キャンセル") }
            },
        )
    }

    if (showDeleteConfirm && targetAccount != null && !isOwnerProfile) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("アカウントを完全削除しますか？") },
            text = {
                Text("${targetAccount.displayName} (@${targetAccount.handle}) とその投稿・いいね・フォロー・連携MCPトークンをすべて削除します。AI住人の人数枠も1つ空きます。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteNonHumanAccount(targetAccount.id) {
                            showDeleteConfirm = false
                            onBack()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("完全削除")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("キャンセル") }
            },
        )
    }
}
