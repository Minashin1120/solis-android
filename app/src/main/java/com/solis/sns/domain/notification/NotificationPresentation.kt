package com.solis.sns.domain.notification

import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity

/**
 * How a notification row is presented in the notifications tab.
 *
 * Notifications are rendered with the same post card UI as the timeline:
 * - REPLY / MENTION: [NotificationEntity.targetPostId] is the actor's post,
 *   shown as-is under a type label.
 * - LIKE / REPOST: the target is the owner's own post, shown as a preview
 *   under a label naming the actor.
 * - FOLLOW (and rows whose post is gone or safety-hidden): no post card,
 *   a plain actor row with [fallbackText].
 * - SAFETY_FLAG / SAFETY_APPEAL_RESULT: a metadata-only card (category,
 *   source, status, appeal count) with an appeal button. The flagged post
 *   body is never rendered in the notification row, even after an appeal
 *   overturns the flag.
 * - REPORT / REPORT_RESULT: a plain row with the metadata-only detail
 *   (report category / AI-review outcome). The reported post body is not
 *   rendered in the row; a violation's appeal lives on its SAFETY_FLAG row.
 *   REPORT rows are legacy: filing no longer notifies the author, and
 *   REPORT_RESULT is created only for a violation verdict.
 */
object NotificationPresentation {

    /** Small label shown above the post card. */
    fun label(type: String, actorDisplayName: String): String = when (type) {
        "REPLY" -> "あなたへの返信"
        "MENTION" -> "メンション"
        "LIKE" -> "$actorDisplayName さんがいいね"
        "REPOST" -> "$actorDisplayName さんがリポスト"
        "QUOTE" -> "$actorDisplayName さんが引用"
        "FOLLOW" -> "フォロー"
        "SAFETY_FLAG" -> "安全フラグ"
        "SAFETY_APPEAL_RESULT" -> "異議申し立て結果"
        "SAFETY_ANALYSIS_SKIPPED" -> "安全保護（分析スキップ）"
        "ANALYSIS_QUEUED" -> "投稿分析キュー"
        "REPORT" -> "通報"
        "REPORT_RESULT" -> "通報審査結果"
        else -> "通知"
    }

    /** One-line text for rows without a displayable post. */
    fun fallbackText(type: String, actorDisplayName: String): String = when (type) {
        "LIKE" -> "$actorDisplayName があなたの投稿にいいねしました"
        "REPLY" -> "$actorDisplayName があなたの投稿に返信しました"
        "REPOST" -> "$actorDisplayName があなたの投稿をリポストしました"
        "QUOTE" -> "$actorDisplayName があなたの投稿を引用しました"
        "FOLLOW" -> "$actorDisplayName があなたをフォローしました"
        "MENTION" -> "$actorDisplayName があなたをメンションしました"
        "SAFETY_FLAG" -> "$actorDisplayName の投稿に安全フラグが付きました"
        "SAFETY_APPEAL_RESULT" -> "$actorDisplayName の安全フラグ異議申し立ての結果"
        "SAFETY_ANALYSIS_SKIPPED" -> "安全非表示または削除済みの投稿の重複分析をスキップしました"
        "ANALYSIS_QUEUED" -> "投稿分析を再試行キューに追加しました"
        "REPORT" -> "$actorDisplayName が投稿を通報しました"
        "REPORT_RESULT" -> "通報のAI審査結果"
        else -> "$actorDisplayName がリアクションしました"
    }

    fun isSafetyNotification(type: String): Boolean =
        type == "SAFETY_FLAG" || type == "SAFETY_APPEAL_RESULT" || type == "SAFETY_ANALYSIS_SKIPPED"

    fun isReportNotification(type: String): Boolean =
        type == "REPORT" || type == "REPORT_RESULT"

    /**
     * The post to render as a card, or null when the row should fall back to
     * plain text (follow, deleted post, or safety-hidden post whose content
     * must not be shown). A repost row resolves to its original post.
     */
    fun displayPost(
        notification: NotificationEntity,
        postsById: Map<String, PostEntity>,
    ): PostEntity? {
        if (notification.type == "FOLLOW" ||
            notification.type == "SAFETY_FLAG" ||
            notification.type == "SAFETY_APPEAL_RESULT" ||
            notification.type == "SAFETY_ANALYSIS_SKIPPED" ||
            notification.type == "ANALYSIS_QUEUED" ||
            notification.type == "REPORT" ||
            notification.type == "REPORT_RESULT"
        ) {
            return null
        }
        val target = notification.targetPostId?.let { postsById[it] } ?: return null
        val original = target.repostOfPostId?.let { postsById[it] } ?: target
        if (original.isHiddenBySafety) return null
        return original
    }
}
