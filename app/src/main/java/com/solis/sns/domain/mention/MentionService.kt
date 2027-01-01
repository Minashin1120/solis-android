package com.solis.sns.domain.mention

import com.solis.sns.core.notification.SolisNotificationHelper
import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.MentionDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.MentionEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import java.util.UUID

/**
 * Records `@handle` mentions for a saved post and notifies the mentioned
 * human owner / external agent. Autonomous AI residents are reacted to via
 * the stored queue rows (see SimulationEngine), so they need no
 * notification row. A reply to an autonomous AI resident's post also queues
 * that resident (kind `REPLY`) even without an explicit mention, so a
 * conversation can continue; the same decay/caps as mentions bound loops.
 * Reposts never re-notify: their content is a copy.
 */
class MentionService(
    private val accountDao: AccountDao,
    private val postDao: PostDao,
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
        val now = clock.nowMs()
        if (mentioned.isNotEmpty()) {
            mentionDao.insertAllIgnore(
                mentioned.map { target ->
                    MentionEntity(
                        postId = post.id,
                        mentionedAccountId = target.id,
                        createdAt = now,
                    )
                },
            )
        }
        queueRepliedToResident(post, author, mentioned, now)
        recordQuoteNotification(post, author, mentioned, now, osNotificationsEnabled)

        for (target in mentioned) {
            if (target.id == author.id) continue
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

    /**
     * A quote notifies the quoted author (human owner / external agent) or
     * queues an autonomous AI resident for a priority reaction
     * (kind `QUOTE`), unless they were already explicitly mentioned.
     * Self-quotes never notify.
     */
    private suspend fun recordQuoteNotification(
        post: PostEntity,
        author: AccountEntity,
        mentioned: List<AccountEntity>,
        now: Long,
        osNotificationsEnabled: Boolean,
    ) {
        val quotedId = post.quoteOfPostId ?: return
        val quoted = postDao.getById(quotedId) ?: return
        if (quoted.isHiddenBySafety || quoted.authorId == author.id) return
        if (mentioned.any { it.id == quoted.authorId }) return
        val quotedAuthor = accountDao.getById(quoted.authorId) ?: return
        if (quotedAuthor.isHumanOwner || quotedAuthor.isExternalAgent) {
            engagementDao.upsertNotification(
                NotificationEntity(
                    id = "notif_${UUID.randomUUID()}",
                    type = "QUOTE",
                    actorAccountId = author.id,
                    recipientAccountId = quotedAuthor.id,
                    targetPostId = post.id,
                    isRead = false,
                    createdAt = now,
                ),
            )
            if (quotedAuthor.isHumanOwner) {
                notificationHelper?.notifySnsEvent(
                    title = "Solis",
                    body = "${author.displayName}があなたの投稿を引用しました: ${post.content.take(60)}",
                    enabled = osNotificationsEnabled,
                )
            }
        } else if (!quotedAuthor.isBlocked && !quotedAuthor.isMuted) {
            mentionDao.insertAllIgnore(
                listOf(
                    MentionEntity(
                        postId = post.id,
                        mentionedAccountId = quotedAuthor.id,
                        kind = "QUOTE",
                        createdAt = now,
                    ),
                ),
            )
        }
    }

    /**
     * Queues the author of the post being replied to for a priority
     * reaction when they are an autonomous AI resident who was not already
     * explicitly mentioned. Human/external authors get their normal reply
     * notification elsewhere and are not queued here.
     */
    private suspend fun queueRepliedToResident(
        post: PostEntity,
        author: AccountEntity,
        mentioned: List<AccountEntity>,
        now: Long,
    ) {
        val parentId = post.replyToPostId ?: return
        val parent = postDao.getById(parentId) ?: return
        if (parent.isHiddenBySafety || parent.authorId == author.id) return
        if (mentioned.any { it.id == parent.authorId }) return
        val parentAuthor = accountDao.getById(parent.authorId) ?: return
        if (parentAuthor.isHumanOwner || parentAuthor.isExternalAgent ||
            parentAuthor.isBlocked || parentAuthor.isMuted
        ) {
            return
        }
        mentionDao.insertAllIgnore(
            listOf(
                MentionEntity(
                    postId = post.id,
                    mentionedAccountId = parentAuthor.id,
                    kind = "REPLY",
                    createdAt = now,
                ),
            ),
        )
    }
}
