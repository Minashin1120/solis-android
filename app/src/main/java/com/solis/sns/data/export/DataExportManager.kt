package com.solis.sns.data.export

import androidx.room.withTransaction
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.AlgorithmWeightVersionEntity
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.FollowEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.MentionEntity
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.NotInterestedPostEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
import com.solis.sns.data.local.entity.SettingsChatMessageEntity
import com.solis.sns.data.local.entity.UserAuthorAffinityEntity
import com.solis.sns.data.local.entity.UserInteractionEntity
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class ImportMode {
    REPLACE_ALL,
    MERGE,
}

@Serializable
data class ExportManifest(
    val app: String = "Solis",
    val formatVersion: Int = 1,
    val schemaVersion: Int = SolisDatabase.SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val includesSecrets: Boolean = false,
    val mediaFiles: List<String> = emptyList(),
)

@Serializable
data class SolisExportPayload(
    val manifest: ExportManifest,
    val accounts: List<AccountEntity>,
    val posts: List<PostEntity>,
    val postAnalyses: List<PostAnalysisEntity>,
    val userInteractions: List<UserInteractionEntity>,
    val topicAffinities: List<UserTopicAffinityEntity>,
    val authorAffinities: List<UserAuthorAffinityEntity>,
    val weightVersions: List<AlgorithmWeightVersionEntity>,
    val follows: List<FollowEntity>,
    val likes: List<LikeEntity>,
    val bookmarks: List<BookmarkEntity>,
    val notifications: List<NotificationEntity>,
    val mentions: List<MentionEntity> = emptyList(),
    /** Explicit not-interested marks; absent in older backups. */
    val notInterestedPosts: List<NotInterestedPostEntity> = emptyList(),
    val settingsChatMessages: List<SettingsChatMessageEntity> = emptyList(),
    /** Safety-flag records; absent in older backups. Metadata only, no secrets. */
    val safetyFlags: List<SafetyFlagEntity> = emptyList(),
    val searchHistory: List<SearchHistoryEntity>,
    val roleAssignments: List<ModelRoleAssignmentEntity>,
    val apiUsageLogs: List<ApiUsageLogEntity>,
)

data class ImportSummary(
    val mode: ImportMode,
    val accountsImported: Int,
    val postsImported: Int,
    val mediaFilesRestored: Int,
)

/**
 * Full portable export & import manager.
 * Strictly excludes secrets: LLM API keys (`llm_providers`), MCP tokens/hashes (`mcp_agent_tokens`),
 * MCP audit/idempotency tables, and `Device Instance ID`.
 */
class DataExportManager(
    private val db: SolisDatabase,
    private val mediaStorage: MediaStorage,
    private val clock: Clock,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun buildPayload(): SolisExportPayload {
        val mediaFiles = mediaStorage.getMediaDir()
            .listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()

        return SolisExportPayload(
            manifest = ExportManifest(
                exportedAtEpochMs = clock.nowMs(),
                includesSecrets = false,
                mediaFiles = mediaFiles,
            ),
            accounts = db.accountDao().getAll(),
            posts = db.postDao().getAll(),
            postAnalyses = db.postAnalysisDao().getAll(),
            userInteractions = db.algorithmDao().getAllInteractions(),
            topicAffinities = db.algorithmDao().getAllTopicAffinities(),
            authorAffinities = db.algorithmDao().getAllAuthorAffinities(),
            weightVersions = db.algorithmDao().getAllWeightVersions(),
            follows = db.engagementDao().getAllFollows(),
            likes = db.engagementDao().getAllLikes(),
            bookmarks = db.engagementDao().getAllBookmarks(),
            notifications = db.engagementDao().getAllNotifications(),
            mentions = db.mentionDao().getAll(),
            notInterestedPosts = db.algorithmDao().getAllNotInterestedPosts(),
            settingsChatMessages = db.settingsChatDao().getAll(),
            safetyFlags = db.safetyFlagDao().getAll(),
            searchHistory = db.searchHistoryDao().getAll(),
            roleAssignments = db.llmConfigDao().getAllRoleAssignments(),
            apiUsageLogs = db.apiUsageDao().getAll(),
        )
    }

    suspend fun exportJson(outputStream: OutputStream) {
        val payload = buildPayload()
        val encoded = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        outputStream.write(encoded)
        outputStream.flush()
    }

    suspend fun exportZip(outputStream: OutputStream) {
        val payload = buildPayload()
        ZipOutputStream(outputStream).use { zos ->
            writeZipText(zos, "manifest.json", json.encodeToString(payload.manifest))
            writeZipText(zos, "data/payload.json", json.encodeToString(payload))
            writeZipText(zos, "data/accounts.json", json.encodeToString(payload.accounts))
            writeZipText(zos, "data/posts.json", json.encodeToString(payload.posts))
            writeZipText(zos, "data/post_analyses.json", json.encodeToString(payload.postAnalyses))
            writeZipText(zos, "data/search_history.json", json.encodeToString(payload.searchHistory))
            writeZipText(zos, "data/safety_flags.json", json.encodeToString(payload.safetyFlags))

            val mediaDir = mediaStorage.getMediaDir()
            for (fileName in payload.manifest.mediaFiles) {
                val file = File(mediaDir, fileName)
                if (file.isFile) {
                    zos.putNextEntry(ZipEntry("media/$fileName"))
                    zos.write(file.readBytes())
                    zos.closeEntry()
                }
            }
        }
    }

    suspend fun importZip(inputStream: InputStream, mode: ImportMode): ImportSummary {
        var manifestJson: String? = null
        var payloadJson: String? = null
        val extractedMedia = mutableMapOf<String, ByteArray>()

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                validateZipEntryName(name)
                if (!entry.isDirectory) {
                    val bytes = readBoundedBytes(zis, MAX_SINGLE_ENTRY_BYTES)
                    when {
                        name == "manifest.json" -> manifestJson = String(bytes, Charsets.UTF_8)
                        name == "data/payload.json" -> payloadJson = String(bytes, Charsets.UTF_8)
                        name.startsWith("media/") -> {
                            val fileName = name.removePrefix("media/")
                            require(!fileName.contains("/") && !fileName.contains("\\") && fileName.isNotBlank()) {
                                "Invalid media entry name: $name"
                            }
                            extractedMedia[fileName] = bytes
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val manifest = json.decodeFromString<ExportManifest>(
            requireNotNull(manifestJson) { "Export ZIP is missing manifest.json" },
        )
        require(manifest.app == "Solis") { "Unsupported export archive: ${manifest.app}" }
        require(manifest.schemaVersion <= SolisDatabase.SCHEMA_VERSION) {
            "Export schema version ${manifest.schemaVersion} is newer than app version ${SolisDatabase.SCHEMA_VERSION}"
        }

        val payload = json.decodeFromString<SolisExportPayload>(
            requireNotNull(payloadJson) { "Export ZIP is missing data/payload.json" },
        )
        return applyPayload(payload, extractedMedia, mode)
    }

    suspend fun importJson(inputStream: InputStream, mode: ImportMode): ImportSummary {
        val raw = String(readBoundedBytes(inputStream, MAX_SINGLE_ENTRY_BYTES), Charsets.UTF_8)
        val payload = json.decodeFromString<SolisExportPayload>(raw)
        require(payload.manifest.app == "Solis") { "Unsupported export payload" }
        require(payload.manifest.schemaVersion <= SolisDatabase.SCHEMA_VERSION) {
            "Unsupported schema version: ${payload.manifest.schemaVersion}"
        }
        return applyPayload(payload, emptyMap(), mode)
    }

    private suspend fun applyPayload(
        payload: SolisExportPayload,
        mediaBytesByName: Map<String, ByteArray>,
        mode: ImportMode,
    ): ImportSummary {
        if (mode == ImportMode.REPLACE_ALL) {
            mediaStorage.clearAllMedia()
        }

        val mediaDir = mediaStorage.getMediaDir()
        var mediaRestored = 0
        val mediaCanonical = mediaDir.canonicalFile
        for ((fileName, bytes) in mediaBytesByName) {
            val dest = File(mediaDir, fileName).canonicalFile
            require(dest.path.startsWith(mediaCanonical.path + File.separator)) {
                "Zip Slip path traversal blocked for $fileName"
            }
            if (mode == ImportMode.REPLACE_ALL || !dest.exists()) {
                dest.writeBytes(bytes)
                mediaRestored++
            }
        }

        var accountsInserted = 0
        var postsInserted = 0

        db.withTransaction {
            when (mode) {
                ImportMode.REPLACE_ALL -> {
                    db.safetyFlagDao().deleteAll()
                    db.postDao().deleteAll()
                    db.postAnalysisDao().deleteAll()
                    db.engagementDao().deleteAllFollows()
                    db.engagementDao().deleteAllLikes()
                    db.engagementDao().deleteAllBookmarks()
                    db.engagementDao().deleteAllNotifications()
                    db.mentionDao().deleteAll()
                    db.settingsChatDao().deleteAll()
                    db.algorithmDao().deleteAllInteractions()
                    db.algorithmDao().deleteAllTopicAffinities()
                    db.algorithmDao().deleteAllAuthorAffinities()
                    db.algorithmDao().deleteAllWeightVersions()
                    db.algorithmDao().deleteAllNotInterestedPosts()
                    db.searchHistoryDao().deleteAll()
                    db.apiUsageDao().deleteAll()
                    db.accountDao().deleteAll()

                    // Enforce single human owner even if archive was manually edited
                    var sawHuman = false
                    val sanitizedAccounts = payload.accounts.map { acc ->
                        if (acc.isHumanOwner) {
                            if (!sawHuman) {
                                sawHuman = true
                                acc
                            } else {
                                acc.copy(isHumanOwner = false)
                            }
                        } else {
                            acc
                        }
                    }
                    sanitizedAccounts.forEach {
                        db.accountDao().upsert(it)
                        accountsInserted++
                    }
                    val remappedPosts = payload.posts.map { remapPostMediaPaths(it, mediaDir) }
                    remappedPosts.forEach {
                        db.postDao().upsert(it)
                        postsInserted++
                    }
                    db.postAnalysisDao().insertAllIgnore(payload.postAnalyses)
                    db.algorithmDao().insertInteractions(payload.userInteractions)
                    db.algorithmDao().insertTopicAffinities(payload.topicAffinities)
                    db.algorithmDao().insertAuthorAffinities(payload.authorAffinities)
                    db.algorithmDao().insertWeightVersions(payload.weightVersions)
                    db.engagementDao().insertFollows(payload.follows)
                    db.engagementDao().insertLikes(payload.likes)
                    db.engagementDao().insertBookmarks(payload.bookmarks)
                    db.engagementDao().insertNotifications(payload.notifications)
                    db.safetyFlagDao().insertAllIgnore(payload.safetyFlags)
                    db.mentionDao().insertAllIgnore(payload.mentions)
                    db.algorithmDao().insertNotInterestedPosts(payload.notInterestedPosts)
                    db.settingsChatDao().insertAll(payload.settingsChatMessages)
                    db.searchHistoryDao().insertAllIgnore(payload.searchHistory)
                    db.apiUsageDao().insertAllIgnore(payload.apiUsageLogs)
                }

                ImportMode.MERGE -> {
                    val existingHuman = db.accountDao().getHumanOwner()
                    val existingAccounts = db.accountDao().getAll()
                    val existingIds = existingAccounts.map { it.id }.toMutableSet()
                    val existingHandles = existingAccounts.map { it.handle.lowercase() }.toMutableSet()
                    val authorIdRemap = mutableMapOf<String, String>()

                    for (incoming in payload.accounts) {
                        if (incoming.isHumanOwner && existingHuman != null) {
                            // Keep existing human owner; remap incoming human's posts/follows/likes to existing owner
                            authorIdRemap[incoming.id] = existingHuman.id
                            continue
                        }
                        if (incoming.id in existingIds) {
                            continue
                        }
                        val safeHandle = deduplicateHandle(incoming.handle, existingHandles)
                        existingHandles.add(safeHandle.lowercase())
                        existingIds.add(incoming.id)
                        db.accountDao().upsert(incoming.copy(handle = safeHandle))
                        accountsInserted++
                    }

                    val existingPostIds = db.postDao().getAll().map { it.id }.toSet()
                    for (incomingPost in payload.posts) {
                        if (incomingPost.id in existingPostIds) continue
                        val remappedAuthor = authorIdRemap[incomingPost.authorId] ?: incomingPost.authorId
                        val remapped = remapPostMediaPaths(incomingPost.copy(authorId = remappedAuthor), mediaDir)
                        db.postDao().upsert(remapped)
                        postsInserted++
                    }

                    db.postAnalysisDao().insertAllIgnore(payload.postAnalyses)
                    db.algorithmDao().insertInteractions(
                        payload.userInteractions.map {
                            it.copy(authorId = authorIdRemap[it.authorId] ?: it.authorId)
                        },
                    )
                    db.algorithmDao().insertTopicAffinities(payload.topicAffinities)
                    db.algorithmDao().insertAuthorAffinities(
                        payload.authorAffinities.map {
                            it.copy(authorId = authorIdRemap[it.authorId] ?: it.authorId)
                        },
                    )
                    db.algorithmDao().insertWeightVersions(payload.weightVersions)
                    db.engagementDao().insertFollows(
                        payload.follows.mapNotNull { f ->
                            val fr = authorIdRemap[f.followerId] ?: f.followerId
                            val fe = authorIdRemap[f.followeeId] ?: f.followeeId
                            if (fr == fe) null else f.copy(followerId = fr, followeeId = fe)
                        },
                    )
                    db.engagementDao().insertLikes(
                        payload.likes.map { l ->
                            l.copy(accountId = authorIdRemap[l.accountId] ?: l.accountId)
                        },
                    )
                    db.engagementDao().insertBookmarks(payload.bookmarks)
                    db.engagementDao().insertNotifications(
                        payload.notifications.map { n ->
                            n.copy(
                                actorAccountId = authorIdRemap[n.actorAccountId] ?: n.actorAccountId,
                                recipientAccountId = n.recipientAccountId?.let { authorIdRemap[it] ?: it },
                            )
                        },
                    )
                    val mergedPostIds = existingPostIds + payload.posts.map { it.id }
                    db.safetyFlagDao().insertAllIgnore(
                        payload.safetyFlags.mapNotNull { flag ->
                            val authorId = authorIdRemap[flag.authorAccountId]
                                ?: flag.authorAccountId
                            if (flag.postId in mergedPostIds && authorId in existingIds) {
                                flag.copy(authorAccountId = authorId)
                            } else {
                                null
                            }
                        },
                    )
                    db.mentionDao().insertAllIgnore(
                        payload.mentions.map { m ->
                            m.copy(mentionedAccountId = authorIdRemap[m.mentionedAccountId] ?: m.mentionedAccountId)
                        },
                    )
                    db.algorithmDao().insertNotInterestedPosts(
                        payload.notInterestedPosts.map { n ->
                            n.copy(authorId = authorIdRemap[n.authorId] ?: n.authorId)
                        },
                    )
                    db.settingsChatDao().insertAll(payload.settingsChatMessages)
                    db.searchHistoryDao().insertAllIgnore(payload.searchHistory)
                    db.apiUsageDao().insertAllIgnore(payload.apiUsageLogs)
                }
            }
        }

        return ImportSummary(
            mode = mode,
            accountsImported = accountsInserted,
            postsImported = postsInserted,
            mediaFilesRestored = mediaRestored,
        )
    }

    private fun remapPostMediaPaths(post: PostEntity, mediaDir: File): PostEntity {
        val newPrimary = post.imageUri?.let { path ->
            val name = File(path).name
            val candidate = File(mediaDir, name)
            if (candidate.exists()) candidate.absolutePath else path
        }
        val uris = runCatching { json.decodeFromString<List<String>>(post.imageUrisJson) }
            .getOrDefault(emptyList())
            .map { path ->
                val name = File(path).name
                val candidate = File(mediaDir, name)
                if (candidate.exists()) candidate.absolutePath else path
            }
        return post.copy(
            imageUri = newPrimary,
            imageUrisJson = json.encodeToString(uris),
        )
    }

    private fun deduplicateHandle(base: String, usedLower: Set<String>): String {
        if (base.lowercase() !in usedLower) return base
        var suffix = 2
        while ("${base}_$suffix".lowercase() in usedLower) {
            suffix++
        }
        return "${base}_$suffix"
    }

    private fun writeZipText(zos: ZipOutputStream, entryName: String, content: String) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun validateZipEntryName(name: String) {
        require(!name.contains("..") && !name.startsWith("/") && !name.startsWith("\\")) {
            "Unsafe ZIP entry path rejected: $name"
        }
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            require(total <= maxBytes) { "Archive entry exceeds safety limit of $maxBytes bytes" }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        private const val MAX_SINGLE_ENTRY_BYTES = 32 * 1024 * 1024
    }
}
