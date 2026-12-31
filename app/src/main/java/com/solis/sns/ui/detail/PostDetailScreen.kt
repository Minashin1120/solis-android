package com.solis.sns.ui.detail

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.domain.engagement.PostEngagement
import com.solis.sns.domain.thread.ThreadChain
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.components.SolisAvatar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailScreen(
    viewModel: SolisViewModel,
    postId: String,
    onBack: () -> Unit,
    onPostClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
    onProfileClick: (String) -> Unit,
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val owner by viewModel.ownerAccount.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val posts by viewModel.posts.collectAsState()
    val analyses by viewModel.analyses.collectAsState()
    val likes by viewModel.likes.collectAsState()
    val bookmarks by viewModel.bookmarks.collectAsState()

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val analysesByPostId = remember(analyses) { analyses.associateBy { it.postId } }
    val post = remember(posts, postId) {
        posts.firstOrNull { it.id == postId && !it.isHiddenBySafety }
    }
    // Root post -> ... -> tapped post, so the conversation context above the
    // tapped reply is visible instead of starting mid-thread.
    val ancestorChain = remember(posts, postId) {
        ThreadChain.ancestorChain(posts.associateBy { it.id }, postId)
    }
    val targetIndex = (ancestorChain.size - 1).coerceAtLeast(0)
    val listState = rememberLazyListState()
    LaunchedEffect(postId, ancestorChain.size) {
        if (ancestorChain.size > 1) {
            listState.scrollToItem(targetIndex)
        }
    }
    // Opening the detail view is a mild positive interest signal.
    LaunchedEffect(post?.id) {
        post?.let { viewModel.recordDetailOpen(it) }
    }
    val replies = remember(posts, postId) {
        posts.filter { it.replyToPostId == postId && !it.isHiddenBySafety }.sortedBy { it.createdAt }
    }
    val likedPostIds = remember(likes, owner) {
        val id = owner?.id ?: return@remember emptySet()
        likes.filter { it.accountId == id }.map { it.postId }.toSet()
    }
    val bookmarkedIds = remember(bookmarks) { bookmarks.map { it.postId }.toSet() }
    // Who engaged with the tapped post. Bookmarkers are listed only when
    // the owner turned that setting on (default off: bookmarks private).
    val engagementActors = remember(post, likes, posts, bookmarks, owner, settings.showBookmarkersInEngagement) {
        post?.let {
            PostEngagement.actors(
                post = it,
                likes = likes,
                posts = posts,
                bookmarks = bookmarks,
                ownerAccountId = owner?.id,
                showBookmarkers = settings.showBookmarkersInEngagement,
            )
        }
    }

    var quickReply by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("投稿") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
            )
        },
        bottomBar = {
            if (post != null) {
                Column {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = quickReply,
                            onValueChange = { if (it.length <= 500) quickReply = it },
                            placeholder = { Text("返信をポスト") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                viewModel.publishHumanPost(
                                    context = context,
                                    content = quickReply,
                                    photoUris = emptyList(),
                                    replyToPostId = post.id,
                                ) { quickReply = "" }
                            },
                            enabled = quickReply.isNotBlank(),
                        ) {
                            Text("返信")
                        }
                    }
                }
            }
        },
    ) { padding ->
        if (post == null) {
            Column(modifier = Modifier.padding(padding).padding(24.dp)) {
                Text("投稿が見つかりませんでした")
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(ancestorChain, key = { "chain_${it.id}" }) { chainPost ->
                    val chainAuthor = accountsById[chainPost.authorId] ?: return@items
                    val isTarget = chainPost.id == post.id
                    PostCard(
                        post = chainPost,
                        author = chainAuthor,
                        analysis = analysesByPostId[chainPost.id],
                        isLiked = chainPost.id in likedPostIds,
                        isBookmarked = chainPost.id in bookmarkedIds,
                        debugMode = settings.debugMode,
                        onPostClick = { if (!isTarget) onPostClick(chainPost.id) },
                        onAuthorClick = { onProfileClick(chainAuthor.id) },
                        onLikeClick = { viewModel.toggleLike(chainPost) },
                        onReplyClick = { onReplyClick(chainPost.id) },
                        onRepostClick = { viewModel.repostAsHuman(chainPost) },
                        onBookmarkClick = { viewModel.toggleBookmark(chainPost) },
                        mentionAccounts = accounts,
                        onMentionClick = onProfileClick,
                        modifier = solisAnimateItem().then(
                            if (isTarget) {
                                Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                            } else {
                                Modifier
                            },
                        ),
                    )
                    if (!isTarget) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 52.dp),
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }

                if (engagementActors != null) {
                    item {
                        EngagementSection(
                            likers = engagementActors.likerIds.mapNotNull { accountsById[it] },
                            reposters = engagementActors.reposterIds.mapNotNull { accountsById[it] },
                            bookmarkers = if (settings.showBookmarkersInEngagement) {
                                engagementActors.bookmarkerIds.mapNotNull { accountsById[it] }
                            } else {
                                null
                            },
                            onProfileClick = onProfileClick,
                        )
                    }
                }

                if (replies.isNotEmpty()) {
                    item {
                        Text(
                            text = "返信 (${replies.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }

                items(replies, key = { it.id }) { reply ->
                    val replyAuthor = accountsById[reply.authorId] ?: return@items
                    PostCard(
                        post = reply,
                        author = replyAuthor,
                        analysis = analysesByPostId[reply.id],
                        isLiked = reply.id in likedPostIds,
                        isBookmarked = reply.id in bookmarkedIds,
                        debugMode = settings.debugMode,
                        onPostClick = { onPostClick(reply.id) },
                        onAuthorClick = { onProfileClick(replyAuthor.id) },
                        onLikeClick = { viewModel.toggleLike(reply) },
                        onReplyClick = { onReplyClick(reply.id) },
                        onRepostClick = { viewModel.repostAsHuman(reply) },
                        onBookmarkClick = { viewModel.toggleBookmark(reply) },
                        mentionAccounts = accounts,
                        onMentionClick = onProfileClick,
                        modifier = solisAnimateItem(),
                    )
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }
}

/**
 * Who engaged with the tapped post: plain account rows (avatar, name,
 * handle) grouped by like / repost / bookmark, in the same design
 * language as the rest of the detail screen. No charts or metrics.
 * [bookmarkers] is null when the owner keeps bookmarks private.
 */
@Composable
private fun EngagementSection(
    likers: List<AccountEntity>,
    reposters: List<AccountEntity>,
    bookmarkers: List<AccountEntity>?,
    onProfileClick: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = "エンゲージメント",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        EngagementGroup("いいねした人", likers, onProfileClick)
        EngagementGroup("リポストした人", reposters, onProfileClick)
        if (bookmarkers != null) {
            EngagementGroup("ブックマークした人", bookmarkers, onProfileClick)
        }
        HorizontalDivider(
            modifier = Modifier.padding(top = 8.dp),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
private fun EngagementGroup(
    title: String,
    accounts: List<AccountEntity>,
    onProfileClick: (String) -> Unit,
) {
    Text(
        text = "$title (${accounts.size})",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
    if (accounts.isEmpty()) {
        Text(
            text = "まだいません",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        )
    }
    accounts.forEach { account ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onProfileClick(account.id) }
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            SolisAvatar(account = account, size = 32.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                text = account.displayName,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "@${account.handle}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
