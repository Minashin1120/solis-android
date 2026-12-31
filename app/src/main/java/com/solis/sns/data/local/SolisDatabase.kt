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
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.dao.SearchHistoryDao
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
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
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

    /**
     * Safely deletes a non-human (AI or external agent) account and cleans up its posts,
     * follows, likes, notifications, and MCP tokens without touching the human owner.
     */
    suspend fun deleteNonHumanAccountCascade(accountId: String): Boolean {
        val target = accountDao().getById(accountId) ?: return false
        if (target.isHumanOwner) return false
        withTransaction {
            postDao().deleteByAuthor(accountId)
            postAnalysisDao().deleteOrphans()
            engagementDao().deleteFollowsForAccount(accountId)
            engagementDao().deleteLikesForAccount(accountId)
            engagementDao().deleteNotificationsByActor(accountId)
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
            algorithmDao().deleteAllInteractions()
            algorithmDao().deleteAllTopicAffinities()
            algorithmDao().deleteAllAuthorAffinities()
            algorithmDao().deleteAllWeightVersions()
            searchHistoryDao().deleteAll()
            apiUsageDao().deleteAll()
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
        const val SCHEMA_VERSION = 2
        private const val DB_NAME = "solis.db"

        fun create(context: Context): SolisDatabase {
            // NOTE: fallbackToDestructiveMigration() is intentionally NOT used.
            // Future schema changes must provide explicit Migration(from, to) definitions.
            return Room.databaseBuilder(context.applicationContext, SolisDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2)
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
