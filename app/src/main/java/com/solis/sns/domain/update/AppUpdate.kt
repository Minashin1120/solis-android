package com.solis.sns.domain.update

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * A semantic version as used by Solis release tags (`v1.2.3`) and Android
 * `versionName` values (`1.2.3`, optionally with a build suffix such as
 * `-debug`).
 *
 * Build metadata after `+` is ignored for ordering. A version without a
 * pre-release suffix sorts after the same core version with one.
 */
data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: List<String> = emptyList(),
) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }

        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1
        if (other.prerelease.isEmpty()) return -1

        val common = minOf(prerelease.size, other.prerelease.size)
        for (index in 0 until common) {
            val left = prerelease[index]
            val right = other.prerelease[index]
            val leftNumber = left.toLongOrNull()
            val rightNumber = right.toLongOrNull()
            val compared = when {
                leftNumber != null && rightNumber != null -> compareValues(leftNumber, rightNumber)
                leftNumber != null -> -1
                rightNumber != null -> 1
                else -> left.compareTo(right)
            }
            if (compared != 0) return compared
        }
        return compareValues(prerelease.size, other.prerelease.size)
    }

    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        if (prerelease.isNotEmpty()) {
            append('-').append(prerelease.joinToString("."))
        }
    }

    companion object {
        private val VERSION_PATTERN = Regex(
            """^v?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""",
        )

        fun parse(raw: String): AppVersion? {
            val match = VERSION_PATTERN.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val prerelease = match.groupValues[4]
                .takeIf { it.isNotEmpty() }
                ?.split('.')
                ?.filter { it.isNotEmpty() }
                ?: emptyList()
            if (match.groupValues[4].isNotEmpty() && prerelease.isEmpty()) return null
            return AppVersion(major, minor, patch, prerelease)
        }
    }
}

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class AppRelease(
    val version: AppVersion,
    val tagName: String,
    val name: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String?,
    val apkAsset: ReleaseAsset,
    val checksumAsset: ReleaseAsset,
)

/** One entry of the release history shown from settings. */
data class ReleaseHistoryEntry(
    val version: AppVersion,
    val tagName: String,
    val name: String,
    val notes: String,
    val htmlUrl: String,
    val publishedAt: String?,
    val prerelease: Boolean,
)

/**
 * Update-check/download failure. [httpCode] and [retryNotBeforeEpochMs]
 * carry GitHub rate-limit information (HTTP 403/429 with
 * `X-RateLimit-Reset` / `Retry-After`) so the automatic check can back
 * off until the limit resets instead of failing silently forever.
 */
class AppUpdateException(
    message: String,
    cause: Throwable? = null,
    val httpCode: Int? = null,
    val retryNotBeforeEpochMs: Long? = null,
) : Exception(message, cause) {
    val isRateLimited: Boolean
        get() = httpCode == 403 || httpCode == 429
}

/** Parser for the GitHub Releases API response used by the in-app updater. */
object GitHubReleaseParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseLatestRelease(responseBody: String): AppRelease {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonObject }
            .getOrElse { throw AppUpdateException("GitHubリリース情報の解析に失敗しました", it) }

        if (root.boolean("draft") == true) {
            throw AppUpdateException("最新リリースが下書きのため更新できません")
        }

        val tagName = root.string("tag_name")
            ?: throw AppUpdateException("GitHubリリースにバージョンタグがありません")
        val version = AppVersion.parse(tagName)
            ?: throw AppUpdateException("GitHubリリースのバージョンを読み取れませんでした: $tagName")
        val htmlUrl = root.string("html_url")
            ?: throw AppUpdateException("GitHubリリースページのURLがありません")
        val assets = (root["assets"] as? JsonArray)
            ?.mapNotNull { element -> (element as? JsonObject)?.let(::parseAsset) }
            ?: throw AppUpdateException("GitHubリリースに添付ファイルがありません")

        val expectedApkName = "solis-v$version.apk"
        val apkAsset = assets.firstOrNull { it.name == expectedApkName }
            ?: assets.filter { it.name.startsWith("solis-") && it.name.endsWith(".apk") }
                .singleOrNull()
            ?: throw AppUpdateException("GitHubリリースにSolisのAPKが見つかりません")
        val checksumAsset = assets.firstOrNull { it.name == "SHA256SUMS.txt" }
            ?: throw AppUpdateException("GitHubリリースにSHA256SUMS.txtが見つかりません")

        return AppRelease(
            version = version,
            tagName = tagName,
            name = root.string("name")?.takeIf { it.isNotBlank() } ?: tagName,
            notes = root.string("body").orEmpty(),
            htmlUrl = htmlUrl,
            publishedAt = root.string("published_at"),
            apkAsset = apkAsset,
            checksumAsset = checksumAsset,
        )
    }

    /**
     * Parses the releases list for the update history. Drafts and entries
     * without a parseable version tag or release page are skipped rather
     * than failing the whole history.
     */
    fun parseReleaseHistory(responseBody: String): List<ReleaseHistoryEntry> {
        val root = runCatching { json.parseToJsonElement(responseBody).jsonArray }
            .getOrElse { throw AppUpdateException("更新履歴の解析に失敗しました", it) }
        return root.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            if (obj.boolean("draft") == true) return@mapNotNull null
            val tagName = obj.string("tag_name") ?: return@mapNotNull null
            val version = AppVersion.parse(tagName) ?: return@mapNotNull null
            val htmlUrl = obj.string("html_url") ?: return@mapNotNull null
            ReleaseHistoryEntry(
                version = version,
                tagName = tagName,
                name = obj.string("name")?.takeIf { it.isNotBlank() } ?: tagName,
                notes = obj.string("body").orEmpty(),
                htmlUrl = htmlUrl,
                publishedAt = obj.string("published_at"),
                prerelease = obj.boolean("prerelease") == true,
            )
        }
    }

    private fun parseAsset(obj: JsonObject): ReleaseAsset? {
        val name = obj.string("name") ?: return null
        val url = obj.string("browser_download_url") ?: return null
        val size = (obj["size"] as? JsonPrimitive)?.longOrNull ?: 0L
        return ReleaseAsset(name = name, downloadUrl = url, sizeBytes = size)
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull
}

/**
 * Parser for the GitHub Releases Atom feed (`releases.atom`), used only as
 * a fallback when the REST API is rate-limited (unauthenticated requests
 * are limited to 60/hour per IP) or returns a server error. The feed is
 * served from github.com and does not consume the REST API quota.
 *
 * Asset URLs follow GitHub's stable download layout
 * (`<release page>/../download/<tag>/<asset>`); sizes are unknown from the
 * feed, so the download still relies on the SHA-256 checksum verification.
 * Unlike `/releases/latest`, the feed can include pre-releases, which is
 * why this is a fallback and not the primary path.
 */
object GitHubReleaseFeedParser {
    private val ENTRY_PATTERN = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
    private val LINK_PATTERN = Regex(
        "<link[^>]*rel=\"alternate\"[^>]*href=\"([^\"]+)\"",
    )
    private val TITLE_PATTERN = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
    private val UPDATED_PATTERN = Regex("<updated>(.*?)</updated>", RegexOption.DOT_MATCHES_ALL)
    private val CONTENT_PATTERN = Regex(
        """<content[^>]*>(.*?)</content>""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val TAG_PATTERN = Regex("""/releases/tag/([^/"?#]+)""")

    fun parseLatestRelease(feedBody: String): AppRelease {
        val entry = ENTRY_PATTERN.find(feedBody)?.groupValues?.get(1)
            ?: throw AppUpdateException("GitHubリリースフィードにリリースがありません")
        val htmlUrl = LINK_PATTERN.find(entry)?.groupValues?.get(1)?.let(::unescapeXml)
            ?: throw AppUpdateException("GitHubリリースフィードにリリースURLがありません")
        val tagName = TAG_PATTERN.find(htmlUrl)?.groupValues?.get(1)
            ?: throw AppUpdateException("GitHubリリースフィードのバージョンを読み取れませんでした")
        val version = AppVersion.parse(tagName)
            ?: throw AppUpdateException("GitHubリリースフィードのバージョンを読み取れませんでした: $tagName")
        val downloadBase = htmlUrl.replace("/releases/tag/", "/releases/download/")
        val apkName = "solis-v$version.apk"
        return AppRelease(
            version = version,
            tagName = tagName,
            name = TITLE_PATTERN.find(entry)?.groupValues?.get(1)
                ?.let(::unescapeXml)?.trim()?.takeIf { it.isNotBlank() } ?: tagName,
            notes = CONTENT_PATTERN.find(entry)?.groupValues?.get(1)
                ?.let(::htmlToText).orEmpty(),
            htmlUrl = htmlUrl,
            publishedAt = UPDATED_PATTERN.find(entry)?.groupValues?.get(1)?.trim(),
            apkAsset = ReleaseAsset(apkName, "$downloadBase/$apkName", sizeBytes = 0L),
            checksumAsset = ReleaseAsset(
                "SHA256SUMS.txt",
                "$downloadBase/SHA256SUMS.txt",
                sizeBytes = 0L,
            ),
        )
    }

    private fun htmlToText(html: String): String {
        val unescaped = unescapeXml(html)
        return unescaped
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|li|h[1-6]|ul|ol)>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            // Atom escapes the HTML and the HTML escapes its own entities,
            // so text entities need a second unescape pass.
            .let(::unescapeXml)
    }

    private fun unescapeXml(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
}

/** SHA-256 helpers for the `SHA256SUMS.txt` asset published with each release. */
object Sha256Sums {
    private val LINE_PATTERN = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")

    fun parse(content: String): Map<String, String> = content.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .mapNotNull { line ->
            val match = LINE_PATTERN.matchEntire(line) ?: return@mapNotNull null
            val fileName = match.groupValues[2].trim().substringAfterLast('/')
            fileName to match.groupValues[1].lowercase()
        }
        .toMap()

    fun expectedHash(content: String, fileName: String): String? = parse(content)[fileName]

    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    fun sha256Hex(file: File): String = file.inputStream().buffered().use(::sha256Hex)

    fun matches(file: File, expectedHash: String): Boolean =
        sha256Hex(file).equals(expectedHash.trim(), ignoreCase = true)
}
