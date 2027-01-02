package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationContextTest {

    private fun ownPost(id: String, content: String) =
        PostEntity(id = id, authorId = "resident", content = content, createdAt = 1L)

    private fun repost(id: String, originalId: String, content: String) = PostEntity(
        id = id,
        authorId = "resident",
        content = content,
        repostOfPostId = originalId,
        createdAt = 1L,
    )

    @Test
    fun `own posts exclude reposts of other peoples posts`() {
        val recent = listOf(
            repost("rp1", "orig1", "会議の5分だけは相対性理論"),
            ownPost("p1", "今日は眠い"),
            ownPost("p2", "ラーメン食べた"),
        )
        assertEquals(
            listOf("p1", "p2"),
            GenerationContext.ownPosts(recent, limit = 5).map { it.id },
        )
        assertEquals(
            listOf("rp1"),
            GenerationContext.ownReposts(recent, limit = 3).map { it.id },
        )
    }

    @Test
    fun `history block attributes reposts to the original author`() {
        val recent = listOf(
            repost("rp1", "orig1", "会議の5分だけは相対性理論"),
            ownPost("p1", "今日は眠い"),
        )
        val block = GenerationContext.ownHistoryBlock(
            recentByAccount = recent,
            ownLimit = 5,
            repostLimit = 3,
            contentLimit = 100,
            originalAuthorLabel = { "住民_787 (@resident_787)" },
        )
        val ownSection = block.substringBefore("あなたが最近リポストした")
        assertTrue(ownSection.contains("今日は眠い"))
        assertTrue(!ownSection.contains("相対性理論"))
        assertTrue(block.contains("あなた自身の発言ではありません"))
        assertTrue(block.contains("住民_787 (@resident_787)さんの投稿のリポスト"))
        assertTrue(block.contains("会議の5分だけは相対性理論"))
    }

    @Test
    fun `timeline line carries relative age when now is given`() {
        val now = 1L + 30 * 60_000L
        val line = GenerationContext.timelineLine(ownPost("p1", "今日は眠い"), "住民", 100, nowMs = now)
        assertTrue(line.contains("住民さん（30分前）: 今日は眠い"))
        val noAge = GenerationContext.timelineLine(ownPost("p1", "今日は眠い"), "住民", 100)
        assertTrue(!noAge.contains("分前"))
    }

    @Test
    fun `history block without reposts has no repost section`() {
        val block = GenerationContext.ownHistoryBlock(
            recentByAccount = listOf(ownPost("p1", "今日は眠い")),
            ownLimit = 5,
            repostLimit = 3,
            contentLimit = 100,
            originalAuthorLabel = { null },
        )
        assertTrue(block.contains("今日は眠い"))
        assertTrue(!block.contains("リポスト"))
    }

    @Test
    fun `timeline lines attribute posts and reposts`() {
        val post = PostEntity(id = "p1", authorId = "other", content = "こんにちは", createdAt = 1L)
        assertEquals(
            "- 他の人さん: こんにちは",
            GenerationContext.timelineLine(post, "他の人", 90),
        )
        val rp = repost("rp1", "orig1", "元の投稿")
        assertTrue(
            GenerationContext.timelineLine(rp, "住民", 90).contains("リポストした投稿"),
        )
        assertTrue(
            GenerationContext.timelineLine(post, null, 90).startsWith("- 他のユーザーさん:"),
        )
        val quote = post.copy(content = "これ分かる", quoteOfPostId = "orig1", quoteCount = 2)
        val quoteLine = GenerationContext.timelineLine(
            quote, "住民", 90, quotedAuthorLabel = "他の人", quotedContent = "元の投稿",
        )
        assertTrue(quoteLine.contains("住民さんの引用投稿"))
        assertTrue(quoteLine.contains("引用元: 他の人さん「元の投稿」"))
        assertTrue(quoteLine.contains("引用2"))
    }

    @Test
    fun `context budget scales with daily api call limit and is capped`() {
        assertEquals(20, GenerationContext.budgetFor(120).surroundingPosts)
        assertEquals(24, GenerationContext.budgetFor(0).surroundingPosts)
        assertEquals(24, GenerationContext.budgetFor(10_000).surroundingPosts)
        assertEquals(16, GenerationContext.budgetFor(60).surroundingPosts)
        assertEquals(12, GenerationContext.budgetFor(30).surroundingPosts)
        assertEquals(8, GenerationContext.budgetFor(120).ownPosts)
        assertEquals(6, GenerationContext.budgetFor(120).sampledReplies)
    }

    @Test
    fun `engagement summary names reactors and timeline line carries counts`() {
        val post = PostEntity(
            id = "p1",
            authorId = "other",
            content = "バズった",
            likeCount = 5,
            replyCount = 2,
            repostCount = 1,
            createdAt = 1L,
        )
        assertEquals(
            "いいね5（A、B、Cほか2人）・返信2・リポスト1（D）",
            GenerationContext.engagementSummary(post, listOf("A", "B", "C"), listOf("D")),
        )
        assertEquals(
            "いいね5（A、B、Cほか2人）・返信2・リポスト1（D）・ブックマーク1（E）",
            GenerationContext.engagementSummary(post, listOf("A", "B", "C"), listOf("D"), listOf("E")),
        )
        assertEquals(null, GenerationContext.engagementSummary(ownPost("p2", "静か")))
        val reply = post.copy(replyToPostId = "root")
        val line = GenerationContext.timelineLine(reply, "他の人", 90)
        assertTrue(line.startsWith("- 他の人さんの返信:"))
        assertTrue(line.contains("いいね5"))
        // A prebuilt label (who reacted) rides on any context post, not
        // only the resident's own posts or the reply target.
        val labelled = GenerationContext.timelineLine(
            reply, "他の人", 90, engagementLabel = "いいね2（A、B）",
        )
        assertTrue(labelled.contains("（いいね2（A、B））"))
        // The visibility note only states that engagement is visible; it
        // never tells the model to check or react to it.
        assertTrue(GenerationContext.ENGAGEMENT_VISIBILITY_NOTE.contains("見えています"))
        assertTrue(!GenerationContext.ENGAGEMENT_VISIBILITY_NOTE.contains("確認"))
        assertTrue(!GenerationContext.ENGAGEMENT_VISIBILITY_NOTE.contains("反応して"))
    }

    @Test
    fun `thread ancestor chars keep short branches full and truncate long ones`() {
        // Short branch: ancestors keep full text (posts are ~500 chars max).
        assertEquals(500, GenerationContext.threadAncestorContentChars(1))
        assertEquals(500, GenerationContext.threadAncestorContentChars(6))
        assertEquals(500, GenerationContext.threadAncestorContentChars(13))
        // Long branch: every post stays, each truncated to share the budget.
        assertEquals(300, GenerationContext.threadAncestorContentChars(21))
        assertEquals(120, GenerationContext.threadAncestorContentChars(51))
        // Floor keeps very long branches legible.
        assertEquals(60, GenerationContext.threadAncestorContentChars(1_000))
    }

    @Test
    fun `reply prompt puts sampled replies before thread and target last`() {
        // Regression: sampled replies used to be listed after the thread
        // with a "react to the last post" instruction, so the model
        // sometimes answered a sampled post from another conversation
        // while the reply was attached to the actual target.
        val prompt = GenerationContext.replyUserPrompt(
            timeLine = "現在時刻",
            targetAuthorLine = "返信相手: 相手",
            historyBlock = "自分の直近投稿",
            sampledReplyLines = listOf("- 他の人さんの返信: 無関係な誤字の話"),
            threadLines = listOf("- 相手さん: めっちゃ誤字ってるよ君"),
            targetReactionsLine = null,
            imageCaptionLine = null,
            targetLine = "- 相手さん: めっちゃ誤字ってるよ君",
        )
        val sampledAt = prompt.indexOf("無関係な誤字の話")
        val threadAt = prompt.indexOf("スレッド文脈")
        val targetBlockAt = prompt.indexOf("【返信先】")
        assertTrue(sampledAt in 0 until threadAt)
        assertTrue(threadAt < targetBlockAt)
        assertTrue(prompt.contains("これらは返信先ではありません"))
        assertTrue(prompt.substring(targetBlockAt).contains("めっちゃ誤字ってるよ君"))
        assertTrue(prompt.contains("上の【返信先】の投稿の内容に直接反応"))
        assertTrue(!prompt.contains("最後の投稿の内容に直接反応"))
    }

    @Test
    fun `history block shows reactions to own posts`() {
        val block = GenerationContext.ownHistoryBlock(
            recentByAccount = listOf(ownPost("p1", "今日は眠い")),
            ownLimit = 8,
            repostLimit = 4,
            contentLimit = 80,
            originalAuthorLabel = { null },
            engagementLabel = { "いいね3（A）" },
        )
        assertTrue(block.contains("今日は眠い（反応: いいね3（A））"))
    }

    @Test
    fun `persona prompt block strips internal numeric and config keys`() {
        val resident = AccountEntity(
            id = "ai_168",
            handle = "resident_168",
            displayName = "住民_168",
            bio = "カフェ巡りが好き",
            personaJson = """
                {
                  "displayName": "住民_168",
                  "handle": "resident_168",
                  "bio": "カフェ巡りが好き",
                  "personalitySummary": "マイペースで観察好き",
                  "speakingStyle": "ゆるい常体",
                  "interests": ["コーヒー", "散歩"],
                  "interestNotes": [
                    {"topic": "喫茶店", "kind": "like", "freshness": "new", "note": "最近純喫茶にハマり始めた", "updatedAtMs": 1767200000000}
                  ],
                  "activeHours": [9, 10, 11],
                  "instantResponder": true,
                  "aggressionCap": 0.72,
                  "rebuttalTendency": 0.64,
                  "adultInterest": 0.88,
                  "notInterestedPostIds": ["post_1", "post_2"]
                }
            """.trimIndent(),
            createdAt = 1L,
        )
        val block = GenerationContext.personaPromptBlock(resident)
        assertTrue(block.contains("住民_168 (@resident_168)"))
        assertTrue(block.contains("マイペースで観察好き"))
        assertTrue(block.contains("コーヒー、散歩"))
        assertTrue(block.contains("最近純喫茶にハマり始めた"))
        assertFalse(block.contains("aggressionCap"))
        assertFalse(block.contains("rebuttalTendency"))
        assertFalse(block.contains("adultInterest"))
        assertFalse(block.contains("instantResponder"))
        assertFalse(block.contains("notInterestedPostIds"))
        assertFalse(block.contains("activeHours"))
        assertFalse(block.contains("updatedAtMs"))
    }

    @Test
    fun `classifyAddressing distinguishes direct, other-addressed, and unaddressed posts`() {
        val viewer = AccountEntity(id = "ai_other", handle = "other_ai", displayName = "別の住民", createdAt = 1L)
        val muse = AccountEntity(id = "ai_muse", handle = "muse", displayName = "Muse", createdAt = 1L)

        // Reply to Muse / mentioning Muse is ADDRESSED_TO_OTHER for another resident.
        val toMuse = PostEntity(
            id = "p_muse",
            authorId = "owner",
            content = "@muse museくんが？",
            replyToPostId = "muse_root",
            createdAt = 1L,
        )
        val otherAddr = GenerationContext.classifyAddressing(
            post = toMuse,
            viewer = viewer,
            replyToAuthor = muse,
            mentionedAccounts = listOf(muse),
        )
        assertEquals(AddressingRelation.ADDRESSED_TO_OTHER, otherAddr.relation)
        val otherSummary = otherAddr.targetSummaryLine(viewer.displayName, viewer.handle)
        assertTrue(otherSummary.contains("あなた宛てではありません"))
        assertTrue(otherSummary.contains("Muse (@muse)"))
        assertTrue(otherSummary.contains("横から答えないでください"))

        // Unaddressed user post is UNADDRESSED (timeline observation).
        val unaddressedPost = PostEntity(id = "p_open", authorId = "owner", content = "今日は眠いな", createdAt = 1L)
        val unaddr = GenerationContext.classifyAddressing(post = unaddressedPost, viewer = viewer)
        assertEquals(AddressingRelation.UNADDRESSED, unaddr.relation)
        val unaddrSummary = unaddr.targetSummaryLine(viewer.displayName, viewer.handle)
        assertTrue(unaddrSummary.contains("宛先なしの通常投稿"))
        assertTrue(unaddrSummary.contains("タイムライン観察"))

        // Mentioning viewer or replying to viewer is DIRECT_TO_SELF.
        val directAddr = GenerationContext.classifyAddressing(
            post = toMuse,
            viewer = muse,
            replyToAuthor = muse,
            mentionedAccounts = listOf(muse),
            isMentionReaction = true,
        )
        assertEquals(AddressingRelation.DIRECT_TO_SELF, directAddr.relation)
        assertTrue(directAddr.targetSummaryLine(muse.displayName, muse.handle).contains("宛ての会話です"))

        // Timeline line and replyUserPrompt expose reply-to and mention labels.
        val line = GenerationContext.timelineLine(
            post = toMuse,
            authorLabel = "オーナー",
            contentLimit = 100,
            replyToAuthorLabel = "Muse",
            mentionLabels = listOf("Muse (@muse)"),
        )
        assertTrue(line.contains("オーナーさんからMuseさんへの返信"))
        assertTrue(line.contains("メンション宛先: Muse (@muse)"))

        val replyPrompt = GenerationContext.replyUserPrompt(
            timeLine = "現在時刻",
            targetAuthorLine = "返信相手: オーナー",
            historyBlock = "",
            sampledReplyLines = emptyList(),
            threadLines = listOf(line),
            targetReactionsLine = null,
            imageCaptionLine = null,
            targetLine = line,
            addressingBlock = otherSummary,
        )
        assertTrue(replyPrompt.contains("【宛先と立場】"))
        assertTrue(replyPrompt.contains("あなた宛てではありません"))
    }
}
