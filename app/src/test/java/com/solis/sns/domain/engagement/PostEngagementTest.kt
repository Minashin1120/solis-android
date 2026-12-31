package com.solis.sns.domain.engagement

import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PostEngagementTest {

    private fun post(id: String, author: String, createdAt: Long, repostOf: String? = null, hidden: Boolean = false) =
        PostEntity(
            id = id,
            authorId = author,
            content = "x",
            repostOfPostId = repostOf,
            isHiddenBySafety = hidden,
            createdAt = createdAt,
        )

    @Test
    fun `likers and reposters are listed newest first without duplicates`() {
        val target = post("p1", "author", 1L)
        val actors = PostEngagement.actors(
            post = target,
            likes = listOf(
                LikeEntity("a", "p1", 10L),
                LikeEntity("b", "p1", 30L),
                LikeEntity("a", "p1", 20L),
                LikeEntity("c", "other", 40L),
            ),
            posts = listOf(
                target,
                post("rp1", "d", 15L, repostOf = "p1"),
                post("rp2", "e", 25L, repostOf = "p1"),
                post("rp3", "f", 35L, repostOf = "p1", hidden = true),
                post("rp4", "d", 5L, repostOf = "p1"),
            ),
            bookmarks = emptyList(),
            ownerAccountId = "owner",
            showBookmarkers = true,
        )
        assertEquals(listOf("b", "a"), actors.likerIds)
        assertEquals(listOf("e", "d"), actors.reposterIds)
        assertTrue(actors.bookmarkerIds.isEmpty())
    }

    @Test
    fun `repost row shares the original post engagement`() {
        val original = post("p1", "author", 1L)
        val repostRow = post("rp1", "reposter", 2L, repostOf = "p1")
        val actors = PostEngagement.actors(
            post = repostRow,
            likes = listOf(LikeEntity("a", "p1", 10L), LikeEntity("b", "rp1", 20L)),
            posts = listOf(original, repostRow),
            bookmarks = listOf(BookmarkEntity("p1", 10L)),
            ownerAccountId = "owner",
            showBookmarkers = true,
        )
        assertEquals(listOf("b", "a"), actors.likerIds)
        assertEquals(listOf("reposter"), actors.reposterIds)
        assertEquals(listOf("owner"), actors.bookmarkerIds)
    }

    @Test
    fun `bookmarkers stay hidden unless the setting is on`() {
        val target = post("p1", "author", 1L)
        val bookmarks = listOf(BookmarkEntity("p1", 10L))
        val hidden = PostEngagement.actors(target, emptyList(), listOf(target), bookmarks, "owner", false)
        assertTrue(hidden.bookmarkerIds.isEmpty())
        val shown = PostEngagement.actors(target, emptyList(), listOf(target), bookmarks, "owner", true)
        assertEquals(listOf("owner"), shown.bookmarkerIds)
    }
}
