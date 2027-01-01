package com.solis.sns.ui.compose

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.solis.sns.domain.mention.MentionParser
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.QuotedPostCard
import com.solis.sns.ui.components.SolisAvatar
import com.solis.sns.ui.components.SolisSectionCard
import com.solis.sns.ui.components.SolisTopAppBar
import com.solis.sns.ui.theme.LocalSolisSemanticColors
import com.solis.sns.ui.theme.LocalSolisUiTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposePostScreen(
    viewModel: SolisViewModel,
    replyToPostId: String? = null,
    quoteOfPostId: String? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val posts by viewModel.posts.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val parentPost = remember(posts, replyToPostId) { replyToPostId?.let { id -> posts.firstOrNull { it.id == id } } }
    val parentAuthor = remember(accounts, parentPost) { parentPost?.let { p -> accounts.firstOrNull { it.id == p.authorId } } }
    val quotedPost = remember(posts, quoteOfPostId) {
        quoteOfPostId?.let { id -> posts.firstOrNull { it.id == id && !it.isHiddenBySafety } }
    }
    val quotedAuthor = remember(accounts, quotedPost) {
        quotedPost?.let { p -> accounts.firstOrNull { it.id == p.authorId } }
    }

    var contentField by remember { mutableStateOf(TextFieldValue("")) }
    val content = contentField.text
    val owner by viewModel.ownerAccount.collectAsState()
    val mentionQuery = remember(contentField) {
        MentionParser.activeQuery(contentField.text, contentField.selection.end)
    }
    val mentionCandidates = remember(mentionQuery, accounts, owner) {
        mentionQuery?.let { MentionParser.candidates(it.query, owner?.id, accounts) }.orEmpty()
    }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4),
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = (selectedUris + uris).distinct().take(4)
        }
    }

    val uiTokens = LocalSolisUiTokens.current
    val semantic = LocalSolisSemanticColors.current

    Scaffold(
        topBar = {
            SolisTopAppBar(
                title = {
                    Text(
                        text = when {
                            parentPost != null -> "返信を書く"
                            quoteOfPostId != null -> "引用投稿"
                            else -> "新規投稿"
                        },
                        fontWeight = uiTokens.topBarTitleWeight,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    Button(
                        onClick = {
                            viewModel.publishHumanPost(
                                context = context,
                                content = content,
                                photoUris = selectedUris,
                                replyToPostId = replyToPostId,
                                quoteOfPostId = quoteOfPostId,
                                onDone = onBack,
                            )
                        },
                        enabled = content.isNotBlank() || selectedUris.isNotEmpty(),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Text("投稿")
                    }
                },
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    HorizontalDivider(color = semantic.cardBorder)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            enabled = selectedUris.size < 4,
                        ) {
                            Icon(Icons.Filled.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("写真 (${selectedUris.size}/4)")
                        }
                        val countColor = when {
                            content.length >= 480 -> MaterialTheme.colorScheme.error
                            content.length >= 420 -> semantic.warning
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = "${content.length} / 500",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (content.length >= 420) FontWeight.SemiBold else FontWeight.Medium,
                            color = countColor,
                        )
                    }
                    Text(
                        text = "添付写真の EXIF（位置情報・カメラ情報など）は保存時および AI 認識送信前に自動除去されます。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 8.dp),
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (parentPost != null) {
                SolisSectionCard {
                    Text(
                        text = "返信先: ${parentAuthor?.displayName ?: "ユーザー"} (@${parentAuthor?.handle ?: ""})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(parentPost.content, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                owner?.let { me ->
                    SolisAvatar(account = me, size = 40.dp, modifier = Modifier.padding(top = 4.dp))
                }
                OutlinedTextField(
                    value = contentField,
                    onValueChange = { if (it.text.length <= 500) contentField = it },
                    placeholder = { Text("いまどうしてる？（@でメンション）") },
                    minLines = 5,
                    maxLines = 12,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedBorderColor = semantic.cardBorder,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }

            if (mentionQuery != null && mentionCandidates.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column {
                        mentionCandidates.forEach { candidate ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val replacement = "@${candidate.handle} "
                                        val newText = content.replaceRange(
                                            mentionQuery.range.first,
                                            mentionQuery.range.last + 1,
                                            replacement,
                                        ).take(500)
                                        val newCursor = (mentionQuery.range.first + replacement.length)
                                            .coerceIn(0, newText.length)
                                        contentField = TextFieldValue(newText, TextRange(newCursor))
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                SolisAvatar(account = candidate, size = 32.dp)
                                Spacer(Modifier.size(10.dp))
                                Column {
                                    Text(candidate.displayName, style = MaterialTheme.typography.bodyMedium)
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

            if (quoteOfPostId != null) {
                QuotedPostCard(quotedPost = quotedPost, quotedAuthor = quotedAuthor)
            }

            if (selectedUris.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(selectedUris) { uri ->
                        Box(modifier = Modifier.size(96.dp)) {
                            AsyncImage(
                                model = uri,
                                contentDescription = "選択画像",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(12.dp)),
                            )
                            IconButton(
                                onClick = { selectedUris = selectedUris - uri },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(semantic.scrim),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "削除",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
