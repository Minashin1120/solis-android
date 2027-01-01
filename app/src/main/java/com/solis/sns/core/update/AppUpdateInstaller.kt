package com.solis.sns.core.update

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Result of handing a verified APK to Android's package installer. */
sealed interface AppUpdateInstallResult {
    /** Legacy `ACTION_VIEW` installer was opened (Android 11 and below). */
    data object Launched : AppUpdateInstallResult

    /** A [PackageInstaller] session was committed; watch the callbacks. */
    data class SessionStarted(val sessionId: Int) : AppUpdateInstallResult

    data object PermissionRequired : AppUpdateInstallResult
    data class Failed(val message: String) : AppUpdateInstallResult
}

/** Terminal outcome of a committed [PackageInstaller] session. */
sealed interface AppUpdateInstallOutcome {
    data object Success : AppUpdateInstallOutcome
    data object Aborted : AppUpdateInstallOutcome
    data class Failed(val message: String) : AppUpdateInstallOutcome
}

/**
 * Android-side update installation helpers: unknown-app permission guidance,
 * APK package/signature preflight, and installation.
 *
 * On Android 12 (API 31) and later the verified APK is installed through a
 * [PackageInstaller] session instead of an `ACTION_VIEW` intent:
 *
 * - The session declares `USER_ACTION_NOT_REQUIRED` and the app declares
 *   `UPDATE_PACKAGES_WITHOUT_USER_ACTION`. Per the official
 *   `SessionParams.setRequireUserAction` reference, Android then skips its
 *   own confirmation screen when all of these hold: the installer was
 *   granted `REQUEST_INSTALL_PACKAGES` (the per-app "install unknown apps"
 *   toggle), the APK being installed targets a recent enough API level
 *   (API 34+ on Android 16; Solis targets 35), and the installer is
 *   updating itself (or is the update owner / installer of record). The
 *   user has already explicitly tapped "install" in Solis at that point,
 *   so this removes only the duplicate system confirmation.
 * - Android may still require user action (older target API on a future
 *   Android, ownership enforcement by another installer, verification
 *   prompts, ...). That arrives as `STATUS_PENDING_USER_ACTION` with a
 *   confirmation intent in `Intent.EXTRA_INTENT`, which is launched so the
 *   system update screen is shown; cancelling it reports
 *   `STATUS_FAILURE_ABORTED`.
 * - Install progress is reported through
 *   [PackageInstaller.SessionCallback.onProgressChanged] plus staging
 *   progress while the APK is written into the session.
 *
 * `SessionParams.setRequestUpdateOwnership(true)` (API 34+) is deliberately
 * not used: the reference says update-ownership enforcement can only be
 * enabled on the *initial* installation and is a no-op on update, and
 * Solis's first install is done by the browser/files app, not by Solis
 * itself, so it cannot become the update owner this way.
 * `Session.requestUserPreapproval` (API 34+) is also not used: it exists
 * to ask for approval *before* downloading/staging, while Solis only
 * installs after an explicit in-app download + install tap, so it would
 * add a second confirmation without changing the outcome.
 *
 * Play In-App Updates is not usable here: it only delivers updates for
 * apps installed from Google Play, and Solis is distributed as a
 * sideloaded APK from GitHub Releases.
 *
 * Android 11 (API 30) and below keep the legacy `ACTION_VIEW` +
 * FileProvider flow, which always shows the system installer screen.
 */
object AppUpdateInstaller {
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    /** First API level using the PackageInstaller session flow. */
    const val SESSION_INSTALL_MIN_SDK = 31

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun unknownAppSourcesIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Installs [apkFile] after preflight. [onProgress] receives 0f..1f
     * session progress and [onOutcome] the terminal result; both are only
     * used by the session flow (API 31+). Call from a background thread:
     * writing the APK into the session is file I/O.
     */
    fun install(
        context: Context,
        apkFile: File,
        onProgress: (Float) -> Unit = {},
        onOutcome: (AppUpdateInstallOutcome) -> Unit = {},
    ): AppUpdateInstallResult {
        if (!apkFile.isFile) {
            return AppUpdateInstallResult.Failed("ダウンロードしたAPKが見つかりません。もう一度ダウンロードしてください")
        }
        preflightFailure(context, apkFile)?.let { return AppUpdateInstallResult.Failed(it) }
        if (!canRequestPackageInstalls(context)) {
            return AppUpdateInstallResult.PermissionRequired
        }
        return if (Build.VERSION.SDK_INT >= SESSION_INSTALL_MIN_SDK) {
            installViaSession(context, apkFile, onProgress, onOutcome)
        } else {
            installViaViewIntent(context, apkFile)
        }
    }

    private fun installViaSession(
        context: Context,
        apkFile: File,
        onProgress: (Float) -> Unit,
        onOutcome: (AppUpdateInstallOutcome) -> Unit,
    ): AppUpdateInstallResult {
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL,
        ).apply {
            setAppPackageName(context.packageName)
            setAppLabel(
                context.applicationInfo.loadLabel(context.packageManager),
            )
            setSize(apkFile.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(
                    PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                )
            }
        }

        val sessionId = try {
            packageInstaller.createSession(params)
        } catch (error: Exception) {
            return AppUpdateInstallResult.Failed(
                "インストールセッションを作成できませんでした: ${error.message ?: "不明なエラー"}",
            )
        }

        val finished = AtomicBoolean(false)
        var receiver: BroadcastReceiver? = null
        var sessionCallback: PackageInstaller.SessionCallback? = null

        fun cleanup(abandon: Boolean) {
            receiver?.let {
                runCatching { context.unregisterReceiver(it) }
                receiver = null
            }
            sessionCallback?.let {
                runCatching { packageInstaller.unregisterSessionCallback(it) }
                sessionCallback = null
            }
            if (abandon) {
                runCatching { packageInstaller.abandonSession(sessionId) }
            }
        }

        fun finish(outcome: AppUpdateInstallOutcome, abandon: Boolean = false) {
            if (!finished.compareAndSet(false, true)) return
            cleanup(abandon)
            onOutcome(outcome)
        }

        val statusReceiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.getIntExtra(EXTRA_SESSION_ID, -1) != sessionId) return
                when (val status = intent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE,
                )) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        // Android wants its own confirmation screen (the
                        // no-user-action conditions were not all met).
                        @Suppress("DEPRECATION")
                        val confirmation = intent.getParcelableExtra<Intent>(
                            Intent.EXTRA_INTENT,
                        )
                        if (confirmation == null) {
                            finish(
                                AppUpdateInstallOutcome.Failed(
                                    "Androidの更新確認画面を開けませんでした",
                                ),
                                abandon = true,
                            )
                            return
                        }
                        try {
                            receiverContext.startActivity(
                                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } catch (error: Exception) {
                            finish(
                                AppUpdateInstallOutcome.Failed(
                                    "Androidの更新確認画面を開けませんでした: " +
                                        (error.message ?: "不明なエラー"),
                                ),
                                abandon = true,
                            )
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS ->
                        finish(AppUpdateInstallOutcome.Success)
                    PackageInstaller.STATUS_FAILURE_ABORTED ->
                        finish(AppUpdateInstallOutcome.Aborted)
                    else -> finish(
                        AppUpdateInstallOutcome.Failed(
                            installFailureMessage(
                                status,
                                intent.getStringExtra(
                                    PackageInstaller.EXTRA_STATUS_MESSAGE,
                                ),
                            ),
                        ),
                    )
                }
            }
        }

        val progressCallback = object : PackageInstaller.SessionCallback() {
            override fun onCreated(createdSessionId: Int) = Unit
            override fun onBadgingChanged(changedSessionId: Int) = Unit
            override fun onActiveChanged(changedSessionId: Int, active: Boolean) = Unit
            override fun onProgressChanged(changedSessionId: Int, progress: Float) {
                if (changedSessionId == sessionId) {
                    onProgress(progress.coerceIn(0f, 1f))
                }
            }
            override fun onFinished(finishedSessionId: Int, success: Boolean) {
                // The status broadcast carries the detailed result
                // (success / aborted / failure reason); do not race it
                // with a generic message here.
            }
        }

        receiver = statusReceiver
        sessionCallback = progressCallback

        return try {
            ContextCompat.registerReceiver(
                context,
                statusReceiver,
                IntentFilter(statusAction(context)),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            packageInstaller.registerSessionCallback(
                progressCallback,
                Handler(Looper.getMainLooper()),
            )

            packageInstaller.openSession(sessionId).use { session ->
                session.openWrite(apkFile.name, 0, apkFile.length()).use { output ->
                    apkFile.inputStream().buffered().use { input ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var written = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            written += read
                            if (apkFile.length() > 0) {
                                val fraction =
                                    (written.toFloat() / apkFile.length()).coerceIn(0f, 1f)
                                runCatching { session.setStagingProgress(fraction) }
                                onProgress(fraction)
                            }
                        }
                    }
                    session.fsync(output)
                }

                val statusIntent = Intent(statusAction(context)).apply {
                    setPackage(context.packageName)
                    putExtra(EXTRA_SESSION_ID, sessionId)
                }
                // The PendingIntent must be mutable: the system fills in
                // EXTRA_STATUS / EXTRA_INTENT, and commit() rejects an
                // immutable status receiver when targeting API 35+.
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    statusIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pendingIntent.intentSender)
            }
            AppUpdateInstallResult.SessionStarted(sessionId)
        } catch (error: Exception) {
            cleanup(abandon = true)
            AppUpdateInstallResult.Failed(
                "インストールを開始できませんでした: ${error.message ?: "不明なエラー"}",
            )
        }
    }

    private fun statusAction(context: Context): String =
        "${context.packageName}.APP_UPDATE_INSTALL_STATUS"

    private const val EXTRA_SESSION_ID = "com.solis.sns.extra.UPDATE_SESSION_ID"

    /** User-facing message for a `PackageInstaller.STATUS_FAILURE*` code. */
    fun installFailureMessage(status: Int, detail: String?): String {
        val reason = when (status) {
            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                "Androidにインストールがブロックされました"
            PackageInstaller.STATUS_FAILURE_INVALID ->
                "APKが無効なためインストールできませんでした"
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "既存のアプリと競合するためインストールできませんでした"
            PackageInstaller.STATUS_FAILURE_STORAGE ->
                "空き容量が不足しているためインストールできませんでした"
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "この端末と互換性がないためインストールできませんでした"
            PackageInstaller.STATUS_FAILURE_TIMEOUT ->
                "インストールがタイムアウトしました"
            else -> "インストールに失敗しました"
        }
        return if (detail.isNullOrBlank()) reason else "$reason（$detail）"
    }

    private fun installViaViewIntent(
        context: Context,
        apkFile: File,
    ): AppUpdateInstallResult {
        val apkUri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
        }.getOrElse {
            return AppUpdateInstallResult.Failed("APKをインストーラーへ渡せませんでした: ${it.message ?: "不明なエラー"}")
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(intent)
            AppUpdateInstallResult.Launched
        } catch (_: ActivityNotFoundException) {
            AppUpdateInstallResult.Failed("APKインストーラーを開けませんでした")
        } catch (error: SecurityException) {
            AppUpdateInstallResult.Failed("APKインストーラーの起動が許可されませんでした: ${error.message ?: "権限エラー"}")
        }
    }

    /**
     * Returns a user-facing failure reason, or null when the APK looks
     * installable over the current app. Android itself still makes the final
     * decision; this catches the common package/signature mismatch cases
     * before the system installer shows a generic failure.
     */
    fun preflightFailure(context: Context, apkFile: File): String? {
        val packageManager = context.packageManager
        val archiveInfo = archivePackageInfo(packageManager, apkFile)
            ?: return "APKを読み取れませんでした。ファイルが壊れている可能性があります"

        if (archiveInfo.packageName != context.packageName) {
            return "このAPKは別パッケージ（${archiveInfo.packageName}）のため、現在のアプリを更新できません"
        }

        val currentInfo = runCatching {
            installedPackageInfo(packageManager, context.packageName)
        }.getOrNull() ?: return null

        if (archiveInfo.longVersionCodeCompat() <= currentInfo.longVersionCodeCompat()) {
            return "ダウンロードしたAPKは現在のバージョン以下（versionCode ${archiveInfo.longVersionCodeCompat()}）のため更新できません"
        }

        val currentSigners = signerDigests(currentInfo)
        val archiveSigners = signerDigests(archiveInfo)
        if (currentSigners.isNotEmpty() && archiveSigners.isNotEmpty() && currentSigners != archiveSigners) {
            return "署名が現在のアプリと異なるため、Androidは上書き更新を拒否します。" +
                "同じ署名のリリースを使うか、データが消えることを理解したうえで手動で入れ替えてください"
        }
        return null
    }

    private fun archivePackageInfo(packageManager: PackageManager, apkFile: File): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return runCatching {
            packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }.getOrNull()
    }

    private fun installedPackageInfo(packageManager: PackageManager, packageName: String): PackageInfo {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(flags.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, flags)
        }
    }

    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures ?: emptyArray()
        }
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte) }
        }.toSet()
    }

    private fun PackageInfo.longVersionCodeCompat(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            longVersionCode
        } else {
            @Suppress("DEPRECATION")
            versionCode.toLong()
        }
}
