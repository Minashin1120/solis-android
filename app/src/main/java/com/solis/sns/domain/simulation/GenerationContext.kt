package com.solis.sns.domain.simulation

import com.solis.sns.data.local.entity.PostEntity

/**
 * Prompt context assembly that keeps authorship straight.
 *
 * A repost row carries the original post's text with the reposter as its
 * authorId, so feeding "recent posts by this account" verbatim into the
 * prompt makes a resident believe it said things it merely reposted. These
 * helpers split an account's recent rows into its own words and reposts of
 * other people's words (labelled with the original author), and attribute
 * timeline/thread posts to their authors, so generated text never claims
 * someone else's post as its own.
 */
object GenerationContext {

    /** The account's own authored posts (reposts excluded). */
    fun ownPosts(recentByAccount: List<PostEntity>, limit: Int): List<PostEntity> =
        recentByAccount.filter { it.repostOfPostId == null }.take(limit)

    /** Reposts this account made of other people's posts. */
    fun ownReposts(recentByAccount: List<PostEntity>, limit: Int): List<PostEntity> =
        recentByAccount.filter { it.repostOfPostId != null }.take(limit)

    /**
     * "Your recent posts" block containing only words the account actually
     * wrote, followed by a clearly separated repost block. [originalAuthorLabel]
     * resolves a repost's original author display label (name/handle).
     */
    fun ownHistoryBlock(
        recentByAccount: List<PostEntity>,
        ownLimit: Int,
        repostLimit: Int,
        contentLimit: Int,
        originalAuthorLabel: (PostEntity) -> String?,
    ): String = buildString {
        val own = ownPosts(recentByAccount, ownLimit)
        if (own.isNotEmpty()) {
            appendLine("あなたの直近の投稿（あなた自身が書いたもの。内容が重複しないようにしてください）:")
            own.forEach { appendLine("- ${it.content.take(contentLimit)}") }
        }
        val reposts = ownReposts(recentByAccount, repostLimit)
        if (reposts.isNotEmpty()) {
            appendLine("あなたが最近リポストした他人の投稿（あなた自身の発言ではありません。自分が言ったことのように話さないでください）:")
            reposts.forEach { repost ->
                val author = originalAuthorLabel(repost)
                if (author.isNullOrBlank()) {
                    appendLine("- （他人の投稿のリポスト）${repost.content.take(contentLimit)}")
                } else {
                    appendLine("- （${author}さんの投稿のリポスト）${repost.content.take(contentLimit)}")
                }
            }
        }
    }.trimEnd()

    /** One attributed timeline line: other people's posts are never anonymous. */
    fun timelineLine(post: PostEntity, authorLabel: String?, contentLimit: Int): String {
        val label = authorLabel?.takeIf { it.isNotBlank() } ?: "他のユーザー"
        return if (post.repostOfPostId != null) {
            "- ${label}さんがリポストした投稿: ${post.content.take(contentLimit)}"
        } else {
            "- ${label}さん: ${post.content.take(contentLimit)}"
        }
    }
}
