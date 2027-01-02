package com.solis.sns.data.export

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import com.solis.sns.core.crypto.InMemorySecretCipher
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.DataCategory
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.prefs.ActivityPace
import com.solis.sns.data.local.prefs.AppPreferences
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import com.solis.sns.data.local.entity.MentionEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.NotInterestedPostEntity
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
import com.solis.sns.data.local.entity.RouteBlockHistoryEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.entity.SettingsChatMessageEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataExportManagerTest {

    private lateinit var db: SolisDatabase
    private lateinit var mediaDir: File
    private lateinit var mediaStorage: MediaStorage
    private lateinit var clock: FakeClock
    private lateinit var manager: DataExportManager
    private lateinit var cipher: InMemorySecretCipher
    private lateinit var preferences: AppPreferences

    @Before
    fun setUp() {
        val context: Context = RuntimeEnvironment.getApplication()
        db = SolisDatabase.createInMemory(context)
        mediaDir = Files.createTempDirectory("solis_export_media").toFile()
        mediaStorage = MediaStorage(mediaDir)
        clock = FakeClock(1_767_200_000_000L)
        cipher = InMemorySecretCipher()
        preferences = AppPreferences(context, cipher)
        manager = DataExportManager(db, mediaStorage, clock, cipher, preferences)
    }

    @After
    fun tearDown() {
        db.close()
        mediaDir.deleteRecursively()
    }

    @Test(expected = SQLiteConstraintException::class)
    fun singleHumanOwnerTriggerRejectsSecondHuman() = runTest {
        db.accountDao().insert(
            AccountEntity(
                id = "human_1",
                handle = "owner1",
                displayName = "Owner 1",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "human_2",
                handle = "owner2",
                displayName = "Owner 2",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
    }

    @Test
    fun exportWithoutSecretsCategoryExcludesSecretsAndRestoresBothModes() = runTest {
        val secretApiKey = "sk-SUPER-SECRET-DO-NOT-EXPORT"
        val secretMcpHash = "deadbeefcafebabe1234567890"

        db.accountDao().insert(
            AccountEntity(
                id = "human_a",
                handle = "alice",
                displayName = "Alice",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "ai_1",
                handle = "kuro_dev",
                displayName = "クロ",
                isHumanOwner = false,
                createdAt = clock.nowMs(),
            ),
        )
        val photo = mediaStorage.saveAiGeneratedImagePreservingProvenance(
            byteArrayOf(1, 2, 3, 4, 5),
            "image/jpeg",
        )
        db.postDao().upsert(
            PostEntity(
                id = "post_1",
                authorId = "human_a",
                content = "テスト投稿です",
                imageUri = photo.absolutePath,
                imageUrisJson = "[\"${photo.absolutePath}\"]",
                isAiGeneratedImage = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.llmConfigDao().upsertProvider(
            LlmProviderEntity(
                id = "prov_1",
                providerType = "OPENAI",
                displayName = "OpenAI",
                baseUrl = "https://api.openai.com/v1",
                encryptedApiKey = secretApiKey,
                createdAt = clock.nowMs(),
            ),
        )
        db.mcpDao().upsertToken(
            McpAgentTokenEntity(
                id = "tok_1",
                agentName = "ExternalAgent",
                boundAccountId = "ai_1",
                tokenHashSha256 = secretMcpHash,
                tokenPrefix = "solis_mcp_abc",
                createdAt = clock.nowMs(),
            ),
        )

        val zipBytes = ByteArrayOutputStream().also {
            manager.exportZip(
                it,
                "backup-password".toCharArray(),
                DataCategory.ALL - DataCategory.SECRETS,
            )
        }.toByteArray()
        assertTrue(manager.isEncryptedExport(ByteArrayInputStream(zipBytes)))

        // Verify the decrypted ZIP contains no secret API keys or MCP token hashes
        val decryptedZip = EncryptedExportCrypto.decrypt(zipBytes, "backup-password".toCharArray())
        var allZipText = ""
        ZipInputStream(ByteArrayInputStream(decryptedZip)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name.endsWith(".json")) {
                    allZipText += String(zis.readBytes(), Charsets.UTF_8)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        assertFalse("Export must never contain API keys", allZipText.contains(secretApiKey))
        assertFalse("Export must never contain MCP token hashes", allZipText.contains(secretMcpHash))

        // 1) Test REPLACE_ALL import on empty state
        db.resetSocialData(preserveProvidersAndKeys = false)
        assertEquals(0, db.accountDao().getAll().size)

        val replaceSummary = manager.importZip(ByteArrayInputStream(zipBytes), ImportMode.REPLACE_ALL, "backup-password".toCharArray())
        assertEquals(ImportMode.REPLACE_ALL, replaceSummary.mode)
        assertEquals(2, replaceSummary.accountsImported)
        assertEquals(1, replaceSummary.postsImported)
        assertEquals(1, replaceSummary.mediaFilesRestored)
        assertNotNull(db.accountDao().getHumanOwner())

        // 2) Test MERGE import with a different existing human owner (enforces single human owner)
        db.resetSocialData(preserveProvidersAndKeys = false)
        db.accountDao().insert(
            AccountEntity(
                id = "human_local",
                handle = "local_owner",
                displayName = "Local Owner",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "ai_existing",
                handle = "kuro_dev", // colliding handle with incoming ai_1
                displayName = "既存クロ",
                isHumanOwner = false,
                createdAt = clock.nowMs(),
            ),
        )

        val mergeSummary = manager.importZip(ByteArrayInputStream(zipBytes), ImportMode.MERGE, "backup-password".toCharArray())
        assertEquals(ImportMode.MERGE, mergeSummary.mode)
        assertEquals(1, db.accountDao().countHumanOwners())
        assertEquals("human_local", db.accountDao().getHumanOwner()?.id)
        // Incoming human post was safely remapped to local human owner
        assertEquals("human_local", db.postDao().getById("post_1")?.authorId)
        // Colliding handle deduplicated
        val importedAi = db.accountDao().getById("ai_1")
        assertNotNull(importedAi)
        assertEquals("kuro_dev_2", importedAi?.handle)

        // 3) Verify AI account cascade deletion frees slot without touching human owner
        val deletedAi = db.deleteNonHumanAccountCascade("ai_1")
        assertTrue(deletedAi)
        assertNull(db.accountDao().getById("ai_1"))
        val deletedHuman = db.deleteNonHumanAccountCascade("human_local")
        assertFalse("Human owner cannot be deleted via AI deletion", deletedHuman)
        assertNotNull(db.accountDao().getById("human_local"))
    }

    @Test
    fun exportImportRoundTripsMentionsNotificationRecipientsAndSettingsChat() = runTest {
        db.accountDao().insert(
            AccountEntity(
                id = "human_rt",
                handle = "owner_rt",
                displayName = "Owner RT",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "ai_rt",
                handle = "ai_rt",
                displayName = "AI RT",
                createdAt = clock.nowMs(),
            ),
        )
        db.postDao().upsert(
            PostEntity(
                id = "post_rt",
                authorId = "ai_rt",
                content = "@owner_rt hi",
                createdAt = clock.nowMs(),
            ),
        )
        db.mentionDao().insertAllIgnore(
            listOf(
                MentionEntity(
                    postId = "post_rt",
                    mentionedAccountId = "human_rt",
                    createdAt = clock.nowMs(),
                ),
            ),
        )
        db.safetyFlagDao().upsert(
            SafetyFlagEntity(
                id = "flag_rt",
                postId = "post_rt",
                authorAccountId = "ai_rt",
                category = "MODERATION",
                reason = "モデレーションで検出",
                source = "MODERATION",
                appealCount = 1,
                createdAt = clock.nowMs(),
                updatedAt = clock.nowMs(),
                authorDisplayNameSnapshot = "AI RT",
                authorHandleSnapshot = "ai_rt",
                authorKindSnapshot = "AI_RESIDENT",
                postKindSnapshot = "NORMAL",
                postContentSnapshot = "@owner_rt hi",
                postImageCountSnapshot = 0,
                sexualScore = 0.1234,
                categoryScoresJson = "{\"sexual\":0.1234}",
                lastAppealOutcome = "UPHELD",
                lastAppealDetail = "再審査詳細",
            ),
        )
        db.routeBlockHistoryDao().insert(
            RouteBlockHistoryEntity(
                id = "route_rt",
                route = "POST_TEXT_ANALYSIS",
                targetLabel = "OpenAI/gpt-test",
                category = "sexual",
                score = 0.9,
                outcome = "REROUTED",
                createdAt = clock.nowMs(),
                alternativeLabel = "Grok/grok-test",
                reason = "遮断理由",
                contentSnapshot = "遮断対象本文",
                contentImageCount = 1,
                sexualScore = 0.9,
            ),
        )
        db.apiUsageDao().insert(
            com.solis.sns.data.local.entity.ApiUsageLogEntity(
                id = "refusal_rt",
                dateKey = clock.todayDateKey(),
                providerId = "prov_rt",
                providerType = "OPENAI",
                providerName = "OpenAI",
                modelId = "gpt-test",
                purpose = "POST_GENERATION_GENERAL",
                success = false,
                safetyBlocked = true,
                createdAt = clock.nowMs(),
                httpStatus = 403,
                failureKind = "SAFETY_OR_POLICY_REFUSAL",
                refusalReason = "拒否理由",
                circuitBreakerReason = "停止理由",
                contentSnapshot = "送信本文",
            ),
        )
        db.engagementDao().insertNotifications(
            listOf(
                NotificationEntity(
                    id = "notif_rt",
                    type = "MENTION",
                    actorAccountId = "ai_rt",
                    recipientAccountId = "human_rt",
                    targetPostId = "post_rt",
                    createdAt = clock.nowMs(),
                ),
                NotificationEntity(
                    id = "notif_flag_rt",
                    type = "SAFETY_FLAG",
                    actorAccountId = "ai_rt",
                    recipientAccountId = "ai_rt",
                    targetPostId = "post_rt",
                    createdAt = clock.nowMs(),
                    detail = "カテゴリ: MODERATION / 判定経路: MODERATION / 理由: モデレーションで検出",
                    safetyFlagId = "flag_rt",
                ),
            ),
        )
        db.settingsChatDao().insert(
            SettingsChatMessageEntity(
                id = "chat_rt",
                role = "assistant",
                text = "履歴テスト",
                createdAt = clock.nowMs(),
            ),
        )

        val zipBytes = ByteArrayOutputStream()
            .also { manager.exportZip(it, "backup-password".toCharArray()) }
            .toByteArray()
        db.resetSocialData(preserveProvidersAndKeys = false)
        assertEquals(0, db.settingsChatDao().getAll().size)

        manager.importZip(ByteArrayInputStream(zipBytes), ImportMode.REPLACE_ALL, "backup-password".toCharArray())

        assertEquals(listOf("human_rt"), db.mentionDao().getByPostId("post_rt").map { it.mentionedAccountId })
        val restoredNotifications = db.engagementDao().getAllNotifications()
        assertEquals(
            "human_rt",
            restoredNotifications.single { it.id == "notif_rt" }.recipientAccountId,
        )
        val restoredFlag = db.safetyFlagDao().getById("flag_rt")
        assertNotNull(restoredFlag)
        assertEquals("MODERATION", restoredFlag?.category)
        assertEquals(1, restoredFlag?.appealCount)
        // Moderation-history detail snapshots round-trip too.
        assertEquals("@owner_rt hi", restoredFlag?.postContentSnapshot)
        assertEquals("ai_rt", restoredFlag?.authorHandleSnapshot)
        assertEquals(0.1234, restoredFlag?.sexualScore ?: -1.0, 0.0001)
        assertEquals("再審査詳細", restoredFlag?.lastAppealDetail)
        val restoredRoute = db.routeBlockHistoryDao().getAll().single { it.id == "route_rt" }
        assertEquals("遮断対象本文", restoredRoute.contentSnapshot)
        assertEquals("Grok/grok-test", restoredRoute.alternativeLabel)
        val restoredRefusal = db.apiUsageDao().getAll().single { it.id == "refusal_rt" }
        assertEquals(403, restoredRefusal.httpStatus)
        assertEquals("拒否理由", restoredRefusal.refusalReason)
        assertEquals("停止理由", restoredRefusal.circuitBreakerReason)
        assertEquals("送信本文", restoredRefusal.contentSnapshot)
        val restoredFlagNotification = restoredNotifications.single { it.id == "notif_flag_rt" }
        assertEquals("flag_rt", restoredFlagNotification.safetyFlagId)
        assertTrue(restoredFlagNotification.detail.orEmpty().contains("MODERATION"))
        assertEquals(listOf("履歴テスト"), db.settingsChatDao().getAll().map { it.text })
    }
    @Test
    fun notInterestedMarksAndDetailedProfilesSurviveExportResetAndReplaceImport() = runTest {
        db.accountDao().insert(
            AccountEntity(
                id = "human_ni",
                handle = "owner_ni",
                displayName = "Owner NI",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.algorithmDao().upsertTopicAffinity(
            UserTopicAffinityEntity(
                topic = "cat:食事|topic:ラーメン",
                score = 0.9,
                interactionCount = 7,
                updatedAt = clock.nowMs(),
                positiveScore = 1.4,
                negativeScore = 0.5,
                eventCountsJson = "{\"LIKE\":5,\"NOT_INTERESTED\":2}",
                lastPositiveAt = clock.nowMs(),
                lastNegativeAt = clock.nowMs(),
            ),
        )
        db.algorithmDao().upsertNotInterestedPost(
            NotInterestedPostEntity(postId = "post_ni", authorId = "ai_ni", createdAt = clock.nowMs()),
        )

        val zipBytes = ByteArrayOutputStream()
            .also { manager.exportZip(it, "backup-password".toCharArray()) }
            .toByteArray()
        db.resetSocialData(preserveProvidersAndKeys = true)
        assertEquals(0, db.algorithmDao().getAllNotInterestedPosts().size)
        assertEquals(0, db.algorithmDao().getAllTopicAffinities().size)

        manager.importZip(ByteArrayInputStream(zipBytes), ImportMode.REPLACE_ALL, "backup-password".toCharArray())

        val restoredMark = db.algorithmDao().getAllNotInterestedPosts().single()
        assertEquals("post_ni", restoredMark.postId)
        val restoredProfile = db.algorithmDao().getAllTopicAffinities().single()
        assertEquals(1.4, restoredProfile.positiveScore, 0.001)
        assertEquals(0.5, restoredProfile.negativeScore, 0.001)
        assertTrue(restoredProfile.eventCountsJson.contains("NOT_INTERESTED"))
    }
    @Test
    fun encryptedExportRestoresSecretsSettingsAndInstanceId() = runTest {
        val plainApiKey = "sk-test-encrypted-export-key"
        db.accountDao().insert(
            AccountEntity(
                id = "human_enc",
                handle = "owner_enc",
                displayName = "Owner Enc",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "ai_enc",
                handle = "ai_enc",
                displayName = "AI Enc",
                isHumanOwner = false,
                createdAt = clock.nowMs(),
            ),
        )
        db.llmConfigDao().upsertProvider(
            LlmProviderEntity(
                id = "prov_enc",
                providerType = "OPENAI",
                displayName = "OpenAI",
                baseUrl = "https://api.openai.com/v1",
                encryptedApiKey = cipher.encrypt(plainApiKey),
                tokenLimit = 123_456L,
                createdAt = clock.nowMs(),
            ),
        )
        db.llmConfigDao().upsertModel(
            LlmModelConfigEntity(
                id = "model_enc",
                providerId = "prov_enc",
                modelId = "test-model",
                displayName = "Test Model",
            ),
        )
        db.llmConfigDao().upsertRoleAssignment(
            ModelRoleAssignmentEntity(
                role = "POST_GENERATION_GENERAL",
                selectedModelConfigIdsJson = "[\"model_enc\"]",
                updatedAt = clock.nowMs(),
            ),
        )
        db.mcpDao().upsertToken(
            McpAgentTokenEntity(
                id = "tok_enc",
                agentName = "ExternalAgent",
                boundAccountId = "ai_enc",
                tokenHashSha256 = "hash-of-held-token",
                tokenPrefix = "solis_mcp_xyz",
                createdAt = clock.nowMs(),
            ),
        )
        preferences.update {
            it.copy(activityPace = ActivityPace.HYPER, dailyApiCallLimit = 240, uiRefreshMode = true)
        }
        val instanceId = preferences.getOrCreateDeviceInstanceId()
        preferences.update { it.copy(mcpRelayUrl = "wss://relay.example.com/relay") }
        preferences.setMcpRelaySecret("relay-shared-secret-do-not-export")
        assertTrue(preferences.hasMcpRelaySecret())

        val container = ByteArrayOutputStream()
            .also { manager.exportZip(it, "backup-password".toCharArray()) }
            .toByteArray()
        assertTrue(manager.isEncryptedExport(ByteArrayInputStream(container)))
        assertFalse(
            "Ciphertext must not contain the API key",
            String(container, Charsets.ISO_8859_1).contains(plainApiKey),
        )
        assertFalse(
            "Encrypted export must not contain the device-local relay secret",
            String(container, Charsets.ISO_8859_1).contains("relay-shared-secret-do-not-export"),
        )
        // Inspect the decrypted archive payload too: ciphertext search alone would
        // not catch a secret mistakenly included inside the encrypted container.
        val decryptedZip = EncryptedExportCrypto.decrypt(container, "backup-password".toCharArray())
        var payloadJson = ""
        ZipInputStream(ByteArrayInputStream(decryptedZip)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "data/payload.json") {
                    payloadJson = zis.readBytes().toString(Charsets.UTF_8)
                }
                entry = zis.nextEntry
            }
        }
        assertTrue(payloadJson.contains("wss://relay.example.com/relay"))
        assertTrue(
            "Encrypted payload carries the relay secret for migration",
            payloadJson.contains("relay-shared-secret-do-not-export"),
        )

        // Wrong password: rejected before anything is applied.
        assertThrows(WrongExportPasswordException::class.java) {
            kotlinx.coroutines.runBlocking {
                manager.importZip(
                    ByteArrayInputStream(container),
                    ImportMode.REPLACE_ALL,
                    "wrong-password".toCharArray(),
                )
            }
        }
        assertThrows(ExportPasswordRequiredException::class.java) {
            kotlinx.coroutines.runBlocking {
                manager.importZip(ByteArrayInputStream(container), ImportMode.REPLACE_ALL)
            }
        }

        // Simulate a fresh install with an unrelated device-local relay secret:
        // importing the encrypted backup must replace it with the backed-up one.
        db.resetSocialData(preserveProvidersAndKeys = false)
        preferences.resetAllPreferences()
        preferences.setMcpRelaySecret("old-device-relay-secret-should-be-cleared")
        assertEquals(0, db.llmConfigDao().getAllProviders().size)
        assertEquals(ActivityPace.NORMAL, preferences.current().activityPace)

        manager.importZip(
            ByteArrayInputStream(container),
            ImportMode.REPLACE_ALL,
            "backup-password".toCharArray(),
        )

        val restoredProvider = db.llmConfigDao().getProviderById("prov_enc")
        assertNotNull(restoredProvider)
        assertEquals(plainApiKey, cipher.decrypt(restoredProvider!!.encryptedApiKey))
        assertEquals(123_456L, restoredProvider.tokenLimit)
        assertEquals("test-model", db.llmConfigDao().getModelById("model_enc")?.modelId)
        assertEquals(
            "[\"model_enc\"]",
            db.llmConfigDao().getAllRoleAssignments()
                .single { it.role == "POST_GENERATION_GENERAL" }
                .selectedModelConfigIdsJson,
        )
        assertEquals("hash-of-held-token", db.mcpDao().getAllTokens().single().tokenHashSha256)
        assertEquals(ActivityPace.HYPER, preferences.current().activityPace)
        assertEquals(240, preferences.current().dailyApiCallLimit)
        assertTrue(preferences.current().uiRefreshMode)
        assertEquals(instanceId, preferences.getOrCreateDeviceInstanceId())
        assertEquals("wss://relay.example.com/relay", preferences.current().mcpRelayUrl)
        assertEquals(
            "Relay secret is restored from the encrypted backup",
            "relay-shared-secret-do-not-export",
            preferences.getMcpRelaySecret(),
        )
    }

    @Test
    fun changingRelayUrlOriginClearsStoredSecret() = runTest {
        preferences.update { it.copy(mcpRelayUrl = "wss://relay.example.com/relay") }
        preferences.setMcpRelaySecret("device-relay-secret-for-host-a")
        assertTrue(preferences.hasMcpRelaySecret())

        // Changing only the path on the same origin keeps the secret.
        preferences.update { it.copy(mcpRelayUrl = "wss://relay.example.com/ws") }
        assertTrue(preferences.hasMcpRelaySecret())

        // Changing host/origin clears it so it is never sent to a new host.
        preferences.update { it.copy(mcpRelayUrl = "wss://other.example.com/relay") }
        assertEquals("", preferences.getMcpRelaySecret())
        assertFalse(preferences.hasMcpRelaySecret())
    }

    @Test
    fun selectiveExportOnlyIncludesSelectedCategories() = runTest {
        db.accountDao().insert(
            AccountEntity(
                id = "human_sel",
                handle = "owner_sel",
                displayName = "Owner Sel",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.postDao().upsert(
            PostEntity(
                id = "post_sel",
                authorId = "human_sel",
                content = "選択エクスポート対象の投稿",
                createdAt = clock.nowMs(),
            ),
        )
        db.searchHistoryDao().upsert(
            SearchHistoryEntity(
                id = "search_sel",
                query = "秘密の検索語",
                normalizedQuery = "秘密の検索語",
                lastSearchedAt = clock.nowMs(),
            ),
        )

        val payload = manager.buildPayload(setOf(DataCategory.POSTS_MEDIA))
        assertEquals(listOf("post_sel"), payload.posts.map { it.id })
        assertTrue(payload.accounts.isEmpty())
        assertTrue(payload.searchHistory.isEmpty())
        assertNull(payload.secrets)
        assertEquals(listOf("POSTS_MEDIA"), payload.manifest.includedCategories)
        assertFalse(payload.manifest.includesSecrets)
        assertTrue(payload.manifest.encrypted)
    }

    @Test
    fun exportRequiresPasswordAndAtLeastOneCategory() = runTest {
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                manager.exportZip(ByteArrayOutputStream(), CharArray(0))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                manager.exportZip(
                    ByteArrayOutputStream(),
                    "backup-password".toCharArray(),
                    emptySet(),
                )
            }
        }
    }

    @Test
    fun partialReplaceImportKeepsUnselectedCategories() = runTest {
        db.accountDao().insert(
            AccountEntity(
                id = "human_part",
                handle = "owner_part",
                displayName = "Owner Part",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.postDao().upsert(
            PostEntity(
                id = "post_part",
                authorId = "human_part",
                content = "置き換え対象の投稿",
                createdAt = clock.nowMs(),
            ),
        )
        val container = ByteArrayOutputStream().also {
            manager.exportZip(
                it,
                "backup-password".toCharArray(),
                setOf(DataCategory.POSTS_MEDIA),
            )
        }.toByteArray()

        // Local state gains a search entry and a different post after export.
        db.searchHistoryDao().upsert(
            SearchHistoryEntity(
                id = "search_part",
                query = "残るはずの検索",
                normalizedQuery = "残るはずの検索",
                lastSearchedAt = clock.nowMs(),
            ),
        )
        db.postDao().upsert(
            PostEntity(
                id = "post_local_only",
                authorId = "human_part",
                content = "ローカルだけの投稿",
                createdAt = clock.nowMs(),
            ),
        )

        manager.importZip(
            ByteArrayInputStream(container),
            ImportMode.REPLACE_ALL,
            "backup-password".toCharArray(),
        )

        // Posts were replaced, search history and accounts were untouched.
        assertEquals(listOf("post_part"), db.postDao().getAll().map { it.id })
        assertEquals(listOf("search_part"), db.searchHistoryDao().getAll().map { it.id })
        assertNotNull(db.accountDao().getHumanOwner())
    }

    @Test
    fun selectiveResetOnlyErasesSelectedCategories() = runTest {
        db.accountDao().insert(
            AccountEntity(
                id = "human_reset",
                handle = "owner_reset",
                displayName = "Owner Reset",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "ai_reset",
                handle = "ai_reset",
                displayName = "AI Reset",
                createdAt = clock.nowMs(),
            ),
        )
        db.postDao().upsert(
            PostEntity(
                id = "post_reset",
                authorId = "ai_reset",
                content = "消える投稿",
                createdAt = clock.nowMs(),
            ),
        )
        db.searchHistoryDao().upsert(
            SearchHistoryEntity(
                id = "search_reset",
                query = "残る検索",
                normalizedQuery = "残る検索",
                lastSearchedAt = clock.nowMs(),
            ),
        )
        db.llmConfigDao().upsertProvider(
            LlmProviderEntity(
                id = "prov_reset",
                providerType = "OPENAI",
                displayName = "OpenAI",
                baseUrl = "https://api.openai.com/v1",
                encryptedApiKey = cipher.encrypt("sk-reset-test"),
                isEnabled = false,
                budgetPausedUntilEpochMs = clock.nowMs() + 86_400_000L,
                circuitBrokenReason = "403",
                createdAt = clock.nowMs(),
            ),
        )
        db.llmConfigDao().upsertProvider(
            LlmProviderEntity(
                id = "prov_manual_disabled",
                providerType = "OPENAI",
                displayName = "Manual Disabled",
                baseUrl = "https://api.openai.com/v1",
                encryptedApiKey = cipher.encrypt("sk-manual-test"),
                isEnabled = false,
                budgetPausedUntilEpochMs = clock.nowMs() + 86_400_000L,
                circuitBrokenReason = null,
                createdAt = clock.nowMs(),
            ),
        )
        db.apiUsageDao().insert(
            ApiUsageLogEntity(
                id = "usage_reset",
                dateKey = clock.todayDateKey(),
                providerId = "prov_reset",
                modelId = "gpt-test",
                purpose = "GENERATION",
                promptTokens = 10,
                completionTokens = 5,
                estimatedPromptTokens = 10,
                costUsd = 0.01,
                success = true,
                latencyMs = 100,
                createdAt = clock.nowMs(),
            ),
        )
        db.mcpDao().upsertToken(
            McpAgentTokenEntity(
                id = "tok_reset",
                agentName = "ExternalAgent",
                boundAccountId = "ai_reset",
                tokenHashSha256 = "hash-reset",
                tokenPrefix = "solis_mcp_reset",
                createdAt = clock.nowMs(),
            ),
        )

        // Posts only: residents, search, provider, and token survive.
        db.resetCategories(setOf(DataCategory.POSTS_MEDIA))
        assertEquals(0, db.postDao().getAll().size)
        assertNotNull(db.accountDao().getById("ai_reset"))
        assertEquals(1, db.searchHistoryDao().getAll().size)
        assertEquals(1, db.mcpDao().getAllTokens().size)

        // Secrets only: API key blanked and MCP token gone, provider row kept.
        db.resetCategories(setOf(DataCategory.SECRETS))
        assertEquals("", db.llmConfigDao().getProviderById("prov_reset")?.encryptedApiKey)
        assertEquals(0, db.mcpDao().getAllTokens().size)

        // API usage only: logs gone, and both the budget pause and the
        // 1-strike protection stop derived from them are lifted (the
        // tripped provider is re-enabled). A manually disabled provider
        // without a circuit-breaker reason stays disabled.
        db.resetCategories(setOf(DataCategory.API_USAGE))
        assertEquals(0, db.apiUsageDao().getAll().size)
        val afterUsageReset = db.llmConfigDao().getProviderById("prov_reset")
        assertNull(afterUsageReset?.budgetPausedUntilEpochMs)
        assertNull(afterUsageReset?.circuitBrokenReason)
        assertEquals(true, afterUsageReset?.isEnabled)
        val manualDisabled = db.llmConfigDao().getProviderById("prov_manual_disabled")
        assertNull(manualDisabled?.budgetPausedUntilEpochMs)
        assertNull(manualDisabled?.circuitBrokenReason)
        assertEquals(false, manualDisabled?.isEnabled)

        // Residents: AI account goes, owner stays.
        db.resetCategories(setOf(DataCategory.RESIDENT_ACCOUNTS))
        assertNull(db.accountDao().getById("ai_reset"))
        assertNotNull(db.accountDao().getHumanOwner())
        assertEquals(1, db.searchHistoryDao().getAll().size)
    }

    @Test
    fun snsResetKeepsExternalAgentAndMcpKeys() = runTest {
        db.accountDao().insert(
            AccountEntity(
                id = "human_keep",
                handle = "owner_keep",
                displayName = "Owner Keep",
                isHumanOwner = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "ai_keep",
                handle = "ai_keep",
                displayName = "AI Keep",
                createdAt = clock.nowMs(),
            ),
        )
        db.accountDao().insert(
            AccountEntity(
                id = "ext_keep",
                handle = "ext_keep",
                displayName = "External Keep",
                isExternalAgent = true,
                createdAt = clock.nowMs(),
            ),
        )
        db.mcpDao().upsertAgentKey(
            McpAgentKeyEntity(
                id = "key_keep",
                agentName = "External Keep",
                boundAccountId = "ext_keep",
                publicKeyEd25519 = "test-public-key",
                fingerprintSha256 = "test-fingerprint",
                createdAt = clock.nowMs(),
            ),
        )
        db.mcpDao().upsertToken(
            McpAgentTokenEntity(
                id = "tok_keep",
                agentName = "External Keep",
                boundAccountId = "ext_keep",
                tokenHashSha256 = "hash-keep",
                tokenPrefix = "solis_mcp_keep",
                createdAt = clock.nowMs(),
            ),
        )

        // SNS reset (no secrets): AI resident goes, external agent and its
        // MCP public key / token stay registered.
        db.resetCategories(DataCategory.SNS_RESET)
        assertNull(db.accountDao().getById("ai_keep"))
        assertNotNull(db.accountDao().getById("ext_keep"))
        assertEquals(1, db.mcpDao().getAllAgentKeys().size)
        assertEquals(1, db.mcpDao().getAllTokens().size)

        // Factory reset (all categories incl. secrets): everything goes.
        db.resetCategories(DataCategory.ALL, deleteOwner = true)
        assertNull(db.accountDao().getById("ext_keep"))
        assertEquals(0, db.mcpDao().getAllAgentKeys().size)
        assertEquals(0, db.mcpDao().getAllTokens().size)
    }
}
