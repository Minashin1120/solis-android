package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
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
    }
}
