package com.solis.sns.ui.explore

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.solisAnimateItem
import com.solis.sns.ui.components.PostCard
import com.solis.sns.ui.components.SolisSectionCard
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisUiTokens

/**
 * Local-only instant search + Trends + Search History (saved for deferred AI topic generation).
 * Never calls external LLM APIs during search.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExploreScreen(
    viewModel: SolisViewModel,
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
    val likes by viewModel.likes.collectAsState()
    val bookmarks by viewModel.bookmarks.collectAsState()
    val searchHistory by viewModel.searchHistory.collectAsState()

    var query by remember { mutableStateOf("") }
    var submittedQuery by remember { mutableStateOf("") }

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val analysesByPostId = remember(analyses) { analyses.associateBy { it.postId } }
    val likedIds = remember(likes, owner) {
        val id = owner?.id ?: return@remember emptySet()
        likes.filter { it.accountId == id }.map { it.postId }.toSet()
    }
    val bookmarkedIds = remember(bookmarks) { bookmarks.map { it.postId }.toSet() }

    val postsById = remember(posts) { posts.associateBy { it.id } }
    val topTrends = remember(analyses, postsById) {
        analyses
            .filter { postsById[it.postId]?.isHiddenBySafety != true }
            .flatMap { viewModel.container.feedRankingEngine.parseTopics(it.topicsJson) }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(10)
    }

    val matchingPosts = remember(posts, analysesByPostId, accountsById, submittedQuery) {
        val q = submittedQuery.trim()
        if (q.isBlank()) return@remember emptyList()
        posts.filter { p ->
            if (p.isHiddenBySafety) return@filter false
            if (p.repostOfPostId?.let { postsById[it]?.isHiddenBySafety } == true) {
                return@filter false
            }
            val author = accountsById[p.authorId]
            if (author?.isBlocked == true) return@filter false
            val topics = viewModel.container.feedRankingEngine.parseTopics(analysesByPostId[p.id]?.topicsJson)
            p.content.contains(q, ignoreCase = true) ||
                topics.any { it.contains(q, ignoreCase = true) } ||
                author?.displayName?.contains(q, ignoreCase = true) == true
        }
    }

    fun executeSearch(q: String) {
        val trimmed = q.trim()
        query = trimmed
        submittedQuery = trimmed
        if (trimmed.length >= 2) {
            viewModel.saveSearchHistory(trimmed)
        }
    }

    val uiTokens = LocalSolisUiTokens.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = { Text("検索・トレンド", fontWeight = uiTokens.topBarTitleWeight) },
            )
        },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(bottom = 84.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            item {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            if (it.isBlank()) submittedQuery = ""
                        },
                        placeholder = { Text("キーワードを検索（ローカル即時検索）") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = ""; submittedQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "クリア")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            unfocusedBorderColor = Color.Transparent,
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { executeSearch(query) }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (submittedQuery.isNotBlank()) {
                item {
                    Text(
                        text = "「$submittedQuery」の検索結果 (${matchingPosts.size}件)",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                if (matchingPosts.isEmpty()) {
                    item {
                        SolisSectionCard(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "一致する投稿はまだありません。安全なキーワードであれば検索履歴に記録され、今後のAIサイクルで関連投稿が生まれることがあります。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(matchingPosts, key = { it.id }) { post ->
                        val author = accountsById[post.authorId] ?: return@items
                        PostCard(
                            post = post,
                            author = author,
                            analysis = analysesByPostId[post.id],
                            isLiked = post.id in likedIds,
                            isBookmarked = post.id in bookmarkedIds,
                            debugMode = settings.debugMode,
                            onPostClick = { onPostClick(post.id) },
                            onAuthorClick = { onProfileClick(author.id) },
                            onLikeClick = { viewModel.toggleLike(post) },
                            onReplyClick = { onReplyClick(post.id) },
                            onRepostClick = { viewModel.repostAsHuman(post) },
                            quotedPost = post.quoteOfPostId?.let { postsById[it] },
                            quotedAuthor = post.quoteOfPostId?.let { postsById[it] }?.let { accountsById[it.authorId] },
                            onQuoteClick = { onQuoteClick(post.id) },
                            onQuotedPostClick = { post.quoteOfPostId?.let(onPostClick) },
                            onBookmarkClick = { viewModel.toggleBookmark(post) },
                            onReportClick = { viewModel.openReport(post, author) },
                            mentionAccounts = accounts,
                            onMentionClick = onProfileClick,
                            modifier = solisAnimateItem(),
                        )
                    }
                }
            } else {
                if (topTrends.isNotEmpty()) {
                    item {
                        val trendHorizontalPadding = if (uiTokens.refresh) uiTokens.timelineHorizontalMargin else 16.dp
                        SolisSectionCard(
                            modifier = Modifier.padding(horizontal = trendHorizontalPadding, vertical = 6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.TrendingUp,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text("いまのローカル・トレンド", style = MaterialTheme.typography.titleSmall)
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                topTrends.forEach { (topic, count) ->
                                    AssistChip(
                                        onClick = { executeSearch(topic) },
                                        label = { Text("#$topic ($count)") },
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("検索履歴 (${searchHistory.size})", style = MaterialTheme.typography.titleSmall)
                            if (searchHistory.isNotEmpty()) {
                                TextButton(onClick = { viewModel.clearAllSearchHistory() }) {
                                    Text("すべて削除")
                                }
                            }
                        }
                        Text(
                            text = if (settings.searchHistoryDeferredGenEnabled) {
                                "安全なキーワードのみ保存され、今後のAI投稿にさりげなく反映されます（検索時のAPI消費なし）。"
                            } else {
                                "検索履歴のAI投稿反映は現在OFFです（設定から変更可能）。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (uiTokens.refresh && searchHistory.isNotEmpty()) {
                    item {
                        SolisSectionCard(
                            modifier = Modifier.padding(
                                horizontal = uiTokens.timelineHorizontalMargin,
                                vertical = 4.dp,
                            ),
                            contentPadding = PaddingValues(vertical = 4.dp),
                        ) {
                            searchHistory.forEachIndexed { index, entry ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                        modifier = Modifier.padding(horizontal = 14.dp),
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { executeSearch(entry.query) }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Filled.History,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 12.dp),
                                    ) {
                                        Text(entry.query, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            text = "検索 ${entry.searchCount}回 · 生成反映 ${entry.usedForGenerationCount}回",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(
                                        onClick = { viewModel.deleteSearchHistory(entry.id) },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = "履歴を削除",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(searchHistory, key = { it.id }) { entry ->
                        Row(
                            modifier = solisAnimateItem()
                                .fillMaxWidth()
                                .clickable { executeSearch(entry.query) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 12.dp),
                            ) {
                                Text(entry.query, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "検索 ${entry.searchCount}回 · 生成反映 ${entry.usedForGenerationCount}回",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { viewModel.deleteSearchHistory(entry.id) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "履歴を削除",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
                    }
                }
            }
        }
    }
}
