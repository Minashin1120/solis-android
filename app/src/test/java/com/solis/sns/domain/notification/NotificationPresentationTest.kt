package com.solis.sns.domain.notification

import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationPresentationTest {

    private fun post(
        id: String,
        authorId: String = "actor",
        repostOf: String? = null,
        hidden: Boolean = false,
    ) = PostEntity(
        id = id,
        authorId = authorId,
        content = "post $id",
        repostOfPostId = repostOf,
        isHiddenBySafety = hidden,
        createdAt = 0L,
    )

    private fun notif(type: String, targetPostId: String?) = NotificationEntity(
        id = "n1",
        type = type,
        actorAccountId = "actor",
        targetPostId = targetPostId,
        createdAt = 0L,
    )

    @Test
    fun labelsCoverEveryType() {
        assertEquals("あなたへの返信", NotificationPresentation.label("REPLY", "はるのぶ"))
        assertEquals("メンション", NotificationPresentation.label("MENTION", "はるのぶ"))
        assertEquals("はるのぶ さんがいいね", NotificationPresentation.label("LIKE", "はるのぶ"))
        assertEquals("はるのぶ さんがリポスト", NotificationPresentation.label("REPOST", "はるのぶ"))
        assertEquals("はるのぶ さんが引用", NotificationPresentation.label("QUOTE", "はるのぶ"))
        assertEquals("フォロー", NotificationPresentation.label("FOLLOW", "はるのぶ"))
        assertEquals("安全フラグ", NotificationPresentation.label("SAFETY_FLAG", "はるのぶ"))
        assertEquals("異議申し立て結果", NotificationPresentation.label("SAFETY_APPEAL_RESULT", "はるのぶ"))
        assertEquals("安全保護（分析スキップ）", NotificationPresentation.label("SAFETY_ANALYSIS_SKIPPED", "はるのぶ"))
        assertEquals("通報", NotificationPresentation.label("REPORT", "はるのぶ"))
        assertEquals("通報審査結果", NotificationPresentation.label("REPORT_RESULT", "はるのぶ"))
        assertEquals("通知", NotificationPresentation.label("UNKNOWN", "はるのぶ"))
    }

    @Test
    fun replyAndMentionShowActorPost() {
        val reply = post("reply1")
        val posts = mapOf(reply.id to reply)
        assertEquals(reply, NotificationPresentation.displayPost(notif("REPLY", "reply1"), posts))
        assertEquals(reply, NotificationPresentation.displayPost(notif("MENTION", "reply1"), posts))
    }

    @Test
    fun likeAndRepostShowOwnerPostPreview() {
        val own = post("own1", authorId = "owner")
        val posts = mapOf(own.id to own)
        assertEquals(own, NotificationPresentation.displayPost(notif("LIKE", "own1"), posts))
        assertEquals(own, NotificationPresentation.displayPost(notif("REPOST", "own1"), posts))
    }

    @Test
    fun repostRowResolvesToOriginal() {
        val original = post("orig1", authorId = "owner")
        val repostRow = post("rp1", repostOf = "orig1")
        val posts = mapOf(original.id to original, repostRow.id to repostRow)
        assertEquals(original, NotificationPresentation.displayPost(notif("REPOST", "rp1"), posts))
    }

    @Test
    fun followMissingAndHiddenFallBackToText() {
        val hidden = post("hidden1", hidden = true)
        val posts = mapOf(hidden.id to hidden)
        assertNull(NotificationPresentation.displayPost(notif("FOLLOW", null), posts))
        assertNull(NotificationPresentation.displayPost(notif("REPLY", "deleted"), posts))
        assertNull(NotificationPresentation.displayPost(notif("MENTION", "hidden1"), posts))
        assertEquals(
            "はるのぶ があなたをフォローしました",
            NotificationPresentation.fallbackText("FOLLOW", "はるのぶ"),
        )
    }

    @Test
    fun safetyNotificationsNeverShowPostBody() {
        val hidden = post("hidden_flag", hidden = true)
        val visibleAfterAppeal = post("visible_flag", hidden = false)
        val posts = mapOf(hidden.id to hidden, visibleAfterAppeal.id to visibleAfterAppeal)
        // Hidden flagged post: metadata card only.
        assertNull(NotificationPresentation.displayPost(notif("SAFETY_FLAG", "hidden_flag"), posts))
        // Even after an appeal overturns the flag, the notification row stays
        // metadata-only instead of rendering the body as a post card.
        assertNull(
            NotificationPresentation.displayPost(
                notif("SAFETY_APPEAL_RESULT", "visible_flag"),
                posts,
            ),
        )
        assertEquals(
            "はるのぶ の投稿に安全フラグが付きました",
            NotificationPresentation.fallbackText("SAFETY_FLAG", "はるのぶ"),
        )
        assertEquals(
            "はるのぶ の安全フラグ異議申し立ての結果",
            NotificationPresentation.fallbackText("SAFETY_APPEAL_RESULT", "はるのぶ"),
        )
    }

    @Test
    fun reportNotificationsNeverShowPostBody() {
        val visible = post("reported1", hidden = false)
        val posts = mapOf(visible.id to visible)
        // Report rows are metadata-only even while the post is still visible.
        assertNull(NotificationPresentation.displayPost(notif("REPORT", "reported1"), posts))
        assertNull(
            NotificationPresentation.displayPost(notif("REPORT_RESULT", "reported1"), posts),
        )
        assertEquals(
            "はるのぶ が投稿を通報しました",
            NotificationPresentation.fallbackText("REPORT", "はるのぶ"),
        )
        assertEquals(
            "通報のAI審査結果",
            NotificationPresentation.fallbackText("REPORT_RESULT", "はるのぶ"),
        )
    }
}
