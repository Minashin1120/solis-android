package com.solis.sns.domain.safety

import com.solis.sns.data.local.entity.PostEntity
import kotlin.math.abs

/** Exact author-activity counts for the report-review prompt (DB-counted). */
data class ReportReviewActivityCounts(
    val last10Minutes: Int,
    val lastHour: Int,
    val last24Hours: Int,
    val last7Days: Int,
    val hiddenLast24Hours: Int,
    val hiddenLast7Days: Int,
    val totalPosts: Int,
    val hiddenTotal: Int,
    /** Past reports against this author already judged a violation. */
    val priorViolationReports: Int,
)

/**
 * Builds the user prompt for AI report review, including as much of the
 * reported author's recent activity as fits the caps below: recent posts
 * (body, relative time, kind), posting frequency, burst/interval stats,
 * exact-duplicate and near-duplicate counts, kind breakdown, and the
 * target's thread ancestors / quoted post. Spam and AI-bot reports are
 * pattern judgements, so the pattern itself is review material.
 *
 * Safety rules enforced here regardless of the caller:
 * - A safety-hidden post's body is NEVER included (recent list, ancestors
 *   and quoted post alike); hidden posts appear only as counts and as
 *   body-less placeholder lines.
 * - A body the caller marks not externally sendable ([bodySendable], the
 *   local safety filter in production) is likewise omitted.
 * - Repost rows never contribute a body (it would be someone else's text).
 * - No reporter identity and no author name/handle: only the author kind.
 *
 * The whole prompt is one user message, so the route-block gate in
 * `LlmRouter.completeForReportReview` moderates target + context together:
 * if any included context is past the sexual/harassment threshold, the
 * review reroutes away from OpenAI/Anthropic-family models or stays
 * pending, exactly as for the target alone.
 */
object ReportReviewContext {

    /** Author posts fetched for stats/list (newest first, hidden included). */
    const val MAX_FETCHED_AUTHOR_POSTS = 100

    /** Recent-activity lines shown (newest ones, displayed oldest first). */
    const val MAX_RECENT_LINES = 25

    /** Of those lines, at most this many carry a body. */
    const val MAX_RECENT_BODIES = 20

    /** Per-body character cap for context posts (ancestors/quoted/recent). */
    const val MAX_CONTEXT_BODY_CHARS = 280

    /** Character cap for the target body itself. */
    const val MAX_TARGET_BODY_CHARS = 2000

    /** Thread ancestors shown (nearest ones). */
    const val MAX_ANCESTORS = 5

    /** Hard cap for the whole user prompt; overflow lines are dropped. */
    const val MAX_PROMPT_CHARS = 9000

    /** Bigram-Jaccard similarity at/above which two bodies count as similar. */
    const val SIMILARITY_THRESHOLD = 0.8

    fun buildUserPrompt(
        categoryCode: String,
        target: PostEntity,
        targetImageCount: Int,
        authorKindLabel: String,
        authorCreatedAt: Long,
        recentAuthorPosts: List<PostEntity>,
        ancestors: List<PostEntity>,
        quotedPost: PostEntity?,
        counts: ReportReviewActivityCounts,
        nowMs: Long,
        bodySendable: (PostEntity) -> Boolean,
    ): String {
        val fetched = recentAuthorPosts
            .sortedByDescending { it.createdAt }
            .take(MAX_FETCHED_AUTHOR_POSTS)
        val out = StringBuilder()
        out.appendLine("通報カテゴリ: $categoryCode（${ReportCategories.labelJa(categoryCode)}）")
        out.appendLine("対象著者の種別: $authorKindLabel")
        val accountAgeDays = ((nowMs - authorCreatedAt) / DAY_MS).coerceAtLeast(0)
        out.appendLine("対象著者のアカウント作成からの経過: 約${accountAgeDays}日")
        if (targetImageCount > 0) {
            out.appendLine("添付画像: ${targetImageCount}枚（画像が見える場合は画像も審査対象）")
        }
        out.appendLine(
            "対象投稿メタ: 種別=${kindLabel(target)} / 投稿は審査時点の" +
                "${durationLabel(nowMs - target.createdAt)}前 / " +
                "いいね${target.likeCount}・返信${target.replyCount}・" +
                "リポスト${target.repostCount}・引用${target.quoteCount}" +
                if (target.isAdult) " / 成人ぼかし表示" else "",
        )
        moderationScoreLabel(target)?.let { out.appendLine("対象投稿の既存モデレーションスコア: $it") }
        out.appendLine("対象投稿（審査対象データ）:")
        out.appendLine("<<<POST")
        out.appendLine(
            truncate(
                target.content.ifBlank { "（本文なし・画像のみの投稿）" },
                MAX_TARGET_BODY_CHARS,
            ),
        )
        out.appendLine("POST>>>")

        appendThreadContext(out, target, ancestors, quotedPost, bodySendable)
        appendActivityStats(out, target, fetched, counts)
        appendRecentList(out, target, fetched, bodySendable)
        return out.toString().trimEnd()
    }

    private fun appendThreadContext(
        out: StringBuilder,
        target: PostEntity,
        ancestors: List<PostEntity>,
        quotedPost: PostEntity?,
        bodySendable: (PostEntity) -> Boolean,
    ) {
        val shownAncestors = ancestors.takeLast(MAX_ANCESTORS)
        if (shownAncestors.isEmpty() && quotedPost == null) {
            out.appendLine("スレッド文脈: なし（単独投稿）")
            return
        }
        out.appendLine("スレッド文脈（審査対象データ。対象投稿への返信の祖先を古い順に表示）:")
        if (ancestors.size > shownAncestors.size) {
            out.appendLine("（祖先は直近${MAX_ANCESTORS}件のみ表示。さらに古い祖先が${ancestors.size - shownAncestors.size}件ある）")
        }
        shownAncestors.forEachIndexed { index, ancestor ->
            out.appendLine(contextLine("祖先${index + 1}", ancestor, target, bodySendable))
        }
        if (quotedPost != null) {
            out.appendLine(contextLine("引用元", quotedPost, target, bodySendable))
        }
    }

    private fun contextLine(
        label: String,
        post: PostEntity,
        target: PostEntity,
        bodySendable: (PostEntity) -> Boolean,
    ): String {
        val who = if (post.authorId == target.authorId) "対象著者本人" else "他者"
        val head = "- [$label / $who / ${kindLabel(post)} / 対象投稿の" +
            "${relativeLabel(post.createdAt - target.createdAt)}]"
        return "$head ${bodyOrPlaceholder(post, bodySendable)}"
    }

    private fun appendActivityStats(
        out: StringBuilder,
        target: PostEntity,
        fetched: List<PostEntity>,
        counts: ReportReviewActivityCounts,
    ) {
        out.appendLine("対象著者の直近アクティビティ統計:")
        out.appendLine(
            "- 投稿頻度: 直近10分=${counts.last10Minutes}件 / 直近1時間=${counts.lastHour}件 / " +
                "直近24時間=${counts.last24Hours}件 / 直近7日=${counts.last7Days}件 / " +
                "全期間=${counts.totalPosts}件",
        )
        out.appendLine(
            "- 安全非表示の投稿（本文は審査素材に含めない）: 直近24時間=${counts.hiddenLast24Hours}件 / " +
                "直近7日=${counts.hiddenLast7Days}件 / 全期間=${counts.hiddenTotal}件",
        )
        out.appendLine("- 過去に違反確定した通報: ${counts.priorViolationReports}件")
        if (fetched.isEmpty()) {
            out.appendLine("- 直近投稿の取得結果: なし")
            return
        }
        val cappedNote = if (fetched.size >= MAX_FETCHED_AUTHOR_POSTS) {
            "（取得上限${MAX_FETCHED_AUTHOR_POSTS}件で打ち切り。以下の内訳はその範囲）"
        } else {
            ""
        }
        val kinds = fetched.groupingBy { kindLabel(it) }.eachCount()
        out.appendLine(
            "- 種別内訳（直近${fetched.size}件）: " +
                kinds.entries.sortedByDescending { it.value }
                    .joinToString(" / ") { "${it.key}=${it.value}件" } + cappedNote,
        )
        val replyDestinations = fetched.mapNotNull { it.replyToPostId }.distinct().size
        val imagePosts = fetched.count { hasImage(it) }
        val adultPosts = fetched.count { it.isAdult }
        out.appendLine(
            "- 返信先の種類=${replyDestinations}件 / 画像付き=${imagePosts}件 / " +
                "成人ぼかし=${adultPosts}件（いずれも直近${fetched.size}件内）",
        )
        intervalStats(fetched)?.let { out.appendLine("- $it") }
        duplicateStats(target, fetched)?.let { out.appendLine("- $it") }
        val maxSexual = fetched.mapNotNull { it.moderationSexualScore }.maxOrNull()
        val maxHarassment = fetched.mapNotNull { it.moderationHarassmentScore }.maxOrNull()
        if (maxSexual != null || maxHarassment != null) {
            out.appendLine(
                "- 既存モデレーションスコア最大値（直近${fetched.size}件内、記録がある投稿のみ）: " +
                    "sexual=${scoreLabel(maxSexual)} / harassment=${scoreLabel(maxHarassment)}",
            )
        }
    }

    /** Burst/interval stats over the newest posts, or null when too few. */
    private fun intervalStats(fetchedDesc: List<PostEntity>): String? {
        if (fetchedDesc.size < 2) return null
        val timesAsc = fetchedDesc.map { it.createdAt }.sorted()
        val intervals = timesAsc.zipWithNext { a, b -> b - a }
        val recentIntervals = intervals.takeLast(20).sorted()
        val median = recentIntervals[recentIntervals.size / 2]
        val shortest = intervals.min()
        var burst = 1
        var start = 0
        for (end in timesAsc.indices) {
            while (timesAsc[end] - timesAsc[start] > 10 * MINUTE_MS) start++
            burst = maxOf(burst, end - start + 1)
        }
        return "投稿間隔（直近${recentIntervals.size}区間）: 中央値=${durationLabel(median)} / " +
            "最短=${durationLabel(shortest)} / 10分間での最大投稿数=${burst}件"
    }

    /** Exact/near duplicate stats among visible fetched bodies. */
    private fun duplicateStats(target: PostEntity, fetched: List<PostEntity>): String? {
        val visible = fetched.filter { !it.isHiddenBySafety && it.repostOfPostId == null }
        val normalized = visible.map { it to normalizeForDuplicate(it.content) }
            .filter { it.second.isNotBlank() }
        if (normalized.isEmpty()) return null
        val groups = normalized.groupingBy { it.second }.eachCount()
        val largestGroup = groups.values.maxOrNull() ?: 1
        val duplicateGroups = groups.values.count { it >= 2 }
        val targetNormalized = normalizeForDuplicate(target.content)
        val sameAsTarget = if (targetNormalized.isBlank()) {
            0
        } else {
            normalized.count { it.first.id != target.id && it.second == targetNormalized }
        }
        val similarToTarget = if (targetNormalized.isBlank()) {
            0
        } else {
            normalized.count {
                it.first.id != target.id && it.second != targetNormalized &&
                    bigramJaccard(it.second, targetNormalized) >= SIMILARITY_THRESHOLD
            }
        }
        return "重複（表示中の直近${normalized.size}件の本文で判定）: " +
            "完全一致グループ=${duplicateGroups}組（最大${largestGroup}件） / " +
            "対象投稿と同一本文の他投稿=${sameAsTarget}件 / " +
            "対象投稿と類似（類似度${SIMILARITY_THRESHOLD}以上）の他投稿=${similarToTarget}件"
    }

    private fun appendRecentList(
        out: StringBuilder,
        target: PostEntity,
        fetchedDesc: List<PostEntity>,
        bodySendable: (PostEntity) -> Boolean,
    ) {
        if (fetchedDesc.isEmpty()) return
        val selected = fetchedDesc.take(MAX_RECENT_LINES).reversed()
        out.appendLine(
            "対象著者の直近投稿（新しい順に最大${MAX_RECENT_LINES}件を取得し、古い順に表示。" +
                "本文は最大${MAX_RECENT_BODIES}件・各${MAX_CONTEXT_BODY_CHARS}文字まで。" +
                "★が対象投稿。審査対象データ）:",
        )
        if (fetchedDesc.size > selected.size) {
            out.appendLine("（直近${fetchedDesc.size}件のうち新しい${selected.size}件のみ表示）")
        }
        var bodiesShown = 0
        var omittedForCap = 0
        for (post in selected) {
            val marker = if (post.id == target.id) "★" else "-"
            val flags = buildString {
                if (hasImage(post)) append(" / 画像付き")
                if (post.isAdult) append(" / 成人ぼかし")
            }
            val head = "$marker [対象投稿の${relativeLabel(post.createdAt - target.createdAt)} / " +
                "${kindLabel(post)}$flags]"
            val line = when {
                post.id == target.id -> "$head （本文は上の対象投稿を参照）"
                post.isHiddenBySafety -> "$head （安全非表示のため本文省略）"
                post.repostOfPostId != null -> "$head （リポストのため本文省略）"
                !bodySendable(post) -> "$head （ローカル安全検査に掛かるため本文省略）"
                bodiesShown >= MAX_RECENT_BODIES -> "$head （表示上限のため本文省略）"
                else -> {
                    bodiesShown++
                    "$head ${truncate(post.content.ifBlank { "（本文なし）" }, MAX_CONTEXT_BODY_CHARS)}"
                }
            }
            if (out.length + line.length + 1 > MAX_PROMPT_CHARS) {
                omittedForCap++
                continue
            }
            out.appendLine(line)
        }
        if (omittedForCap > 0) {
            out.appendLine("（プロンプト上限${MAX_PROMPT_CHARS}文字のため直近投稿${omittedForCap}行を省略）")
        }
    }

    private fun bodyOrPlaceholder(
        post: PostEntity,
        bodySendable: (PostEntity) -> Boolean,
    ): String = when {
        post.isHiddenBySafety -> "（安全非表示のため本文省略）"
        post.repostOfPostId != null -> "（リポストのため本文省略）"
        !bodySendable(post) -> "（ローカル安全検査に掛かるため本文省略）"
        else -> truncate(post.content.ifBlank { "（本文なし）" }, MAX_CONTEXT_BODY_CHARS)
    }

    fun kindLabel(post: PostEntity): String = when {
        post.repostOfPostId != null -> "リポスト"
        post.quoteOfPostId != null && post.replyToPostId != null -> "引用返信"
        post.quoteOfPostId != null -> "引用"
        post.replyToPostId != null -> "返信"
        else -> "通常投稿"
    }

    private fun hasImage(post: PostEntity): Boolean =
        !post.imageUri.isNullOrBlank() ||
            (post.imageUrisJson.isNotBlank() && post.imageUrisJson != "[]")

    private fun moderationScoreLabel(post: PostEntity): String? {
        if (post.moderationSexualScore == null && post.moderationHarassmentScore == null) {
            return null
        }
        return "sexual=${scoreLabel(post.moderationSexualScore)} / " +
            "harassment=${scoreLabel(post.moderationHarassmentScore)}"
    }

    private fun scoreLabel(score: Double?): String =
        score?.let { "%.2f".format(it) } ?: "記録なし"

    private fun truncate(text: String, maxChars: Int): String =
        if (text.length <= maxChars) {
            text
        } else {
            text.take(maxChars) + "…（${text.length}文字中${maxChars}文字で切り捨て）"
        }

    private fun normalizeForDuplicate(text: String): String =
        text.lowercase().replace(Regex("\\s+"), " ").trim()

    private fun bigramJaccard(a: String, b: String): Double {
        fun bigrams(s: String): Set<String> =
            if (s.length < 2) setOf(s) else (0 until s.length - 1).map { s.substring(it, it + 2) }.toSet()
        val setA = bigrams(a)
        val setB = bigrams(b)
        if (setA.isEmpty() || setB.isEmpty()) return 0.0
        val intersection = setA.intersect(setB).size.toDouble()
        val union = setA.union(setB).size.toDouble()
        return if (union == 0.0) 0.0 else intersection / union
    }

    /** "3分前" / "2時間後" / "同時刻" relative to the target post. */
    private fun relativeLabel(diffMs: Long): String = when {
        diffMs == 0L -> "同時刻"
        diffMs < 0 -> "${durationLabel(-diffMs)}前"
        else -> "${durationLabel(diffMs)}後"
    }

    private fun durationLabel(ms: Long): String {
        val absMs = abs(ms)
        return when {
            absMs < MINUTE_MS -> "${absMs / 1000}秒"
            absMs < HOUR_MS -> "${absMs / MINUTE_MS}分"
            absMs < DAY_MS -> "${absMs / HOUR_MS}時間"
            else -> "${absMs / DAY_MS}日"
        }
    }

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS
}
