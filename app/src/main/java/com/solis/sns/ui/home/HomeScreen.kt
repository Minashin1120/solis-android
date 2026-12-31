package com.solis.sns.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.solis.sns.domain.algorithm.RankingWeights
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.settings.AppUpdateUiState
import kotlinx.serialization.json.Json

private val homeJson = Json { ignoreUnknownKeys = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: SolisViewModel,
    onComposeClick: () -> Unit,
    onPostClick: (String) -> Unit,
    onReplyClick: (String) -> Unit,
    onProfileClick: (String) -> Unit,
    onSettingsClick: () -> Unit,
) {
    val settings by viewModel.settings.collectAsState()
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
    val isRunningCycle by viewModel.isRunningCycle.collectAsState()
    val appUpdateState by viewModel.appUpdateState.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = For You, 1 = Following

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

    val feedItems = remember(posts, analysesByPostId, accountsById, activeWeights, topicAffinities, authorAffinities, followingIds, owner, selectedTab) {
        val now = System.currentTimeMillis()
        if (selectedTab == 0) {
            viewModel.container.feedRankingEngine.rankForHuman(
                posts = posts,
                analysesByPostId = analysesByPostId,
                accountsById = accountsById,
                weights = activeWeights,
                topicAffinities = topicAffinities.associate { it.topic.lowercase() to it.score },
                authorAffinities = authorAffinities.associate { it.authorId to it.score },
                followingIds = followingIds,
                nowMs = now,
            )
        } else {
            viewModel.container.feedRankingEngine.buildFollowingTimeline(
                posts = posts,
                analysesByPostId = analysesByPostId,
                accountsById = accountsById,
                followingIds = followingIds,
                ownerId = owner?.id,
            )
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text("Solis", fontWeight = FontWeight.Black) },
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
                        IconButton(onClick = onSettingsClick) {
                            BadgedBox(
                                badge = {
                                    if (appUpdateState is AppUpdateUiState.Available ||
                                        appUpdateState is AppUpdateUiState.ReadyToInstall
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
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("おすすめ") })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("フォロー中") })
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
        if (feedItems.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (selectedTab == 0) "まだ投稿がありません" else "フォロー中の投稿がありません",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "最初の投稿をしてみるか、右上の✨ボタン（今すぐAIサイクル実行）で最初のAI住人を呼び出すことができます。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = { viewModel.runSimulationCycleNow() }, enabled = !isRunningCycle) {
                        Text(if (isRunningCycle) "AIサイクル実行中..." else "今すぐAIサイクル実行")
                    }
                    OutlinedButton(onClick = onComposeClick) {
                        Text("最初の投稿を書く")
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                items(feedItems, key = { it.post.id }) { scored ->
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
                        analysis = analysesByPostId[originalPost.id],
                        isLiked = originalPost.id in likedPostIds,
                        isBookmarked = originalPost.id in bookmarkedIds,
                        debugMode = settings.debugMode,
                        onPostClick = { onPostClick(originalPost.id) },
                        onAuthorClick = { onProfileClick(displayAuthor.id) },
                        onLikeClick = { viewModel.toggleLike(originalPost) },
                        onReplyClick = { onReplyClick(originalPost.id) },
                        onRepostClick = { viewModel.repostAsHuman(originalPost) },
                        onBookmarkClick = { viewModel.toggleBookmark(originalPost) },
                        mentionAccounts = accounts,
                        onMentionClick = onProfileClick,
                    )
                }
                item { Spacer(Modifier.height(80.dp)) }
            }
        }
    }
}
