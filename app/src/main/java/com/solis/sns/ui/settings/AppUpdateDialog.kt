package com.solis.sns.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.solis.sns.core.update.AppUpdateInstaller
import com.solis.sns.domain.update.AppUpdateUiState
import com.solis.sns.ui.SolisViewModel

/**
 * Update dialog shown above any screen when a new version is found.
 * Download (with progress and cancel) and install happen in place; the
 * settings section remains available as well. Closing the dialog while
 * downloading keeps the download running and reopens the dialog when it
 * finishes.
 */
@Composable
fun AppUpdateDialog(viewModel: SolisViewModel) {
    val visible by viewModel.appUpdateDialogVisible.collectAsState()
    val state by viewModel.appUpdateState.collectAsState()
    if (!visible) return

    val context = LocalContext.current
    var showPermissionDialog by remember { mutableStateOf(false) }

    fun install() {
        if (AppUpdateInstaller.canRequestPackageInstalls(context)) {
            // The dialog closes when the installer actually launches;
            // failures stay in the dialog for retry.
            viewModel.installDownloadedAppUpdate(context)
        } else {
            showPermissionDialog = true
        }
    }

    // Record the announcement only once the dialog is actually composed,
    // so a version whose dialog never appeared is announced again later.
    val announcedRelease = (state as? AppUpdateUiState.Available)?.release
    LaunchedEffect(announcedRelease) {
        announcedRelease?.let { viewModel.markAppUpdateDialogShown(it) }
    }

    when (val currentState = state) {
        is AppUpdateUiState.Available -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissAppUpdateDialog() },
                title = { Text("アプリの更新があります") },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 400.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ReleaseSummary(currentState.release)
                        Text(
                            text = "ダウンロード後にSHA-256チェックサムを検証してからインストールします。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = { viewModel.downloadAppUpdate() }) {
                        Text("ダウンロード")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissAppUpdateDialog() }) {
                        Text("あとで")
                    }
                },
            )
        }

        is AppUpdateUiState.Downloading -> {
            AlertDialog(
                // Closing only hides the dialog; the download continues and
                // the dialog returns when it finishes.
                onDismissRequest = { viewModel.dismissAppUpdateDialog() },
                title = { Text("${currentState.release.tagName} をダウンロード中") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                "${formatBytes(currentState.downloadedBytes)} / " +
                                    formatBytes(currentState.totalBytes)
                            } else {
                                "${formatBytes(currentState.downloadedBytes)} ダウンロード済み"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "閉じてもダウンロードは続き、完了したらまた表示します。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.dismissAppUpdateDialog() }) {
                        Text("閉じる")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            viewModel.cancelAppUpdateDownload()
                            viewModel.dismissAppUpdateDialog()
                        },
                    ) {
                        Text("ダウンロードをキャンセル")
                    }
                },
            )
        }

        is AppUpdateUiState.ReadyToInstall -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissAppUpdateDialog() },
                title = { Text("ダウンロード完了") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReleaseSummary(currentState.release)
                        Text(
                            text = "ダウンロードとSHA-256検証が完了しました。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                },
                confirmButton = {
                    Button(onClick = { install() }) {
                        Text("インストール")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissAppUpdateDialog() }) {
                        Text("あとで")
                    }
                },
            )
        }

        is AppUpdateUiState.Installing -> {
            AlertDialog(
                // Closing only hides the dialog; the install continues and
                // the dialog returns if it needs attention.
                onDismissRequest = { viewModel.dismissAppUpdateDialog() },
                title = { Text("${currentState.release.tagName} をインストール中") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LinearProgressIndicator(
                            progress = { currentState.progressFraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Androidが確認画面を表示した場合は、画面の指示に従ってください。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.dismissAppUpdateDialog() }) {
                        Text("閉じる")
                    }
                },
            )
        }

        is AppUpdateUiState.Failed -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissAppUpdateDialog() },
                title = { Text("更新に失敗しました") },
                text = {
                    Text(
                        text = currentState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                confirmButton = {
                    if (currentState.downloadedApkFile != null) {
                        Button(onClick = { install() }) {
                            Text("インストールを再試行")
                        }
                    } else if (currentState.release != null) {
                        Button(onClick = { viewModel.downloadAppUpdate() }) {
                            Text("ダウンロードを再試行")
                        }
                    } else {
                        Button(onClick = { viewModel.dismissAppUpdateDialog() }) {
                            Text("閉じる")
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissAppUpdateDialog() }) {
                        Text("閉じる")
                    }
                },
            )
        }

        else -> Unit
    }

    if (showPermissionDialog) {
        InstallPermissionDialog(onDismiss = { showPermissionDialog = false })
    }
}
