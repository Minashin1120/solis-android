package com.solis.sns.core.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

/** Result of handing a verified APK to Android's package installer. */
sealed interface AppUpdateInstallResult {
    data object Launched : AppUpdateInstallResult
    data object PermissionRequired : AppUpdateInstallResult
    data class Failed(val message: String) : AppUpdateInstallResult
}

/**
 * Android-side update installation helpers: unknown-app permission guidance,
 * APK package/signature preflight, and launching the system installer.
 */
object AppUpdateInstaller {
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun unknownAppSourcesIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun install(context: Context, apkFile: File): AppUpdateInstallResult {
        if (!apkFile.isFile) {
            return AppUpdateInstallResult.Failed("ダウンロードしたAPKが見つかりません。もう一度ダウンロードしてください")
        }
        preflightFailure(context, apkFile)?.let { return AppUpdateInstallResult.Failed(it) }
        if (!canRequestPackageInstalls(context)) {
            return AppUpdateInstallResult.PermissionRequired
        }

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
