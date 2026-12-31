package com.solis.sns.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.AlgorithmDao
import com.solis.sns.data.local.dao.ApiUsageDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.LlmConfigDao
import com.solis.sns.data.local.dao.McpDao
import com.solis.sns.data.local.dao.MentionDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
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
import com.solis.sns.data.local.entity.SearchHistoryEntity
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

    /**
     * Safely deletes a non-human (AI or external agent) account and cleans up its posts,
     * follows, likes, notifications, and MCP tokens without touching the human owner.
     */
    suspend fun deleteNonHumanAccountCascade(accountId: String): Boolean {
        val target = accountDao().getById(accountId) ?: return false
        if (target.isHumanOwner) return false
        withTransaction {
            // Delete mentions before posts so the postId subquery in deleteForAccount can still see them.
            mentionDao().deleteForAccount(accountId)
            postDao().deleteByAuthor(accountId)
            postAnalysisDao().deleteOrphans()
            engagementDao().deleteFollowsForAccount(accountId)
            engagementDao().deleteLikesForAccount(accountId)
            engagementDao().deleteNotificationsByActor(accountId)
            engagementDao().deleteNotificationsByRecipient(accountId)
            algorithmDao().deleteNotInterestedPostsByAuthor(accountId)
            algorithmDao().deleteAuthorAffinity(accountId)
            mcpDao().deleteTokensForAccount(accountId)
            mcpDao().deleteAgentKeysForAccount(accountId)
            accountDao().deleteNonHumanAccount(accountId)
        }
        return true
    }

    /**
     * Resets SNS social content while optionally preserving registered LLM API providers,
     * models, role routing, and MCP tokens.
     */
    suspend fun resetSocialData(preserveProvidersAndKeys: Boolean) {
        withTransaction {
            postDao().deleteAll()
            postAnalysisDao().deleteAll()
            engagementDao().deleteAllFollows()
            engagementDao().deleteAllLikes()
            engagementDao().deleteAllBookmarks()
            engagementDao().deleteAllNotifications()
            mentionDao().deleteAll()
            algorithmDao().deleteAllInteractions()
            algorithmDao().deleteAllTopicAffinities()
            algorithmDao().deleteAllAuthorAffinities()
            algorithmDao().deleteAllNotInterestedPosts()
            algorithmDao().deleteAllWeightVersions()
            searchHistoryDao().deleteAll()
            apiUsageDao().deleteAll()
            settingsChatDao().deleteAll()
            if (preserveProvidersAndKeys) {
                // Keep human owner account and LLM configs, remove AI residents
                val all = accountDao().getAll()
                all.filter { !it.isHumanOwner }.forEach {
                    mcpDao().deleteTokensForAccount(it.id)
                    mcpDao().deleteAgentKeysForAccount(it.id)
                    accountDao().deleteNonHumanAccount(it.id)
                }
            } else {
                accountDao().deleteAll()
                llmConfigDao().deleteAllModels()
                llmConfigDao().deleteAllProviders()
                llmConfigDao().deleteAllRoleAssignments()
                mcpDao().deleteAllTokens()
                mcpDao().deleteAllAgentKeys()
                mcpDao().deleteAllAuditLogs()
                mcpDao().deleteAllIdempotencyKeys()
            }
        }
    }

    companion object {
        const val SCHEMA_VERSION = 5
        private const val DB_NAME = "solis.db"

        fun create(context: Context): SolisDatabase {
            // NOTE: fallbackToDestructiveMigration() is intentionally NOT used.
            // Future schema changes must provide explicit Migration(from, to) definitions.
            return Room.databaseBuilder(context.applicationContext, SolisDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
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
