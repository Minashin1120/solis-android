package com.solis.sns.core.update

import android.content.Context
import com.solis.sns.core.time.Clock
import com.solis.sns.domain.update.AppRelease
import com.solis.sns.domain.update.AppUpdateAutoCheckGate
import com.solis.sns.domain.update.AppUpdateDialogPolicy
import com.solis.sns.domain.update.AppUpdateException
import com.solis.sns.domain.update.AppUpdateUiState
import com.solis.sns.domain.update.AppVersion
import com.solis.sns.domain.update.ReleaseHistoryEntry
import com.solis.sns.domain.update.ReleaseHistoryUiState
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Process-scoped coordinator for GitHub Releases in-app update checks,
 * downloads, installation progress, and release history.
 *
 * Keeping update state and jobs here (in [com.solis.sns.SolisAppContainer])
 * rather than in Activity-scoped [com.solis.sns.ui.SolisViewModel] ensures
 * that destroying and recreating `MainActivity` while the process stays alive
 * never resets a found update, in-flight check, scheduled retry, or active
 * download back to `Idle` while the throttle gate still remembers the check.
 */
class AppUpdateManager(
    private val currentVersionName: String,
    private val clock: Clock,
    private val fetchLatestRelease: suspend () -> AppRelease,
    private val fetchReleaseHistory: suspend () -> List<ReleaseHistoryEntry>,
    private val downloadAndVerify: suspend (
        release: AppRelease,
        destinationDirectory: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) -> File,
    private val updateDirectoryProvider: () -> File,
    private val isAutoCheckEnabled: suspend () -> Boolean,
    private val getLastNotifiedVersion: suspend () -> String,
    private val setLastNotifiedVersion: suspend (String) -> Unit,
    private val installApk: suspend (
        context: Context,
        apkFile: File,
        onProgress: (Float) -> Unit,
        onOutcome: (AppUpdateInstallOutcome) -> Unit,
    ) -> AppUpdateInstallResult = { context, apkFile, onProgress, onOutcome ->
        AppUpdateInstaller.install(
            context = context.applicationContext,
            apkFile = apkFile,
            onProgress = onProgress,
            onOutcome = onOutcome,
        )
    },
    private val gate: AppUpdateAutoCheckGate = AppUpdateAutoCheckGate(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val jobLock = Any()

    private val _state = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    private val _dialogVisible = MutableStateFlow(false)
    val dialogVisible: StateFlow<Boolean> = _dialogVisible.asStateFlow()

    private val _releaseHistoryState =
        MutableStateFlow<ReleaseHistoryUiState>(ReleaseHistoryUiState.Idle)
    val releaseHistoryState: StateFlow<ReleaseHistoryUiState> = _releaseHistoryState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    // True while an update dialog flow (announce -> download -> install) is
    // in progress, so completion reopens the dialog even if it was closed
    // while downloading.
    @Volatile
    private var dialogSession = false

    private var activeJob: Job? = null
    private var retryJob: Job? = null
    private var releaseHistoryJob: Job? = null

    /**
     * Triggers an automatic check if allowed by [gate] and current UI state.
     * Pass [isLaunch] = true on a fresh Activity launch (`savedInstanceState == null`)
     * or when the user just enabled automatic checks.
     */
    fun maybeAutoCheck(isLaunch: Boolean) {
        val current = _state.value
        // Never replace a downloaded-but-not-installed APK state with a
        // fresh check; the user may be about to retry the install.
        if (current is AppUpdateUiState.Failed && current.downloadedApkFile != null) {
            return
        }
        when (current) {
            is AppUpdateUiState.Downloading,
            is AppUpdateUiState.Installing,
            is AppUpdateUiState.ReadyToInstall,
            AppUpdateUiState.Checking -> return
            else -> Unit
        }
        startCheck(manual = false, isLaunch = isLaunch)
    }

    fun checkForUpdate(manual: Boolean = true) {
        startCheck(manual = manual, isLaunch = false)
    }

    private fun startCheck(manual: Boolean, isLaunch: Boolean) {
        val previous: AppUpdateUiState
        synchronized(jobLock) {
            // Block overlapping checks (including manual checks while an
            // existing check is already running) so in-flight work is never
            // clobbered or duplicated.
            if (activeJob?.isActive == true || _state.value is AppUpdateUiState.Checking) {
                if (manual) {
                    _messages.tryEmit("更新を確認中です")
                }
                return
            }
            previous = _state.value
            if (previous is AppUpdateUiState.Downloading ||
                previous is AppUpdateUiState.Installing
            ) {
                return
            }
            if (!manual && !gate.tryClaim(clock.nowMs(), isLaunch = isLaunch)) return
            _state.value = AppUpdateUiState.Checking
            activeJob = scope.launch {
                try {
                    if (!manual && !isAutoCheckEnabled()) {
                        gate.releaseClaim()
                        _state.value = previous
                        return@launch
                    }
                    val release = fetchLatestRelease()
                    val checkedAt = clock.nowMs()
                    val currentVersion = AppVersion.parse(currentVersionName)
                        ?: throw AppUpdateException(
                            "現在のバージョンを読み取れませんでした: $currentVersionName",
                        )
                    gate.recordSuccess(checkedAt)
                    synchronized(jobLock) {
                        retryJob?.cancel()
                        retryJob = null
                    }
                    if (release.version > currentVersion) {
                        _state.value = AppUpdateUiState.Available(release)
                        maybeShowDialog(release, manual)
                    } else {
                        _state.value = AppUpdateUiState.UpToDate(release, checkedAt)
                    }
                } catch (error: CancellationException) {
                    if (!manual) gate.releaseClaim()
                    _state.value = previous
                    throw error
                } catch (error: Exception) {
                    val retryDelayMs = gate.recordFailure(
                        nowMs = clock.nowMs(),
                        retryNotBeforeMs =
                            (error as? AppUpdateException)?.retryNotBeforeEpochMs,
                    )
                    if (manual) {
                        _state.value = AppUpdateUiState.Failed(
                            message = error.message ?: "更新確認に失敗しました",
                            release = (previous as? AppUpdateUiState.Available)?.release
                                ?: (previous as? AppUpdateUiState.ReadyToInstall)?.release
                                ?: (previous as? AppUpdateUiState.Failed)?.release,
                            downloadedApkFile = (previous as? AppUpdateUiState.ReadyToInstall)?.apkFile
                                ?: (previous as? AppUpdateUiState.Failed)?.downloadedApkFile,
                        )
                    } else {
                        // Automatic failures stay silent in the UI (the previous
                        // state, e.g. an already-found update, is kept), and
                        // schedule a short in-process retry with backoff.
                        _state.value = previous
                        if (retryDelayMs != null) {
                            synchronized(jobLock) {
                                retryJob?.cancel()
                                retryJob = scope.launch {
                                    delay(retryDelayMs)
                                    maybeAutoCheck(isLaunch = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Shows the update dialog for a newly found release. Automatic checks
     * announce each version only once (see [AppUpdateDialogPolicy]); a manual
     * check always shows it because the user explicitly asked.
     *
     * The version is recorded as notified only when the dialog is actually
     * composed ([markDialogShown]), not here.
     */
    private suspend fun maybeShowDialog(release: AppRelease, manual: Boolean) {
        if (!manual) {
            val lastNotified = getLastNotifiedVersion()
            if (!AppUpdateDialogPolicy.shouldShowOnAutoCheck(release.version, lastNotified)) return
        }
        dialogSession = true
        _dialogVisible.value = true
    }

    /** Records that the update dialog for [release] was actually shown. */
    fun markDialogShown(release: AppRelease) {
        scope.launch {
            val lastNotified = getLastNotifiedVersion()
            if (AppUpdateDialogPolicy.shouldShowOnAutoCheck(release.version, lastNotified)) {
                setLastNotifiedVersion(release.version.toString())
            }
        }
    }

    /** Loads the GitHub Releases history for the settings update section. */
    fun loadReleaseHistory(force: Boolean = false) {
        synchronized(jobLock) {
            if (releaseHistoryJob?.isActive == true) return
            if (!force && _releaseHistoryState.value is ReleaseHistoryUiState.Loaded) return
            _releaseHistoryState.value = ReleaseHistoryUiState.Loading
            releaseHistoryJob = scope.launch {
                try {
                    val entries = fetchReleaseHistory()
                    _releaseHistoryState.value = ReleaseHistoryUiState.Loaded(entries)
                } catch (error: CancellationException) {
                    _releaseHistoryState.value = ReleaseHistoryUiState.Idle
                    throw error
                } catch (error: Exception) {
                    _releaseHistoryState.value = ReleaseHistoryUiState.Failed(
                        error.message ?: "更新履歴の取得に失敗しました",
                    )
                }
            }
        }
    }

    fun dismissDialog() {
        _dialogVisible.value = false
        // Closing during a download/install keeps the session so the
        // dialog returns when it finishes; closing otherwise ends it.
        if (_state.value !is AppUpdateUiState.Downloading &&
            _state.value !is AppUpdateUiState.Installing
        ) {
            dialogSession = false
        }
    }

    fun downloadUpdate() {
        val release: AppRelease
        synchronized(jobLock) {
            if (activeJob?.isActive == true) return
            release = when (val current = _state.value) {
                is AppUpdateUiState.Available -> current.release
                is AppUpdateUiState.Failed -> current.release ?: return
                else -> return
            }
            _state.value = AppUpdateUiState.Downloading(release, 0L, release.apkAsset.sizeBytes)
            activeJob = scope.launch {
                var lastReportedBytes = 0L
                try {
                    val apkFile = downloadAndVerify(
                        release,
                        updateDirectoryProvider(),
                    ) { downloadedBytes, totalBytes ->
                        if (downloadedBytes - lastReportedBytes >= PROGRESS_STEP_BYTES ||
                            (totalBytes > 0 && downloadedBytes >= totalBytes)
                        ) {
                            lastReportedBytes = downloadedBytes
                            _state.value = AppUpdateUiState.Downloading(
                                release = release,
                                downloadedBytes = downloadedBytes,
                                totalBytes = totalBytes,
                            )
                        }
                    }
                    _state.value = AppUpdateUiState.ReadyToInstall(release, apkFile)
                    if (dialogSession) {
                        _dialogVisible.value = true
                    }
                } catch (error: CancellationException) {
                    _state.value = AppUpdateUiState.Available(release)
                    throw error
                } catch (error: Exception) {
                    _state.value = AppUpdateUiState.Failed(
                        message = error.message ?: "APKのダウンロードに失敗しました",
                        release = release,
                    )
                    if (dialogSession) {
                        _dialogVisible.value = true
                    }
                }
            }
        }
    }

    fun cancelDownload() {
        synchronized(jobLock) {
            if (_state.value is AppUpdateUiState.Downloading) {
                activeJob?.cancel()
            }
        }
    }

    fun installDownloadedUpdate(
        context: Context,
        onMessage: ((String) -> Unit)? = null,
    ) {
        val emitMessage: (String) -> Unit = { msg ->
            _messages.tryEmit(msg)
            onMessage?.invoke(msg)
        }
        val (release, apkFile) = synchronized(jobLock) {
            if (activeJob?.isActive == true) return
            val target = when (val current = _state.value) {
                is AppUpdateUiState.ReadyToInstall -> current.release to current.apkFile
                is AppUpdateUiState.Failed -> {
                    val failedRelease = current.release ?: return
                    val failedFile = current.downloadedApkFile ?: return
                    failedRelease to failedFile
                }
                else -> return
            }
            _state.value = AppUpdateUiState.Installing(target.first, target.second, 0f)
            target
        }
        val appContext = context.applicationContext
        synchronized(jobLock) {
            activeJob = scope.launch {
                val result = installApk(
                    appContext,
                    apkFile,
                    { fraction ->
                        val current = _state.value
                        if (current is AppUpdateUiState.Installing &&
                            current.release == release
                        ) {
                            _state.value = current.copy(progressFraction = fraction)
                        }
                    },
                    onOutcome@ { outcome ->
                        // The session result can arrive before install()
                        // returns; only the Installing state is ours to move.
                        if (_state.value !is AppUpdateUiState.Installing) {
                            return@onOutcome
                        }
                        when (outcome) {
                            AppUpdateInstallOutcome.Success -> {
                                // Android normally restarts the process into the
                                // new version; this covers it not doing so.
                                dialogSession = false
                                _dialogVisible.value = false
                                _state.value = AppUpdateUiState.Idle
                                emitMessage("更新が完了しました")
                            }
                            AppUpdateInstallOutcome.Aborted -> {
                                _state.value = AppUpdateUiState.Failed(
                                    message = "インストールがキャンセルされました",
                                    release = release,
                                    downloadedApkFile = apkFile,
                                )
                                if (dialogSession) {
                                    _dialogVisible.value = true
                                }
                            }
                            is AppUpdateInstallOutcome.Failed -> {
                                _state.value = AppUpdateUiState.Failed(
                                    message = outcome.message,
                                    release = release,
                                    downloadedApkFile = apkFile,
                                )
                                if (dialogSession) {
                                    _dialogVisible.value = true
                                }
                            }
                        }
                    },
                )
                // A terminal outcome may already have moved the state on.
                if (_state.value !is AppUpdateUiState.Installing) return@launch
                when (result) {
                    AppUpdateInstallResult.Launched -> {
                        // Legacy installer screen (Android 11 and below): its
                        // result is not reported back, so stay ready to retry.
                        dialogSession = false
                        _dialogVisible.value = false
                        _state.value = AppUpdateUiState.ReadyToInstall(release, apkFile)
                        emitMessage("インストーラーを開きました。画面の指示に従って更新してください")
                    }
                    is AppUpdateInstallResult.SessionStarted -> {
                        // Progress/outcome arrive through the callbacks; if
                        // Android needs its confirmation screen it is launched
                        // by the installer's status receiver.
                        if (dialogSession) {
                            _dialogVisible.value = true
                        }
                    }
                    AppUpdateInstallResult.PermissionRequired -> {
                        _state.value = AppUpdateUiState.Failed(
                            message = "このアプリからAPKをインストールする許可が必要です。" +
                                "下のボタンからAndroidの設定で「不明なアプリのインストール」を許可してください",
                            release = release,
                            downloadedApkFile = apkFile,
                        )
                    }
                    is AppUpdateInstallResult.Failed -> {
                        _state.value = AppUpdateUiState.Failed(
                            message = result.message,
                            release = release,
                            downloadedApkFile = apkFile,
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val PROGRESS_STEP_BYTES = 256L * 1024L
    }
}
