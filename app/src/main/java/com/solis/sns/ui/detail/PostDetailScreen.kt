package com.solis.sns.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.solis.sns.domain.thread.ThreadChain
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.components.PostCard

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
