package com.solis.sns.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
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
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(account: AccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: AccountEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(accounts: List<AccountEntity>)

    @Update
    suspend fun update(account: AccountEntity)

    @Query("SELECT * FROM accounts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE handle = :handle LIMIT 1")
    suspend fun getByHandle(handle: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE isHumanOwner = 1 LIMIT 1")
    suspend fun getHumanOwner(): AccountEntity?

    @Query("SELECT * FROM accounts WHERE isHumanOwner = 1 LIMIT 1")
    fun observeHumanOwner(): Flow<AccountEntity?>

    @Query("SELECT * FROM accounts ORDER BY createdAt DESC")
    suspend fun getAll(): List<AccountEntity>

    @Query("SELECT * FROM accounts ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE isHumanOwner = 0 AND isExternalAgent = 0 ORDER BY createdAt ASC")
    suspend fun getAutonomousAiAccounts(): List<AccountEntity>

    @Query("SELECT COUNT(*) FROM accounts WHERE isHumanOwner = 0 AND isExternalAgent = 0")
    suspend fun countAutonomousAiAccounts(): Int

    @Query("SELECT COUNT(*) FROM accounts WHERE isHumanOwner = 1")
    suspend fun countHumanOwners(): Int

    @Query("UPDATE accounts SET isMuted = :muted WHERE id = :accountId")
    suspend fun setMuted(accountId: String, muted: Boolean)

    @Query("UPDATE accounts SET isBlocked = :blocked WHERE id = :accountId")
    suspend fun setBlocked(accountId: String, blocked: Boolean)

    @Query("DELETE FROM accounts WHERE id = :accountId AND isHumanOwner = 0")
    suspend fun deleteNonHumanAccount(accountId: String)

    /** Only for replace-import / factory reset paths that recreate the owner. */
    @Query("DELETE FROM accounts WHERE isHumanOwner = 1")
    suspend fun deleteHumanOwner()

    @Query("DELETE FROM accounts")
    suspend fun deleteAll()
}

@Dao
interface PostDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(post: PostEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(posts: List<PostEntity>)

    @Query("SELECT * FROM posts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PostEntity?

    @Query(
        "SELECT * FROM posts WHERE isHiddenBySafety = 0 AND " +
            "(repostOfPostId IS NULL OR repostOfPostId NOT IN " +
            "(SELECT id FROM posts WHERE isHiddenBySafety = 1)) " +
            "ORDER BY createdAt DESC LIMIT :limit",
    )
    suspend fun getRecentVisible(limit: Int = 200): List<PostEntity>

    @Query("SELECT * FROM posts ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<PostEntity>>

    @Query("SELECT * FROM posts ORDER BY createdAt DESC")
    suspend fun getAll(): List<PostEntity>

    @Query(
        "SELECT * FROM posts WHERE authorId = :authorId AND isHiddenBySafety = 0 AND " +
            "(repostOfPostId IS NULL OR repostOfPostId NOT IN " +
            "(SELECT id FROM posts WHERE isHiddenBySafety = 1)) " +
            "ORDER BY createdAt DESC LIMIT :limit",
    )
    suspend fun getByAuthor(authorId: String, limit: Int = 50): List<PostEntity>

    @Query(
        "SELECT * FROM posts WHERE replyToPostId = :postId AND isHiddenBySafety = 0 AND " +
            "(repostOfPostId IS NULL OR repostOfPostId NOT IN " +
            "(SELECT id FROM posts WHERE isHiddenBySafety = 1)) ORDER BY createdAt ASC",
    )
    suspend fun getReplies(postId: String): List<PostEntity>

    @Query(
        "SELECT * FROM posts WHERE rootThreadPostId = :rootId AND isHiddenBySafety = 0 AND " +
            "(repostOfPostId IS NULL OR repostOfPostId NOT IN " +
            "(SELECT id FROM posts WHERE isHiddenBySafety = 1)) ORDER BY createdAt ASC",
    )
    suspend fun getThread(rootId: String): List<PostEntity>

    /**
     * Analysis queue: never-analyzed posts first, then due FAILED retries
     * (budget pause / provider failure) oldest first. FAILED rows at the
     * attempt cap are terminal and never returned again.
     */
    @Query(
        "SELECT * FROM posts WHERE isHiddenBySafety = 0 AND (" +
            "analysisStatus = 'PENDING' OR (" +
            "analysisStatus = 'FAILED' AND analysisAttempts < :maxAttempts AND " +
            "(analysisNextRetryAt IS NULL OR analysisNextRetryAt <= :nowMs))) " +
            "ORDER BY CASE WHEN analysisStatus = 'PENDING' THEN 0 ELSE 1 END, createdAt ASC " +
            "LIMIT :limit",
    )
    suspend fun getPendingAnalysis(nowMs: Long, maxAttempts: Int, limit: Int = 20): List<PostEntity>

    @Query(
        "SELECT COUNT(*) FROM posts WHERE isHiddenBySafety = 0 AND " +
            "analysisStatus = 'FAILED' AND analysisAttempts < :maxAttempts",
    )
    suspend fun countQueuedAnalysis(maxAttempts: Int): Int

    @Query(
        "UPDATE posts SET analysisStatus = 'FAILED', analysisAttempts = :attempts, " +
            "analysisNextRetryAt = :nextRetryAt WHERE id = :postId",
    )
    suspend fun updateAnalysisFailure(postId: String, attempts: Int, nextRetryAt: Long?)

    @Query(
        "SELECT * FROM posts WHERE isHiddenBySafety = 0 AND " +
            "(repostOfPostId IS NULL OR repostOfPostId NOT IN " +
            "(SELECT id FROM posts WHERE isHiddenBySafety = 1)) AND " +
            "content LIKE '%' || :query || '%' ORDER BY createdAt DESC LIMIT :limit",
    )
    suspend fun searchByContent(query: String, limit: Int = 100): List<PostEntity>

    @Query(
        "UPDATE posts SET analysisStatus = :status, " +
            "analysisAttempts = CASE WHEN :status = 'DONE' THEN 0 ELSE analysisAttempts END, " +
            "analysisNextRetryAt = CASE WHEN :status = 'DONE' THEN NULL ELSE analysisNextRetryAt END " +
            "WHERE id = :postId",
    )
    suspend fun updateAnalysisStatus(postId: String, status: String)

    @Query("UPDATE posts SET isHiddenBySafety = :hidden WHERE id = :postId")
    suspend fun setHiddenBySafety(postId: String, hidden: Boolean)

    @Query("UPDATE posts SET isAdult = :adult WHERE id = :postId")
    suspend fun setAdult(postId: String, adult: Boolean)

    @Query(
        "UPDATE posts SET moderationSexualScore = :sexualScore, " +
            "moderationHarassmentScore = :harassmentScore WHERE id = :postId",
    )
    suspend fun updateModerationScores(postId: String, sexualScore: Double?, harassmentScore: Double?)

    @Query("UPDATE posts SET likeCount = likeCount + :delta WHERE id = :postId")
    suspend fun incrementLikeCount(postId: String, delta: Int)

    @Query("UPDATE posts SET replyCount = replyCount + :delta WHERE id = :postId")
    suspend fun incrementReplyCount(postId: String, delta: Int)

    @Query("UPDATE posts SET repostCount = repostCount + :delta WHERE id = :postId")
    suspend fun incrementRepostCount(postId: String, delta: Int)

    @Query("UPDATE posts SET quoteCount = quoteCount + :delta WHERE id = :postId")
    suspend fun incrementQuoteCount(postId: String, delta: Int)

    @Query("SELECT COUNT(*) FROM posts WHERE quoteOfPostId = :postId AND authorId = :authorId AND isHiddenBySafety = 0")
    suspend fun countQuotesByAuthor(postId: String, authorId: String): Int

    @Query("SELECT COUNT(*) FROM posts WHERE replyToPostId = :postId AND authorId = :authorId")
    suspend fun countRepliesByAuthorToPost(postId: String, authorId: String): Int

    @Query("SELECT COUNT(*) FROM posts WHERE repostOfPostId = :postId AND authorId = :authorId")
    suspend fun countRepostsByAuthor(postId: String, authorId: String): Int

    /** Visible repost rows of the given posts, newest first (engagement lookup). */
    @Query(
        "SELECT * FROM posts WHERE repostOfPostId IN (:postIds) AND isHiddenBySafety = 0 " +
            "ORDER BY createdAt DESC",
    )
    suspend fun getRepostsOfPosts(postIds: List<String>): List<PostEntity>

    /**
     * Newest posts by one author INCLUDING safety-hidden rows, for report
     * review context. Callers must never send a hidden body externally;
     * hidden rows are counts/placeholders only there.
     */
    @Query(
        "SELECT * FROM posts WHERE authorId = :authorId " +
            "ORDER BY createdAt DESC LIMIT :limit",
    )
    suspend fun getByAuthorIncludingHidden(authorId: String, limit: Int): List<PostEntity>

    @Query("SELECT COUNT(*) FROM posts WHERE authorId = :authorId AND createdAt >= :sinceMs")
    suspend fun countByAuthorSince(authorId: String, sinceMs: Long): Int

    @Query(
        "SELECT COUNT(*) FROM posts WHERE authorId = :authorId " +
            "AND isHiddenBySafety = 1 AND createdAt >= :sinceMs",
    )
    suspend fun countHiddenByAuthorSince(authorId: String, sinceMs: Long): Int

    @Query("SELECT COUNT(*) FROM posts WHERE authorId = :authorId")
    suspend fun countByAuthor(authorId: String): Int

    @Query("SELECT COUNT(*) FROM posts WHERE authorId = :authorId AND isHiddenBySafety = 1")
    suspend fun countHiddenByAuthor(authorId: String): Int

    @Query("DELETE FROM posts WHERE id = :postId")
    suspend fun deleteById(postId: String)

    @Query("DELETE FROM posts WHERE authorId = :authorId")
    suspend fun deleteByAuthor(authorId: String)

    @Query("DELETE FROM posts")
    suspend fun deleteAll()
}

@Dao
interface PostAnalysisDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(analysis: PostAnalysisEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(items: List<PostAnalysisEntity>)

    @Query("SELECT * FROM post_analyses WHERE postId = :postId LIMIT 1")
    suspend fun getByPostId(postId: String): PostAnalysisEntity?

    @Query("SELECT * FROM post_analyses")
    suspend fun getAll(): List<PostAnalysisEntity>

    @Query("SELECT * FROM post_analyses")
    fun observeAll(): Flow<List<PostAnalysisEntity>>

    @Query("DELETE FROM post_analyses WHERE postId = :postId")
    suspend fun deleteByPostId(postId: String)

    @Query("DELETE FROM post_analyses WHERE postId NOT IN (SELECT id FROM posts)")
    suspend fun deleteOrphans()

    @Query("DELETE FROM post_analyses")
    suspend fun deleteAll()
}

@Dao
interface EngagementDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFollow(follow: FollowEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFollows(follows: List<FollowEntity>)

    @Query("DELETE FROM follows WHERE followerId = :followerId AND followeeId = :followeeId")
    suspend fun deleteFollow(followerId: String, followeeId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM follows WHERE followerId = :followerId AND followeeId = :followeeId)")
    suspend fun isFollowing(followerId: String, followeeId: String): Boolean

    @Query("SELECT followeeId FROM follows WHERE followerId = :followerId")
    suspend fun getFolloweeIds(followerId: String): List<String>

    @Query("SELECT followerId FROM follows WHERE followeeId = :followeeId")
    suspend fun getFollowerIds(followeeId: String): List<String>

    @Query("SELECT * FROM follows")
    suspend fun getAllFollows(): List<FollowEntity>

    @Query("SELECT * FROM follows")
    fun observeAllFollows(): Flow<List<FollowEntity>>

    @Query("DELETE FROM follows WHERE followerId = :accountId OR followeeId = :accountId")
    suspend fun deleteFollowsForAccount(accountId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLike(like: LikeEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLikes(likes: List<LikeEntity>)

    @Query("DELETE FROM likes WHERE accountId = :accountId AND postId = :postId")
    suspend fun deleteLike(accountId: String, postId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM likes WHERE accountId = :accountId AND postId = :postId)")
    suspend fun isLiked(accountId: String, postId: String): Boolean

    @Query("SELECT * FROM likes")
    suspend fun getAllLikes(): List<LikeEntity>

    @Query("SELECT * FROM likes")
    fun observeAllLikes(): Flow<List<LikeEntity>>

    @Query("DELETE FROM likes WHERE accountId = :accountId")
    suspend fun deleteLikesForAccount(accountId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookmark(bookmark: BookmarkEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBookmarks(bookmarks: List<BookmarkEntity>)

    @Query("DELETE FROM bookmarks WHERE postId = :postId")
    suspend fun deleteBookmark(postId: String)

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    suspend fun getAllBookmarks(): List<BookmarkEntity>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeAllBookmarks(): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotification(notification: NotificationEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNotifications(notifications: List<NotificationEntity>)

    @Query("SELECT * FROM notifications ORDER BY createdAt DESC LIMIT :limit")
    fun observeNotifications(limit: Int = 200): Flow<List<NotificationEntity>>

    // Safety-flag and report notifications are owner-visible regardless of
    // the flagged/reported author (human, AI resident, or MCP agent) so
    // every flag can be appealed and every report outcome inspected from
    // the notifications tab; other rows stay recipient-scoped.
    @Query(
        "SELECT * FROM notifications WHERE recipientAccountId IS NULL OR recipientAccountId = :ownerAccountId " +
            "OR type IN ('SAFETY_FLAG', 'SAFETY_APPEAL_RESULT', 'REPORT', 'REPORT_RESULT') " +
            "ORDER BY createdAt DESC LIMIT :limit",
    )
    fun observeNotificationsForOwner(ownerAccountId: String?, limit: Int = 200): Flow<List<NotificationEntity>>

    @Query(
        "SELECT * FROM notifications WHERE (" +
            "recipientAccountId = :accountId OR " +
            "(recipientAccountId IS NULL AND targetPostId IN (SELECT id FROM posts WHERE authorId = :accountId))" +
            ") AND NOT (type = 'REPLY' AND COALESCE(actorAccountId, '') = :accountId) " +
            "ORDER BY createdAt DESC LIMIT :limit",
    )
    suspend fun getNotificationsForAccount(accountId: String, limit: Int = 50): List<NotificationEntity>

    @Query("SELECT * FROM notifications ORDER BY createdAt DESC")
    suspend fun getAllNotifications(): List<NotificationEntity>

    @Query("UPDATE notifications SET isRead = 1")
    suspend fun markAllNotificationsRead()

    @Query(
        "UPDATE notifications SET isRead = 1 WHERE recipientAccountId IS NULL OR recipientAccountId = :ownerAccountId " +
            "OR type IN ('SAFETY_FLAG', 'SAFETY_APPEAL_RESULT', 'REPORT', 'REPORT_RESULT')",
    )
    suspend fun markOwnerNotificationsRead(ownerAccountId: String?)

    @Query("DELETE FROM notifications WHERE targetPostId = :postId")
    suspend fun deleteNotificationsByTargetPost(postId: String)

    @Query("DELETE FROM notifications WHERE actorAccountId = :accountId")
    suspend fun deleteNotificationsByActor(accountId: String)

    @Query("DELETE FROM notifications WHERE recipientAccountId = :accountId")
    suspend fun deleteNotificationsByRecipient(accountId: String)

    @Query("DELETE FROM follows")
    suspend fun deleteAllFollows()

    @Query("DELETE FROM likes")
    suspend fun deleteAllLikes()

    @Query("DELETE FROM bookmarks")
    suspend fun deleteAllBookmarks()

    @Query("DELETE FROM notifications")
    suspend fun deleteAllNotifications()
}

@Dao
interface AlgorithmDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInteraction(interaction: UserInteractionEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertInteractions(items: List<UserInteractionEntity>)

    @Query("SELECT * FROM user_interactions WHERE isProcessed = 0 ORDER BY createdAt ASC")
    suspend fun getUnprocessedInteractions(): List<UserInteractionEntity>

    @Query("SELECT * FROM user_interactions ORDER BY createdAt DESC")
    suspend fun getAllInteractions(): List<UserInteractionEntity>

    @Query("UPDATE user_interactions SET isProcessed = 1 WHERE id IN (:ids)")
    suspend fun markInteractionsProcessed(ids: List<String>)

    @Query("SELECT * FROM user_topic_affinities WHERE topic = :topic LIMIT 1")
    suspend fun getTopicAffinity(topic: String): UserTopicAffinityEntity?

    @Query("SELECT * FROM user_topic_affinities ORDER BY score DESC")
    suspend fun getAllTopicAffinities(): List<UserTopicAffinityEntity>

    @Query("SELECT * FROM user_topic_affinities ORDER BY score DESC")
    fun observeTopicAffinities(): Flow<List<UserTopicAffinityEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTopicAffinity(entity: UserTopicAffinityEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTopicAffinities(items: List<UserTopicAffinityEntity>)

    @Query("SELECT * FROM user_author_affinities WHERE authorId = :authorId LIMIT 1")
    suspend fun getAuthorAffinity(authorId: String): UserAuthorAffinityEntity?

    @Query("SELECT * FROM user_author_affinities ORDER BY score DESC")
    suspend fun getAllAuthorAffinities(): List<UserAuthorAffinityEntity>

    @Query("SELECT * FROM user_author_affinities ORDER BY score DESC")
    fun observeAuthorAffinities(): Flow<List<UserAuthorAffinityEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAuthorAffinity(entity: UserAuthorAffinityEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAuthorAffinities(items: List<UserAuthorAffinityEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWeightVersion(entity: AlgorithmWeightVersionEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWeightVersions(items: List<AlgorithmWeightVersionEntity>)

    @Query("SELECT * FROM algorithm_weight_versions WHERE isActive = 1 LIMIT 1")
    suspend fun getActiveWeightVersion(): AlgorithmWeightVersionEntity?

    @Query("SELECT * FROM algorithm_weight_versions ORDER BY version DESC")
    suspend fun getAllWeightVersions(): List<AlgorithmWeightVersionEntity>

    @Query("SELECT * FROM algorithm_weight_versions ORDER BY version DESC")
    fun observeWeightVersions(): Flow<List<AlgorithmWeightVersionEntity>>

    @Query("UPDATE algorithm_weight_versions SET isActive = CASE WHEN version = :version THEN 1 ELSE 0 END")
    suspend fun activateWeightVersion(version: Int)

    @Query("DELETE FROM user_interactions WHERE id = :id")
    suspend fun deleteInteraction(id: String)

    @Query("DELETE FROM user_topic_affinities WHERE topic = :topic")
    suspend fun deleteTopicAffinity(topic: String)

    @Query("DELETE FROM user_author_affinities WHERE authorId = :authorId")
    suspend fun deleteAuthorAffinity(authorId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotInterestedPost(entity: NotInterestedPostEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNotInterestedPosts(items: List<NotInterestedPostEntity>)

    @Query("SELECT * FROM not_interested_posts ORDER BY createdAt DESC")
    suspend fun getAllNotInterestedPosts(): List<NotInterestedPostEntity>

    @Query("SELECT * FROM not_interested_posts ORDER BY createdAt DESC")
    fun observeNotInterestedPosts(): Flow<List<NotInterestedPostEntity>>

    @Query("DELETE FROM not_interested_posts WHERE postId = :postId")
    suspend fun deleteNotInterestedPost(postId: String)

    @Query("DELETE FROM not_interested_posts WHERE authorId = :authorId")
    suspend fun deleteNotInterestedPostsByAuthor(authorId: String)

    @Query("DELETE FROM not_interested_posts")
    suspend fun deleteAllNotInterestedPosts()

    /** Records recommended-feed impressions; first sighting wins. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSeenPosts(items: List<SeenPostEntity>)

    /**
     * Seen post IDs for one viewer, served by the (viewerId, postId)
     * primary-key index so the set stays cheap as it grows. Callers
     * filter candidates in memory instead of a NOT IN subquery.
     */
    @Query("SELECT postId FROM seen_posts WHERE viewerId = :viewerId")
    suspend fun getSeenPostIds(viewerId: String): List<String>

    @Query("SELECT postId FROM seen_posts WHERE viewerId = :viewerId")
    fun observeSeenPostIds(viewerId: String): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM seen_posts WHERE viewerId = :viewerId)")
    fun observeHasSeenPosts(viewerId: String): Flow<Boolean>

    @Query("SELECT * FROM seen_posts ORDER BY seenAt ASC")
    suspend fun getAllSeenPosts(): List<SeenPostEntity>

    @Query("DELETE FROM seen_posts WHERE viewerId = :accountId OR authorId = :accountId")
    suspend fun deleteSeenPostsForAccount(accountId: String)

    @Query("DELETE FROM seen_posts")
    suspend fun deleteAllSeenPosts()

    @Query("DELETE FROM user_interactions")
    suspend fun deleteAllInteractions()

    @Query("DELETE FROM user_topic_affinities")
    suspend fun deleteAllTopicAffinities()

    @Query("DELETE FROM user_author_affinities")
    suspend fun deleteAllAuthorAffinities()

    @Query("DELETE FROM algorithm_weight_versions")
    suspend fun deleteAllWeightVersions()
}

@Dao
interface LlmConfigDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProvider(provider: LlmProviderEntity)

    @Query("SELECT * FROM llm_providers ORDER BY createdAt ASC")
    suspend fun getAllProviders(): List<LlmProviderEntity>

    @Query("SELECT * FROM llm_providers ORDER BY createdAt ASC")
    fun observeProviders(): Flow<List<LlmProviderEntity>>

    @Query("SELECT * FROM llm_providers WHERE id = :id LIMIT 1")
    suspend fun getProviderById(id: String): LlmProviderEntity?

    @Query("UPDATE llm_providers SET isEnabled = :enabled, circuitBrokenReason = CASE WHEN :enabled = 1 THEN NULL ELSE circuitBrokenReason END WHERE id = :providerId")
    suspend fun setProviderEnabled(providerId: String, enabled: Boolean)

    @Query("UPDATE llm_providers SET isEnabled = 0, circuitBrokenReason = :reason WHERE id = :providerId")
    suspend fun tripCircuitBreaker(providerId: String, reason: String)

    @Query("UPDATE llm_providers SET budgetPausedUntilEpochMs = :pausedUntil WHERE id = :providerId")
    suspend fun setProviderBudgetPause(providerId: String, pausedUntil: Long?)

    /**
     * Budget and 1-strike protection pauses derive from the usage/refusal
     * logs; wiping those logs must lift both. A provider tripped by the
     * circuit breaker (disabled with a reason) is re-enabled, while a
     * manually disabled provider without a reason stays disabled.
     */
    @Query(
        "UPDATE llm_providers SET " +
            "isEnabled = CASE WHEN circuitBrokenReason IS NOT NULL " +
            "AND TRIM(circuitBrokenReason) <> '' THEN 1 ELSE isEnabled END, " +
            "budgetPausedUntilEpochMs = NULL, circuitBrokenReason = NULL",
    )
    suspend fun clearAllProviderPauses()

    @Query("UPDATE llm_providers SET budgetPausedUntilEpochMs = NULL, budgetWindowStartEpochMs = :windowStart WHERE id = :providerId")
    suspend fun resetProviderBudgetWindow(providerId: String, windowStart: Long)

    @Query("DELETE FROM llm_providers WHERE id = :providerId")
    suspend fun deleteProvider(providerId: String)

    /** Wipes stored API keys while keeping provider registration rows. */
    @Query("UPDATE llm_providers SET encryptedApiKey = ''")
    suspend fun clearAllApiKeys()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModel(model: LlmModelConfigEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModels(models: List<LlmModelConfigEntity>)

    @Query("SELECT * FROM llm_model_configs ORDER BY displayName ASC")
    suspend fun getAllModels(): List<LlmModelConfigEntity>

    @Query("SELECT * FROM llm_model_configs ORDER BY displayName ASC")
    fun observeModels(): Flow<List<LlmModelConfigEntity>>

    @Query("SELECT * FROM llm_model_configs WHERE id = :id LIMIT 1")
    suspend fun getModelById(id: String): LlmModelConfigEntity?

    @Query("SELECT * FROM llm_model_configs WHERE providerId = :providerId")
    suspend fun getModelsForProvider(providerId: String): List<LlmModelConfigEntity>

    @Query("UPDATE llm_model_configs SET isEnabled = :enabled WHERE id = :modelConfigId")
    suspend fun setModelEnabled(modelConfigId: String, enabled: Boolean)

    @Query("DELETE FROM llm_model_configs WHERE providerId = :providerId")
    suspend fun deleteModelsForProvider(providerId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoleAssignment(assignment: ModelRoleAssignmentEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRoleAssignmentsIgnore(assignments: List<ModelRoleAssignmentEntity>)

    @Query("SELECT * FROM model_role_assignments")
    suspend fun getAllRoleAssignments(): List<ModelRoleAssignmentEntity>

    @Query("SELECT * FROM model_role_assignments")
    fun observeRoleAssignments(): Flow<List<ModelRoleAssignmentEntity>>

    @Query("SELECT * FROM model_role_assignments WHERE role = :role LIMIT 1")
    suspend fun getRoleAssignment(role: String): ModelRoleAssignmentEntity?

    @Query("DELETE FROM llm_providers")
    suspend fun deleteAllProviders()

    @Query("DELETE FROM llm_model_configs")
    suspend fun deleteAllModels()

    @Query("DELETE FROM model_role_assignments")
    suspend fun deleteAllRoleAssignments()
}

@Dao
interface SearchHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SearchHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entries: List<SearchHistoryEntity>)

    @Query("SELECT * FROM search_history WHERE normalizedQuery = :normalized LIMIT 1")
    suspend fun getByNormalized(normalized: String): SearchHistoryEntity?

    @Query("SELECT * FROM search_history ORDER BY lastSearchedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<SearchHistoryEntity>>

    @Query("SELECT * FROM search_history ORDER BY lastSearchedAt DESC")
    suspend fun getAll(): List<SearchHistoryEntity>

    @Query("SELECT * FROM search_history WHERE isSafeForTopic = 1 ORDER BY usedForGenerationCount ASC, lastSearchedAt DESC LIMIT :limit")
    suspend fun getCandidateTopicsForGeneration(limit: Int = 10): List<SearchHistoryEntity>

    @Query("UPDATE search_history SET usedForGenerationCount = usedForGenerationCount + 1, lastUsedForGenerationAt = :usedAt WHERE id = :id")
    suspend fun markUsedForGeneration(id: String, usedAt: Long)

    @Query("DELETE FROM search_history WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM search_history")
    suspend fun deleteAll()
}

/** Per-status MCP audit-log tally for aggregate reference (no log detail). */
data class McpAuditStatusCount(
    val status: String,
    val count: Long,
)

@Dao
interface McpDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertToken(token: McpAgentTokenEntity)

    @Query("SELECT * FROM mcp_agent_tokens ORDER BY createdAt DESC")
    fun observeTokens(): Flow<List<McpAgentTokenEntity>>

    @Query("SELECT * FROM mcp_agent_tokens ORDER BY createdAt DESC")
    suspend fun getAllTokens(): List<McpAgentTokenEntity>

    @Query("SELECT * FROM mcp_agent_tokens WHERE tokenHashSha256 = :hash LIMIT 1")
    suspend fun getByTokenHash(hash: String): McpAgentTokenEntity?

    @Query("SELECT * FROM mcp_agent_tokens WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): McpAgentTokenEntity?

    @Query("UPDATE mcp_agent_tokens SET isRevoked = 1 WHERE id = :id")
    suspend fun revokeToken(id: String)

    @Query("UPDATE mcp_agent_tokens SET lastUsedAtEpochMs = :usedAt WHERE id = :id")
    suspend fun updateLastUsed(id: String, usedAt: Long)

    @Query("DELETE FROM mcp_agent_tokens WHERE boundAccountId = :accountId")
    suspend fun deleteTokensForAccount(accountId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAgentKey(key: McpAgentKeyEntity)

    @Query("SELECT * FROM mcp_agent_keys ORDER BY createdAt DESC")
    fun observeAgentKeys(): Flow<List<McpAgentKeyEntity>>

    @Query("SELECT * FROM mcp_agent_keys ORDER BY createdAt DESC")
    suspend fun getAllAgentKeys(): List<McpAgentKeyEntity>

    @Query("SELECT * FROM mcp_agent_keys WHERE id = :id LIMIT 1")
    suspend fun getAgentKeyById(id: String): McpAgentKeyEntity?

    @Query("SELECT * FROM mcp_agent_keys WHERE fingerprintSha256 = :fingerprint LIMIT 1")
    suspend fun getAgentKeyByFingerprint(fingerprint: String): McpAgentKeyEntity?

    @Query("UPDATE mcp_agent_keys SET isRevoked = 1 WHERE id = :id")
    suspend fun revokeAgentKey(id: String)

    @Query("UPDATE mcp_agent_keys SET lastUsedAtEpochMs = :usedAt WHERE id = :id")
    suspend fun updateAgentKeyLastUsed(id: String, usedAt: Long)

    @Query("DELETE FROM mcp_agent_keys WHERE boundAccountId = :accountId")
    suspend fun deleteAgentKeysForAccount(accountId: String)

    @Query("DELETE FROM mcp_agent_keys")
    suspend fun deleteAllAgentKeys()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditLog(log: McpAuditLogEntity)

    @Query("SELECT * FROM mcp_audit_logs ORDER BY createdAt DESC LIMIT :limit")
    fun observeAuditLogs(limit: Int = 100): Flow<List<McpAuditLogEntity>>

    @Query("SELECT * FROM mcp_audit_logs ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentAuditLogs(limit: Int = 100): List<McpAuditLogEntity>

    @Query("SELECT COUNT(*) FROM mcp_audit_logs")
    suspend fun countAuditLogs(): Int

    @Query(
        "SELECT status AS status, COUNT(*) AS count FROM mcp_audit_logs " +
            "GROUP BY status ORDER BY count DESC",
    )
    suspend fun auditStatusCounts(): List<McpAuditStatusCount>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIdempotencyKey(entry: McpIdempotencyKeyEntity)

    @Query("SELECT * FROM mcp_idempotency_keys WHERE agentTokenId = :tokenId AND idempotencyKey = :key LIMIT 1")
    suspend fun getIdempotencyKey(tokenId: String, key: String): McpIdempotencyKeyEntity?

    @Query("DELETE FROM mcp_idempotency_keys WHERE createdAt < :olderThanMs")
    suspend fun purgeOldIdempotencyKeys(olderThanMs: Long)

    @Query("DELETE FROM mcp_agent_tokens")
    suspend fun deleteAllTokens()

    @Query("DELETE FROM mcp_audit_logs")
    suspend fun deleteAllAuditLogs()

    @Query("DELETE FROM mcp_idempotency_keys")
    suspend fun deleteAllIdempotencyKeys()
}

@Dao
interface ApiUsageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: ApiUsageLogEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(logs: List<ApiUsageLogEntity>)

    @Query("SELECT * FROM api_usage_logs ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<ApiUsageLogEntity>>

    @Query("SELECT * FROM api_usage_logs ORDER BY createdAt DESC")
    suspend fun getAll(): List<ApiUsageLogEntity>

    @Query("SELECT * FROM api_usage_logs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ApiUsageLogEntity>>

    @Query("SELECT COUNT(*) FROM api_usage_logs WHERE dateKey = :dateKey AND success = 1")
    suspend fun countCallsForDate(dateKey: String): Int

    @Query("SELECT COUNT(*) FROM api_usage_logs WHERE dateKey = :dateKey AND success = 1 AND purpose = :purpose")
    suspend fun countCallsForDateByPurpose(dateKey: String, purpose: String): Int

    @Query("SELECT COUNT(*) FROM api_usage_logs WHERE dateKey = :dateKey AND success = 1 AND purpose != :excludePurpose")
    suspend fun countCallsForDateExcludingPurpose(dateKey: String, excludePurpose: String): Int

    @Query("SELECT COALESCE(SUM(promptTokens + completionTokens), 0) FROM api_usage_logs WHERE providerId = :providerId AND createdAt >= :windowStartMs")
    suspend fun sumTokensForProviderSince(providerId: String, windowStartMs: Long): Long

    @Query("SELECT COALESCE(SUM(costUsd), 0.0) FROM api_usage_logs WHERE providerId = :providerId AND createdAt >= :windowStartMs")
    suspend fun sumCostForProviderSince(providerId: String, windowStartMs: Long): Double

    @Query("SELECT COUNT(*) FROM api_usage_logs WHERE safetyBlocked = 1")
    suspend fun countSafetyBlocked(): Int

    @Query("DELETE FROM api_usage_logs")
    suspend fun deleteAll()
}

@Dao
interface MentionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(mentions: List<MentionEntity>)

    @Query("SELECT * FROM post_mentions WHERE postId = :postId ORDER BY createdAt ASC")
    suspend fun getByPostId(postId: String): List<MentionEntity>

    @Query("SELECT * FROM post_mentions WHERE mentionedAccountId = :accountId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getForAccount(accountId: String, limit: Int = 100): List<MentionEntity>

    @Query("SELECT * FROM post_mentions ORDER BY createdAt ASC")
    suspend fun getAll(): List<MentionEntity>

    @Query("SELECT * FROM post_mentions WHERE isReactionProcessed = 0 ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getUnprocessed(limit: Int = 20): List<MentionEntity>

    @Query(
        "SELECT * FROM post_mentions WHERE isReactionProcessed = 0 " +
            "ORDER BY createdAt ASC, postId ASC, mentionedAccountId ASC",
    )
    suspend fun getAllUnprocessed(): List<MentionEntity>

    /** Explicit `@handle` mentions in the post (reply-queue rows excluded). */
    @Query("SELECT COUNT(*) FROM post_mentions WHERE postId = :postId AND kind = 'MENTION'")
    suspend fun countForPost(postId: String): Int

    /** Mentions of [mentionedAccountId] by [authorId] since [sinceMs], excluding [excludePostId]. */
    @Query(
        "SELECT COUNT(*) FROM post_mentions m INNER JOIN posts p ON p.id = m.postId " +
            "WHERE m.mentionedAccountId = :mentionedAccountId AND p.authorId = :authorId " +
            "AND m.createdAt >= :sinceMs AND m.postId != :excludePostId",
    )
    suspend fun countRecentFromAuthor(
        mentionedAccountId: String,
        authorId: String,
        sinceMs: Long,
        excludePostId: String,
    ): Int

    @Query(
        "SELECT COUNT(*) FROM post_mentions WHERE mentionedAccountId = :accountId " +
            "AND reactionPostId IS NOT NULL AND reactedAt >= :sinceMs",
    )
    suspend fun countRecentReactions(accountId: String, sinceMs: Long): Int

    @Query(
        "UPDATE post_mentions SET isReactionProcessed = 1, reactionPostId = :reactionPostId, " +
            "reactedAt = :reactedAt WHERE postId = :postId AND mentionedAccountId = :mentionedAccountId",
    )
    suspend fun markReactionProcessed(
        postId: String,
        mentionedAccountId: String,
        reactionPostId: String?,
        reactedAt: Long?,
    )

    /** Keeps the row queued for a later revisit after a declined roll. */
    @Query(
        "UPDATE post_mentions SET reactionAttempts = :attempts, nextReactionAt = :nextReactionAt " +
            "WHERE postId = :postId AND mentionedAccountId = :mentionedAccountId",
    )
    suspend fun scheduleReactionRevisit(
        postId: String,
        mentionedAccountId: String,
        attempts: Int,
        nextReactionAt: Long,
    )

    @Query("DELETE FROM post_mentions WHERE postId = :postId")
    suspend fun deleteByPostId(postId: String)

    @Query("DELETE FROM post_mentions WHERE mentionedAccountId = :accountId OR postId IN (SELECT id FROM posts WHERE authorId = :accountId)")
    suspend fun deleteForAccount(accountId: String)

    @Query("DELETE FROM post_mentions")
    suspend fun deleteAll()
}

@Dao
interface SettingsChatDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: SettingsChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(messages: List<SettingsChatMessageEntity>)

    @Query("SELECT * FROM settings_chat_messages ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<SettingsChatMessageEntity>>

    @Query("SELECT * FROM settings_chat_messages ORDER BY createdAt ASC")
    suspend fun getAll(): List<SettingsChatMessageEntity>

    @Query("SELECT * FROM settings_chat_messages ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getRecent(limit: Int = 40): List<SettingsChatMessageEntity>

    @Query("SELECT * FROM (SELECT * FROM settings_chat_messages ORDER BY createdAt DESC LIMIT :limit) ORDER BY createdAt ASC")
    suspend fun getLatest(limit: Int = 40): List<SettingsChatMessageEntity>

    @Query("SELECT * FROM settings_chat_messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SettingsChatMessageEntity?

    @Query("DELETE FROM settings_chat_messages")
    suspend fun deleteAll()

    @Query("DELETE FROM settings_chat_messages WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM settings_chat_messages WHERE role IN ('user', 'assistant')")
    suspend fun deleteSettingsChat()

    @Query("DELETE FROM settings_chat_messages WHERE role IN ('tuning_user', 'tuning_assistant')")
    suspend fun deleteTuningChat()
}

@Dao
interface SafetyFlagDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(flag: SafetyFlagEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(flags: List<SafetyFlagEntity>)

    @Query("SELECT * FROM safety_flags WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SafetyFlagEntity?

    @Query("SELECT * FROM safety_flags ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<SafetyFlagEntity>>

    @Query("SELECT * FROM safety_flags ORDER BY createdAt DESC")
    suspend fun getAll(): List<SafetyFlagEntity>

    /** Latest still-active (not overturned) flag for a post, if any. */
    @Query(
        "SELECT * FROM safety_flags WHERE postId = :postId AND status != 'OVERTURNED' " +
            "ORDER BY createdAt DESC LIMIT 1",
    )
    suspend fun getActiveForPost(postId: String): SafetyFlagEntity?

    /** Overturned flag for the same post/category/source, if any. */
    @Query(
        "SELECT * FROM safety_flags WHERE postId = :postId AND category = :category " +
            "AND source = :source AND status = 'OVERTURNED' " +
            "ORDER BY createdAt DESC LIMIT 1",
    )
    suspend fun getOverturnedForPost(postId: String, category: String, source: String): SafetyFlagEntity?

    @Query(
        "SELECT * FROM safety_flags WHERE isReactionProcessed = 0 AND reactionEligible = 1 " +
            "ORDER BY createdAt ASC",
    )
    suspend fun getAllUnprocessedReactions(): List<SafetyFlagEntity>

    @Query(
        "UPDATE safety_flags SET isReactionProcessed = 1, reactionPostId = :reactionPostId, " +
            "reactedAt = :reactedAt, updatedAt = :reactedAt WHERE id = :id",
    )
    suspend fun markReactionProcessed(id: String, reactionPostId: String?, reactedAt: Long)

    /** Marks a flag reaction processed and snapshots the reaction post. */
    @Query(
        "UPDATE safety_flags SET isReactionProcessed = 1, reactionPostId = :reactionPostId, " +
            "reactedAt = :reactedAt, updatedAt = :reactedAt, " +
            "reactionAuthorDisplayNameSnapshot = :authorDisplayName, " +
            "reactionAuthorHandleSnapshot = :authorHandle, " +
            "reactionPostContentSnapshot = :postContent, " +
            "reactionPostCreatedAtSnapshot = :postCreatedAt WHERE id = :id",
    )
    suspend fun markReactionProcessedWithSnapshot(
        id: String,
        reactionPostId: String?,
        reactedAt: Long,
        authorDisplayName: String?,
        authorHandle: String?,
        postContent: String?,
        postCreatedAt: Long?,
    )

    @Query("DELETE FROM safety_flags WHERE postId = :postId")
    suspend fun deleteByPostId(postId: String)

    @Query(
        "DELETE FROM safety_flags WHERE authorAccountId = :accountId " +
            "OR postId IN (SELECT id FROM posts WHERE authorId = :accountId)",
    )
    suspend fun deleteForAccount(accountId: String)

    @Query("DELETE FROM safety_flags")
    suspend fun deleteAll()
}


@Dao
interface RouteBlockHistoryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: RouteBlockHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entries: List<RouteBlockHistoryEntity>)

    @Query("SELECT * FROM route_block_history ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<RouteBlockHistoryEntity>>

    @Query("SELECT * FROM route_block_history ORDER BY createdAt DESC")
    suspend fun getAll(): List<RouteBlockHistoryEntity>

    @Query("DELETE FROM route_block_history")
    suspend fun deleteAll()
}

@Dao
interface PostReportDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(report: PostReportEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(reports: List<PostReportEntity>)

    @Query("SELECT * FROM post_reports WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PostReportEntity?

    @Query("SELECT * FROM post_reports ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<PostReportEntity>>

    @Query("SELECT * FROM post_reports ORDER BY createdAt DESC")
    suspend fun getAll(): List<PostReportEntity>

    /** Latest report by the same reporter against the same post/category (dedupe). */
    @Query(
        "SELECT * FROM post_reports WHERE reporterAccountId = :reporterId " +
            "AND postId = :postId AND category = :category ORDER BY createdAt DESC LIMIT 1",
    )
    suspend fun getLatestByReporterPostCategory(
        reporterId: String,
        postId: String,
        category: String,
    ): PostReportEntity?

    @Query("SELECT COUNT(*) FROM post_reports WHERE reporterAccountId = :reporterId AND postId = :postId")
    suspend fun countByReporterAndPost(reporterId: String, postId: String): Int

    /** Pending reports whose review retry is due, oldest first. */
    @Query(
        "SELECT * FROM post_reports WHERE status = 'PENDING' " +
            "AND (nextReviewAt IS NULL OR nextReviewAt <= :nowMs) ORDER BY createdAt ASC LIMIT :limit",
    )
    suspend fun getPendingDue(nowMs: Long, limit: Int): List<PostReportEntity>

    /**
     * Reaction queue: only decided reports. A resident is told about a
     * report (and may angrily react) only when the verdict is a violation,
     * so PENDING rows stay queued until decided and NO_VIOLATION rows are
     * returned once so the engine can consume them silently.
     */
    @Query(
        "SELECT * FROM post_reports WHERE isReactionProcessed = 0 " +
            "AND status IN ('VIOLATION', 'NO_VIOLATION') ORDER BY createdAt ASC",
    )
    suspend fun getAllUnprocessedReactions(): List<PostReportEntity>

    @Query(
        "SELECT COUNT(*) FROM post_reports WHERE authorAccountId = :authorId " +
            "AND status = :status",
    )
    suspend fun countByAuthorAndStatus(authorId: String, status: String): Int

    @Query(
        "UPDATE post_reports SET isReactionProcessed = 1, reactionPostId = :reactionPostId, " +
            "reactedAt = :reactedAt, updatedAt = :reactedAt WHERE id = :id",
    )
    suspend fun markReactionProcessed(id: String, reactionPostId: String?, reactedAt: Long)

    @Query(
        "DELETE FROM post_reports WHERE reporterAccountId = :accountId " +
            "OR authorAccountId = :accountId " +
            "OR postId IN (SELECT id FROM posts WHERE authorId = :accountId)",
    )
    suspend fun deleteForAccount(accountId: String)

    @Query("DELETE FROM post_reports")
    suspend fun deleteAll()
}
