package com.solis.sns.domain.engagement

import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.PostEntity

/** Account ids that engaged with one post, newest engagement first. */
data class EngagementActors(
    val likerIds: List<String> = emptyList(),
    val reposterIds: List<String> = emptyList(),
    val bookmarkerIds: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = likerIds.isEmpty() && reposterIds.isEmpty() && bookmarkerIds.isEmpty()
}

/**
 * Who liked / reposted / bookmarked a post, for the post-detail
 * engagement list. Deterministic: every recorded engagement is listed
 * (newest first, one row per account), never a random sample.
 *
 * A repost row shares its original post's engagement, so likes and
 * bookmarks recorded against either row are merged. Bookmarks are
 * owner-only rows in the current schema, so the bookmarker is the
 * human owner; they are only reported when [showBookmarkers] is on
 * (the setting defaults to off, keeping bookmarks private).
 * Safety-hidden repost rows never contribute a reposter.
 */
object PostEngagement {

    fun actors(
        post: PostEntity,
        likes: List<LikeEntity>,
        posts: List<PostEntity>,
        bookmarks: List<BookmarkEntity>,
        ownerAccountId: String?,
        showBookmarkers: Boolean,
    ): EngagementActors {
        val targetIds = setOfNotNull(post.id, post.repostOfPostId)
        val likerIds = likes
            .filter { it.postId in targetIds }
            .sortedByDescending { it.createdAt }
            .map { it.accountId }
            .distinct()
        val reposterIds = posts
            .filter { it.repostOfPostId in targetIds && !it.isHiddenBySafety }
            .sortedByDescending { it.createdAt }
            .map { it.authorId }
            .distinct()
        val bookmarkerIds = if (
            showBookmarkers && ownerAccountId != null &&
            bookmarks.any { it.postId in targetIds }
        ) {
            listOf(ownerAccountId)
        } else {
            emptyList()
        }
        return EngagementActors(likerIds, reposterIds, bookmarkerIds)
    }
}
