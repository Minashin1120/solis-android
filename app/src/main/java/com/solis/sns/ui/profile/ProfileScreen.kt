package com.solis.sns.ui.profile

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.solis.sns.ui.components.SolisAvatarBanner
import com.solis.sns.ui.components.SolisSectionCard
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisUiTokens

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    viewModel: SolisViewModel,
    accountId: String?, // null = owner's own profile
    showBackButton: Boolean,
    onBack: () -> Unit,
    onPostClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
    onQuoteClick: (String) -> Unit = {},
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

    val uiTokens = LocalSolisUiTokens.current
    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showAccountMenu by remember { mutableStateOf(false) }
    var selectedTab by remember(accountId) { mutableStateOf(ProfilePostTab.POSTS) }
    // null = hidden, true = following list, false = followers list
    var followListMode by remember(accountId) { mutableStateOf<Boolean?>(null) }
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
            SolisTopAppBar(
                title = {
                    Text(
                        text = targetAccount?.displayName ?: "プロフィール",
                        fontWeight = uiTokens.topBarTitleWeight,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                        }
                    }
                },
                actions = {
                    if (targetAccount != null && !isOwnerProfile) {
                        Box {
                            IconButton(onClick = { showAccountMenu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "アカウント操作")
                            }
                            DropdownMenu(
                                expanded = showAccountMenu,
                                onDismissRequest = { showAccountMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(if (targetAccount.isMuted) "ミュート解除" else "ミュート") },
                                    onClick = {
                                        showAccountMenu = false
                                        viewModel.toggleMute(targetAccount.id, targetAccount.isMuted)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (targetAccount.isBlocked) "ブロック解除" else "ブロック") },
                                    onClick = {
                                        showAccountMenu = false
                                        viewModel.toggleBlock(targetAccount.id, targetAccount.isBlocked)
                                    },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            "このアカウントを完全削除",
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = {
                                        showAccountMenu = false
                                        showDeleteConfirm = true
                                    },
                                )
                            }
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
                contentPadding = PaddingValues(bottom = 84.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                item {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SolisAvatarBanner(account = targetAccount, height = 88.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                SolisAvatar(
                                    account = targetAccount,
                                    size = 68.dp,
                                    modifier = Modifier
                                        .offset(y = (-24).dp)
                                        .border(3.dp, MaterialTheme.colorScheme.background, CircleShape),
                                )
                                Box(modifier = Modifier.padding(top = 8.dp)) {
                                    if (isOwnerProfile) {
                                        OutlinedButton(onClick = { showEditDialog = true }) {
                                            Text("プロフィール編集")
                                        }
                                    } else if (isFollowing) {
                                        OutlinedButton(onClick = { viewModel.toggleFollow(targetAccount.id) }) {
                                            Text("フォロー中")
                                        }
                                    } else {
                                        Button(onClick = { viewModel.toggleFollow(targetAccount.id) }) {
                                            Text("フォロー")
                                        }
                                    }
                                }
                            }

                            Column(modifier = Modifier.offset(y = (-12).dp)) {
                                Text(targetAccount.displayName, style = MaterialTheme.typography.headlineSmall)
                                Text(
                                    "@${targetAccount.handle}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            if (!isOwnerProfile && (targetAccount.isMuted || targetAccount.isBlocked)) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (targetAccount.isMuted) {
                                        ProfileStatusBadge("ミュート中")
                                    }
                                    if (targetAccount.isBlocked) {
                                        ProfileStatusBadge("ブロック中", isError = true)
                                    }
                                }
                            }

                            if (targetAccount.bio.isNotBlank()) {
                                Text(targetAccount.bio, style = MaterialTheme.typography.bodyLarge)
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                ProfileStatItem(count = followingCount, label = "フォロー中", onClick = { followListMode = true })
                                ProfileStatItem(count = followersCount, label = "フォロワー", onClick = { followListMode = false })
                                ProfileStatItem(count = accountEntries.size, label = "投稿")
                            }

                            if (settings.debugMode && !isOwnerProfile) {
                                SolisSectionCard {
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
                    if (!uiTokens.refresh) {
                        HorizontalDivider()
                    }
                }

                item {
                    val selectedTabIndex = profileTabs.indexOfFirst { it.first == selectedTab }
                        .coerceAtLeast(0)
                    TabRow(
                        selectedTabIndex = selectedTabIndex,
                        containerColor = if (uiTokens.refresh) {
                            MaterialTheme.colorScheme.background
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        indicator = { tabPositions ->
                            SolisTabIndicator(tabPositions, selectedTabIndex, rounded = uiTokens.refresh)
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
                        quotedPost = displayPost.quoteOfPostId?.let { postsById[it] },
                        quotedAuthor = displayPost.quoteOfPostId?.let { postsById[it] }?.let { accountsById[it.authorId] },
                        onQuoteClick = { onQuoteClick(displayPost.id) },
                        onQuotedPostClick = { displayPost.quoteOfPostId?.let(onPostClick) },
                        onBookmarkClick = { viewModel.toggleBookmark(displayPost) },
                        onReportClick = { viewModel.openReport(displayPost, displayAuthor) },
                        mentionAccounts = accounts,
                        onMentionClick = onProfileClick,
                        modifier = solisAnimateItem(),
                    )
                }
            }
        }
    }

    followListMode?.let { followingMode ->
        if (targetAccount != null) {
            val allAccountsById = remember(accounts, owner) {
                accounts.associateBy { it.id } + listOfNotNull(owner).associateBy { it.id }
            }
            val listAccounts = remember(follows, targetAccount, followingMode, allAccountsById) {
                follows
                    .filter {
                        if (followingMode) it.followerId == targetAccount.id
                        else it.followeeId == targetAccount.id
                    }
                    .mapNotNull { allAccountsById[if (followingMode) it.followeeId else it.followerId] }
                    .distinctBy { it.id }
                    .sortedBy { it.displayName.lowercase() }
            }
            AlertDialog(
                onDismissRequest = { followListMode = null },
                title = { Text(if (followingMode) "フォロー中" else "フォロワー") },
                text = {
                    if (listAccounts.isEmpty()) {
                        Text(if (followingMode) "まだ誰もフォローしていません" else "まだフォロワーがいません")
                    } else {
                        LazyColumn(modifier = Modifier.height(420.dp)) {
                            items(listAccounts, key = { it.id }) { account ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            followListMode = null
                                            onProfileClick(account.id)
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    SolisAvatar(account = account, size = 40.dp)
                                    Column {
                                        Text(
                                            account.displayName,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            "@${account.handle}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { followListMode = null }) { Text("閉じる") }
                },
            )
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

@Composable
private fun ProfileStatItem(count: Int, label: String, onClick: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = if (onClick != null) {
            Modifier.clickable(onClick = onClick).padding(vertical = 4.dp)
        } else {
            Modifier
        },
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.alignByBaseline(),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

@Composable
private fun ProfileStatusBadge(text: String, isError: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (isError) {
            MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (isError) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
