package com.solis.sns.data.update

import com.solis.sns.domain.update.AppRelease
import com.solis.sns.domain.update.AppUpdateException
import com.solis.sns.domain.update.GitHubReleaseFeedParser
import com.solis.sns.domain.update.GitHubReleaseParser
import com.solis.sns.domain.update.ReleaseHistoryEntry
import com.solis.sns.domain.update.Sha256Sums
import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Fetches the latest Solis release from GitHub and downloads its APK after
 * verifying the published SHA-256 checksum. No credentials are sent; the
 * repository and release assets are public.
 *
 * Unauthenticated REST API requests are limited to 60/hour per IP, which a
 * shared carrier/VPN address can exhaust without Solis doing anything
 * wrong. When the API answers 403/429 (rate limit) or a server error, the
 * latest-release check falls back to the `releases.atom` feed on
 * github.com, which does not consume the REST quota. Text responses are
 * also revalidated with ETag/`If-None-Match` within the process so repeat
 * checks transfer no body when nothing changed (note: GitHub only exempts
 * *authenticated* 304 responses from the primary rate limit, so this is a
 * bandwidth/latency saving, not a quota saving).
 */
class GitHubAppUpdateClient(
    private val httpClient: OkHttpClient,
    private val currentVersionName: String,
    private val latestReleaseUrl: String = LATEST_RELEASE_URL,
    private val releaseHistoryUrl: String = RELEASE_HISTORY_URL,
    private val releaseFeedUrl: String = RELEASE_FEED_URL,
    private val requireHttps: Boolean = true,
    private val allowedHosts: Set<String>? = DEFAULT_ALLOWED_HOSTS,
) {
    suspend fun fetchLatestRelease(): AppRelease {
        val release = try {
            val body = executeText(
                request(latestReleaseUrl)
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .build(),
                maxBytes = MAX_RELEASE_JSON_BYTES,
            )
            GitHubReleaseParser.parseLatestRelease(body)
        } catch (error: AppUpdateException) {
            val code = error.httpCode
            if (code == null || !(error.isRateLimited || code >= 500)) throw error
            // Rate-limited or GitHub-side failure: the Atom feed on
            // github.com still tells us the newest release and its notes.
            val feedBody = try {
                executeText(
                    request(releaseFeedUrl)
                        .header("Accept", "application/atom+xml")
                        .build(),
                    maxBytes = MAX_FEED_BYTES,
                )
            } catch (_: Exception) {
                throw error
            }
            GitHubReleaseFeedParser.parseLatestRelease(feedBody)
        }
        validateDownloadUrl(release.htmlUrl)
        validateDownloadUrl(release.apkAsset.downloadUrl)
        validateDownloadUrl(release.checksumAsset.downloadUrl)
        return release
    }

    /** Fetches recent releases (newest first) for the update history. */
    suspend fun fetchReleaseHistory(limit: Int = DEFAULT_HISTORY_LIMIT): List<ReleaseHistoryEntry> {
        val separator = if (releaseHistoryUrl.contains('?')) "&" else "?"
        val url = releaseHistoryUrl + separator + "per_page=" + limit.coerceIn(1, MAX_HISTORY_LIMIT)
        val body = executeText(
            request(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .build(),
            maxBytes = MAX_HISTORY_JSON_BYTES,
        )
        val entries = GitHubReleaseParser.parseReleaseHistory(body)
        entries.forEach { validateDownloadUrl(it.htmlUrl) }
        return entries
    }

    /**
     * Downloads [release]'s APK into [destinationDirectory], verifies it
     * against `SHA256SUMS.txt`, and returns the verified file. A checksum
     * mismatch deletes the download and throws [AppUpdateException].
     */
    suspend fun downloadAndVerify(
        release: AppRelease,
        destinationDirectory: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        if (!destinationDirectory.exists() && !destinationDirectory.mkdirs()) {
            throw AppUpdateException("更新ファイルの保存先を作成できませんでした")
        }
        if (release.apkAsset.sizeBytes > MAX_APK_BYTES) {
            throw AppUpdateException("APKサイズが想定より大きいためダウンロードを中止しました")
        }

        val checksumText = executeText(
            request(release.checksumAsset.downloadUrl).build(),
            maxBytes = MAX_CHECKSUM_BYTES,
        )
        val expectedHash = Sha256Sums.expectedHash(checksumText, release.apkAsset.name)
            ?: throw AppUpdateException("SHA256SUMS.txtに ${release.apkAsset.name} のチェックサムがありません")

        val destination = File(destinationDirectory, release.apkAsset.name)
        val partial = File(destinationDirectory, "${release.apkAsset.name}.part")
        partial.delete()
        // Keep only the APK being downloaded; older verified downloads are
        // superseded by the latest release.
        destinationDirectory.listFiles()
            ?.filter { it.isFile && it.name.startsWith("solis-") && it.name.endsWith(".apk") && it != destination }
            ?.forEach { it.delete() }

        try {
            downloadToFile(release, partial, onProgress)
            if (release.apkAsset.sizeBytes > 0 && partial.length() != release.apkAsset.sizeBytes) {
                throw AppUpdateException(
                    "APKのダウンロードが不完全です（${partial.length()} / ${release.apkAsset.sizeBytes} bytes）",
                )
            }
            if (!Sha256Sums.matches(partial, expectedHash)) {
                throw AppUpdateException("APKのSHA-256チェックサムが一致しないため、更新を中止しました")
            }
            destination.delete()
            if (!partial.renameTo(destination)) {
                partial.copyTo(destination, overwrite = true)
                partial.delete()
            }
            destination
        } catch (error: Throwable) {
            partial.delete()
            throw error
        }
    }

    private suspend fun downloadToFile(
        release: AppRelease,
        destination: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        val response = execute(request(release.apkAsset.downloadUrl).build())
        response.use {
            if (!it.isSuccessful) {
                throw AppUpdateException("APKのダウンロードに失敗しました（HTTP ${it.code}）")
            }
            val body = it.body ?: throw AppUpdateException("APKのダウンロード応答が空でした")
            val total = when {
                body.contentLength() > 0 -> body.contentLength()
                release.apkAsset.sizeBytes > 0 -> release.apkAsset.sizeBytes
                else -> -1L
            }
            if (total > MAX_APK_BYTES) {
                throw AppUpdateException("APKサイズが想定より大きいためダウンロードを中止しました")
            }
            var downloaded = 0L
            body.byteStream().buffered().use { input ->
                destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            throw AppUpdateException("APKサイズが想定より大きいためダウンロードを中止しました")
                        }
                        output.write(buffer, 0, read)
                        onProgress(downloaded, total)
                    }
                }
            }
        }
    }

    /**
     * In-process ETag cache for text responses (release JSON, history,
     * feed, checksum file), keyed by URL. There is deliberately no
     * on-disk HTTP cache: a stale "latest release" answer is exactly the
     * failure mode this avoids, and 304 revalidation keeps it fresh.
     */
    private val textCache = mutableMapOf<String, Pair<String, String>>()

    private suspend fun executeText(request: Request, maxBytes: Long): String {
        val url = request.url.toString()
        val cached = synchronized(textCache) { textCache[url] }
        val effectiveRequest = if (cached != null) {
            request.newBuilder().header("If-None-Match", cached.first).build()
        } else {
            request
        }
        val response = execute(effectiveRequest)
        return response.use {
            if (it.code == 304 && cached != null) {
                return@use cached.second
            }
            if (!it.isSuccessful) {
                val hint = if (it.code == 403 || it.code == 429) {
                    "（GitHub APIのレート制限の可能性があります。しばらく待って再試行してください）"
                } else {
                    ""
                }
                throw AppUpdateException(
                    "GitHubへの接続に失敗しました（HTTP ${it.code}）$hint",
                    httpCode = it.code,
                    retryNotBeforeEpochMs = retryNotBeforeEpochMs(it),
                )
            }
            val body = it.body ?: throw AppUpdateException("GitHubからの応答が空でした")
            if (body.contentLength() > maxBytes) {
                throw AppUpdateException("GitHubからの応答が想定より大きいため中止しました")
            }
            val bytes = body.bytes()
            if (bytes.size > maxBytes) {
                throw AppUpdateException("GitHubからの応答が想定より大きいため中止しました")
            }
            val text = bytes.toString(Charsets.UTF_8)
            it.header("ETag")?.let { etag ->
                synchronized(textCache) { textCache[url] = etag to text }
            }
            text
        }
    }

    /** Earliest retry time from GitHub rate-limit response headers. */
    private fun retryNotBeforeEpochMs(response: Response): Long? {
        response.header("Retry-After")?.toLongOrNull()?.let { seconds ->
            return System.currentTimeMillis() + seconds * 1000L
        }
        // X-RateLimit-Reset is epoch seconds; only meaningful when the
        // remaining quota is actually exhausted.
        val remaining = response.header("X-RateLimit-Remaining")?.toLongOrNull()
        val resetSeconds = response.header("X-RateLimit-Reset")?.toLongOrNull()
        if (remaining == 0L && resetSeconds != null) {
            return resetSeconds * 1000L
        }
        return null
    }

    private fun request(url: String): Request.Builder {
        validateDownloadUrl(url)
        return Request.Builder()
            .url(url)
            .header("User-Agent", "Solis/$currentVersionName (Android; in-app updater)")
    }

    private fun validateDownloadUrl(url: String) {
        val uri = runCatching { URI(url) }.getOrElse {
            throw AppUpdateException("更新URLが不正です", it)
        }
        if (requireHttps && !uri.scheme.equals("https", ignoreCase = true)) {
            throw AppUpdateException("更新URLがHTTPSではないため中止しました")
        }
        val host = uri.host?.lowercase()
            ?: throw AppUpdateException("更新URLのホストを読み取れませんでした")
        if (allowedHosts != null && host !in allowedHosts) {
            throw AppUpdateException("想定外の更新URLホストのため中止しました: $host")
        }
    }

    private suspend fun execute(request: Request): Response {
        val call = httpClient.newCall(request)
        return suspendCancellableCoroutine { continuation: CancellableContinuation<Response> ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isCancelled) return
                    continuation.resumeWithException(
                        AppUpdateException("GitHubへの接続に失敗しました: ${e.message ?: "ネットワークエラー"}", e),
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isCancelled) {
                        response.close()
                        return
                    }
                    continuation.resume(response)
                }
            })
        }
    }

    companion object {
        const val REPOSITORY = "Minashin1120/solis-android"
        const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPOSITORY/releases/latest"
        const val RELEASE_HISTORY_URL = "https://api.github.com/repos/$REPOSITORY/releases"
        const val RELEASE_FEED_URL = "https://github.com/$REPOSITORY/releases.atom"
        const val DEFAULT_HISTORY_LIMIT = 20
        const val MAX_HISTORY_LIMIT = 50
        const val RELEASES_PAGE_URL = "https://github.com/$REPOSITORY/releases"

        private const val MAX_RELEASE_JSON_BYTES = 1_000_000L
        private const val MAX_HISTORY_JSON_BYTES = 4_000_000L
        private const val MAX_CHECKSUM_BYTES = 64_000L
        private const val MAX_FEED_BYTES = 1_000_000L
        private const val MAX_APK_BYTES = 250_000_000L

        private val DEFAULT_ALLOWED_HOSTS = setOf(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )
    }
}
