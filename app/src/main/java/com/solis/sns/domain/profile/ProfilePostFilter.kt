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
 * The posts tab contains top-level posts, reposts, and the account's own
 * replies inside a thread whose root post also belongs to that account.
 * Replies in other accounts' threads are kept out of the posts tab. The
 * replies tab contains every reply authored by the account, including
 * self-thread replies that also appear on the posts tab.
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
            ProfilePostTab.POSTS -> belongsOnPostsTab(post, postsById, accountId)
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
        accountId: String,
    ): Boolean {
        if (post.repostOfPostId != null) {
            val original = postsById[post.repostOfPostId]
            return original?.isHiddenBySafety != true
        }
        if (post.replyToPostId == null) return true

        val root = resolveThreadRoot(post, postsById) ?: return false
        return root.authorId == accountId &&
            root.replyToPostId == null &&
            root.repostOfPostId == null &&
            !root.isHiddenBySafety
    }

    /**
     * Walks the actual reply chain instead of trusting [PostEntity.rootThreadPostId]
     * alone. Missing or safety-hidden ancestors, and reply cycles, make the
     * thread unverifiable and therefore keep the reply off the posts tab.
     */
    private fun resolveThreadRoot(
        post: PostEntity,
        postsById: Map<String, PostEntity>,
    ): PostEntity? {
        val visited = mutableSetOf(post.id)
        var current = post
        while (true) {
            val parentId = current.replyToPostId ?: break
            if (!visited.add(parentId)) return null
            val parent = postsById[parentId] ?: return null
            if (parent.isHiddenBySafety) return null
            current = parent
        }
        val declaredRootId = post.rootThreadPostId
        if (declaredRootId != null && declaredRootId != current.id) return null
        return current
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
