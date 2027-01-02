package com.solis.sns.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.solis.sns.core.update.AppUpdateInstaller
import com.solis.sns.data.update.GitHubAppUpdateClient
import com.solis.sns.domain.update.AppRelease
import com.solis.sns.domain.update.AppUpdateUiState
import com.solis.sns.domain.update.AppVersion
import com.solis.sns.domain.update.ReleaseHistoryUiState
import com.solis.sns.domain.update.ReleaseNoteBlock
import com.solis.sns.domain.update.ReleaseNotes
import com.solis.sns.ui.SolisViewModel
import java.text.DateFormat
import java.util.Date

/**
 * GitHub Releases based in-app update controls. Downloading is explicit and
 * checksum-verified; installation is handed to Android's package installer.
 */
@Composable
fun AppUpdateSection(viewModel: SolisViewModel) {
    val context = LocalContext.current
    val state by viewModel.appUpdateState.collectAsState()
    var showPermissionDialog by remember { mutableStateOf(false) }
    var showReleaseHistory by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "現在のバージョン: ${viewModel.currentVersionName} (${viewModel.currentVersionCode})",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = "GitHub Releases（${GitHubAppUpdateClient.REPOSITORY}）の最新版を確認します。" +
                "APKはSHA-256チェックサムを検証してからインストーラーへ渡します。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedButton(
            onClick = { showReleaseHistory = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("更新履歴")
        }

        when (val currentState = state) {
            AppUpdateUiState.Idle -> {
                Button(
                    onClick = { viewModel.checkForAppUpdate(manual = true) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("更新を確認")
                }
            }

            AppUpdateUiState.Checking -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Spacer(Modifier.width(12.dp))
                    Text("GitHub Releasesを確認しています…")
                }
            }

            is AppUpdateUiState.UpToDate -> {
                Text(
                    text = "最新版です（${currentState.latestRelease.tagName}）。" +
                        "確認日時: ${formatDateTime(currentState.checkedAtEpochMs)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(
                    onClick = { viewModel.checkForAppUpdate(manual = true) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("もう一度確認")
                }
            }

            is AppUpdateUiState.Available -> {
                ReleaseSummary(currentState.release)
                Button(
                    onClick = { viewModel.downloadAppUpdate() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("${currentState.release.tagName} をダウンロード")
                }
                ReleasePageButton(currentState.release.htmlUrl)
            }

            is AppUpdateUiState.Downloading -> {
                ReleaseSummary(currentState.release)
                val fraction = currentState.progressFraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    text = if (currentState.totalBytes > 0) {
                        "${formatBytes(currentState.downloadedBytes)} / ${formatBytes(currentState.totalBytes)}"
                    } else {
                        "${formatBytes(currentState.downloadedBytes)} ダウンロード済み"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { viewModel.cancelAppUpdateDownload() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("ダウンロードをキャンセル")
                }
            }

            is AppUpdateUiState.ReadyToInstall -> {
                ReleaseSummary(currentState.release)
                Text(
                    text = "ダウンロードとSHA-256検証が完了しました。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(
                    onClick = {
                        if (AppUpdateInstaller.canRequestPackageInstalls(context)) {
                            viewModel.installDownloadedAppUpdate(context)
                        } else {
                            showPermissionDialog = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("${currentState.release.tagName} をインストール")
                }
                if (!AppUpdateInstaller.canRequestPackageInstalls(context)) {
                    Text(
                        text = "インストールには、Androidの設定でこのアプリへ「不明なアプリのインストール」を許可する必要があります。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ReleasePageButton(currentState.release.htmlUrl)
            }

            is AppUpdateUiState.Installing -> {
                ReleaseSummary(currentState.release)
                LinearProgressIndicator(
                    progress = { currentState.progressFraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "${currentState.release.tagName} をインストールしています…" +
                        "Androidが確認画面を表示した場合は、画面の指示に従ってください。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            is AppUpdateUiState.Failed -> {
                Text(
                    text = currentState.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                val release = currentState.release
                if (release != null) {
                    ReleaseSummary(release)
                }
                if (currentState.downloadedApkFile != null) {
                    Button(
                        onClick = {
                            if (AppUpdateInstaller.canRequestPackageInstalls(context)) {
                                viewModel.installDownloadedAppUpdate(context)
                            } else {
                                showPermissionDialog = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("インストールを再試行")
                    }
                } else if (release != null) {
                    Button(
                        onClick = { viewModel.downloadAppUpdate() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("ダウンロードを再試行")
                    }
                }
                OutlinedButton(
                    onClick = { viewModel.checkForAppUpdate(manual = true) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("更新を再確認")
                }
                ReleasePageButton(release?.htmlUrl ?: GitHubAppUpdateClient.RELEASES_PAGE_URL)
            }
        }
    }

    if (showPermissionDialog) {
        InstallPermissionDialog(onDismiss = { showPermissionDialog = false })
    }
    if (showReleaseHistory) {
        ReleaseHistoryDialog(
            viewModel = viewModel,
            onDismiss = { showReleaseHistory = false },
        )
    }
}

/**
 * Release history from GitHub Releases: past versions with their release
 * notes, newest first. Loading and failure (e.g. offline) states offer a
 * retry instead of an empty list.
 */
@Composable
private fun ReleaseHistoryDialog(viewModel: SolisViewModel, onDismiss: () -> Unit) {
    val historyState by viewModel.releaseHistoryState.collectAsState()
    LaunchedEffect(Unit) { viewModel.loadReleaseHistory() }
    val currentVersion = AppVersion.parse(viewModel.currentVersionName)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("更新履歴") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (val current = historyState) {
                    ReleaseHistoryUiState.Idle, ReleaseHistoryUiState.Loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator()
                            Spacer(Modifier.width(12.dp))
                            Text("GitHub Releasesから取得しています…")
                        }
                    }

                    is ReleaseHistoryUiState.Failed -> {
                        Text(
                            text = "更新履歴を取得できませんでした。通信状態を確認して再試行してください。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = current.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(
                            onClick = { viewModel.loadReleaseHistory(force = true) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("再試行")
                        }
                    }

                    is ReleaseHistoryUiState.Loaded -> {
                        if (current.entries.isEmpty()) {
                            Text(
                                text = "表示できる更新履歴がありません。",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        current.entries.forEach { entry ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val isCurrent = currentVersion != null &&
                                    entry.version == currentVersion
                                Text(
                                    text = entry.tagName +
                                        if (isCurrent) "（現在のバージョン）" else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                val publishedDate = entry.publishedAt?.take(10)
                                if (!publishedDate.isNullOrBlank()) {
                                    Text(
                                        text = "公開日: $publishedDate",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val notes = entry.notes.trim()
                                if (notes.isEmpty()) {
                                    Text(
                                        text = "更新内容は記載されていません。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    ReleaseNotesText(notes.take(MAX_RELEASE_NOTES_CHARS))
                                }
                                if (notes.length > MAX_RELEASE_NOTES_CHARS) {
                                    Text(
                                        text = "（リリースノートは一部のみ表示しています）",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                        TextButton(
                            onClick = { viewModel.loadReleaseHistory(force = true) },
                        ) {
                            Text("再読み込み")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる")
            }
        },
    )
}

/** Explains the unknown-app install permission and opens Android settings. */
@Composable
internal fun InstallPermissionDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("インストール許可が必要です") },
        text = {
            Text(
                "GitHubから取得したAPKをインストールするには、Androidの設定でSolisへ" +
                    "「不明なアプリのインストール」を許可してください。許可後、この画面に戻って" +
                    "インストールボタンをもう一度押してください。\n\n" +
                    "署名が現在のアプリと異なるAPKは、許可してもAndroidが上書き更新を拒否します。",
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onDismiss()
                    context.startActivity(AppUpdateInstaller.unknownAppSourcesIntent(context))
                },
            ) {
                Text("Androidの設定を開く")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("キャンセル")
            }
        },
    )
}

@Composable
internal fun ReleaseSummary(release: AppRelease) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "新しいバージョン: ${release.tagName}",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
        )
        if (release.apkAsset.sizeBytes > 0) {
            Text(
                text = "APKサイズ: ${formatBytes(release.apkAsset.sizeBytes)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "更新内容",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
        val notes = release.notes.trim()
        if (notes.isEmpty()) {
            Text(
                text = "更新内容は記載されていません。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ReleaseNotesText(notes.take(MAX_RELEASE_NOTES_CHARS))
            if (notes.length > MAX_RELEASE_NOTES_CHARS) {
                Text(
                    text = "（リリースノートは一部のみ表示しています）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReleasePageButton(url: String) {
    val context = LocalContext.current
    TextButton(
        onClick = {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        },
    ) {
        Text("GitHubのリリースページを開く")
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.1f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

private fun formatDateTime(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(epochMs))

/**
 * Renders a Markdown release note (fixed template: version heading,
 * summary, detail bullets) as styled blocks instead of raw Markdown.
 */
@Composable
internal fun ReleaseNotesText(notes: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        ReleaseNotes.parse(notes).forEach { block ->
            when (block) {
                is ReleaseNoteBlock.Heading -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                )
                is ReleaseNoteBlock.Bullet -> Text(
                    text = "・" + block.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                is ReleaseNoteBlock.Paragraph -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private const val MAX_RELEASE_NOTES_CHARS = 2_000
