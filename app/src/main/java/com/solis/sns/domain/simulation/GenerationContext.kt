package com.solis.sns.domain.simulation

import com.solis.sns.core.time.TimeContext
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

    /**
     * Neutral visibility note for generation prompts: engagement (who
     * liked / reposted a post) is part of the context the resident can
     * see. It only states that fact — it must not instruct the model to
     * check, use, or react to engagement, so the note itself never
     * manufactures a reason to look at it.
     */
    const val ENGAGEMENT_VISIBILITY_NOTE =
        "投稿に付く反応（いいね・リポスト・引用した人など）は、あなたにも見えています。"

    /**
     * How much of the timeline a resident model sees per generation.
     * Sized automatically from the existing daily API call limit so a
     * tighter budget buys a narrower view instead of more calls; every
     * dimension is capped, so context cost stays bounded (surrounding
     * posts are truncated to [surroundingContentChars] each).
     */
    data class ContextBudget(
        val surroundingPosts: Int,
        val ownPosts: Int,
        val ownReposts: Int,
        val trends: Int,
        val sampledReplies: Int,
        val surroundingContentChars: Int = 70,
        val ownContentChars: Int = 80,
    )

    /** [dailyApiCallLimit] 0 means unlimited. Default limit (120) -> 20 surrounding posts. */
    fun budgetFor(dailyApiCallLimit: Int): ContextBudget = when {
        dailyApiCallLimit == 0 || dailyApiCallLimit >= 240 ->
            ContextBudget(surroundingPosts = 24, ownPosts = 8, ownReposts = 4, trends = 8, sampledReplies = 6)
        dailyApiCallLimit >= 120 ->
            ContextBudget(surroundingPosts = 20, ownPosts = 8, ownReposts = 4, trends = 6, sampledReplies = 6)
        dailyApiCallLimit >= 60 ->
            ContextBudget(surroundingPosts = 16, ownPosts = 6, ownReposts = 3, trends = 5, sampledReplies = 5)
        else ->
            ContextBudget(surroundingPosts = 12, ownPosts = 5, ownReposts = 2, trends = 5, sampledReplies = 4)
    }

    /**
     * Per-post character limit for ancestors in the reply thread branch.
     * The whole branch (root to target) is always included — posts are
     * never dropped for length — so a long branch is kept affordable by
     * truncating each ancestor instead. The target post itself is passed
     * in full by the caller. Short branches keep full text (posts are at
     * most ~500 chars); the floor keeps even very long branches legible.
     */
    fun threadAncestorContentChars(chainSize: Int): Int {
        val ancestors = (chainSize - 1).coerceAtLeast(1)
        return (THREAD_ANCESTOR_TOTAL_CHARS / ancestors).coerceIn(60, 500)
    }

    private const val THREAD_ANCESTOR_TOTAL_CHARS = 6_000

    /**
     * Compact reaction summary for one post, e.g.
     * "いいね3（A、Bほか1人）・返信2・リポスト1（C）・ブックマーク1（D）".
     * Null when the post has no reactions yet.
     */
    fun engagementSummary(
        post: PostEntity,
        likerLabels: List<String> = emptyList(),
        reposterLabels: List<String> = emptyList(),
        bookmarkerLabels: List<String> = emptyList(),
    ): String? {
        fun named(count: Int, labels: List<String>): String {
            val shown = labels.distinct().take(3)
            if (shown.isEmpty()) return count.toString()
            val rest = count - shown.size
            val suffix = if (rest > 0) "ほか${rest}人" else ""
            return "$count（${shown.joinToString("、")}$suffix）"
        }
        val parts = mutableListOf<String>()
        if (post.likeCount > 0 || likerLabels.isNotEmpty()) {
            parts += "いいね${named(maxOf(post.likeCount, likerLabels.size), likerLabels)}"
        }
        if (post.replyCount > 0) parts += "返信${post.replyCount}"
        if (post.repostCount > 0 || reposterLabels.isNotEmpty()) {
            parts += "リポスト${named(maxOf(post.repostCount, reposterLabels.size), reposterLabels)}"
        }
        if (post.quoteCount > 0) parts += "引用${post.quoteCount}"
        if (bookmarkerLabels.isNotEmpty()) {
            parts += "ブックマーク${named(bookmarkerLabels.size, bookmarkerLabels)}"
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("・")
    }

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
        engagementLabel: (PostEntity) -> String? = { null },
        quotedLabel: (PostEntity) -> String? = { null },
        nowMs: Long? = null,
    ): String = buildString {
        fun age(post: PostEntity): String =
            nowMs?.let { "（${TimeContext.relativeAgeLabel(post.createdAt, it)}）" } ?: ""

        val own = ownPosts(recentByAccount, ownLimit)
        if (own.isNotEmpty()) {
            appendLine("あなたの直近の投稿（あなた自身が書いたもの。内容が重複しないようにしてください）:")
            own.forEach { post ->
                val reactions = engagementLabel(post)?.let { "（反応: $it）" } ?: ""
                val quoteNote = if (post.quoteOfPostId != null) {
                    quotedLabel(post)?.let { "（${it}さんの投稿を引用したコメント）" }
                        ?: "（他人の投稿を引用したコメント）"
                } else {
                    ""
                }
                appendLine("- $quoteNote${post.content.take(contentLimit)}${age(post)}$reactions")
            }
        }
        val reposts = ownReposts(recentByAccount, repostLimit)
        if (reposts.isNotEmpty()) {
            appendLine("あなたが最近リポストした他人の投稿（あなた自身の発言ではありません。自分が言ったことのように話さないでください）:")
            reposts.forEach { repost ->
                val author = originalAuthorLabel(repost)
                if (author.isNullOrBlank()) {
                    appendLine("- （他人の投稿のリポスト）${repost.content.take(contentLimit)}${age(repost)}")
                } else {
                    appendLine("- （${author}さんの投稿のリポスト）${repost.content.take(contentLimit)}${age(repost)}")
                }
            }
        }
    }.trimEnd()

    /**
     * Assembles the reply-generation user prompt with the reply target
     * unambiguously last.
     *
     * Sampled replies (other replies in the thread / replies to the
     * resident's own posts) are reference material only and must come
     * BEFORE the thread: when they were listed after the thread and the
     * instruction said "react to the last post", the model sometimes
     * replied to a sampled post from another conversation while the
     * reply was attached to the actual target. The target is therefore
     * repeated in a final 【返信先】 block and the closing instruction
     * names that block, never "the last post".
     */
    fun replyUserPrompt(
        timeLine: String,
        targetAuthorLine: String,
        historyBlock: String,
        sampledReplyLines: List<String>,
        threadLines: List<String>,
        targetReactionsLine: String?,
        imageCaptionLine: String?,
        targetLine: String,
    ): String = buildString {
        appendLine(timeLine)
        appendLine(targetAuthorLine)
        if (historyBlock.isNotEmpty()) appendLine(historyBlock)
        if (sampledReplyLines.isNotEmpty()) {
            appendLine("\n参考: 同じスレッドの他の返信・あなたの投稿への最近の返信（ランダム抽出）。これらは返信先ではありません。内容に反応しないでください:")
            sampledReplyLines.forEach { appendLine(it) }
        }
        appendLine("\nスレッド文脈（古い順。最後の1件が返信先です）:")
        threadLines.forEach { appendLine(it) }
        if (!targetReactionsLine.isNullOrBlank()) {
            appendLine("返信先投稿への反応: $targetReactionsLine")
        }
        if (!imageCaptionLine.isNullOrBlank()) {
            appendLine("返信先投稿の添付画像説明: $imageCaptionLine")
        }
        appendLine("\n【返信先】")
        appendLine(targetLine)
        appendLine("\n上の【返信先】の投稿の内容に直接反応する自然な返信を1件作成してください。参考欄やスレッド文脈の他の投稿へ返信しないでください。自分の直近投稿と同じ言い回しは繰り返さないでください。")
    }.trimEnd()

    /**
     * One attributed timeline line: other people's posts are never
     * anonymous, replies are marked as replies, and reaction counts ride
     * along so the model can tell what is getting attention.
     */
    fun timelineLine(
        post: PostEntity,
        authorLabel: String?,
        contentLimit: Int,
        nowMs: Long? = null,
        engagementLabel: String? = null,
        quotedAuthorLabel: String? = null,
        quotedContent: String? = null,
    ): String {
        val label = authorLabel?.takeIf { it.isNotBlank() } ?: "他のユーザー"
        val head = when {
            post.repostOfPostId != null -> "- ${label}さんがリポストした投稿"
            post.quoteOfPostId != null -> "- ${label}さんの引用投稿"
            post.replyToPostId != null -> "- ${label}さんの返信"
            else -> "- ${label}さん"
        }
        val age = nowMs?.let { "（${TimeContext.relativeAgeLabel(post.createdAt, it)}）" } ?: ""
        val reactions = (engagementLabel ?: engagementSummary(post))?.let { "（$it）" } ?: ""
        val quotePart = if (post.quoteOfPostId != null && !quotedContent.isNullOrBlank()) {
            val qa = quotedAuthorLabel?.takeIf { it.isNotBlank() } ?: "他のユーザー"
            "（引用元: ${qa}さん「${quotedContent.take(120)}」）"
        } else {
            ""
        }
        return "$head$age$quotePart: ${post.content.take(contentLimit)}$reactions"
    }
}
