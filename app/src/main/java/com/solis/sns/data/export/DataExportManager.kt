package com.solis.sns.data.export

import androidx.room.withTransaction
import com.solis.sns.core.crypto.SecretCipher
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.Clock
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
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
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
    /**
     * Secret-bearing section (API keys, provider/model config, MCP credential
     * hashes and public keys, Device Instance ID, app settings). Only ever
     * present inside a password-encrypted export; plain exports leave it null.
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
 * Full portable export & import manager.
 *
 * Plain exports strictly exclude secrets: LLM API keys (`llm_providers`),
 * MCP tokens/hashes (`mcp_agent_tokens`), MCP audit/idempotency tables, and
 * `Device Instance ID`. A password-encrypted export (see
 * [EncryptedExportCrypto]) additionally carries an [ExportSecrets] section so
 * a device migration can restore providers, models, role routing, MCP
 * credentials, and app settings; the secrets exist in plaintext only inside
 * the encrypted container and in memory during export/import.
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

    suspend fun buildPayload(includeSecrets: Boolean = false): SolisExportPayload {
        val mediaFiles = mediaStorage.getMediaDir()
            .listFiles()
            ?.filter { it.isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()

        return SolisExportPayload(
            manifest = ExportManifest(
                exportedAtEpochMs = clock.nowMs(),
                includesSecrets = includeSecrets,
                encrypted = includeSecrets,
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
            secrets = if (includeSecrets) buildSecrets() else null,
        )
    }

    /**
     * Collects everything a plain export excludes. API keys are decrypted
     * with the device KeyStore cipher here and re-encrypted on import; they
     * must only be serialized into the password-encrypted container.
     */
    private suspend fun buildSecrets(): ExportSecrets {
        val secretCipher = requireNotNull(cipher) { "暗号化エクスポートには暗号化基盤が必要です" }
        val prefs = requireNotNull(preferences) { "暗号化エクスポートには設定ストアが必要です" }
        val providers = db.llmConfigDao().getAllProviders().map { provider ->
            val plainKey = if (provider.encryptedApiKey.isBlank()) {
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
        return ExportSecrets(
            providers = providers,
            models = db.llmConfigDao().getAllModels().map { ExportModel.fromEntity(it) },
            mcpTokens = db.mcpDao().getAllTokens().map { ExportMcpToken.fromEntity(it) },
            mcpAgentKeys = db.mcpDao().getAllAgentKeys().map { ExportMcpAgentKey.fromEntity(it) },
            deviceInstanceId = prefs.getOrCreateDeviceInstanceId(),
            mcpRelaySecret = prefs.getMcpRelaySecret(),
            settings = ExportSettings.fromSettings(prefs.current()),
        )
    }

    suspend fun exportJson(outputStream: OutputStream) {
        val payload = buildPayload()
        val encoded = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        outputStream.write(encoded)
        outputStream.flush()
    }

    /**
     * Writes the ZIP backup. With a [password], the payload additionally
     * includes secrets and the whole archive is wrapped in the
     * password-encrypted container; without one it stays the plain,
     * secret-free ZIP. The caller owns (and should wipe) the password array.
     */
    suspend fun exportZip(outputStream: OutputStream, password: CharArray? = null) {
        if (password == null) {
            writeZipArchive(outputStream, buildPayload(includeSecrets = false))
            return
        }
        val plainZip = ByteArrayOutputStream()
        writeZipArchive(plainZip, buildPayload(includeSecrets = true))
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
     * Imports a plain ZIP backup, or a password-encrypted container when the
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
        var authorIdRemap: Map<String, String> = emptyMap()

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
                    val mergeRemap = mutableMapOf<String, String>()
                    authorIdRemap = mergeRemap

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

            if (secrets != null) {
                restoreSecretsToDb(payload, secrets, mode, authorIdRemap)
            }
        }

        if (secrets != null) {
            val prefs = requireNotNull(preferences)
            secrets.settings?.let { exported ->
                prefs.update { exported.toSettings() }
            }
            // Relay secret rides only inside the encrypted container.
            // Restore after settings so a relay-host change during the
            // settings update cannot clear it; older backups without the
            // field clear any existing secret instead of carrying it over.
            if (secrets.mcpRelaySecret.isNotBlank()) {
                prefs.setMcpRelaySecret(secrets.mcpRelaySecret)
            } else {
                prefs.clearMcpRelaySecret()
            }
            secrets.deviceInstanceId?.takeIf { it.isNotBlank() }?.let { instanceId ->
                prefs.restoreDeviceInstanceId(instanceId)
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
     * backup. API keys are re-encrypted with this device's KeyStore cipher.
     * MCP bearer tokens come back as hashes, so a token an agent already
     * holds becomes valid again once the Device Instance ID is also restored.
     */
    private suspend fun restoreSecretsToDb(
        payload: SolisExportPayload,
        secrets: ExportSecrets,
        mode: ImportMode,
        authorIdRemap: Map<String, String>,
    ) {
        val secretCipher = requireNotNull(cipher)
        if (mode == ImportMode.REPLACE_ALL) {
            db.llmConfigDao().deleteAllRoleAssignments()
            db.llmConfigDao().deleteAllModels()
            db.llmConfigDao().deleteAllProviders()
            db.mcpDao().deleteAllTokens()
            db.mcpDao().deleteAllAgentKeys()
        }
        secrets.providers.forEach { provider ->
            db.llmConfigDao().upsertProvider(
                provider.toEntity(
                    encryptedApiKey = if (provider.apiKey.isBlank()) {
                        ""
                    } else {
                        secretCipher.encrypt(provider.apiKey)
                    },
                ),
            )
        }
        secrets.models.forEach { db.llmConfigDao().upsertModel(it.toEntity()) }
        payload.roleAssignments.forEach { db.llmConfigDao().upsertRoleAssignment(it) }

        val knownAccountIds = db.accountDao().getAll().map { it.id }.toSet()
        secrets.mcpTokens.forEach { token ->
            val bound = authorIdRemap[token.boundAccountId] ?: token.boundAccountId
            if (bound in knownAccountIds) {
                db.mcpDao().upsertToken(token.toEntity(boundAccountId = bound))
            }
        }
        secrets.mcpAgentKeys.forEach { key ->
            val bound = authorIdRemap[key.boundAccountId] ?: key.boundAccountId
            if (bound in knownAccountIds) {
                db.mcpDao().upsertAgentKey(key.toEntity(boundAccountId = bound))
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
