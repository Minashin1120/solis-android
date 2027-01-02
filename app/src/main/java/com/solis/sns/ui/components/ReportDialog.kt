package com.solis.sns.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.domain.safety.ReportCategories

/**
 * Report dialog for one post: terms-violation categories (mirroring the
 * existing moderation categories) plus the AI report ("looks like a
 * bot"), offered for every author kind. Filing runs an AI review with
 * the model chosen in settings; the author is notified only on a
 * violation verdict, which hides the post through the shared
 * safety-flag flow (appealable).
 */
@Composable
fun ReportDialog(
    author: AccountEntity,
    isSubmitting: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (category: String) -> Unit,
) {
    val categories = remember { ReportCategories.availableFor() }
    var selected by remember(author.id) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = { Text("投稿を通報") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "${author.displayName} (@${author.handle}) の投稿を通報します。" +
                        "設定で選んだモデルが、相手の直近の投稿傾向も含めてAI審査します。" +
                        "相手への通知は違反と判定された場合のみで、その場合は投稿が非表示になり、相手は異議申し立てできます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                categories.forEach { category ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isSubmitting) { selected = category.code }
                            .padding(vertical = 4.dp),
                    ) {
                        RadioButton(
                            selected = selected == category.code,
                            onClick = { selected = category.code },
                            enabled = !isSubmitting,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = category.labelJa,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (category.isAiReport) {
                                    FontWeight.Bold
                                } else {
                                    FontWeight.Normal
                                },
                            )
                            Text(
                                text = category.descriptionJa,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { selected?.let(onSubmit) },
                enabled = selected != null && !isSubmitting,
            ) {
                Text(if (isSubmitting) "AI審査中..." else "通報する")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) {
                Text("キャンセル")
            }
        },
    )
}
