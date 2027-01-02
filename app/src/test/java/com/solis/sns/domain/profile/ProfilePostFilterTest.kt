package com.solis.sns.domain.profile

import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfilePostFilterTest {

    private fun post(
        id: String,
        authorId: String,
        replyTo: String? = null,
        repostOf: String? = null,
        root: String? = null,
        hidden: Boolean = false,
    ) = PostEntity(
        id = id,
        authorId = authorId,
        content = "post $id",
        replyToPostId = replyTo,
        repostOfPostId = repostOf,
        rootThreadPostId = root,
        isHiddenBySafety = hidden,
        createdAt = 1L,
    )

    @Test
    fun `posts tab keeps only top-level posts and reposts, never replies`() {
        val posts = listOf(
            post("reply_other_thread", "me", replyTo = "other_root", root = "other_root"),
            post("own_root", "me"),
            post("other_in_own_thread", "other", replyTo = "own_root", root = "own_root"),
            post("self_reply_direct", "me", replyTo = "own_root", root = "own_root"),
            post("self_reply_nested", "me", replyTo = "other_in_own_thread", root = "own_root"),
            post("other_root", "other"),
            post("reply_to_own_reply_in_other_thread", "me", replyTo = "reply_other_thread", root = "other_root"),
            post("repost_other", "me", repostOf = "other_root"),
            post("other_top_level", "other"),
            post("hidden_own", "me", hidden = true),
        )

        assertEquals(
            listOf("own_root", "repost_other"),
            ProfilePostFilter.postsForTab(posts, "me", ProfilePostTab.POSTS).map { it.id },
        )
    }

    @Test
    fun `replies tab contains every reply by the account`() {
        val posts = listOf(
            post("own_root", "me"),
            post("self_reply", "me", replyTo = "own_root", root = "own_root"),
            post("other_root", "other"),
            post("reply_other_thread", "me", replyTo = "other_root", root = "other_root"),
            post("repost_other", "me", repostOf = "other_root"),
            post("other_reply", "other", replyTo = "own_root", root = "own_root"),
            post("hidden_reply", "me", replyTo = "other_root", root = "other_root", hidden = true),
        )

        assertEquals(
            listOf("self_reply", "reply_other_thread"),
            ProfilePostFilter.postsForTab(posts, "me", ProfilePostTab.REPLIES).map { it.id },
        )
    }

    @Test
    fun `unverifiable thread roots stay off posts tab but remain replies`() {
        val posts = listOf(
            post("orphan_reply", "me", replyTo = "gone", root = "gone"),
            post("hidden_root", "me", hidden = true),
            post("reply_hidden_root", "me", replyTo = "hidden_root", root = "hidden_root"),
            post("cycle_reply", "me", replyTo = "cycle_parent", root = "cycle_reply"),
            post("cycle_parent", "other", replyTo = "cycle_reply", root = "cycle_reply"),
            post("declared_root_mismatch", "me", replyTo = "other_root", root = "own_root"),
            post("own_root", "me"),
            post("other_root", "other"),
        )

        assertEquals(
            listOf("own_root"),
            ProfilePostFilter.postsForTab(posts, "me", ProfilePostTab.POSTS).map { it.id },
        )
        assertEquals(
            listOf("orphan_reply", "reply_hidden_root", "cycle_reply", "declared_root_mismatch"),
            ProfilePostFilter.postsForTab(posts, "me", ProfilePostTab.REPLIES).map { it.id },
        )
    }

    @Test
    fun `repost of safety-hidden or deleted original is not shown on posts tab`() {
        val posts = listOf(
            post("hidden_original", "other", hidden = true),
            post("repost_hidden", "me", repostOf = "hidden_original"),
            post("repost_missing_original", "me", repostOf = "gone"),
            post("visible_original", "other", hidden = false),
            post("repost_visible", "me", repostOf = "visible_original"),
        )

        assertEquals(
            listOf("repost_visible"),
            ProfilePostFilter.postsForTab(posts, "me", ProfilePostTab.POSTS).map { it.id },
        )
    }

    @Test
    fun `liked posts are owner only newest first and skip missing or hidden`() {
        val posts = listOf(
            post("a", "other"),
            post("b", "other"),
            post("hidden", "other", hidden = true),
            post("repost_hidden", "other", repostOf = "hidden"),
        )
        val likes = listOf(
            LikeEntity(accountId = "me", postId = "a", createdAt = 10L),
            LikeEntity(accountId = "me", postId = "b", createdAt = 30L),
            LikeEntity(accountId = "me", postId = "hidden", createdAt = 40L),
            LikeEntity(accountId = "me", postId = "gone", createdAt = 50L),
            LikeEntity(accountId = "me", postId = "repost_hidden", createdAt = 60L),
            LikeEntity(accountId = "someone_else", postId = "a", createdAt = 70L),
        )
        assertEquals(
            listOf("b", "a"),
            ProfileCollectionFilter.likedPosts(posts, likes, "me").map { it.id },
        )
    }

    @Test
    fun `bookmarked posts are newest bookmark first and skip missing or hidden`() {
        val posts = listOf(
            post("a", "other"),
            post("b", "me"),
            post("hidden", "other", hidden = true),
        )
        val bookmarks = listOf(
            BookmarkEntity(postId = "a", createdAt = 10L),
            BookmarkEntity(postId = "b", createdAt = 20L),
            BookmarkEntity(postId = "hidden", createdAt = 30L),
            BookmarkEntity(postId = "gone", createdAt = 40L),
        )
        assertEquals(
            listOf("b", "a"),
            ProfileCollectionFilter.bookmarkedPosts(posts, bookmarks).map { it.id },
        )
    }

    @Test
    fun `collection tabs never match by authorship`() {
        val posts = listOf(post("own", "me"))
        assertEquals(
            emptyList<String>(),
            ProfilePostFilter.postsForTab(posts, "me", ProfilePostTab.LIKES).map { it.id },
        )
        assertEquals(
            emptyList<String>(),
            ProfilePostFilter.postsForTab(posts, "me", ProfilePostTab.BOOKMARKS).map { it.id },
        )
    }
}
