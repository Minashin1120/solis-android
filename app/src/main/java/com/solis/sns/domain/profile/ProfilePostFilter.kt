package com.solis.sns.domain.profile

import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.PostEntity

enum class ProfilePostTab {
    POSTS,
    REPLIES,
    LIKES,
    BOOKMARKS,
}

/**
 * Decides which of an account's entries belong on each profile tab.
 *
 * The posts tab contains only top-level posts and reposts; replies never
 * appear there, including replies inside the account's own threads.
 * The replies tab contains every reply authored by the account.
 *
 * Input order is preserved; callers supply posts newest-first.
 */
object ProfilePostFilter {

    fun postsForTab(
        posts: List<PostEntity>,
        accountId: String,
        tab: ProfilePostTab,
    ): List<PostEntity> {
        val postsById = posts.associateBy { it.id }
        return posts.filter { isVisibleInTab(it, postsById, accountId, tab) }
    }

    fun isVisibleInTab(
        post: PostEntity,
        postsById: Map<String, PostEntity>,
        accountId: String,
        tab: ProfilePostTab,
    ): Boolean {
        if (post.authorId != accountId || post.isHiddenBySafety) return false
        return when (tab) {
            ProfilePostTab.POSTS -> belongsOnPostsTab(post, postsById)
            ProfilePostTab.REPLIES -> isReply(post)
            // Owner-only collections are resolved by [ProfileCollectionFilter],
            // not by authorship, so they never match here.
            ProfilePostTab.LIKES, ProfilePostTab.BOOKMARKS -> false
        }
    }

    private fun isReply(post: PostEntity): Boolean =
        post.replyToPostId != null && post.repostOfPostId == null

    private fun belongsOnPostsTab(
        post: PostEntity,
        postsById: Map<String, PostEntity>,
    ): Boolean {
        if (post.replyToPostId != null) return false
        if (post.repostOfPostId != null) {
            val original = postsById[post.repostOfPostId] ?: return false
            return !original.isHiddenBySafety
        }
        return true
    }

}

/**
 * Resolves the human owner's private collections (liked / bookmarked posts)
 * for the owner-only profile tabs. Newest engagement first; missing or
 * safety-hidden posts (including a hidden repost original) are skipped.
 */
object ProfileCollectionFilter {

    fun likedPosts(
        posts: List<PostEntity>,
        likes: List<LikeEntity>,
        ownerAccountId: String,
    ): List<PostEntity> {
        val postsById = posts.associateBy { it.id }
        return likes
            .filter { it.accountId == ownerAccountId }
            .sortedByDescending { it.createdAt }
            .mapNotNull { visiblePost(postsById, it.postId) }
            .distinctBy { it.id }
    }

    fun bookmarkedPosts(
        posts: List<PostEntity>,
        bookmarks: List<BookmarkEntity>,
    ): List<PostEntity> {
        val postsById = posts.associateBy { it.id }
        return bookmarks
            .sortedByDescending { it.createdAt }
            .mapNotNull { visiblePost(postsById, it.postId) }
            .distinctBy { it.id }
    }

    private fun visiblePost(postsById: Map<String, PostEntity>, postId: String): PostEntity? {
        val post = postsById[postId] ?: return null
        if (post.isHiddenBySafety) return null
        val originalId = post.repostOfPostId
        if (originalId != null) {
            val original = postsById[originalId] ?: return null
            if (original.isHiddenBySafety) return null
        }
        return post
    }
}
