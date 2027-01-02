package com.solis.sns.data.export

import androidx.room.withTransaction
import com.solis.sns.core.crypto.SecretCipher
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.Clock
import com.solis.sns.data.DataCategory
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.prefs.AppPreferences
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
import com.solis.sns.data.local.entity.PostReportEntity
import com.solis.sns.data.local.entity.RouteBlockHistoryEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
import com.solis.sns.data.local.entity.SeenPostEntity
import com.solis.sns.data.local.entity.SettingsChatMessageEntity
import com.solis.sns.data.local.entity.UserAuthorAffinityEntity
import com.solis.sns.data.local.entity.UserInteractionEntity
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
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
    /** True when this archive was written inside the password-encrypted container. */
    val encrypted: Boolean = false,
    /**
     * Names of [DataCategory] entries included in this archive.
     * Empty means a legacy backup written before selective export,
     * which always contained every category.
     */
    val includedCategories: List<String> = emptyList(),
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
    /** Recommended-feed seen records per viewer; absent in older backups. */
    val seenPosts: List<SeenPostEntity> = emptyList(),
    val settingsChatMessages: List<SettingsChatMessageEntity> = emptyList(),
    /**
     * Safety-flag records with full moderation-history detail snapshots
     * (body, reason, scores); absent in older backups. No secrets, and the
     * archive itself is always password-encrypted.
     */
    val safetyFlags: List<SafetyFlagEntity> = emptyList(),
    /** Route-block history with blocked-content snapshots; absent in older backups. */
    val routeBlockHistory: List<RouteBlockHistoryEntity> = emptyList(),
    /** Post reports with AI-review verdicts; absent in older backups. */
    val postReports: List<PostReportEntity> = emptyList(),
    val searchHistory: List<SearchHistoryEntity>,
    val roleAssignments: List<ModelRoleAssignmentEntity>,
    val apiUsageLogs: List<ApiUsageLogEntity>,
    /**
     * Secret-bearing section (API keys, provider/model config, MCP credential
     * hashes and public keys, Device Instance ID, app settings). Present only
     * when the LLM-config, secrets, or app-settings category was selected,
     * and only ever inside the password-encrypted container.
     */
    val secrets: ExportSecrets? = null,
)

data class ImportSummary(
    val mode: ImportMode,
    val accountsImported: Int,
    val postsImported: Int,
    val mediaFilesRestored: Int,
)

/**
 * Selective, always-encrypted export & import manager.
 *
 * Export requires a password: the archive is always wrapped in the
 * password-encrypted container (see [EncryptedExportCrypto]), and only the
 * [DataCategory] entries the user selected are written. Unselected
 * categories are empty lists / a null secrets section, and the manifest
 * records the selection so a replace-import only touches those categories.
 * Import still accepts legacy plain ZIP backups (which contain every
 * category and never carry secrets).
 */
class DataExportManager(
    private val db: SolisDatabase,
    private val mediaStorage: MediaStorage,
    private val clock: Clock,
    private val cipher: SecretCipher? = null,
    private val preferences: AppPreferences? = null,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun buildPayload(categories: Set<DataCategory> = DataCategory.ALL): SolisExportPayload {
        require(categories.isNotEmpty()) { "エクスポート対象が選択されていません" }
        val mediaFiles = if (DataCategory.POSTS_MEDIA in categories) {
            mediaStorage.getMediaDir()
                .listFiles()
                ?.filter { it.isFile }
                ?.map { it.name }
                ?.sorted()
                ?: emptyList()
        } else {
            emptyList()
        }
        val includeSecretsSection = categories.any {
            it == DataCategory.LLM_CONFIG || it == DataCategory.SECRETS || it == DataCategory.APP_SETTINGS
        }

        return SolisExportPayload(
            manifest = ExportManifest(
                exportedAtEpochMs = clock.nowMs(),
                includesSecrets = DataCategory.SECRETS in categories,
                encrypted = true,
                includedCategories = categories.map { it.name }.sorted(),
                mediaFiles = mediaFiles,
            ),
            accounts = if (DataCategory.RESIDENT_ACCOUNTS in categories) db.accountDao().getAll() else emptyList(),
            posts = if (DataCategory.POSTS_MEDIA in categories) db.postDao().getAll() else emptyList(),
            postAnalyses = if (DataCategory.POST_ANALYSES in categories) db.postAnalysisDao().getAll() else emptyList(),
            userInteractions = if (DataCategory.ALGORITHM_LEARNING in categories) db.algorithmDao().getAllInteractions() else emptyList(),
            topicAffinities = if (DataCategory.ALGORITHM_LEARNING in categories) db.algorithmDao().getAllTopicAffinities() else emptyList(),
            authorAffinities = if (DataCategory.ALGORITHM_LEARNING in categories) db.algorithmDao().getAllAuthorAffinities() else emptyList(),
            weightVersions = if (DataCategory.ALGORITHM_LEARNING in categories) db.algorithmDao().getAllWeightVersions() else emptyList(),
            follows = if (DataCategory.ENGAGEMENT in categories) db.engagementDao().getAllFollows() else emptyList(),
            likes = if (DataCategory.ENGAGEMENT in categories) db.engagementDao().getAllLikes() else emptyList(),
            bookmarks = if (DataCategory.ENGAGEMENT in categories) db.engagementDao().getAllBookmarks() else emptyList(),
            notifications = if (DataCategory.NOTIFICATIONS in categories) db.engagementDao().getAllNotifications() else emptyList(),
            mentions = if (DataCategory.NOTIFICATIONS in categories) db.mentionDao().getAll() else emptyList(),
            notInterestedPosts = if (DataCategory.ALGORITHM_LEARNING in categories) db.algorithmDao().getAllNotInterestedPosts() else emptyList(),
            seenPosts = if (DataCategory.ALGORITHM_LEARNING in categories) db.algorithmDao().getAllSeenPosts() else emptyList(),
            settingsChatMessages = if (DataCategory.SETTINGS_CHAT in categories) db.settingsChatDao().getAll() else emptyList(),
            safetyFlags = if (DataCategory.SAFETY_FLAGS in categories) db.safetyFlagDao().getAll() else emptyList(),
            routeBlockHistory = if (DataCategory.SAFETY_FLAGS in categories) db.routeBlockHistoryDao().getAll() else emptyList(),
            postReports = if (DataCategory.SAFETY_FLAGS in categories) db.postReportDao().getAll() else emptyList(),
            searchHistory = if (DataCategory.SEARCH_HISTORY in categories) db.searchHistoryDao().getAll() else emptyList(),
            roleAssignments = if (DataCategory.LLM_CONFIG in categories) db.llmConfigDao().getAllRoleAssignments() else emptyList(),
            apiUsageLogs = if (DataCategory.API_USAGE in categories) db.apiUsageDao().getAll() else emptyList(),
            secrets = if (includeSecretsSection) buildSecrets(categories) else null,
        )
    }

    /**
     * Collects the configuration/secret section for the selected categories.
     * Providers are included when either LLM config or secrets are selected
     * (API keys live on provider rows), but the plaintext key is only filled
     * in when [DataCategory.SECRETS] is selected. API keys are decrypted
     * with the device KeyStore cipher here and re-encrypted on import; they
     * must only be serialized into the password-encrypted container.
     */
    private suspend fun buildSecrets(categories: Set<DataCategory>): ExportSecrets {
        val secretCipher = requireNotNull(cipher) { "暗号化エクスポートには暗号化基盤が必要です" }
        val prefs = requireNotNull(preferences) { "暗号化エクスポートには設定ストアが必要です" }
        val includeSecrets = DataCategory.SECRETS in categories
        val providers = if (DataCategory.LLM_CONFIG in categories || includeSecrets) {
            db.llmConfigDao().getAllProviders().map { provider ->
                val plainKey = if (!includeSecrets || provider.encryptedApiKey.isBlank()) {
                    ""
                } else {
                    runCatching { secretCipher.decrypt(provider.encryptedApiKey) }.getOrElse {
                        throw IllegalStateException(
                            "プロバイダー「${provider.displayName}」のAPIキーを復号できないため、" +
                                "暗号化エクスポートを中止しました",
                        )
                    }
                }
                ExportProvider.fromEntity(provider, plainKey)
            }
        } else {
            emptyList()
        }
        return ExportSecrets(
            providers = providers,
            models = if (DataCategory.LLM_CONFIG in categories) {
                db.llmConfigDao().getAllModels().map { ExportModel.fromEntity(it) }
            } else {
                emptyList()
            },
            mcpTokens = if (includeSecrets) {
                db.mcpDao().getAllTokens().map { ExportMcpToken.fromEntity(it) }
            } else {
                emptyList()
            },
            mcpAgentKeys = if (includeSecrets) {
                db.mcpDao().getAllAgentKeys().map { ExportMcpAgentKey.fromEntity(it) }
            } else {
                emptyList()
            },
            deviceInstanceId = if (includeSecrets) prefs.getOrCreateDeviceInstanceId() else null,
            mcpRelaySecret = if (includeSecrets) prefs.getMcpRelaySecret() else "",
            feedTuningJson = if (DataCategory.ALGORITHM_LEARNING in categories) {
                prefs.current().feedTuningJson
            } else {
                null
            },
            settings = if (DataCategory.APP_SETTINGS in categories) {
                ExportSettings.fromSettings(prefs.current())
            } else {
                null
            },
        )
    }

    /**
     * Writes the password-encrypted backup containing only [categories].
     * Encryption is mandatory: there is no plain export path. The caller
     * owns (and should wipe) the password array.
     */
    suspend fun exportZip(
        outputStream: OutputStream,
        password: CharArray,
        categories: Set<DataCategory> = DataCategory.ALL,
    ) {
        require(password.isNotEmpty()) { "エクスポートにはパスワードが必須です" }
        require(categories.isNotEmpty()) { "エクスポート対象が選択されていません" }
        val plainZip = ByteArrayOutputStream()
        writeZipArchive(plainZip, buildPayload(categories))
        outputStream.write(EncryptedExportCrypto.encrypt(plainZip.toByteArray(), password))
        outputStream.flush()
    }

    private fun writeZipArchive(outputStream: OutputStream, payload: SolisExportPayload) {
        ZipOutputStream(outputStream).use { zos ->
            writeZipText(zos, "manifest.json", json.encodeToString(payload.manifest))
            writeZipText(zos, "data/payload.json", json.encodeToString(payload))
            writeZipText(zos, "data/accounts.json", json.encodeToString(payload.accounts))
            writeZipText(zos, "data/posts.json", json.encodeToString(payload.posts))
            writeZipText(zos, "data/post_analyses.json", json.encodeToString(payload.postAnalyses))
            writeZipText(zos, "data/search_history.json", json.encodeToString(payload.searchHistory))
            writeZipText(zos, "data/safety_flags.json", json.encodeToString(payload.safetyFlags))
            writeZipText(zos, "data/route_block_history.json", json.encodeToString(payload.routeBlockHistory))
            writeZipText(zos, "data/post_reports.json", json.encodeToString(payload.postReports))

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

    /** Peeks at the container magic without consuming the stream. */
    fun isEncryptedExport(inputStream: InputStream): Boolean {
        val buffered = if (inputStream is BufferedInputStream) {
            inputStream
        } else {
            BufferedInputStream(inputStream)
        }
        buffered.mark(16)
        val head = ByteArray(16)
        var read = 0
        while (read < head.size) {
            val n = buffered.read(head, read, head.size - read)
            if (n <= 0) break
            read += n
        }
        buffered.reset()
        return EncryptedExportCrypto.isEncrypted(head.copyOf(read))
    }

    /**
     * Imports a legacy plain ZIP backup, or a password-encrypted container when the
     * magic matches. Encrypted files require [password]; a wrong password
     * throws [WrongExportPasswordException] before anything is applied.
     */
    suspend fun importZip(
        inputStream: InputStream,
        mode: ImportMode,
        password: CharArray? = null,
    ): ImportSummary {
        val buffered = BufferedInputStream(inputStream)
        if (isEncryptedExport(buffered)) {
            if (password == null || password.isEmpty()) {
                throw ExportPasswordRequiredException()
            }
            val container = readBoundedBytes(buffered, MAX_CONTAINER_BYTES)
            val plainZip = EncryptedExportCrypto.decrypt(container, password)
            return importZipArchive(ByteArrayInputStream(plainZip), mode, fromEncryptedContainer = true)
        }
        return importZipArchive(buffered, mode, fromEncryptedContainer = false)
    }

    private suspend fun importZipArchive(
        inputStream: InputStream,
        mode: ImportMode,
        fromEncryptedContainer: Boolean,
    ): ImportSummary {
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
        return applyPayload(payload, extractedMedia, mode, fromEncryptedContainer)
    }

    suspend fun importJson(inputStream: InputStream, mode: ImportMode): ImportSummary {
        val raw = String(readBoundedBytes(inputStream, MAX_SINGLE_ENTRY_BYTES), Charsets.UTF_8)
        val payload = json.decodeFromString<SolisExportPayload>(raw)
        require(payload.manifest.app == "Solis") { "Unsupported export payload" }
        require(payload.manifest.schemaVersion <= SolisDatabase.SCHEMA_VERSION) {
            "Unsupported schema version: ${payload.manifest.schemaVersion}"
        }
        return applyPayload(payload, emptyMap(), mode, fromEncryptedContainer = false)
    }

    private suspend fun applyPayload(
        payload: SolisExportPayload,
        mediaBytesByName: Map<String, ByteArray>,
        mode: ImportMode,
        fromEncryptedContainer: Boolean,
    ): ImportSummary {
        val secrets = payload.secrets
        if (secrets != null) {
            // Secrets may only arrive inside the password-encrypted container;
            // a hand-assembled plain archive must not smuggle credentials in.
            require(fromEncryptedContainer && payload.manifest.encrypted) {
                "秘密情報を含むバックアップは暗号化ファイルからのみインポートできます"
            }
            requireNotNull(cipher) { "秘密情報の復元には暗号化基盤が必要です" }
            requireNotNull(preferences) { "秘密情報の復元には設定ストアが必要です" }
        }
        // Legacy backups have no category list and always contain everything.
        val included: Set<DataCategory> =
            DataCategory.fromNames(payload.manifest.includedCategories)
                .ifEmpty { DataCategory.ALL }
        fun has(category: DataCategory) = category in included

        if (mode == ImportMode.REPLACE_ALL && has(DataCategory.POSTS_MEDIA)) {
            mediaStorage.clearAllMedia()
        }

        val mediaDir = mediaStorage.getMediaDir()
        var mediaRestored = 0
        if (has(DataCategory.POSTS_MEDIA)) {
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
        }

        var accountsInserted = 0
        var postsInserted = 0
        var authorIdRemap: Map<String, String> = emptyMap()

        db.withTransaction {
            when (mode) {
                ImportMode.REPLACE_ALL -> {
                    // Only the categories recorded in the manifest are
                    // replaced; unselected categories keep current data.
                    if (has(DataCategory.SAFETY_FLAGS)) { db.safetyFlagDao().deleteAll(); db.routeBlockHistoryDao().deleteAll(); db.postReportDao().deleteAll() }
                    if (has(DataCategory.POSTS_MEDIA)) db.postDao().deleteAll()
                    if (has(DataCategory.POST_ANALYSES)) db.postAnalysisDao().deleteAll()
                    if (has(DataCategory.ENGAGEMENT)) {
                        db.engagementDao().deleteAllFollows()
                        db.engagementDao().deleteAllLikes()
                        db.engagementDao().deleteAllBookmarks()
                    }
                    if (has(DataCategory.NOTIFICATIONS)) {
                        db.engagementDao().deleteAllNotifications()
                        db.mentionDao().deleteAll()
                    }
                    if (has(DataCategory.SETTINGS_CHAT)) db.settingsChatDao().deleteAll()
                    if (has(DataCategory.ALGORITHM_LEARNING)) {
                        db.algorithmDao().deleteAllInteractions()
                        db.algorithmDao().deleteAllTopicAffinities()
                        db.algorithmDao().deleteAllAuthorAffinities()
                        db.algorithmDao().deleteAllWeightVersions()
                        db.algorithmDao().deleteAllNotInterestedPosts()
                        db.algorithmDao().deleteAllSeenPosts()
                    }
                    if (has(DataCategory.SEARCH_HISTORY)) db.searchHistoryDao().deleteAll()
                    if (has(DataCategory.API_USAGE)) {
                        db.apiUsageDao().deleteAll()
                        // Budget/protection pauses derived from the replaced
                        // logs must not outlive them (restored providers may
                        // re-set theirs).
                        db.llmConfigDao().clearAllProviderPauses()
                    }
                    if (has(DataCategory.RESIDENT_ACCOUNTS)) {
                        // Residents are replaced wholesale. External-agent
                        // accounts and their MCP credentials belong to the
                        // secrets category: without it they are kept (a
                        // payload copy of the account still upserts below),
                        // with it they are replaced/restored below.
                        val keepExternalAgents = !has(DataCategory.SECRETS)
                        db.accountDao().getAll()
                            .filter { !it.isHumanOwner && !(keepExternalAgents && it.isExternalAgent) }
                            .forEach { resident ->
                                db.mcpDao().deleteTokensForAccount(resident.id)
                                db.mcpDao().deleteAgentKeysForAccount(resident.id)
                                db.accountDao().deleteNonHumanAccount(resident.id)
                            }
                        if (payload.accounts.any { it.isHumanOwner }) {
                            db.accountDao().deleteHumanOwner()
                        }
                        val keptAccountsById = db.accountDao().getAll().associateBy { it.id }
                        val usedHandlesLower = keptAccountsById.values
                            .map { it.handle.lowercase() }
                            .toMutableSet()
                        // Enforce single human owner even if archive was manually edited
                        var sawHuman = keptAccountsById.values.any { it.isHumanOwner }
                        val sanitizedAccounts = payload.accounts.map { acc ->
                            val ownerNormalized = if (acc.isHumanOwner) {
                                if (!sawHuman) {
                                    sawHuman = true
                                    acc
                                } else {
                                    acc.copy(isHumanOwner = false)
                                }
                            } else {
                                acc
                            }
                            // Avoid SQLite REPLACE deleting a kept owner/external-agent row on @handle collision
                            val keptSameId = keptAccountsById[ownerNormalized.id]
                            val handleLower = ownerNormalized.handle.lowercase()
                            if (keptSameId == null && handleLower in usedHandlesLower) {
                                val uniqueHandle = deduplicateHandle(ownerNormalized.handle, usedHandlesLower)
                                usedHandlesLower += uniqueHandle.lowercase()
                                ownerNormalized.copy(handle = uniqueHandle)
                            } else {
                                usedHandlesLower += handleLower
                                ownerNormalized
                            }
                        }
                        sanitizedAccounts.forEach {
                            db.accountDao().upsert(it)
                            accountsInserted++
                        }
                    }
                    if (has(DataCategory.POSTS_MEDIA)) {
                        val remappedPosts = payload.posts.map { remapPostMediaPaths(it, mediaDir) }
                        remappedPosts.forEach {
                            db.postDao().upsert(it)
                            postsInserted++
                        }
                    }
                    if (has(DataCategory.POST_ANALYSES)) {
                        db.postAnalysisDao().insertAllIgnore(payload.postAnalyses)
                    }
                    if (has(DataCategory.ALGORITHM_LEARNING)) {
                        db.algorithmDao().insertInteractions(payload.userInteractions)
                        db.algorithmDao().insertTopicAffinities(payload.topicAffinities)
                        db.algorithmDao().insertAuthorAffinities(payload.authorAffinities)
                        db.algorithmDao().insertWeightVersions(payload.weightVersions)
                        db.algorithmDao().insertNotInterestedPosts(payload.notInterestedPosts)
                        db.algorithmDao().insertSeenPosts(payload.seenPosts)
                    }
                    if (has(DataCategory.ENGAGEMENT)) {
                        db.engagementDao().insertFollows(payload.follows)
                        db.engagementDao().insertLikes(payload.likes)
                        db.engagementDao().insertBookmarks(payload.bookmarks)
                    }
                    if (has(DataCategory.NOTIFICATIONS)) {
                        db.engagementDao().insertNotifications(payload.notifications)
                        db.mentionDao().insertAllIgnore(payload.mentions)
                    }
                    if (has(DataCategory.SAFETY_FLAGS)) {
                        db.safetyFlagDao().insertAllIgnore(payload.safetyFlags)
                        db.routeBlockHistoryDao().insertAllIgnore(payload.routeBlockHistory)
                        db.postReportDao().insertAllIgnore(payload.postReports)
                    }
                    if (has(DataCategory.SETTINGS_CHAT)) {
                        db.settingsChatDao().insertAll(payload.settingsChatMessages)
                    }
                    if (has(DataCategory.SEARCH_HISTORY)) {
                        db.searchHistoryDao().insertAllIgnore(payload.searchHistory)
                    }
                    if (has(DataCategory.API_USAGE)) {
                        db.apiUsageDao().insertAllIgnore(payload.apiUsageLogs)
                    }
                }

                ImportMode.MERGE -> {
                    val existingHuman = db.accountDao().getHumanOwner()
                    val existingAccounts = db.accountDao().getAll()
                    val existingIds = existingAccounts.map { it.id }.toMutableSet()
                    val existingHandles = existingAccounts.map { it.handle.lowercase() }.toMutableSet()
                    val mergeRemap = mutableMapOf<String, String>()
                    authorIdRemap = mergeRemap

                    if (has(DataCategory.RESIDENT_ACCOUNTS)) {
                        for (incoming in payload.accounts) {
                            if (incoming.isHumanOwner && existingHuman != null) {
                                // Keep existing human owner; remap incoming human's posts/follows/likes to existing owner
                                mergeRemap[incoming.id] = existingHuman.id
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
                    }

                    val existingPostIds = db.postDao().getAll().map { it.id }.toSet()
                    if (has(DataCategory.POSTS_MEDIA)) {
                        for (incomingPost in payload.posts) {
                            if (incomingPost.id in existingPostIds) continue
                            val remappedAuthor = authorIdRemap[incomingPost.authorId] ?: incomingPost.authorId
                            val remapped = remapPostMediaPaths(incomingPost.copy(authorId = remappedAuthor), mediaDir)
                            db.postDao().upsert(remapped)
                            postsInserted++
                        }
                    }

                    if (has(DataCategory.POST_ANALYSES)) {
                        db.postAnalysisDao().insertAllIgnore(payload.postAnalyses)
                    }
                    if (has(DataCategory.ALGORITHM_LEARNING)) {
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
                        db.algorithmDao().insertNotInterestedPosts(
                            payload.notInterestedPosts.map { n ->
                                n.copy(authorId = authorIdRemap[n.authorId] ?: n.authorId)
                            },
                        )
                        db.algorithmDao().insertSeenPosts(
                            payload.seenPosts.map { seen ->
                                seen.copy(
                                    viewerId = authorIdRemap[seen.viewerId] ?: seen.viewerId,
                                    authorId = authorIdRemap[seen.authorId] ?: seen.authorId,
                                )
                            },
                        )
                    }
                    if (has(DataCategory.ENGAGEMENT)) {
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
                    }
                    if (has(DataCategory.NOTIFICATIONS)) {
                        db.engagementDao().insertNotifications(
                            payload.notifications.map { n ->
                                n.copy(
                                    actorAccountId = authorIdRemap[n.actorAccountId] ?: n.actorAccountId,
                                    recipientAccountId = n.recipientAccountId?.let { authorIdRemap[it] ?: it },
                                )
                            },
                        )
                        db.mentionDao().insertAllIgnore(
                            payload.mentions.map { m ->
                                m.copy(mentionedAccountId = authorIdRemap[m.mentionedAccountId] ?: m.mentionedAccountId)
                            },
                        )
                    }
                    if (has(DataCategory.SAFETY_FLAGS)) {
                        // Flag rows carry author/post/body snapshots, so the
                        // moderation history survives merge import even when
                        // the post or author account is not imported.
                        db.safetyFlagDao().insertAllIgnore(
                            payload.safetyFlags.map { flag ->
                                flag.copy(
                                    authorAccountId = authorIdRemap[flag.authorAccountId]
                                        ?: flag.authorAccountId,
                                )
                            },
                        )
                    }
                    if (has(DataCategory.SAFETY_FLAGS)) {
                        db.routeBlockHistoryDao().insertAllIgnore(payload.routeBlockHistory)
                        db.postReportDao().insertAllIgnore(
                            payload.postReports.map { report ->
                                report.copy(
                                    reporterAccountId = authorIdRemap[report.reporterAccountId]
                                        ?: report.reporterAccountId,
                                    authorAccountId = authorIdRemap[report.authorAccountId]
                                        ?: report.authorAccountId,
                                )
                            },
                        )
                    }
                    if (has(DataCategory.SETTINGS_CHAT)) {
                        db.settingsChatDao().insertAll(payload.settingsChatMessages)
                    }
                    if (has(DataCategory.SEARCH_HISTORY)) {
                        db.searchHistoryDao().insertAllIgnore(payload.searchHistory)
                    }
                    if (has(DataCategory.API_USAGE)) {
                        db.apiUsageDao().insertAllIgnore(payload.apiUsageLogs)
                    }
                }
            }

            if (secrets != null) {
                restoreSecretsToDb(payload, secrets, mode, authorIdRemap, included)
            }
        }

        if (secrets != null) {
            val prefs = requireNotNull(preferences)
            val restoredTuning = secrets.feedTuningJson ?: secrets.settings?.feedTuningJson
            if (has(DataCategory.APP_SETTINGS)) {
                secrets.settings?.let { exported ->
                    prefs.update { current ->
                        exported.toSettings().copy(
                            feedTuningJson = if (has(DataCategory.ALGORITHM_LEARNING)) {
                                restoredTuning ?: exported.feedTuningJson
                            } else {
                                current.feedTuningJson
                            },
                        )
                    }
                }
            } else if (has(DataCategory.ALGORITHM_LEARNING) && restoredTuning != null) {
                prefs.update { it.copy(feedTuningJson = restoredTuning) }
            }
            if (has(DataCategory.SECRETS)) {
                // Relay secret rides only inside the encrypted container.
                // Restore after settings so a relay-host change during the
                // settings update cannot clear it; on REPLACE_ALL older
                // backups without the field clear any existing secret, while
                // MERGE preserves an existing secret when the backup has none.
                if (secrets.mcpRelaySecret.isNotBlank()) {
                    prefs.setMcpRelaySecret(secrets.mcpRelaySecret)
                } else if (mode == ImportMode.REPLACE_ALL) {
                    prefs.clearMcpRelaySecret()
                }
                secrets.deviceInstanceId?.takeIf { it.isNotBlank() }?.let { instanceId ->
                    prefs.restoreDeviceInstanceId(instanceId)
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

    /**
     * Restores provider/model/role/MCP configuration from an encrypted
     * backup, limited to the categories recorded in the manifest. API keys
     * are re-encrypted with this device's KeyStore cipher. MCP bearer tokens
     * come back as hashes, so a token an agent already holds becomes valid
     * again once the Device Instance ID is also restored.
     */
    private suspend fun restoreSecretsToDb(
        payload: SolisExportPayload,
        secrets: ExportSecrets,
        mode: ImportMode,
        authorIdRemap: Map<String, String>,
        included: Set<DataCategory>,
    ) {
        val secretCipher = requireNotNull(cipher)
        val existingProvidersById = db.llmConfigDao().getAllProviders().associateBy { it.id }
        val existingModelsById = db.llmConfigDao().getAllModels().associateBy { it.id }
        val existingRolesByRole = db.llmConfigDao().getAllRoleAssignments().associateBy { it.role }
        val existingTokensById = db.mcpDao().getAllTokens().associateBy { it.id }
        val existingAgentKeysById = db.mcpDao().getAllAgentKeys().associateBy { it.id }
        val includeLlm = DataCategory.LLM_CONFIG in included
        val includeSecrets = DataCategory.SECRETS in included

        if (mode == ImportMode.REPLACE_ALL) {
            if (includeLlm) {
                db.llmConfigDao().deleteAllRoleAssignments()
                db.llmConfigDao().deleteAllModels()
                db.llmConfigDao().deleteAllProviders()
            }
            if (includeSecrets) {
                db.mcpDao().deleteAllTokens()
                db.mcpDao().deleteAllAgentKeys()
            }
        }

        if (includeLlm) {
            secrets.providers.forEach { provider ->
                val existing = existingProvidersById[provider.id]
                if (mode == ImportMode.MERGE && existing != null) {
                    // MERGE keeps existing provider config; only fill a missing API key when SECRETS is included.
                    if (includeSecrets && existing.encryptedApiKey.isBlank() && provider.apiKey.isNotBlank()) {
                        db.llmConfigDao().upsertProvider(
                            existing.copy(encryptedApiKey = secretCipher.encrypt(provider.apiKey)),
                        )
                    }
                } else {
                    val encryptedKey = when {
                        includeSecrets && provider.apiKey.isNotBlank() -> secretCipher.encrypt(provider.apiKey)
                        includeSecrets -> ""
                        else -> existing?.encryptedApiKey.orEmpty()
                    }
                    db.llmConfigDao().upsertProvider(provider.toEntity(encryptedApiKey = encryptedKey))
                }
            }
            secrets.models.forEach { model ->
                if (mode == ImportMode.REPLACE_ALL || model.id !in existingModelsById) {
                    db.llmConfigDao().upsertModel(model.toEntity())
                }
            }
            payload.roleAssignments.forEach { assignment ->
                if (mode == ImportMode.REPLACE_ALL || assignment.role !in existingRolesByRole) {
                    db.llmConfigDao().upsertRoleAssignment(assignment)
                }
            }
        } else if (includeSecrets) {
            // SECRETS without LLM_CONFIG: update API keys on matching providers
            // without overwriting existing provider settings (baseUrl, budgets, enabled state).
            secrets.providers.forEach { provider ->
                val existing = existingProvidersById[provider.id]
                if (existing != null) {
                    if (mode == ImportMode.REPLACE_ALL || existing.encryptedApiKey.isBlank()) {
                        val encryptedKey = if (provider.apiKey.isBlank()) {
                            if (mode == ImportMode.REPLACE_ALL) "" else existing.encryptedApiKey
                        } else {
                            secretCipher.encrypt(provider.apiKey)
                        }
                        db.llmConfigDao().upsertProvider(existing.copy(encryptedApiKey = encryptedKey))
                    }
                }
            }
        }

        if (includeSecrets) {
            val knownAccountIds = db.accountDao().getAll().map { it.id }.toSet()
            secrets.mcpTokens.forEach { token ->
                val bound = authorIdRemap[token.boundAccountId] ?: token.boundAccountId
                if (bound in knownAccountIds && (mode == ImportMode.REPLACE_ALL || token.id !in existingTokensById)) {
                    db.mcpDao().upsertToken(token.toEntity(boundAccountId = bound))
                }
            }
            secrets.mcpAgentKeys.forEach { key ->
                val bound = authorIdRemap[key.boundAccountId] ?: key.boundAccountId
                if (bound in knownAccountIds && (mode == ImportMode.REPLACE_ALL || key.id !in existingAgentKeysById)) {
                    db.mcpDao().upsertAgentKey(key.toEntity(boundAccountId = bound))
                }
            }
        }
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
        private const val MAX_CONTAINER_BYTES = 256 * 1024 * 1024
    }
}
