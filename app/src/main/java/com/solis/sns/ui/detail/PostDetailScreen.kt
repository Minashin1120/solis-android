package com.solis.sns.ui.detail

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.domain.mention.MentionParser
import com.solis.sns.domain.engagement.PostEngagement
import com.solis.sns.domain.thread.ThreadChain
import com.solis.sns.ui.SolisTabIndicator
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.components.SolisAvatar
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisSemanticColors
import com.solis.sns.ui.theme.LocalSolisUiTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailScreen(
    viewModel: SolisViewModel,
    postId: String,
    onBack: () -> Unit,
    onPostClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
    onQuoteClick: (String) -> Unit = {},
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
    val postsById = remember(posts) { posts.associateBy { it.id } }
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

    // Quick-reply composer: same image attachment (max 4, EXIF stripping
    // and pre-publish safety check happen in publishHumanPost) and the
    // same @-mention candidates as the full compose screen.
    var quickReply by remember { mutableStateOf(TextFieldValue("")) }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4),
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = (selectedUris + uris).distinct().take(4)
        }
    }
    val mentionQuery = remember(quickReply) {
        MentionParser.activeQuery(quickReply.text, quickReply.selection.end)
    }
    val mentionCandidates = remember(mentionQuery, accounts, owner) {
        mentionQuery?.let { MentionParser.candidates(it.query, owner?.id, accounts) }.orEmpty()
    }

    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    var engagementSheetTab by remember { mutableStateOf<Int?>(null) }

    val likerAccounts = remember(engagementActors, accountsById) {
        engagementActors?.likerIds?.mapNotNull { accountsById[it] }.orEmpty()
    }
    val reposterAccounts = remember(engagementActors, accountsById) {
        engagementActors?.reposterIds?.mapNotNull { accountsById[it] }.orEmpty()
    }
    val bookmarkerAccounts = remember(engagementActors, accountsById, settings.showBookmarkersInEngagement) {
        if (settings.showBookmarkersInEngagement) {
            engagementActors?.bookmarkerIds?.mapNotNull { accountsById[it] }.orEmpty()
        } else {
            null
        }
    }

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("投稿", fontWeight = uiTokens.topBarTitleWeight) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
            )
        },
        bottomBar = {
            if (post != null) {
                // Edge-to-edge + adjustResize: without imePadding the reply
                // bar stays behind the keyboard instead of moving with it.
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .imePadding(),
                    ) {
                        HorizontalDivider(color = semantic.cardBorder)
                        if (mentionQuery != null && mentionCandidates.isNotEmpty()) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Column {
                                    mentionCandidates.forEach { candidate ->
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    val replacement = "@${candidate.handle} "
                                                    val newText = quickReply.text.replaceRange(
                                                        mentionQuery.range.first,
                                                        mentionQuery.range.last + 1,
                                                        replacement,
                                                    ).take(500)
                                                    val newCursor =
                                                        (mentionQuery.range.first + replacement.length)
                                                            .coerceIn(0, newText.length)
                                                    quickReply = TextFieldValue(newText, TextRange(newCursor))
                                                }
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                        ) {
                                            SolisAvatar(account = candidate, size = 32.dp)
                                            Spacer(Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    candidate.displayName,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                                Text(
                                                    "@${candidate.handle}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (selectedUris.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                selectedUris.forEach { uri ->
                                    Box(modifier = Modifier.size(72.dp)) {
                                        AsyncImage(
                                            model = uri,
                                            contentDescription = "選択画像",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(10.dp)),
                                        )
                                        IconButton(
                                            onClick = { selectedUris = selectedUris - uri },
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(3.dp)
                                                .size(24.dp)
                                                .clip(CircleShape)
                                                .background(semantic.scrim),
                                        ) {
                                            Icon(
                                                Icons.Filled.Close,
                                                contentDescription = "削除",
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    photoPicker.launch(
                                        PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.ImageOnly,
                                        ),
                                    )
                                },
                                enabled = selectedUris.size < 4,
                            ) {
                                Icon(
                                    Icons.Filled.Image,
                                    contentDescription = "写真を追加 (${selectedUris.size}/4)",
                                )
                            }
                            OutlinedTextField(
                                value = quickReply,
                                onValueChange = { if (it.text.length <= 500) quickReply = it },
                                placeholder = { Text("返信をポスト", maxLines = 1) },
                                singleLine = false,
                                maxLines = 4,
                                shape = RoundedCornerShape(24.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    unfocusedBorderColor = Color.Transparent,
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            FilledIconButton(
                                onClick = {
                                    viewModel.publishHumanPost(
                                        context = context,
                                        content = quickReply.text,
                                        photoUris = selectedUris,
                                        replyToPostId = post.id,
                                    ) {
                                        quickReply = TextFieldValue("")
                                        selectedUris = emptyList()
                                    }
                                },
                                enabled = quickReply.text.isNotBlank() || selectedUris.isNotEmpty(),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "返信",
                                )
                            }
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
                contentPadding = PaddingValues(
                    top = if (uiTokens.refresh) 6.dp else 0.dp,
                    bottom = 24.dp,
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(ancestorChain, key = { "chain_${it.id}" }) { chainPost ->
                    val chainAuthor = accountsById[chainPost.authorId] ?: return@items
                    val isTarget = chainPost.id == post.id
                    Column(modifier = solisAnimateItem()) {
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
                            quotedPost = chainPost.quoteOfPostId?.let { postsById[it] },
                            quotedAuthor = chainPost.quoteOfPostId?.let { postsById[it] }?.let { accountsById[it.authorId] },
                            onQuoteClick = { onQuoteClick(chainPost.id) },
                            onQuotedPostClick = { chainPost.quoteOfPostId?.let(onPostClick) },
                            onBookmarkClick = { viewModel.toggleBookmark(chainPost) },
                            onReportClick = { viewModel.openReport(chainPost, chainAuthor) },
                            mentionAccounts = accounts,
                            onMentionClick = onProfileClick,
                            highlighted = isTarget,
                            showDivider = isTarget,
                        )
                        if (!isTarget) {
                            // Visual thread connector down to the next reply in the chain.
                            Box(
                                modifier = Modifier
                                    .padding(start = if (uiTokens.refresh) 48.dp else 36.dp)
                                    .width(2.dp)
                                    .height(14.dp)
                                    .background(semantic.threadLine),
                            )
                        }
                    }
                }

                if (engagementActors != null) {
                    item {
                        EngagementSummaryBar(
                            likeCount = likerAccounts.size,
                            repostCount = reposterAccounts.size,
                            quoteCount = post.quoteCount,
                            bookmarkCount = bookmarkerAccounts?.size,
                            onOpenTab = { tabIndex -> engagementSheetTab = tabIndex },
                        )
                    }
                }

                if (replies.isNotEmpty()) {
                    item {
                        Text(
                            text = "返信 (${replies.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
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
                        quotedPost = reply.quoteOfPostId?.let { postsById[it] },
                        quotedAuthor = reply.quoteOfPostId?.let { postsById[it] }?.let { accountsById[it.authorId] },
                        onQuoteClick = { onQuoteClick(reply.id) },
                        onQuotedPostClick = { reply.quoteOfPostId?.let(onPostClick) },
                        onBookmarkClick = { viewModel.toggleBookmark(reply) },
                        onReportClick = { viewModel.openReport(reply, replyAuthor) },
                        mentionAccounts = accounts,
                        onMentionClick = onProfileClick,
                        modifier = solisAnimateItem(),
                    )
                }
            }
        }
    }

    val initialTab = engagementSheetTab
    if (initialTab != null) {
        EngagementBottomSheet(
            initialTab = initialTab,
            likers = likerAccounts,
            reposters = reposterAccounts,
            bookmarkers = bookmarkerAccounts,
            onDismiss = { engagementSheetTab = null },
            onProfileClick = { accountId ->
                engagementSheetTab = null
                onProfileClick(accountId)
            },
        )
    }
}

/**
 * Compact engagement summary strip right below the focused post.
 * Tapping opens [EngagementBottomSheet] with the full account lists so
 * replies remain immediately reachable without scrolling past long lists.
 */
@Composable
private fun EngagementSummaryBar(
    likeCount: Int,
    repostCount: Int,
    quoteCount: Int,
    bookmarkCount: Int?,
    onOpenTab: (Int) -> Unit,
) {
    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenTab(0) }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                EngagementMetricPill(count = likeCount, label = "いいね", onClick = { onOpenTab(0) })
                EngagementMetricPill(count = repostCount, label = "リポスト", onClick = { onOpenTab(1) })
                if (quoteCount > 0) {
                    EngagementMetricPill(count = quoteCount, label = "引用", onClick = null)
                }
                if (bookmarkCount != null) {
                    EngagementMetricPill(count = bookmarkCount, label = "ブックマーク", onClick = { onOpenTab(2) })
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "エンゲージメント一覧を開く",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }

    if (uiTokens.refresh) {
        Surface(
            shape = RoundedCornerShape(uiTokens.sectionCardCornerRadius),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, semantic.cardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = uiTokens.timelineHorizontalMargin, vertical = 4.dp),
        ) {
            content()
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
        }
    }
}

@Composable
private fun EngagementMetricPill(
    count: Int,
    label: String,
    onClick: (() -> Unit)?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = if (onClick != null) Modifier.clickable { onClick() } else Modifier,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.alignByBaseline(),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

/**
 * Bottom sheet listing who engaged with the tapped post (likers, reposters,
 * and bookmarkers only when [bookmarkers] is non-null).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EngagementBottomSheet(
    initialTab: Int,
    likers: List<AccountEntity>,
    reposters: List<AccountEntity>,
    bookmarkers: List<AccountEntity>?,
    onDismiss: () -> Unit,
    onProfileClick: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val tabs = remember(bookmarkers != null, likers.size, reposters.size, bookmarkers?.size) {
        buildList {
            add("いいね (${likers.size})" to likers)
            add("リポスト (${reposters.size})" to reposters)
            if (bookmarkers != null) {
                add("ブックマーク (${bookmarkers.size})" to bookmarkers)
            }
        }
    }
    var selectedTab by remember(initialTab, tabs.size) {
        mutableIntStateOf(initialTab.coerceIn(0, tabs.lastIndex))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Text(
                text = "エンゲージメント",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.Transparent,
                indicator = { tabPositions ->
                    SolisTabIndicator(tabPositions, selectedTab, rounded = true)
                },
            ) {
                tabs.forEachIndexed { index, (title, _) ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title, maxLines = 1) },
                    )
                }
            }
            val accounts = tabs[selectedTab].second
            if (accounts.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "まだいません",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    items(accounts, key = { it.id }) { account ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onProfileClick(account.id) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            SolisAvatar(account = account, size = 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = account.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "@${account.handle}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
