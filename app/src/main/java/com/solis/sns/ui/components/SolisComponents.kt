package com.solis.sns.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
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
    onBookmarkClick: () -> Unit,
    /** When non-null, shows the not-interested (thumb-down) action. For You feed only. */
    onNotInterestedClick: (() -> Unit)? = null,
    mentionAccounts: List<AccountEntity> = emptyList(),
    onMentionClick: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val mediaPaths = remember(post.imageUrisJson, post.imageUri) {
        val list = runCatching { uiJson.decodeFromString<List<String>>(post.imageUrisJson) }.getOrDefault(emptyList())
        if (list.isNotEmpty()) list else listOfNotNull(post.imageUri)
    }

    val uiTokens = LocalSolisUiTokens.current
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
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, cardShape)
            .clickable { onPostClick() }
            .padding(
                horizontal = uiTokens.postCardHorizontalPadding,
                vertical = uiTokens.postCardVerticalPadding,
            )
    } else {
        Modifier
            .fillMaxWidth()
            .clickable { onPostClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp)
    }
    Column(modifier = outerModifier) {
    Column(modifier = innerModifier) {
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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = author.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { onAuthorClick() },
                    )
                    Text(
                        text = "@${author.handle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "· ${formatRelativeTimeJa(post.createdAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                MentionLinkedText(
                    content = post.content,
                    authorId = post.authorId,
                    accounts = mentionAccounts,
                    onMentionClick = onMentionClick,
                )

                if (mediaPaths.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    PostMediaGrid(mediaPaths = mediaPaths)
                }

                Spacer(Modifier.height(if (uiTokens.refresh) 10.dp else 8.dp))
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
                    ActionCountButton(
                        icon = Icons.Outlined.Repeat,
                        count = post.repostCount,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = "リポスト",
                        onClick = onRepostClick,
                    )
                    ActionCountButton(
                        icon = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        count = post.likeCount,
                        tint = if (isLiked) Color(0xFFF91880) else MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = "いいね",
                        onClick = onLikeClick,
                    )
                    IconButton(onClick = onBookmarkClick, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = "ブックマーク",
                            tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (onNotInterestedClick != null) {
                        IconButton(onClick = onNotInterestedClick, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Outlined.ThumbDown,
                                contentDescription = "興味なし",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
    if (!uiTokens.refresh) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline, thickness = 0.5.dp)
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
private fun PostMediaGrid(mediaPaths: List<String>) {
    val shown = mediaPaths.take(4)
    var viewerIndex by remember { mutableIntStateOf(-1) }
    if (shown.size == 1) {
        AsyncImage(
            model = File(shown[0]),
            contentDescription = "添付画像（タップで拡大）",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                .clickable { viewerIndex = 0 },
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            shown.chunked(2).forEachIndexed { rowIndex, rowItems ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    rowItems.forEachIndexed { colIndex, path ->
                        AsyncImage(
                            model = File(path),
                            contentDescription = "添付画像（タップで拡大）",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1.25f)
                                .clip(RoundedCornerShape(10.dp))
                                .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                                .clickable { viewerIndex = rowIndex * 2 + colIndex },
                        )
                    }
                }
            }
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

/** Full-screen image viewer: pinch to zoom, drag to pan, tap arrows for siblings. */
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
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable { if (scale <= 1f) onDismiss() },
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
                    .padding(12.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = "閉じる", tint = Color.White)
            }
            if (mediaPaths.size > 1) {
                Text(
                    text = "${index + 1} / ${mediaPaths.size}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp),
                )
                if (index > 0) {
                    Text(
                        text = "<",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clickable { index -= 1 }
                            .padding(16.dp),
                    )
                }
                if (index < mediaPaths.lastIndex) {
                    Text(
                        text = ">",
                        color = Color.White,
                        style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clickable { index += 1 }
                            .padding(16.dp),
                    )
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
            .clip(RoundedCornerShape(if (uiTokens.refresh) 14.dp else 16.dp))
            .clickable { onClick() }
            .padding(horizontal = 6.dp, vertical = if (uiTokens.refresh) 6.dp else 4.dp),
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

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
}
