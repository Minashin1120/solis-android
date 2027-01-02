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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import com.solis.sns.domain.algorithm.SeenPostPolicy
import com.solis.sns.domain.algorithm.SeenVisibilityTracker
import com.solis.sns.ui.SolisTabIndicator
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.NotInterestedPostCard
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.components.SolisBrandMark
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.domain.update.AppUpdateUiState
import com.solis.sns.ui.theme.LocalSolisUiTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    onOpenFeedTuningChat: () -> Unit = {},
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
    val hasOwnerSeenPosts by viewModel.hasOwnerSeenPosts.collectAsState()
    val feedSessionGeneration by viewModel.feedSessionGeneration.collectAsState()
    val hiddenNotInterestedIds by viewModel.hiddenNotInterestedPostIds.collectAsState()
    val feedCache by viewModel.homeFeedCache.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val isRunningCycle by viewModel.isRunningCycle.collectAsState()
    val appUpdateState by viewModel.appUpdateState.collectAsState()
    var isRefreshing by remember { mutableStateOf(false) }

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

    suspend fun computeFeed(tab: Int): List<ScoredPost> = withContext(Dispatchers.Default) {
        val engine = viewModel.container.feedRankingEngine
        val nowMs = System.currentTimeMillis()
        when (tab) {
            0 -> engine.rankForHuman(
                posts = posts,
                analysesByPostId = analysesByPostId,
                accountsById = accountsById,
                weights = activeWeights,
                topicAffinities = topicAffinities
                    .filter { it.topic != FeedPromptTuning.EXPLICIT_PROFILE_KEY }
                    .associate {
                        it.topic.lowercase() to it.effectiveScore(nowMs)
                    },
                authorAffinities = authorAffinities.associate {
                    it.authorId to it.effectiveScore(nowMs)
                },
                followingIds = followingIds,
                seenPostIds = viewModel.fetchOwnerSeenPostIds(),
                notInterestedPosts = notInterestedPosts.associate { it.postId to it.createdAt },
                nowMs = nowMs,
            ).let { ranked ->
                // Prompt tuning is a timeline operation: it bends the
                // For You ranking only, after safety/mute exclusion.
                FeedPromptTuning.apply(
                    ranked,
                    FeedPromptTuning.stateFromProfile(topicAffinities)
                        ?: FeedPromptTuning.decode(settings.feedTuningJson),
                    nowMs,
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

    val feedItems = feedCache[selectedTab].orEmpty()
    val feedLoaded = feedCache.containsKey(selectedTab)
    val forYouNeedsInitialLoad = !feedCache.containsKey(0) ||
        (feedCache[0].isNullOrEmpty() && posts.isNotEmpty())

    // For You (tab 0): rank once on initial load (or once posts first arrive),
    // then keep the exact order and membership fixed until the user explicitly
    // pulls to refresh. In-place updates still refresh counts/analysis/author
    // snapshots and drop deleted/safety-hidden/muted/blocked posts.
    LaunchedEffect(selectedTab, forYouNeedsInitialLoad, posts, accountsById, analysesByPostId) {
        if (selectedTab != 0) return@LaunchedEffect
        if (forYouNeedsInitialLoad) {
            delay(300)
            val result = computeFeed(0)
            viewModel.updateHomeFeedCache(0, result)
        } else {
            val current = feedCache[0].orEmpty()
            val refreshed = FeedOrderStabilizer.refreshInPlace(
                current = current,
                postsById = postsById,
                analysesByPostId = analysesByPostId,
                accountsById = accountsById,
            )
            if (refreshed != current) {
                viewModel.updateHomeFeedCache(0, refreshed)
            }
        }
    }

    // Following (tab 1) and Global (tab 2) remain chronological; stabilize order
    // while scrolled away from the top so background emissions do not jump.
    LaunchedEffect(posts, analysesByPostId, accountsById, followingIds, owner, selectedTab) {
        if (selectedTab == 0) return@LaunchedEffect
        delay(300)
        val tab = selectedTab
        val result = computeFeed(tab)
        val listState = listStates[tab]
        val scrolledAway = listState.firstVisibleItemIndex > 0 ||
            listState.firstVisibleItemScrollOffset > 0
        val stabilized = FeedOrderStabilizer.stabilize(
            previous = feedCache[tab].orEmpty(),
            next = result,
            preserveOrder = scrolledAway,
        )
        viewModel.updateHomeFeedCache(tab, stabilized)
    }

    // Seen tracking for the For You tab only: sample the list layout a
    // few times a second and record posts that stay at least half
    // visible for a continuous second (SeenPostPolicy). Recording does
    // not reshuffle the on-screen list; seen posts drop out of the
    // candidates at the next pull-to-refresh. Following/Global never
    // record seen, so browsing them cannot burn recommendations.
    val seenTracker = remember { SeenVisibilityTracker() }
    LaunchedEffect(feedSessionGeneration) {
        seenTracker.reset()
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(selectedTab, lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                seenTracker.clearPendingVisibility()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            seenTracker.clearPendingVisibility()
        }
    }
    // The sampling loop outlives recompositions; read the latest maps
    // through updated-state holders instead of stale captures.
    val currentPostsById by rememberUpdatedState(postsById)
    val currentHiddenNotInterestedIds by rememberUpdatedState(hiddenNotInterestedIds)
    LaunchedEffect(selectedTab) {
        if (selectedTab != 0) return@LaunchedEffect
        while (true) {
            delay(200)
            val layoutInfo = listStates[0].layoutInfo
            val viewportPx = layoutInfo.viewportEndOffset - layoutInfo.viewportStartOffset
            if (viewportPx <= 0) continue
            val sufficientlyVisibleIds = layoutInfo.visibleItemsInfo.mapNotNull { item ->
                val visiblePx = minOf(item.offset + item.size, layoutInfo.viewportEndOffset) -
                    maxOf(item.offset, layoutInfo.viewportStartOffset)
                if (!SeenPostPolicy.isSufficientlyVisible(visiblePx, item.size, viewportPx)) {
                    return@mapNotNull null
                }
                val rawId = item.key as? String ?: return@mapNotNull null
                val originalId = currentPostsById[rawId]?.repostOfPostId ?: rawId
                if (originalId in currentHiddenNotInterestedIds || rawId in currentHiddenNotInterestedIds) {
                    return@mapNotNull null
                }
                originalId
            }.toSet()
            val newlySeenIds = seenTracker.onSample(
                System.currentTimeMillis(),
                sufficientlyVisibleIds,
            )
            if (newlySeenIds.isNotEmpty()) {
                viewModel.markRecommendedSeen(
                    newlySeenIds.mapNotNull { currentPostsById[it] },
                )
            }
        }
    }

    fun refreshCurrentTab() {
        if (isRefreshing) return
        val tab = selectedTab
        coroutineScope.launch {
            isRefreshing = true
            try {
                if (tab == 0) {
                    viewModel.clearNotInterestedPlaceholders()
                }
                val result = computeFeed(tab)
                viewModel.updateHomeFeedCache(tab, result)
            } finally {
                isRefreshing = false
            }
        }
    }

    // Pinned: a collapsing top bar changes the list viewport height while
    // scrolling, which shifts items and reads as stutter.
    val topBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(topBarScrollBehavior.nestedScrollConnection),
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
                        IconButton(onClick = onOpenFeedTuningChat) {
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
                modifier = Modifier
                    .size(50.dp)
                    .offset(y = 10.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Filled.Add, contentDescription = "投稿する")
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { refreshCurrentTab() },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (feedItems.isEmpty() && !feedLoaded) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else if (feedItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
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
                            text = when {
                                selectedTab == 1 -> "フォロー中の投稿がありません"
                                selectedTab == 0 && hasOwnerSeenPosts ->
                                    "おすすめの未読投稿がありません"
                                else -> "まだ投稿がありません"
                            },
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
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        feedItems,
                        key = { it.post.id },
                        contentType = { scored ->
                            val raw = scored.post
                            val origId = raw.repostOfPostId ?: raw.id
                            if (selectedTab == 0 && (origId in hiddenNotInterestedIds || raw.id in hiddenNotInterestedIds)) {
                                "not-interested"
                            } else if (raw.imageUri != null || (raw.imageUrisJson.isNotBlank() && raw.imageUrisJson != "[]")) {
                                "post-media"
                            } else {
                                "post"
                            }
                        },
                    ) { scored ->
                        val rawPost = postsById[scored.post.id] ?: scored.post
                        val originalPost = rawPost.repostOfPostId?.let { postsById[it] } ?: rawPost
                        val displayAuthor = accountsById[originalPost.authorId] ?: scored.author
                        val repostedBy = if (rawPost.repostOfPostId != null) {
                            accountsById[rawPost.authorId] ?: scored.author
                        } else {
                            null
                        }
                        val isNotInterestedPlaceholder = selectedTab == 0 &&
                            (originalPost.id in hiddenNotInterestedIds || rawPost.id in hiddenNotInterestedIds)

                        if (isNotInterestedPlaceholder) {
                            NotInterestedPostCard(
                                onUndoClick = { viewModel.undoNotInterested(originalPost.id) },
                                modifier = solisAnimateItem(),
                            )
                        } else {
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
                                onReportClick = { viewModel.openReport(originalPost, displayAuthor) },
                                onNotInterestedClick = if (selectedTab == 0 && displayAuthor.id != owner?.id) {
                                    { viewModel.markNotInterested(originalPost) }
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
            }
        }
    }
}
