package com.solis.sns.ui.settings

import com.solis.sns.domain.update.AppRelease
import java.io.File

/** State of the GitHub Releases based in-app updater shown in settings. */
sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState

    data object Checking : AppUpdateUiState

    data class UpToDate(
        val latestRelease: AppRelease,
        val checkedAtEpochMs: Long,
    ) : AppUpdateUiState

    data class Available(
        val release: AppRelease,
    ) : AppUpdateUiState

    data class Downloading(
        val release: AppRelease,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : AppUpdateUiState {
        val progressFraction: Float?
            get() = if (totalBytes > 0) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class ReadyToInstall(
        val release: AppRelease,
        val apkFile: File,
    ) : AppUpdateUiState

    data class Failed(
        val message: String,
        val release: AppRelease? = null,
        val downloadedApkFile: File? = null,
    ) : AppUpdateUiState
}
