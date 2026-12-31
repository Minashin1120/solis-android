package com.solis.sns.ui.compose

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.solis.sns.domain.mention.MentionParser
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.SolisAvatar

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposePostScreen(
    viewModel: SolisViewModel,
    replyToPostId: String? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val posts by viewModel.posts.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val parentPost = remember(posts, replyToPostId) { replyToPostId?.let { id -> posts.firstOrNull { it.id == id } } }
    val parentAuthor = remember(accounts, parentPost) { parentPost?.let { p -> accounts.firstOrNull { it.id == p.authorId } } }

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (parentPost != null) "返信を書く" else "新規投稿") },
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
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (parentPost != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "返信先: ${parentAuthor?.displayName ?: "ユーザー"} (@${parentAuthor?.handle ?: ""})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(parentPost.content, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                    }
                }
            }

            OutlinedTextField(
                value = contentField,
                onValueChange = { if (it.text.length <= 500) contentField = it },
                placeholder = { Text("いまどうしてる？（@でメンション）") },
                minLines = 5,
                maxLines = 12,
                modifier = Modifier.fillMaxWidth(),
            )

            if (mentionQuery != null && mentionCandidates.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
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

            Row(
                modifier = Modifier.fillMaxWidth(),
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
                    Text(" 写真を追加 (${selectedUris.size}/4)")
                }
                Text(
                    text = "${content.length}/500",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = "添付写真の EXIF（位置情報・カメラ情報など）は保存時および AI 認識送信前に自動除去されます。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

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
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                            IconButton(
                                onClick = { selectedUris = selectedUris - uri },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(28.dp),
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "削除")
                            }
                        }
                    }
                }
            }
        }
    }
}
