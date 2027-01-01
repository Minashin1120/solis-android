package com.solis.sns.ui.home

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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.solis.sns.domain.algorithm.FeedOrderStabilizer
import com.solis.sns.domain.algorithm.FeedPromptTuning
import com.solis.sns.domain.algorithm.RankingWeights
import com.solis.sns.domain.algorithm.effectiveScore
import com.solis.sns.domain.algorithm.ScoredPost
import com.solis.sns.ui.SolisTabIndicator
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.components.SolisBrandMark
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.settings.AppUpdateUiState
import com.solis.sns.ui.theme.LocalSolisUiTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private val homeJson = Json { ignoreUnknownKeys = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: SolisViewModel,
    onComposeClick: () -> Unit,
    onPostClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
    onQuoteClick: (String) -> Unit = {},
    onProfileClick: (String) -> Unit,
    onSettingsClick: () -> Unit,
) {
    val settings by viewModel.settings.collectAsState()
    val uiTokens = LocalSolisUiTokens.current
    val owner by viewModel.ownerAccount.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val posts by viewModel.posts.collectAsState()
    val analyses by viewModel.analyses.collectAsState()
    val follows by viewModel.follows.collectAsState()
    val likes by viewModel.likes.collectAsState()
    val bookmarks by viewModel.bookmarks.collectAsState()
    val weightVersions by viewModel.weightVersions.collectAsState()
    val topicAffinities by viewModel.topicAffinities.collectAsState()
    val authorAffinities by viewModel.authorAffinities.collectAsState()
    val notInterestedPosts by viewModel.notInterestedPosts.collectAsState()
    val hiddenNotInterestedIds by viewModel.hiddenNotInterestedPostIds.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val isRunningCycle by viewModel.isRunningCycle.collectAsState()
    val appUpdateState by viewModel.appUpdateState.collectAsState()
    val isFeedPromptSending by viewModel.isFeedPromptSending.collectAsState()
    val pendingFeedTuning by viewModel.pendingFeedTuning.collectAsState()
    var showFeedPromptDialog by rememberSaveable { mutableStateOf(false) }
    var feedPromptInput by rememberSaveable { mutableStateOf("") }

    // Saveable so returning from compose/reply restores the tab and scroll
    // position instead of resetting the timeline to the top.
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = For You, 1 = Following, 2 = Global
    val listStates = listOf(
        rememberSaveable(saver = LazyListState.Saver) { LazyListState() },
        rememberSaveable(saver = LazyListState.Saver) { LazyListState() },
        rememberSaveable(saver = LazyListState.Saver) { LazyListState() },
    )

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val analysesByPostId = remember(analyses) { analyses.associateBy { it.postId } }
    val postsById = remember(posts) { posts.associateBy { it.id } }
    val likedPostIds = remember(likes, owner) {
        val ownerId = owner?.id ?: return@remember emptySet()
        likes.filter { it.accountId == ownerId }.map { it.postId }.toSet()
    }
    val bookmarkedIds = remember(bookmarks) { bookmarks.map { it.postId }.toSet() }
    val followingIds = remember(follows, owner) {
        val ownerId = owner?.id ?: return@remember emptySet()
        follows.filter { it.followerId == ownerId }.map { it.followeeId }.toSet()
    }

    val activeWeights = remember(weightVersions) {
        val active = weightVersions.firstOrNull { it.isActive }
        active?.let { runCatching { homeJson.decodeFromString<RankingWeights>(it.weightsJson) }.getOrNull() }
            ?: RankingWeights()
    }

    // Feed computation runs off the main thread and is debounced: posting
    // triggers several database emissions in a row (insert, reply-count
    // increment, analysis), and re-ranking synchronously on each one while
    // the pop transition runs is what made the timeline stutter. The
    // previous list stays on screen until the new one is ready.
    var feedCache by remember { mutableStateOf(viewModel.homeFeedCache) }
    var lastTuningKey by remember { mutableStateOf<String?>(null) }
    var lastNotInterestedCount by remember { mutableStateOf(-1) }
    // Not-interested taps hide the post immediately for this session; the
    // persisted decaying penalty governs ranking after that.
    val feedItems = feedCache[selectedTab].orEmpty().filter { scored ->
        selectedTab != 0 ||
            (scored.post.id !in hiddenNotInterestedIds &&
                scored.post.repostOfPostId !in hiddenNotInterestedIds)
    }
    val feedLoaded = feedCache.containsKey(selectedTab)
    LaunchedEffect(posts, analysesByPostId, accountsById, activeWeights, topicAffinities, authorAffinities, notInterestedPosts, followingIds, owner, selectedTab, settings.feedTuningJson) {
        delay(300)
        val tab = selectedTab
        val result = withContext(Dispatchers.Default) {
            val engine = viewModel.container.feedRankingEngine
            when (tab) {
                0 -> engine.rankForHuman(
                    posts = posts,
                    analysesByPostId = analysesByPostId,
                    accountsById = accountsById,
                    weights = activeWeights,
                    topicAffinities = topicAffinities.associate {
                        it.topic.lowercase() to it.effectiveScore(System.currentTimeMillis())
                    },
                    authorAffinities = authorAffinities.associate {
                        it.authorId to it.effectiveScore(System.currentTimeMillis())
                    },
                    followingIds = followingIds,
                    notInterestedPosts = notInterestedPosts.associate { it.postId to it.createdAt },
                    nowMs = System.currentTimeMillis(),
                ).let { ranked ->
                    // Prompt tuning is a timeline operation: it bends the
                    // For You ranking only, after safety/mute exclusion.
                    FeedPromptTuning.apply(
                        ranked,
                        FeedPromptTuning.decode(settings.feedTuningJson),
                        System.currentTimeMillis(),
                    )
                }
                1 -> engine.buildFollowingTimeline(
                    posts = posts,
                    analysesByPostId = analysesByPostId,
                    accountsById = accountsById,
                    followingIds = followingIds,
                    ownerId = owner?.id,
                )
                else -> engine.buildGlobalTimeline(
                    posts = posts,
                    analysesByPostId = analysesByPostId,
                    accountsById = accountsById,
                )
            }
        }
        val listState = listStates[tab]
        val scrolledAway = listState.firstVisibleItemIndex > 0 ||
            listState.firstVisibleItemScrollOffset > 0
        // Explicit owner actions (prompt tuning applied, not-interested
        // tapped) must be visible immediately, not after scrolling back
        // to the top: bypass order preservation when either changed.
        val tuningKey = settings.feedTuningJson
        val notInterestedKey = notInterestedPosts.size
        val explicitChange = lastTuningKey != tuningKey ||
            lastNotInterestedCount != notInterestedKey
        lastTuningKey = tuningKey
        lastNotInterestedCount = notInterestedKey
        val stabilized = FeedOrderStabilizer.stabilize(
            previous = feedCache[tab].orEmpty(),
            next = result,
            preserveOrder = scrolledAway && !explicitChange,
        )
        feedCache = feedCache + (tab to stabilized)
        viewModel.homeFeedCache = feedCache
    }

    // Pinned: a collapsing top bar changes the list viewport height while
    // scrolling, which shifts items and reads as stutter.
    val topBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(topBarScrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                SolisTopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SolisBrandMark(
                                size = 20.dp,
                                color = if (uiTokens.refresh) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onBackground
                                },
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Solis", fontWeight = uiTokens.topBarTitleWeight)
                        }
                    },
                    scrollBehavior = topBarScrollBehavior,
                    actions = {
                        IconButton(
                            onClick = { viewModel.runSimulationCycleNow() },
                            enabled = !isRunningCycle,
                        ) {
                            if (isRunningCycle) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.AutoAwesome, contentDescription = "今すぐAIサイクル実行")
                            }
                        }
                        IconButton(onClick = { showFeedPromptDialog = true }) {
                            Icon(
                                Icons.Filled.Tune,
                                contentDescription = "プロンプトでおすすめを調整",
                            )
                        }
                        IconButton(onClick = onSettingsClick) {
                            BadgedBox(
                                badge = {
                                    if (appUpdateState is AppUpdateUiState.Available ||
                                        appUpdateState is AppUpdateUiState.ReadyToInstall ||
                                        appUpdateState is AppUpdateUiState.Installing
                                    ) {
                                        Badge()
                                    }
                                },
                            ) {
                                Icon(Icons.Filled.Settings, contentDescription = "設定")
                            }
                        }
                    },
                )
                if (uiTokens.refresh) {
                    TabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = MaterialTheme.colorScheme.background,
                        indicator = { tabPositions ->
                            SolisTabIndicator(tabPositions, selectedTab, rounded = true)
                        },
                    ) {
                        Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("おすすめ") })
                        Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("フォロー中") })
                        Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("全体") })
                    }
                } else {
                    TabRow(
                        selectedTabIndex = selectedTab,
                        indicator = { tabPositions -> SolisTabIndicator(tabPositions, selectedTab) },
                    ) {
                        Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("おすすめ") })
                        Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("フォロー中") })
                        Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("全体") })
                    }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onComposeClick,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Filled.Add, contentDescription = "投稿する")
            }
        },
    ) { padding ->
        if (feedItems.isEmpty() && !feedLoaded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else if (feedItems.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SolisBrandMark(
                        size = 42.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (selectedTab == 1) "フォロー中の投稿がありません" else "まだ投稿がありません",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "最初の投稿をしてみるか、右上の✨ボタン（今すぐAIサイクル実行）で最初のAI住人を呼び出すことができます。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = { viewModel.runSimulationCycleNow() },
                        enabled = !isRunningCycle,
                        modifier = Modifier.fillMaxWidth(0.75f),
                    ) {
                        Text(if (isRunningCycle) "AIサイクル実行中..." else "今すぐAIサイクル実行")
                    }
                    OutlinedButton(
                        onClick = onComposeClick,
                        modifier = Modifier.fillMaxWidth(0.75f),
                    ) {
                        Text("最初の投稿を書く")
                    }
                }
            }
        } else {
            LazyColumn(
                state = listStates[selectedTab],
                contentPadding = PaddingValues(
                    top = if (uiTokens.refresh) 6.dp else 0.dp,
                    bottom = 88.dp,
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(
                    feedItems,
                    key = { it.post.id },
                    contentType = { scored ->
                        val p = scored.post
                        if (p.imageUri != null || (p.imageUrisJson.isNotBlank() && p.imageUrisJson != "[]")) {
                            "post-media"
                        } else {
                            "post"
                        }
                    },
                ) { scored ->
                    val rawPost = scored.post
                    val originalPost = rawPost.repostOfPostId?.let { postsById[it] } ?: rawPost
                    val displayAuthor = accountsById[originalPost.authorId] ?: scored.author
                    val repostedBy = if (rawPost.repostOfPostId != null) scored.author else null

                    // Dwell-time tracking while card stays composed in viewport
                    DisposableEffect(originalPost.id) {
                        val enterTime = System.currentTimeMillis()
                        onDispose {
                            val dwell = System.currentTimeMillis() - enterTime
                            viewModel.recordDwellTime(originalPost, dwell)
                        }
                    }

                    PostCard(
                        post = originalPost,
                        author = displayAuthor,
                        repostedBy = repostedBy,
                        replyToLabel = if (selectedTab == 2 && rawPost.replyToPostId != null) {
                            val parentAuthorId = postsById[rawPost.replyToPostId]?.authorId
                            val parentHandle = parentAuthorId?.let { accountsById[it]?.handle }
                            if (parentHandle != null) "@$parentHandle への返信" else "返信"
                        } else {
                            null
                        },
                        analysis = analysesByPostId[originalPost.id],
                        isLiked = originalPost.id in likedPostIds,
                        isBookmarked = originalPost.id in bookmarkedIds,
                        debugMode = settings.debugMode,
                        onPostClick = { onPostClick(originalPost.id) },
                        onAuthorClick = { onProfileClick(displayAuthor.id) },
                        onLikeClick = { viewModel.toggleLike(originalPost) },
                        onReplyClick = { onReplyClick(originalPost.id) },
                        onRepostClick = { viewModel.repostAsHuman(originalPost) },
                        quotedPost = originalPost.quoteOfPostId?.let { postsById[it] },
                        quotedAuthor = originalPost.quoteOfPostId?.let { postsById[it] }?.let { accountsById[it.authorId] },
                        onQuoteClick = { onQuoteClick(originalPost.id) },
                        onQuotedPostClick = { originalPost.quoteOfPostId?.let(onPostClick) },
                        onBookmarkClick = { viewModel.toggleBookmark(originalPost) },
                        onNotInterestedClick = if (selectedTab == 0 && displayAuthor.id != owner?.id) {
                            {
                                viewModel.markNotInterested(originalPost)
                                coroutineScope.launch {
                                    val result = snackbarHostState.showSnackbar(
                                        message = "興味なしとして記録しました",
                                        actionLabel = "取り消す",
                                        duration = SnackbarDuration.Short,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        viewModel.undoNotInterested(originalPost.id)
                                    }
                                }
                            }
                        } else {
                            null
                        },
                        mentionAccounts = accounts,
                        onMentionClick = onProfileClick,
                        modifier = solisAnimateItem(),
                    )
                }
            }
        }
    if (showFeedPromptDialog) {
        AlertDialog(
            onDismissRequest = { if (!isFeedPromptSending) showFeedPromptDialog = false },
            title = { Text("プロンプトでおすすめを調整") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "見たい投稿の内容や頻度をそのまま書いてください。" +
                            "例:「コーヒーの投稿をたまーに見せて」「猫だけ見せて」" +
                            "「愚痴は減らして、テックを半分くらい。今日だけ」",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = feedPromptInput,
                        onValueChange = { feedPromptInput = it },
                        placeholder = { Text("例: コーヒーの投稿をたまーに見せて") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        enabled = !isFeedPromptSending,
                    )
                    if (settings.feedPromptModelConfigId.isNullOrBlank()) {
                        Text(
                            "使うモデルが未選択です。設定→アルゴリズム解析・統計で選んでください。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.submitFeedPrompt(feedPromptInput)
                        showFeedPromptDialog = false
                        feedPromptInput = ""
                    },
                    enabled = !isFeedPromptSending && feedPromptInput.isNotBlank(),
                ) {
                    Text(if (isFeedPromptSending) "解釈中..." else "送信")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showFeedPromptDialog = false },
                    enabled = !isFeedPromptSending,
                ) { Text("キャンセル") }
            },
        )
    }

    pendingFeedTuning?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.discardPendingFeedTuning() },
            title = { Text("興味を書き換えますか？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (pending.rules.isEmpty()) {
                        Text("興味の書き換えを解除して通常のおすすめに戻します。")
                    } else {
                        pending.describeJa(System.currentTimeMillis()).forEach { line ->
                            Text("・$line", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.applyPendingFeedTuning() }) {
                    Text("適用する")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.discardPendingFeedTuning() }) {
                    Text("やめる")
                }
            },
        )
    }

    }
}
