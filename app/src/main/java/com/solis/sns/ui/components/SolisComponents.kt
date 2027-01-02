package com.solis.sns.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.RoleFallbackPolicy
import com.solis.sns.data.local.entity.RoleSelectionMode
import com.solis.sns.domain.mention.MentionParser
import com.solis.sns.ui.theme.LocalAdultImageBlurEnabled
import com.solis.sns.ui.theme.LocalSolisSemanticColors
import com.solis.sns.ui.theme.LocalSolisUiTokens
import kotlinx.serialization.json.Json
import java.io.File

private val uiJson = Json { ignoreUnknownKeys = true }

fun parseColorHex(hex: String, fallback: Color = Color(0xFF334155)): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)

fun formatRelativeTimeJa(epochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val diffSec = ((nowMs - epochMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "${diffSec}秒"
        diffSec < 3600L -> "${diffSec / 60L}分"
        diffSec < 86400L -> "${diffSec / 3600L}時間"
        else -> "${diffSec / 86400L}日"
    }
}

/** Minimal ring-and-dot brand emblem matching the launcher icon and SplashOverlay. */
@Composable
fun SolisBrandMark(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    Canvas(modifier = modifier.size(size)) {
        val strokeWidth = this.size.minDimension * 0.14f
        val ringSize = Size(this.size.width - strokeWidth, this.size.height - strokeWidth)
        val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
        drawArc(
            color = color,
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = ringSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
        )
        drawCircle(
            color = color,
            radius = this.size.minDimension * 0.12f,
            center = center,
        )
    }
}

/** Theme-consistent TopAppBar that matches background in UI refresh mode. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SolisTopAppBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    val uiTokens = LocalSolisUiTokens.current
    val colors = if (uiTokens.topBarMatchesBackground) {
        TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background,
        )
    } else {
        TopAppBarDefaults.topAppBarColors()
    }
    TopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        colors = colors,
        scrollBehavior = scrollBehavior,
    )
}

/** Reusable section card that adapts corner radius and surface treatment to the active UI mode. */
@Composable
fun SolisSectionCard(
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    val shape = RoundedCornerShape(uiTokens.sectionCardCornerRadius)
    val bg = containerColor ?: if (uiTokens.refresh) {
        MaterialTheme.colorScheme.surface
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val border = if (uiTokens.refresh) {
        BorderStroke(1.dp, semantic.cardBorder)
    } else {
        null
    }
    Surface(
        shape = shape,
        color = bg,
        border = border,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/** Zero-API-cost geometric header banner derived from an account's avatar color and pattern. */
@Composable
fun SolisAvatarBanner(
    account: AccountEntity,
    modifier: Modifier = Modifier,
    height: Dp = 88.dp,
) {
    val baseColor = remember(account.avatarColorHex) { parseColorHex(account.avatarColorHex) }
    val surfaceBg = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        baseColor.copy(alpha = 0.85f),
                        baseColor.copy(alpha = 0.45f),
                        surfaceBg.copy(alpha = 0.25f),
                    ),
                ),
            ),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val accent = Color.White.copy(alpha = 0.16f)
            when (account.avatarPattern) {
                "RING" -> {
                    drawCircle(accent, radius = size.height * 0.72f, center = Offset(size.width * 0.82f, size.height * 0.5f), style = Stroke(width = 8f))
                    drawCircle(accent, radius = size.height * 0.36f, center = Offset(size.width * 0.18f, size.height * 0.2f), style = Stroke(width = 5f))
                }
                "DIAMOND" -> {
                    val cx = size.width * 0.8f
                    val cy = size.height * 0.5f
                    val r = size.height * 0.55f
                    val path = Path().apply {
                        moveTo(cx, cy - r)
                        lineTo(cx + r, cy)
                        lineTo(cx, cy + r)
                        lineTo(cx - r, cy)
                        close()
                    }
                    drawPath(path, color = accent)
                }
                "GRID" -> {
                    for (i in 1..4) {
                        val x = size.width * (i / 5f)
                        drawLine(accent, Offset(x, 0f), Offset(x, size.height), 2f)
                    }
                    drawLine(accent, Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), 2f)
                }
                "WAVE" -> {
                    drawCircle(accent, radius = size.height * 0.9f, center = Offset(size.width * 0.75f, size.height * 1.15f))
                    drawCircle(accent, radius = size.height * 0.55f, center = Offset(size.width * 0.25f, size.height * 1.05f))
                }
                else -> {
                    drawCircle(accent, radius = size.height * 0.6f, center = Offset(size.width * 0.85f, size.height * 0.2f))
                    drawCircle(accent, radius = size.height * 0.28f, center = Offset(size.width * 0.72f, size.height * 0.78f))
                }
            }
        }
    }
}

@Composable
fun SolisAvatar(
    account: AccountEntity,
    size: Dp = 42.dp,
    modifier: Modifier = Modifier,
) {
    val baseColor = remember(account.avatarColorHex) { parseColorHex(account.avatarColorHex) }
    val initial = account.displayName.firstOrNull()?.toString() ?: account.handle.firstOrNull()?.uppercase() ?: "S"

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(baseColor)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (!account.avatarImageUri.isNullOrBlank()) {
            AsyncImage(
                model = File(account.avatarImageUri),
                contentDescription = account.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            // Free geometric pattern overlay (no image generation API cost)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val accent = Color.White.copy(alpha = 0.22f)
                when (account.avatarPattern) {
                    "RING" -> drawCircle(color = accent, radius = this.size.minDimension * 0.36f, style = Stroke(width = 4f))
                    "DIAMOND" -> {
                        val path = Path().apply {
                            moveTo(center.x, this@Canvas.size.height * 0.14f)
                            lineTo(this@Canvas.size.width * 0.86f, center.y)
                            lineTo(center.x, this@Canvas.size.height * 0.86f)
                            lineTo(this@Canvas.size.width * 0.14f, center.y)
                            close()
                        }
                        drawPath(path, color = accent)
                    }
                    "GRID" -> {
                        drawLine(accent, Offset(this.size.width * 0.33f, 0f), Offset(this.size.width * 0.33f, this.size.height), 2f)
                        drawLine(accent, Offset(this.size.width * 0.66f, 0f), Offset(this.size.width * 0.66f, this.size.height), 2f)
                        drawLine(accent, Offset(0f, this.size.height * 0.5f), Offset(this.size.width, this.size.height * 0.5f), 2f)
                    }
                    "WAVE" -> {
                        drawCircle(accent, radius = this.size.minDimension * 0.45f, center = Offset(center.x, this.size.height * 0.85f))
                    }
                    else -> {
                        drawCircle(accent, radius = this.size.minDimension * 0.28f, center = Offset(this.size.width * 0.75f, this.size.height * 0.25f))
                    }
                }
            }
            Text(
                text = initial,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PostCard(
    post: PostEntity,
    author: AccountEntity,
    repostedBy: AccountEntity? = null,
    replyToLabel: String? = null,
    analysis: PostAnalysisEntity? = null,
    isLiked: Boolean,
    isBookmarked: Boolean,
    debugMode: Boolean,
    onPostClick: () -> Unit,
    onAuthorClick: () -> Unit,
    onLikeClick: () -> Unit,
    onReplyClick: () -> Unit,
    onRepostClick: () -> Unit,
    quotedPost: PostEntity? = null,
    quotedAuthor: AccountEntity? = null,
    onQuoteClick: (() -> Unit)? = null,
    onQuotedPostClick: (() -> Unit)? = null,
    onBookmarkClick: () -> Unit,
    /** When non-null, shows the not-interested (thumb-down) action. For You feed only. */
    onNotInterestedClick: (() -> Unit)? = null,
    /** When non-null, shows the report (flag) action opening the report dialog. */
    onReportClick: (() -> Unit)? = null,
    mentionAccounts: List<AccountEntity> = emptyList(),
    onMentionClick: (String) -> Unit = {},
    /** Optional header row rendered inside the card (e.g., notification type label). */
    headerBanner: (@Composable () -> Unit)? = null,
    /** Visual emphasis for the focused post in PostDetailScreen without breaking card corners. */
    highlighted: Boolean = false,
    /** When false, suppresses the bottom hairline divider in classic mode (e.g., thread ancestors). */
    showDivider: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val mediaPaths = remember(post.imageUrisJson, post.imageUri) {
        val list = runCatching { uiJson.decodeFromString<List<String>>(post.imageUrisJson) }.getOrDefault(emptyList())
        if (list.isNotEmpty()) list else listOfNotNull(post.imageUri)
    }

    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    val cardShape = RoundedCornerShape(uiTokens.postCardCornerRadius)
    val outerModifier = if (uiTokens.refresh) {
        modifier
            .fillMaxWidth()
            .padding(
                horizontal = uiTokens.timelineHorizontalMargin,
                vertical = uiTokens.postCardVerticalMargin,
            )
    } else {
        modifier.fillMaxWidth()
    }
    val cardBackground = when {
        uiTokens.refresh && highlighted -> MaterialTheme.colorScheme.surface
        uiTokens.refresh -> MaterialTheme.colorScheme.surface
        highlighted -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        else -> Color.Transparent
    }
    val cardBorderColor = if (highlighted) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        semantic.cardBorder
    }
    val innerModifier = if (uiTokens.refresh) {
        Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(cardBackground)
            .border(if (highlighted) 1.5.dp else 1.dp, cardBorderColor, cardShape)
            .clickable { onPostClick() }
            .padding(
                horizontal = uiTokens.postCardHorizontalPadding,
                vertical = uiTokens.postCardVerticalPadding,
            )
    } else {
        Modifier
            .fillMaxWidth()
            .background(cardBackground)
            .clickable { onPostClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp)
    }
    Column(modifier = outerModifier) {
    Column(modifier = innerModifier) {
        if (headerBanner != null) {
            Box(modifier = Modifier.padding(bottom = 6.dp)) {
                headerBanner()
            }
        }
        if (replyToLabel != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 36.dp, bottom = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ChatBubbleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = replyToLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (repostedBy != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 36.dp, bottom = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Repeat,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${repostedBy.displayName} さんがリポスト",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(verticalAlignment = Alignment.Top) {
            SolisAvatar(
                account = author,
                size = 42.dp,
                modifier = Modifier.clickable { onAuthorClick() },
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = author.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1.2f, fill = false)
                            .clickable { onAuthorClick() },
                    )
                    Text(
                        text = "@${author.handle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "· ${formatRelativeTimeJa(post.createdAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                if (debugMode) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        if (author.isExternalAgent) {
                            DebugPill("外部MCP")
                        } else if (!author.isHumanOwner) {
                            DebugPill(author.archetypeCategory)
                        }
                        if (!post.generatedByModelLabel.isNullOrBlank()) {
                            DebugPill(post.generatedByModelLabel)
                        }
                        if (analysis != null) {
                            DebugPill("Q=${"%.2f".format(analysis.qualityScore)} C=${"%.2f".format(analysis.controversy)} ${analysis.safetyStatus}")
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                // Body text is always visible; only attached images are
                // blurred for adult posts (see PostMediaGrid).
                MentionLinkedText(
                    content = post.content,
                    authorId = post.authorId,
                    accounts = mentionAccounts,
                    onMentionClick = onMentionClick,
                )
                if (mediaPaths.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    PostMediaGrid(mediaPaths = mediaPaths, adultBlurred = post.isAdult)
                }

                if (post.quoteOfPostId != null) {
                    Spacer(Modifier.height(8.dp))
                    QuotedPostCard(
                        quotedPost = quotedPost,
                        quotedAuthor = quotedAuthor,
                        onClick = onQuotedPostClick,
                    )
                }

                Spacer(Modifier.height(if (uiTokens.refresh) 8.dp else 6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActionCountButton(
                        icon = Icons.Outlined.ChatBubbleOutline,
                        count = post.replyCount,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = "返信",
                        onClick = onReplyClick,
                    )
                    Box {
                        var repostMenuOpen by remember { mutableStateOf(false) }
                        ActionCountButton(
                            icon = Icons.Outlined.Repeat,
                            count = post.repostCount + post.quoteCount,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            contentDescription = "リポスト",
                            onClick = {
                                if (onQuoteClick != null) repostMenuOpen = true else onRepostClick()
                            },
                        )
                        DropdownMenu(
                            expanded = repostMenuOpen,
                            onDismissRequest = { repostMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("リポスト") },
                                onClick = { repostMenuOpen = false; onRepostClick() },
                            )
                            DropdownMenuItem(
                                text = { Text("引用") },
                                onClick = { repostMenuOpen = false; onQuoteClick?.invoke() },
                            )
                        }
                    }
                    ActionCountButton(
                        icon = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        count = post.likeCount,
                        tint = if (isLiked) semantic.likeActive else MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = "いいね",
                        onClick = onLikeClick,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        IconButton(onClick = onBookmarkClick, modifier = Modifier.size(38.dp)) {
                            Icon(
                                imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                contentDescription = "ブックマーク",
                                tint = if (isBookmarked) semantic.bookmarkActive else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (onReportClick != null) {
                            IconButton(onClick = onReportClick, modifier = Modifier.size(38.dp)) {
                                Icon(
                                    imageVector = Icons.Outlined.Flag,
                                    contentDescription = "通報",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                        if (onNotInterestedClick != null) {
                            IconButton(onClick = onNotInterestedClick, modifier = Modifier.size(38.dp)) {
                                Icon(
                                    imageVector = Icons.Outlined.ThumbDown,
                                    contentDescription = "興味なし",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (uiTokens.useCardDividers && showDivider) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
    }
    }
}

/**
 * In-place replacement card shown on the For You feed after the owner taps
 * "not interested" on a post, keeping surrounding items in place and offering
 * an inline undo button until the user pulls to refresh.
 */
@Composable
fun NotInterestedPostCard(
    onUndoClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    val cardShape = RoundedCornerShape(uiTokens.postCardCornerRadius)
    val outerModifier = if (uiTokens.refresh) {
        modifier
            .fillMaxWidth()
            .padding(
                horizontal = uiTokens.timelineHorizontalMargin,
                vertical = uiTokens.postCardVerticalMargin,
            )
    } else {
        modifier.fillMaxWidth()
    }
    val innerModifier = if (uiTokens.refresh) {
        Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(semantic.subtleSurface)
            .border(1.dp, semantic.cardBorder, cardShape)
            .padding(
                horizontal = uiTokens.postCardHorizontalPadding,
                vertical = uiTokens.postCardVerticalPadding,
            )
    } else {
        Modifier
            .fillMaxWidth()
            .background(semantic.subtleSurface)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    }
    Column(modifier = outerModifier) {
        Row(
            modifier = innerModifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ThumbDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "この投稿に興味なしと記録しました",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "おすすめへの表示や拡散を抑えます",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onUndoClick) {
                Text("取り消す")
            }
        }
        if (uiTokens.useCardDividers) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
        }
    }
}

/** Embedded original post shown inside a quote post. Hidden/missing originals show no body. */
@Composable
fun QuotedPostCard(
    quotedPost: PostEntity?,
    quotedAuthor: AccountEntity?,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    val shape = RoundedCornerShape(uiTokens.quotedCardCornerRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(semantic.subtleSurface)
            .border(1.dp, semantic.cardBorder, shape)
            .then(
                if (onClick != null && quotedPost != null && !quotedPost.isHiddenBySafety) {
                    Modifier.clickable { onClick() }
                } else {
                    Modifier
                },
            )
            .padding(12.dp),
    ) {
        if (quotedPost == null || quotedPost.isHiddenBySafety) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "引用元の投稿は表示できません",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            if (quotedAuthor != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SolisAvatar(account = quotedAuthor, size = 20.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = quotedAuthor.displayName,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1.2f, fill = false),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "@${quotedAuthor.handle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "· ${formatRelativeTimeJa(quotedPost.createdAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            if (quotedPost.content.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = quotedPost.content,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val quotedMedia = remember(quotedPost.imageUrisJson, quotedPost.imageUri) {
                val list = runCatching {
                    uiJson.decodeFromString<List<String>>(quotedPost.imageUrisJson)
                }.getOrDefault(emptyList())
                if (list.isNotEmpty()) list else listOfNotNull(quotedPost.imageUri)
            }
            if (quotedMedia.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                PostMediaGrid(mediaPaths = quotedMedia, adultBlurred = quotedPost.isAdult)
            }
        }
    }
}

/** Post body with resolved `@handle` mentions rendered as profile links. */
@Composable
fun MentionLinkedText(
    content: String,
    authorId: String,
    accounts: List<AccountEntity>,
    onMentionClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(content, authorId, accounts, linkColor, onMentionClick) {
        val resolved = MentionParser.resolvedOccurrences(content, authorId, accounts)
        buildAnnotatedString {
            var cursor = 0
            for ((occurrence, account) in resolved) {
                if (occurrence.range.first < cursor) continue
                append(content.substring(cursor, occurrence.range.first))
                withLink(
                    LinkAnnotation.Clickable(
                        tag = "mention:${account.id}",
                        styles = TextLinkStyles(
                            style = SpanStyle(color = linkColor, textDecoration = TextDecoration.None),
                        ),
                    ) { onMentionClick(account.id) },
                ) {
                    append(content.substring(occurrence.range.first, occurrence.range.last + 1))
                }
                cursor = occurrence.range.last + 1
            }
            append(content.substring(cursor))
        }
    }
    Text(
        text = annotated,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    )
}

@Composable
private fun PostMediaGrid(mediaPaths: List<String>, adultBlurred: Boolean = false) {
    val shown = mediaPaths.take(4)
    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current
    val outerShape = RoundedCornerShape(uiTokens.mediaCornerRadius)
    val tileShape = RoundedCornerShape((uiTokens.mediaCornerRadius - 2.dp).coerceAtLeast(8.dp))
    var viewerIndex by remember { mutableIntStateOf(-1) }
    // Adult blur covers images only and can be turned off in settings.
    // Tapping a blurred image opens it enlarged directly (no separate
    // reveal step); the body text above is never blurred.
    val blurImages = adultBlurred && LocalAdultImageBlurEnabled.current
    val useRenderBlur = blurImages &&
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    val adultBlurModifier = if (useRenderBlur) Modifier.blur(12.dp) else Modifier
    val imageDescription = if (blurImages) "成人向け画像（タップで拡大表示）" else "添付画像（タップで拡大）"
    Box {
    when (shown.size) {
        1 -> {
            AsyncImage(
                model = File(shown[0]),
                contentDescription = imageDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.5f)
                    .clip(outerShape)
                    .border(0.5.dp, semantic.cardBorder, outerShape)
                    .clickable { viewerIndex = 0 }.then(adultBlurModifier),
            )
        }
        3 -> {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .clip(outerShape),
            ) {
                AsyncImage(
                    model = File(shown[0]),
                    contentDescription = imageDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(tileShape)
                        .border(0.5.dp, semantic.cardBorder, tileShape)
                        .clickable { viewerIndex = 0 }.then(adultBlurModifier),
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    AsyncImage(
                        model = File(shown[1]),
                        contentDescription = imageDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(tileShape)
                            .border(0.5.dp, semantic.cardBorder, tileShape)
                            .clickable { viewerIndex = 1 }.then(adultBlurModifier),
                    )
                    AsyncImage(
                        model = File(shown[2]),
                        contentDescription = imageDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(tileShape)
                            .border(0.5.dp, semantic.cardBorder, tileShape)
                            .clickable { viewerIndex = 2 }.then(adultBlurModifier),
                    )
                }
            }
        }
        else -> {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                shown.chunked(2).forEachIndexed { rowIndex, rowItems ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        rowItems.forEachIndexed { colIndex, path ->
                            AsyncImage(
                                model = File(path),
                                contentDescription = imageDescription,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(if (shown.size == 2) 1.1f else 1.3f)
                                    .clip(tileShape)
                                    .border(0.5.dp, semantic.cardBorder, tileShape)
                                    .clickable { viewerIndex = rowIndex * 2 + colIndex }.then(adultBlurModifier),
                            )
                        }
                    }
                }
            }
        }
    }
    if (blurImages) {
        if (!useRenderBlur) {
            // Modifier.blur() is a no-op below Android 12 (API 31); cover the
            // media bounds with an opaque scrim so adult images stay hidden.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(outerShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f))
                    .clickable { viewerIndex = 0 },
            )
        }
        Text(
            text = "成人向け画像（タップで拡大表示）",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .align(Alignment.Center)
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    RoundedCornerShape(8.dp),
                )
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
    }
    if (viewerIndex in shown.indices) {
        ImageViewerDialog(
            mediaPaths = shown,
            initialIndex = viewerIndex,
            onDismiss = { viewerIndex = -1 },
        )
    }
}

/** Full-screen image viewer: pinch/double-tap zoom, drag to pan, icon controls with contrast scrim. */
@Composable
private fun ImageViewerDialog(
    mediaPaths: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
) {
    var index by remember { mutableIntStateOf(initialIndex) }
    var scale by remember(index) { mutableFloatStateOf(1f) }
    var offset by remember(index) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 5f)
        offset = if (scale > 1f) offset + panChange else Offset.Zero
    }
    val scrimColor = Color.Black.copy(alpha = 0.58f)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(index) {
                    detectTapGestures(
                        onTap = { if (scale <= 1f) onDismiss() },
                        onDoubleTap = {
                            if (scale > 1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = File(mediaPaths[index]),
                contentDescription = "拡大画像",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    )
                    .transformable(transformState),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(scrimColor),
            ) {
                Icon(Icons.Filled.Close, contentDescription = "閉じる", tint = Color.White)
            }
            if (mediaPaths.size > 1) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = scrimColor,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(20.dp),
                ) {
                    Text(
                        text = "${index + 1} / ${mediaPaths.size}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
                if (index > 0) {
                    IconButton(
                        onClick = { index -= 1 },
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(12.dp)
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(scrimColor),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = "前の画像",
                            tint = Color.White,
                        )
                    }
                }
                if (index < mediaPaths.lastIndex) {
                    IconButton(
                        onClick = { index += 1 },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(12.dp)
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(scrimColor),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "次の画像",
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionCountButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    count: Int,
    tint: Color,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val uiTokens = LocalSolisUiTokens.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(if (uiTokens.refresh) 14.dp else 16.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(18.dp))
        if (count > 0) {
            Spacer(Modifier.width(4.dp))
            Text(text = count.toString(), style = MaterialTheme.typography.labelMedium, color = tint)
        }
    }
}

@Composable
fun DebugPill(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

fun roleDisplayNameJa(role: String): Pair<String, String> = when (role) {
    ModelRole.POST_GENERATION_GENERAL -> "一般AI投稿・リプライ" to "日常・テック・創作などの一般住人の投稿生成"
    ModelRole.POST_GENERATION_SPICE -> "スパイス系投稿" to "規約準拠の範囲でクセ強系ペルソナの投稿生成（DeepSeek系は自動除外）"
    ModelRole.PERSONA_GENERATION -> "ペルソナ・アカウント生成" to "新しいAI住人の名前・Bio・趣味の生成"
    ModelRole.POST_TEXT_ANALYSIS -> "投稿テキスト分析" to "全投稿の8特徴量・トピック・品質スコア抽出"
    ModelRole.IMAGE_VISION_ANALYSIS -> "画像認識（Vision）" to "写真付き投稿の内容理解（対応モデルのみ）"
    ModelRole.ALGORITHM_SELF_IMPROVEMENT -> "アルゴリズム自己改善" to "滞在・エンゲージメント傾向からの重み最適化"
    ModelRole.IMAGE_GENERATION -> "AI画像生成（任意）" to "Grok Imagine等によるAI投稿への画像添付"
    ModelRole.SAFETY_MODERATION -> "安全チェック（任意）" to "OpenAI無料Moderation / Guardモデルによる公開前検査"
    else -> role to ""
}

fun selectionModeLabelJa(mode: String): String = when (mode) {
    RoleSelectionMode.SINGLE -> "固定1モデル"
    RoleSelectionMode.RANDOM_POOL -> "ランダム抽選"
    RoleSelectionMode.ROUND_ROBIN_POOL -> "順番切替"
    RoleSelectionMode.CHEAPEST_FIRST -> "最安優先"
    RoleSelectionMode.ASSIGNED_ACCOUNT_MODEL -> "担当モデル優先"
    RoleSelectionMode.DISABLED -> "無効"
    else -> mode
}

/**
 * Shared 8-role model assignment editor used in BOTH Onboarding Step 4 and Settings -> ModelRoutingScreen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelRoleAssignmentEditor(
    assignments: List<ModelRoleAssignmentEntity>,
    providers: List<LlmProviderEntity>,
    models: List<LlmModelConfigEntity>,
    onUpdateAssignment: (ModelRoleAssignmentEntity) -> Unit,
    onResetRecommended: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val providerById = remember(providers) { providers.associateBy { it.id } }
    val activeModels = remember(models, providers) {
        val activeProvIds = providers.filter { it.isEnabled && it.circuitBrokenReason == null && it.encryptedApiKey.isNotBlank() }.map { it.id }.toSet()
        models.filter { it.providerId in activeProvIds && it.isEnabled }
    }
    val assignMap = remember(assignments) { assignments.associateBy { it.role } }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "用途別モデル割り当て (全8ロール)",
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedButton(onClick = onResetRecommended) {
                Text("おすすめ初期値")
            }
        }

        if (activeModels.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "APIキー設定済みの有効なプロバイダーがまだありません。プロバイダーを追加すると、8つの用途ごとにモデルを複数選択・ランダム抽選・最安優先などで自由に設定できます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        ModelRole.ALL.forEach { role ->
            val (title, desc) = roleDisplayNameJa(role)
            val current = assignMap[role] ?: ModelRoleAssignmentEntity(
                role = role,
                selectionMode = RoleSelectionMode.RANDOM_POOL,
                selectedModelConfigIdsJson = "[]",
                fallbackPolicy = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
                updatedAt = System.currentTimeMillis(),
            )
            val selectedIds = remember(current.selectedModelConfigIdsJson) {
                runCatching { uiJson.decodeFromString<List<String>>(current.selectedModelConfigIdsJson) }
                    .getOrDefault(emptyList())
                    .toSet()
            }

            val roleEligibleModels = remember(activeModels, role) {
                when (role) {
                    ModelRole.IMAGE_VISION_ANALYSIS -> activeModels.filter {
                        it.modelCapability == com.solis.sns.data.local.entity.ModelCapability.TEXT_VISION && it.supportsVision
                    }
                    ModelRole.IMAGE_GENERATION -> activeModels.filter {
                        it.modelCapability == com.solis.sns.data.local.entity.ModelCapability.IMAGE_GENERATION
                    }
                    ModelRole.SAFETY_MODERATION -> activeModels.filter {
                        it.modelCapability == com.solis.sns.data.local.entity.ModelCapability.MODERATION
                    }
                    else -> activeModels.filter {
                        it.modelCapability == com.solis.sns.data.local.entity.ModelCapability.TEXT_VISION
                    }
                }
            }

            val modesForRole = remember(role) {
                buildList {
                    if (role == ModelRole.POST_GENERATION_GENERAL || role == ModelRole.POST_GENERATION_SPICE) {
                        add(RoleSelectionMode.ASSIGNED_ACCOUNT_MODEL)
                    }
                    add(RoleSelectionMode.RANDOM_POOL)
                    add(RoleSelectionMode.CHEAPEST_FIRST)
                    add(RoleSelectionMode.ROUND_ROBIN_POOL)
                    add(RoleSelectionMode.SINGLE)
                    if (role == ModelRole.IMAGE_GENERATION || role == ModelRole.SAFETY_MODERATION) {
                        add(RoleSelectionMode.DISABLED)
                    }
                }
            }

            SolisSectionCard {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Text(text = desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    modesForRole.forEach { mode ->
                        FilterChip(
                            selected = current.selectionMode == mode,
                            onClick = {
                                onUpdateAssignment(current.copy(selectionMode = mode, updatedAt = System.currentTimeMillis()))
                            },
                            label = { Text(selectionModeLabelJa(mode), style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }

                if (current.selectionMode != RoleSelectionMode.DISABLED) {
                    if (roleEligibleModels.isEmpty()) {
                        Text(
                            text = "この用途に対応する有効モデルがありません（プロバイダー設定から追加可能）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        roleEligibleModels.forEach { model ->
                            val provName = providerById[model.providerId]?.displayName ?: model.providerId
                            val checked = model.id in selectedIds
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = if (current.selectionMode == RoleSelectionMode.SINGLE) {
                                            listOf(model.id)
                                        } else if (checked) {
                                            (selectedIds - model.id).toList()
                                        } else {
                                            (selectedIds + model.id).toList()
                                        }
                                        onUpdateAssignment(
                                            current.copy(
                                                selectedModelConfigIdsJson = uiJson.encodeToString(
                                                    kotlinx.serialization.builtins.ListSerializer(kotlinx.serialization.serializer<String>()),
                                                    next,
                                                ),
                                                updatedAt = System.currentTimeMillis(),
                                            ),
                                        )
                                    },
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = null,
                                )
                                Spacer(Modifier.width(4.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${model.displayName} ($provName)",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = model.modelId,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = {
                                val nextPolicy = if (current.fallbackPolicy == RoleFallbackPolicy.FALLBACK_ANY_ACTIVE) {
                                    RoleFallbackPolicy.PAUSE_ROLE
                                } else {
                                    RoleFallbackPolicy.FALLBACK_ANY_ACTIVE
                                }
                                onUpdateAssignment(current.copy(fallbackPolicy = nextPolicy, updatedAt = System.currentTimeMillis()))
                            },
                            label = {
                                Text(
                                    text = if (current.fallbackPolicy == RoleFallbackPolicy.FALLBACK_ANY_ACTIVE) {
                                        "上限時: 他モデルへ自動フォールバック"
                                    } else {
                                        "上限時: この用途を一時停止"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
