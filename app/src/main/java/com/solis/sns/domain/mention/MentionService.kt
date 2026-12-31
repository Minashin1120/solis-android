package com.solis.sns.domain.mention

import com.solis.sns.core.notification.SolisNotificationHelper
import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.MentionDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.MentionEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import java.util.UUID

/**
 * Records `@handle` mentions for a saved post and notifies the mentioned
 * human owner / external agent. Autonomous AI residents are reacted to via
 * the stored mention rows (see SimulationEngine), so they need no
 * notification row. Reposts never re-notify: their content is a copy.
 */
class MentionService(
    private val accountDao: AccountDao,
    private val mentionDao: MentionDao,
    private val engagementDao: EngagementDao,
    private val notificationHelper: SolisNotificationHelper?,
    private val clock: Clock,
) {
    suspend fun recordMentions(
        post: PostEntity,
        author: AccountEntity,
        osNotificationsEnabled: Boolean,
    ): List<AccountEntity> {
        if (post.repostOfPostId != null || post.isHiddenBySafety) return emptyList()
        val mentioned = MentionParser.resolveMentionedAccounts(
            content = post.content,
            authorId = author.id,
            accounts = accountDao.getAll(),
        )
        if (mentioned.isEmpty()) return emptyList()

        val now = clock.nowMs()
        mentionDao.insertAllIgnore(
            mentioned.map { target ->
                MentionEntity(
                    postId = post.id,
                    mentionedAccountId = target.id,
                    createdAt = now,
                )
            },
        )

        for (target in mentioned) {
            if (!target.isHumanOwner && !target.isExternalAgent) continue
            engagementDao.upsertNotification(
                NotificationEntity(
                    id = "notif_${UUID.randomUUID()}",
                    type = "MENTION",
                    actorAccountId = author.id,
                    recipientAccountId = target.id,
                    targetPostId = post.id,
                    isRead = false,
                    createdAt = now,
                ),
            )
            if (target.isHumanOwner) {
                notificationHelper?.notifySnsEvent(
                    title = "Solis",
                    body = "${author.displayName}があなたをメンションしました: ${post.content.take(60)}",
                    enabled = osNotificationsEnabled,
                )
            }
        }
        return mentioned
    }
}
