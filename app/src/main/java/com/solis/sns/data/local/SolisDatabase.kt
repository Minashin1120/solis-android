package com.solis.sns.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.solis.sns.data.DataCategory
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.AlgorithmDao
import com.solis.sns.data.local.dao.ApiUsageDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.LlmConfigDao
import com.solis.sns.data.local.dao.McpDao
import com.solis.sns.data.local.dao.MentionDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.dao.PostReportDao
import com.solis.sns.data.local.dao.RouteBlockHistoryDao
import com.solis.sns.data.local.dao.SafetyFlagDao
import com.solis.sns.data.local.dao.SearchHistoryDao
import com.solis.sns.data.local.dao.SettingsChatDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.AlgorithmWeightVersionEntity
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.FollowEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import com.solis.sns.data.local.entity.McpAuditLogEntity
import com.solis.sns.data.local.entity.McpIdempotencyKeyEntity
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

@Database(
    entities = [
        AccountEntity::class,
        PostEntity::class,
        PostAnalysisEntity::class,
        UserInteractionEntity::class,
        UserTopicAffinityEntity::class,
        UserAuthorAffinityEntity::class,
        AlgorithmWeightVersionEntity::class,
        FollowEntity::class,
        LikeEntity::class,
        BookmarkEntity::class,
        NotificationEntity::class,
        LlmProviderEntity::class,
        LlmModelConfigEntity::class,
        ModelRoleAssignmentEntity::class,
        SearchHistoryEntity::class,
        McpAgentTokenEntity::class,
        McpAgentKeyEntity::class,
        McpAuditLogEntity::class,
        McpIdempotencyKeyEntity::class,
        ApiUsageLogEntity::class,
        MentionEntity::class,
        SettingsChatMessageEntity::class,
        NotInterestedPostEntity::class,
        SafetyFlagEntity::class,
        RouteBlockHistoryEntity::class,
        PostReportEntity::class,
        SeenPostEntity::class,
    ],
    version = SolisDatabase.SCHEMA_VERSION,
    exportSchema = true,
)
abstract class SolisDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun postDao(): PostDao
    abstract fun postAnalysisDao(): PostAnalysisDao
    abstract fun engagementDao(): EngagementDao
    abstract fun algorithmDao(): AlgorithmDao
    abstract fun llmConfigDao(): LlmConfigDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun mcpDao(): McpDao
    abstract fun apiUsageDao(): ApiUsageDao
    abstract fun mentionDao(): MentionDao
    abstract fun settingsChatDao(): SettingsChatDao
    abstract fun safetyFlagDao(): SafetyFlagDao
    abstract fun routeBlockHistoryDao(): RouteBlockHistoryDao
    abstract fun postReportDao(): PostReportDao

    /**
     * Safely deletes a non-human (AI or external agent) account and cleans up its posts,
     * follows, likes, notifications, and MCP tokens without touching the human owner.
     */
    suspend fun deleteNonHumanAccountCascade(accountId: String): Boolean {
        val target = accountDao().getById(accountId) ?: return false
        if (target.isHumanOwner) return false
        withTransaction {
            // Delete mentions/flags before posts so postId subqueries can still see them.
            mentionDao().deleteForAccount(accountId)
            safetyFlagDao().deleteForAccount(accountId)
            postReportDao().deleteForAccount(accountId)
            postDao().deleteByAuthor(accountId)
            postAnalysisDao().deleteOrphans()
            engagementDao().deleteFollowsForAccount(accountId)
            engagementDao().deleteLikesForAccount(accountId)
            engagementDao().deleteNotificationsByActor(accountId)
            engagementDao().deleteNotificationsByRecipient(accountId)
            algorithmDao().deleteNotInterestedPostsByAuthor(accountId)
            algorithmDao().deleteSeenPostsForAccount(accountId)
            algorithmDao().deleteAuthorAffinity(accountId)
            mcpDao().deleteTokensForAccount(accountId)
            mcpDao().deleteAgentKeysForAccount(accountId)
            accountDao().deleteNonHumanAccount(accountId)
        }
        return true
    }

    /**
     * Erases only the selected [categories] from the database. Media files
     * and app preferences live outside the DB and are handled by the caller.
     *
     * The human owner account is kept unless [deleteOwner] is true (factory
     * reset, i.e. every category selected). External-agent accounts and
     * their MCP tokens/public keys belong to [DataCategory.SECRETS]: a
     * resident reset that does not select secrets keeps them, so an SNS
     * reset never silently unregisters an agent. They are removed only
     * when secrets are selected too (which includes the factory reset).
     * Deleting LLM config removes provider
     * rows and therefore their API keys; deleting only secrets blanks the
     * stored API keys and removes MCP credentials/audit/idempotency rows
     * while keeping provider/model registration.
     */
    suspend fun resetCategories(categories: Set<DataCategory>, deleteOwner: Boolean = false) {
        if (categories.isEmpty()) return
        fun has(category: DataCategory) = category in categories
        withTransaction {
            if (has(DataCategory.SAFETY_FLAGS)) { safetyFlagDao().deleteAll(); routeBlockHistoryDao().deleteAll(); postReportDao().deleteAll() }
            if (has(DataCategory.POSTS_MEDIA)) postDao().deleteAll()
            if (has(DataCategory.POST_ANALYSES)) postAnalysisDao().deleteAll()
            if (has(DataCategory.ENGAGEMENT)) {
                engagementDao().deleteAllFollows()
                engagementDao().deleteAllLikes()
                engagementDao().deleteAllBookmarks()
            }
            if (has(DataCategory.NOTIFICATIONS)) {
                engagementDao().deleteAllNotifications()
                mentionDao().deleteAll()
            }
            if (has(DataCategory.SETTINGS_CHAT)) settingsChatDao().deleteAll()
            if (has(DataCategory.ALGORITHM_LEARNING)) {
                algorithmDao().deleteAllInteractions()
                algorithmDao().deleteAllTopicAffinities()
                algorithmDao().deleteAllAuthorAffinities()
                algorithmDao().deleteAllNotInterestedPosts()
                algorithmDao().deleteAllSeenPosts()
                algorithmDao().deleteAllWeightVersions()
            }
            if (has(DataCategory.SEARCH_HISTORY)) searchHistoryDao().deleteAll()
            if (has(DataCategory.API_USAGE)) {
                apiUsageDao().deleteAll()
                // Budget pauses and the 1-strike protection stop
                // (circuitBrokenReason, from 403/safety refusals recorded in
                // these logs) are derived from the usage logs just erased;
                // leaving them would keep providers paused at zero usage.
                llmConfigDao().clearAllProviderPauses()
            }
            if (has(DataCategory.RESIDENT_ACCOUNTS)) {
                val keepExternalAgents = !has(DataCategory.SECRETS)
                accountDao().getAll()
                    .filter { !it.isHumanOwner && !(keepExternalAgents && it.isExternalAgent) }
                    .forEach { resident ->
                        mcpDao().deleteTokensForAccount(resident.id)
                        mcpDao().deleteAgentKeysForAccount(resident.id)
                        accountDao().deleteNonHumanAccount(resident.id)
                    }
                if (deleteOwner) accountDao().deleteAll()
            }
            if (has(DataCategory.LLM_CONFIG)) {
                llmConfigDao().deleteAllModels()
                llmConfigDao().deleteAllProviders()
                llmConfigDao().deleteAllRoleAssignments()
            }
            if (has(DataCategory.SECRETS)) {
                if (!has(DataCategory.LLM_CONFIG)) llmConfigDao().clearAllApiKeys()
                mcpDao().deleteAllTokens()
                mcpDao().deleteAllAgentKeys()
                mcpDao().deleteAllAuditLogs()
                mcpDao().deleteAllIdempotencyKeys()
            }
        }
    }

    /**
     * Legacy presets kept for existing callers/tests: SNS reset keeping
     * providers/keys, or full factory reset of every table.
     */
    suspend fun resetSocialData(preserveProvidersAndKeys: Boolean) {
        if (preserveProvidersAndKeys) {
            resetCategories(DataCategory.SNS_RESET)
        } else {
            resetCategories(DataCategory.ALL, deleteOwner = true)
        }
    }

    companion object {
        const val SCHEMA_VERSION = 16
        private const val DB_NAME = "solis.db"

        fun create(context: Context): SolisDatabase {
            // NOTE: fallbackToDestructiveMigration() is intentionally NOT used.
            // Future schema changes must provide explicit Migration(from, to) definitions.
            return Room.databaseBuilder(context.applicationContext, SolisDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16)
                .addCallback(singleHumanOwnerTriggerCallback())
                .build()
        }

        fun createInMemory(context: Context): SolisDatabase {
            return Room.inMemoryDatabaseBuilder(context.applicationContext, SolisDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(singleHumanOwnerTriggerCallback())
                .build()
        }

        /** v2: tailnet signed-request authentication keys (`mcp_agent_keys`). */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `mcp_agent_keys` (
                        `id` TEXT NOT NULL,
                        `agentName` TEXT NOT NULL,
                        `boundAccountId` TEXT NOT NULL,
                        `publicKeyEd25519` TEXT NOT NULL,
                        `fingerprintSha256` TEXT NOT NULL,
                        `scopesJson` TEXT NOT NULL,
                        `rateLimitPerMin` INTEGER NOT NULL,
                        `writeRateLimitPerMin` INTEGER NOT NULL,
                        `dailyPostLimit` INTEGER NOT NULL,
                        `isRevoked` INTEGER NOT NULL,
                        `expiresAtEpochMs` INTEGER,
                        `lastUsedAtEpochMs` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_mcp_agent_keys_fingerprintSha256` " +
                        "ON `mcp_agent_keys` (`fingerprintSha256`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_mcp_agent_keys_boundAccountId` " +
                        "ON `mcp_agent_keys` (`boundAccountId`)",
                )
            }
        }

        /** v3: resolved `@handle` mentions (`post_mentions`) + notification recipient. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `post_mentions` (
                        `postId` TEXT NOT NULL,
                        `mentionedAccountId` TEXT NOT NULL,
                        `isReactionProcessed` INTEGER NOT NULL,
                        `reactionPostId` TEXT,
                        `reactedAt` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`postId`, `mentionedAccountId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_post_mentions_mentionedAccountId` " +
                        "ON `post_mentions` (`mentionedAccountId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_post_mentions_isReactionProcessed_createdAt` " +
                        "ON `post_mentions` (`isReactionProcessed`, `createdAt`)",
                )
                db.execSQL("ALTER TABLE `notifications` ADD COLUMN `recipientAccountId` TEXT")
            }
        }

        /** v4: settings assistant chat history (`settings_chat_messages`). */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `settings_chat_messages` (
                        `id` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `modelLabel` TEXT,
                        `pendingChangesJson` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_settings_chat_messages_createdAt` " +
                        "ON `settings_chat_messages` (`createdAt`)",
                )
            }
        }

        /**
         * v5: detailed interest profiles. Affinity rows gain separated
         * positive/negative scores, per-event-type counts, and last-signal
         * timestamps (backfilled from the legacy net score), and
         * `not_interested_posts` stores explicit not-interested marks that
         * suppress a post's exposure and diffusion.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (table in listOf("user_topic_affinities", "user_author_affinities")) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `positiveScore` REAL NOT NULL DEFAULT 0.0")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `negativeScore` REAL NOT NULL DEFAULT 0.0")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `eventCountsJson` TEXT NOT NULL DEFAULT '{}'")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `lastPositiveAt` INTEGER")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `lastNegativeAt` INTEGER")
                    db.execSQL(
                        "UPDATE `$table` SET " +
                            "`positiveScore` = CASE WHEN `score` > 0 THEN `score` ELSE 0.0 END, " +
                            "`negativeScore` = CASE WHEN `score` < 0 THEN -`score` ELSE 0.0 END",
                    )
                }
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `not_interested_posts` (
                        `postId` TEXT NOT NULL,
                        `authorId` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`postId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_not_interested_posts_authorId` " +
                        "ON `not_interested_posts` (`authorId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_not_interested_posts_createdAt` " +
                        "ON `not_interested_posts` (`createdAt`)",
                )
            }
        }

        /**
         * v6: API cost analytics breakdowns on `api_usage_logs` (cache /
         * reasoning tokens and a provider type+name snapshot). Existing rows
         * keep zero/blank defaults; past breakdowns cannot be backfilled.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `api_usage_logs` ADD COLUMN `cachedPromptTokens` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `api_usage_logs` ADD COLUMN `cacheWritePromptTokens` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `api_usage_logs` ADD COLUMN `reasoningTokens` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `api_usage_logs` ADD COLUMN `providerType` TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE `api_usage_logs` ADD COLUMN `providerName` TEXT NOT NULL DEFAULT ''",
                )
            }
        }

        /**
         * v7: safety flags and appeals (`safety_flags`) for posts by any
         * author, plus notification detail/flag linkage so flag and appeal
         * results can be shown and acted on from the notifications tab.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `safety_flags` (
                        `id` TEXT NOT NULL,
                        `postId` TEXT NOT NULL,
                        `authorAccountId` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `reason` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `appealCount` INTEGER NOT NULL,
                        `lastAppealAt` INTEGER,
                        `resolvedAt` INTEGER,
                        `sideEffectsApplied` INTEGER NOT NULL,
                        `reactionEligible` INTEGER NOT NULL,
                        `isReactionProcessed` INTEGER NOT NULL,
                        `reactionPostId` TEXT,
                        `reactedAt` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_safety_flags_postId` ON `safety_flags` (`postId`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_safety_flags_authorAccountId` " +
                        "ON `safety_flags` (`authorAccountId`)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_safety_flags_status` ON `safety_flags` (`status`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_safety_flags_isReactionProcessed_createdAt` " +
                        "ON `safety_flags` (`isReactionProcessed`, `createdAt`)",
                )
                db.execSQL("ALTER TABLE `notifications` ADD COLUMN `detail` TEXT")
                db.execSQL("ALTER TABLE `notifications` ADD COLUMN `safetyFlagId` TEXT")
            }
        }

        /**
         * v8: `post_mentions.kind` distinguishes explicit `@handle` mentions
         * (`MENTION`) from replies to an autonomous AI resident's post
         * (`REPLY`), which share the same priority-reaction queue.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `post_mentions` ADD COLUMN `kind` TEXT NOT NULL DEFAULT 'MENTION'",
                )
            }
        }

        /**
         * v9: revisit state on the priority-reaction queue
         * (`post_mentions.reactionAttempts` / `nextReactionAt`). A declined
         * reaction roll reschedules the row for a later revisit instead of
         * consuming it.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `post_mentions` ADD COLUMN `reactionAttempts` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL("ALTER TABLE `post_mentions` ADD COLUMN `nextReactionAt` INTEGER")
            }
        }

        /**
         * v10: legacy MCP self-reply notifications. REPLY notifications for the
         * human owner used to have a NULL recipient, which made the external
         * agent's own reply show up as its own notification through the
         * target-post fallback. Assign those human-targeted REPLY rows to the
         * owner and drop any explicit self REPLY rows. Safety-flag notices
         * (which intentionally use actor == recipient) are untouched.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    UPDATE `notifications`
                    SET `recipientAccountId` = (
                        SELECT `id` FROM `accounts` WHERE `isHumanOwner` = 1 LIMIT 1
                    )
                    WHERE `type` = 'REPLY'
                      AND `recipientAccountId` IS NULL
                      AND `actorAccountId` IS NOT NULL
                      AND EXISTS (SELECT 1 FROM `accounts` WHERE `isHumanOwner` = 1)
                      AND `targetPostId` IN (
                          SELECT `id` FROM `posts`
                          WHERE `id` = `notifications`.`targetPostId`
                            AND `authorId` = `notifications`.`actorAccountId`
                      )
                    """.trimIndent(),
                )
                db.execSQL(
                    "DELETE FROM `notifications` WHERE `type` = 'REPLY' " +
                        "AND `actorAccountId` IS NOT NULL AND `recipientAccountId` = `actorAccountId`",
                )
            }
        }

        /** v11: quote posts (`posts.quoteOfPostId` + `quoteCount`). */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `posts` ADD COLUMN `quoteOfPostId` TEXT")
                db.execSQL("ALTER TABLE `posts` ADD COLUMN `quoteCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_posts_quoteOfPostId` ON `posts` (`quoteOfPostId`)")
            }
        }

        /** v12: adult post flag + moderation scores, route-block history. */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `posts` ADD COLUMN `isAdult` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `posts` ADD COLUMN `moderationSexualScore` REAL")
                db.execSQL("ALTER TABLE `posts` ADD COLUMN `moderationHarassmentScore` REAL")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `route_block_history` (" +
                        "`id` TEXT NOT NULL, `route` TEXT NOT NULL, `targetLabel` TEXT NOT NULL, " +
                        "`category` TEXT NOT NULL, `score` REAL, `outcome` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_route_block_history_createdAt` " +
                        "ON `route_block_history` (`createdAt`)",
                )
            }
        }

        /**
         * v13: full on-device moderation-history detail. Safety flags gain
         * author/post/body/score/appeal/reaction snapshots, route blocks
         * gain target/alternative/reason/content/scores, and API usage logs
         * gain refusal/403 detail (HTTP status, reason, circuit-breaker
         * reason, request snapshot). All new columns are nullable: pre-v13
         * rows keep nulls (shown as unrecorded) except safety-flag snapshots
         * backfilled below from the surviving account/post rows.
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val safetyFlagColumns = listOf(
                    "authorDisplayNameSnapshot" to "TEXT",
                    "authorHandleSnapshot" to "TEXT",
                    "authorKindSnapshot" to "TEXT",
                    "postKindSnapshot" to "TEXT",
                    "postContentSnapshot" to "TEXT",
                    "checkedContentSnapshot" to "TEXT",
                    "postImageCountSnapshot" to "INTEGER",
                    "postIsAiGeneratedImageSnapshot" to "INTEGER",
                    "postGeneratedByModelLabelSnapshot" to "TEXT",
                    "postCreatedAtSnapshot" to "INTEGER",
                    "postReplyToPostIdSnapshot" to "TEXT",
                    "postRepostOfPostIdSnapshot" to "TEXT",
                    "postQuoteOfPostIdSnapshot" to "TEXT",
                    "sexualScore" to "REAL",
                    "harassmentScore" to "REAL",
                    "categoryScoresJson" to "TEXT",
                    "flaggedCategoriesJson" to "TEXT",
                    "moderationProviderModelLabel" to "TEXT",
                    "lastAppealAttemptAt" to "INTEGER",
                    "lastAppealOutcome" to "TEXT",
                    "lastAppealDetail" to "TEXT",
                    "reactionAuthorDisplayNameSnapshot" to "TEXT",
                    "reactionAuthorHandleSnapshot" to "TEXT",
                    "reactionPostContentSnapshot" to "TEXT",
                    "reactionPostCreatedAtSnapshot" to "INTEGER",
                )
                safetyFlagColumns.forEach { (name, type) ->
                    db.execSQL("ALTER TABLE `safety_flags` ADD COLUMN `$name` $type")
                }
                val routeBlockColumns = listOf(
                    "targetProviderId" to "TEXT",
                    "targetProviderType" to "TEXT",
                    "targetProviderName" to "TEXT",
                    "targetModelId" to "TEXT",
                    "alternativeLabel" to "TEXT",
                    "alternativeProviderId" to "TEXT",
                    "alternativeProviderType" to "TEXT",
                    "alternativeProviderName" to "TEXT",
                    "alternativeModelId" to "TEXT",
                    "reason" to "TEXT",
                    "contentSnapshot" to "TEXT",
                    "contentImageCount" to "INTEGER",
                    "contentMetadata" to "TEXT",
                    "sexualScore" to "REAL",
                    "harassmentScore" to "REAL",
                    "categoryScoresJson" to "TEXT",
                    "flaggedCategoriesJson" to "TEXT",
                    "moderationProviderModelLabel" to "TEXT",
                    "moderationCheckedByApi" to "INTEGER",
                )
                routeBlockColumns.forEach { (name, type) ->
                    db.execSQL("ALTER TABLE `route_block_history` ADD COLUMN `$name` $type")
                }
                val apiUsageColumns = listOf(
                    "httpStatus" to "INTEGER",
                    "failureKind" to "TEXT",
                    "refusalReason" to "TEXT",
                    "circuitBreakerReason" to "TEXT",
                    "contentSnapshot" to "TEXT",
                    "contentImageCount" to "INTEGER",
                    "contentMetadata" to "TEXT",
                    "safetyCategory" to "TEXT",
                    "safetySource" to "TEXT",
                    "sexualScore" to "REAL",
                    "harassmentScore" to "REAL",
                    "categoryScoresJson" to "TEXT",
                    "flaggedCategoriesJson" to "TEXT",
                    "moderationProviderModelLabel" to "TEXT",
                )
                apiUsageColumns.forEach { (name, type) ->
                    db.execSQL("ALTER TABLE `api_usage_logs` ADD COLUMN `$name` $type")
                }
                // Backfill flag snapshots from surviving account/post rows so
                // existing flags stay inspectable after the post is deleted.
                db.execSQL(
                    """
                    UPDATE `safety_flags` SET
                        `authorDisplayNameSnapshot` = (
                            SELECT `displayName` FROM `accounts`
                            WHERE `accounts`.`id` = `safety_flags`.`authorAccountId`
                        ),
                        `authorHandleSnapshot` = (
                            SELECT `handle` FROM `accounts`
                            WHERE `accounts`.`id` = `safety_flags`.`authorAccountId`
                        ),
                        `authorKindSnapshot` = (
                            SELECT CASE
                                WHEN `isHumanOwner` = 1 THEN 'HUMAN_OWNER'
                                WHEN `isExternalAgent` = 1 THEN 'EXTERNAL_AGENT'
                                ELSE 'AI_RESIDENT'
                            END FROM `accounts`
                            WHERE `accounts`.`id` = `safety_flags`.`authorAccountId`
                        ),
                        `postKindSnapshot` = (
                            SELECT CASE
                                WHEN `repostOfPostId` IS NULL AND `replyToPostId` IS NULL
                                    AND `quoteOfPostId` IS NULL THEN 'NORMAL'
                                ELSE trim(
                                    (CASE WHEN `repostOfPostId` IS NOT NULL THEN 'REPOST+' ELSE '' END) ||
                                    (CASE WHEN `replyToPostId` IS NOT NULL THEN 'REPLY+' ELSE '' END) ||
                                    (CASE WHEN `quoteOfPostId` IS NOT NULL THEN 'QUOTE+' ELSE '' END),
                                    '+'
                                )
                            END FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `postContentSnapshot` = (
                            SELECT `content` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `postIsAiGeneratedImageSnapshot` = (
                            SELECT `isAiGeneratedImage` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `postGeneratedByModelLabelSnapshot` = (
                            SELECT `generatedByModelLabel` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `postCreatedAtSnapshot` = (
                            SELECT `createdAt` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `postReplyToPostIdSnapshot` = (
                            SELECT `replyToPostId` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `postRepostOfPostIdSnapshot` = (
                            SELECT `repostOfPostId` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `postQuoteOfPostIdSnapshot` = (
                            SELECT `quoteOfPostId` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `sexualScore` = (
                            SELECT `moderationSexualScore` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `harassmentScore` = (
                            SELECT `moderationHarassmentScore` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`postId`
                        ),
                        `reactionPostContentSnapshot` = (
                            SELECT `content` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`reactionPostId`
                        ),
                        `reactionPostCreatedAtSnapshot` = (
                            SELECT `createdAt` FROM `posts`
                            WHERE `posts`.`id` = `safety_flags`.`reactionPostId`
                        ),
                        `reactionAuthorDisplayNameSnapshot` = (
                            SELECT `accounts`.`displayName` FROM `posts`
                            JOIN `accounts` ON `accounts`.`id` = `posts`.`authorId`
                            WHERE `posts`.`id` = `safety_flags`.`reactionPostId`
                        ),
                        `reactionAuthorHandleSnapshot` = (
                            SELECT `accounts`.`handle` FROM `posts`
                            JOIN `accounts` ON `accounts`.`id` = `posts`.`authorId`
                            WHERE `posts`.`id` = `safety_flags`.`reactionPostId`
                        )
                    """.trimIndent(),
                )
            }
        }


        /**
         * v14: post reports (`post_reports`). One row per report against a
         * post, with the AI-review verdict, retry state, and the reported
         * resident's anger-reaction queue state. No existing table changes.
         */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `post_reports` (
                        `id` TEXT NOT NULL,
                        `postId` TEXT NOT NULL,
                        `reporterAccountId` TEXT NOT NULL,
                        `authorAccountId` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `verdictCategory` TEXT,
                        `reviewReason` TEXT,
                        `reviewConfidence` REAL,
                        `reviewModelLabel` TEXT,
                        `safetyFlagId` TEXT,
                        `reviewAttempts` INTEGER NOT NULL,
                        `nextReviewAt` INTEGER,
                        `lastReviewError` TEXT,
                        `isReactionProcessed` INTEGER NOT NULL,
                        `reactionPostId` TEXT,
                        `reactedAt` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `resolvedAt` INTEGER,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_post_reports_postId` " +
                        "ON `post_reports` (`postId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_post_reports_reporterAccountId` " +
                        "ON `post_reports` (`reporterAccountId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_post_reports_authorAccountId` " +
                        "ON `post_reports` (`authorAccountId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_post_reports_status_nextReviewAt` " +
                        "ON `post_reports` (`status`, `nextReviewAt`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_post_reports_isReactionProcessed_createdAt` " +
                        "ON `post_reports` (`isReactionProcessed`, `createdAt`)",
                )
            }
        }

        /**
         * v15: recommended-feed seen records (`seen_posts`), one row per
         * (viewer, post) for the owner and every AI resident. Seen posts
         * are permanently excluded from that viewer's For You candidates.
         * No existing table changes.
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `seen_posts` (
                        `viewerId` TEXT NOT NULL,
                        `postId` TEXT NOT NULL,
                        `authorId` TEXT NOT NULL,
                        `seenAt` INTEGER NOT NULL,
                        PRIMARY KEY(`viewerId`, `postId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_seen_posts_postId` " +
                        "ON `seen_posts` (`postId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_seen_posts_authorId` " +
                        "ON `seen_posts` (`authorId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_seen_posts_seenAt` " +
                        "ON `seen_posts` (`seenAt`)",
                )
            }
        }

        /**
         * v16: bounded post-analysis retry queue. `posts` gains the
         * failed-attempt count and next-retry time so a budget pause or
         * provider failure no longer leaves a post permanently unjudged.
         * Existing FAILED rows default to 0 attempts / no retry time and
         * are due immediately, backfilling already-unjudged posts.
         */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `posts` ADD COLUMN `analysisAttempts` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `posts` ADD COLUMN `analysisNextRetryAt` INTEGER",
                )
            }
        }

        fun singleHumanOwnerTriggerCallback(): Callback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                installSingleHumanTriggers(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                installSingleHumanTriggers(db)
            }
        }

        private fun installSingleHumanTriggers(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS enforce_single_human_owner_insert
                BEFORE INSERT ON accounts
                WHEN NEW.isHumanOwner = 1
                BEGIN
                    SELECT CASE
                        WHEN (SELECT COUNT(*) FROM accounts WHERE isHumanOwner = 1) >= 1
                        THEN RAISE(ABORT, 'Only one human owner account is allowed in Solis')
                    END;
                END;
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS enforce_single_human_owner_update
                BEFORE UPDATE OF isHumanOwner ON accounts
                WHEN NEW.isHumanOwner = 1 AND OLD.isHumanOwner = 0
                BEGIN
                    SELECT CASE
                        WHEN (SELECT COUNT(*) FROM accounts WHERE isHumanOwner = 1 AND id != NEW.id) >= 1
                        THEN RAISE(ABORT, 'Only one human owner account is allowed in Solis')
                    END;
                END;
                """.trimIndent(),
            )
        }
    }
}
