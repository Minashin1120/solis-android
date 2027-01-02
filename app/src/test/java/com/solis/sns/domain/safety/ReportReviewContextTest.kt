package com.solis.sns.domain.safety

import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportReviewContextTest {

    private val now = 1_700_000_000_000L

    private fun post(
        id: String,
        content: String,
        createdAt: Long,
        authorId: String = "author",
        hidden: Boolean = false,
        replyTo: String? = null,
        repostOf: String? = null,
        quoteOf: String? = null,
    ) = PostEntity(
        id = id,
        authorId = authorId,
        content = content,
        replyToPostId = replyTo,
        repostOfPostId = repostOf,
        quoteOfPostId = quoteOf,
        isHiddenBySafety = hidden,
        createdAt = createdAt,
    )

    private fun counts() = ReportReviewActivityCounts(
        last10Minutes = 3,
        lastHour = 5,
        last24Hours = 12,
        last7Days = 40,
        hiddenLast24Hours = 1,
        hiddenLast7Days = 2,
        totalPosts = 100,
        hiddenTotal = 4,
        priorViolationReports = 1,
    )

    private fun build(
        target: PostEntity,
        recent: List<PostEntity>,
        ancestors: List<PostEntity> = emptyList(),
        quoted: PostEntity? = null,
        bodySendable: (PostEntity) -> Boolean = { true },
    ) = ReportReviewContext.buildUserPrompt(
        categoryCode = "SPAM",
        target = target,
        targetImageCount = 0,
        authorKindLabel = "AI住民",
        authorCreatedAt = now - 30L * 24 * 60 * 60 * 1000,
        recentAuthorPosts = recent,
        ancestors = ancestors,
        quotedPost = quoted,
        counts = counts(),
        nowMs = now,
        bodySendable = bodySendable,
    )

    @Test
    fun `prompt carries frequency duplicates kinds and recent bodies`() {
        val target = post("t", "同じ宣伝文です今すぐチェック", now - 60_000)
        val recent = listOf(
            target,
            post("a", "同じ宣伝文です今すぐチェック", now - 120_000),
            post("b", "同じ宣伝文です今すぐチェック", now - 180_000, replyTo = "x"),
            post("c", "別の普通の投稿です", now - 3_600_000, quoteOf = "y"),
            post("d", "", now - 7_200_000, repostOf = "z"),
        )
        val prompt = build(target, recent)
        assertTrue(prompt.contains("直近10分=3件"))
        assertTrue(prompt.contains("直近24時間=12件"))
        assertTrue(prompt.contains("完全一致グループ=1組（最大3件）"))
        assertTrue(prompt.contains("対象投稿と同一本文の他投稿=2件"))
        assertTrue(prompt.contains("返信=1件"))
        assertTrue(prompt.contains("リポスト=1件"))
        assertTrue(prompt.contains("10分間での最大投稿数=3件"))
        assertTrue(prompt.contains("別の普通の投稿です"))
        assertTrue(prompt.contains("★"))
        assertTrue(prompt.contains("過去に違反確定した通報: 1件"))
    }

    @Test
    fun `safety hidden bodies never appear anywhere in the prompt`() {
        val target = post("t", "対象の本文", now - 60_000, replyTo = "parent", quoteOf = "q")
        val hiddenRecent = post("h", "秘密の非表示本文その1", now - 120_000, hidden = true)
        val hiddenAncestor = post(
            "parent", "秘密の非表示本文その2", now - 600_000,
            authorId = "other", hidden = true,
        )
        val hiddenQuoted = post(
            "q", "秘密の非表示本文その3", now - 900_000,
            authorId = "other", hidden = true,
        )
        val prompt = build(
            target,
            recent = listOf(target, hiddenRecent),
            ancestors = listOf(hiddenAncestor),
            quoted = hiddenQuoted,
        )
        assertFalse(prompt.contains("秘密の非表示本文"))
        assertTrue(prompt.contains("安全非表示のため本文省略"))
        // Hidden posts still show up as counts.
        assertTrue(prompt.contains("安全非表示の投稿"))
        assertTrue(prompt.contains("全期間=4件"))
    }

    @Test
    fun `locally blocked and repost bodies are omitted but thread context shows`() {
        val target = post("t", "対象の本文", now - 60_000, replyTo = "parent")
        val ancestor = post("parent", "親投稿の文脈です", now - 600_000, authorId = "other")
        val blocked = post("b", "ローカル検査対象の本文", now - 120_000)
        val repost = post("r", "他人の本文のコピー", now - 180_000, repostOf = "orig")
        val prompt = build(
            target,
            recent = listOf(target, blocked, repost),
            ancestors = listOf(ancestor),
            bodySendable = { it.id != "b" },
        )
        assertTrue(prompt.contains("親投稿の文脈です"))
        assertTrue(prompt.contains("他者"))
        assertFalse(prompt.contains("ローカル検査対象の本文"))
        assertFalse(prompt.contains("他人の本文のコピー"))
        assertTrue(prompt.contains("ローカル安全検査に掛かるため本文省略"))
        assertTrue(prompt.contains("リポストのため本文省略"))
    }

    @Test
    fun `caps bound bodies lines and total prompt size with truncation notes`() {
        val longBody = "あ".repeat(5_000)
        val target = post("t", longBody, now)
        val recent = listOf(target) + (1..60).map { i ->
            post("p$i", "投稿${i} " + "い".repeat(1_000), now - i * 60_000L)
        }
        val prompt = build(target, recent)
        assertTrue(prompt.length <= ReportReviewContext.MAX_PROMPT_CHARS + 200)
        assertTrue(prompt.contains("切り捨て"))
        // At most MAX_RECENT_BODIES context bodies are printed.
        val bodyLines = prompt.lines().count { Regex("投稿\\d+ い").containsMatchIn(it) }
        assertTrue(bodyLines <= ReportReviewContext.MAX_RECENT_BODIES)
    }

    @Test
    fun `empty activity still produces a usable prompt`() {
        val target = post("t", "単独の投稿", now - 60_000)
        val prompt = build(target, recent = listOf(target))
        assertTrue(prompt.contains("単独の投稿"))
        assertTrue(prompt.contains("スレッド文脈: なし"))
    }
}
