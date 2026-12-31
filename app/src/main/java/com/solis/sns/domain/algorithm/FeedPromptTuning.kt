package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** How one prompt-derived rule bends the For You ranking. */
@Serializable
enum class FeedTuningMode {
    /** Show matching posts more (score lift, optionally a target share). */
    BOOST,

    /** Show matching posts less, never a hard exclusion. */
    SUPPRESS,

    /** Show only matching posts. */
    ONLY,

    /** Never show matching posts while the tuning is active. */
    EXCLUDE,
}

/**
 * One structured rule interpreted from the owner's natural-language
 * instruction (e.g. "コーヒーの投稿をたまーに見せて"). Matching is
 * deterministic and on-device: keywords against post text / analysis
 * topics, fixed categories against analysis categories, author handles
 * against the author. No post body is sent anywhere to apply a rule;
 * only the owner's instruction goes to the chosen model, once.
 */
@Serializable
data class FeedTuningRule(
    val keywords: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val authorHandles: List<String> = emptyList(),
    val mode: FeedTuningMode = FeedTuningMode.BOOST,
    /** 0.0..1.0; how hard the rule pushes. */
    val strength: Double = 0.5,
    /** Desired share of matching posts near the top, percent 1..100. */
    val targetSharePercent: Int? = null,
    /** "Every N posts" phrasing; converted to a share when set. */
    val everyN: Int? = null,
    /** Cap matching posts per author in the visible head. */
    val maxPerAuthor: Int? = null,
    val onlyWithImage: Boolean = false,
    val minEngagement: Int? = null,
    /** Only match posts younger than this many hours. */
    val recencyHours: Int? = null,
) {
    val effectiveSharePercent: Int?
        get() = targetSharePercent ?: everyN?.takeIf { it > 0 }?.let { (100 / it).coerceIn(1, 100) }

    fun matches(
        post: PostEntity,
        analysis: PostAnalysisEntity?,
        author: AccountEntity,
        topics: List<String>,
        nowMs: Long,
    ): Boolean {
        if (onlyWithImage && post.imageUri.isNullOrBlank() &&
            (post.imageUrisJson.isBlank() || post.imageUrisJson == "[]")
        ) {
            return false
        }
        if (minEngagement != null) {
            val engagement = post.likeCount + post.replyCount + post.repostCount
            if (engagement < minEngagement) return false
        }
        if (recencyHours != null) {
            val ageMs = nowMs - post.createdAt
            if (ageMs < 0 || ageMs > recencyHours * 3_600_000L) return false
        }
        val hasSelector = keywords.isNotEmpty() || categories.isNotEmpty() ||
            authorHandles.isNotEmpty()
        if (!hasSelector) return true
        val handle = author.handle.removePrefix("@").lowercase()
        if (authorHandles.any { it.removePrefix("@").lowercase() == handle }) return true
        if (categories.isNotEmpty()) {
            val postCategories = topics.mapNotNull { PostCategories.categoryOfTag(it) }
                .ifEmpty { PostCategories.classify(topics, post.content) }
            if (categories.any { it in postCategories }) return true
        }
        if (keywords.isNotEmpty()) {
            val haystack = (post.content + " " + topics.joinToString(" ") + " " +
                (analysis?.summary ?: "")).lowercase()
            if (keywords.any { it.isNotBlank() && haystack.contains(it.lowercase()) }) {
                return true
            }
        }
        return false
    }

    fun describeJa(): String {
        val target = buildList {
            if (keywords.isNotEmpty()) add(keywords.joinToString("・"))
            if (categories.isNotEmpty()) add(categories.joinToString("・") + "カテゴリ")
            if (authorHandles.isNotEmpty()) {
                add(authorHandles.joinToString("・") { "@" + it.removePrefix("@") })
            }
            if (onlyWithImage) add("画像付き")
            if (minEngagement != null) add("反応${minEngagement}以上")
            if (recencyHours != null) add("${recencyHours}時間以内")
        }.ifEmpty { listOf("全投稿") }.joinToString(" / ")
        val action = when (mode) {
            FeedTuningMode.BOOST -> {
                val share = effectiveSharePercent
                if (share != null) "約${share}%の割合で表示" else "多めに表示"
            }
            FeedTuningMode.SUPPRESS -> "少なめに表示"
            FeedTuningMode.ONLY -> "だけ表示"
            FeedTuningMode.EXCLUDE -> "表示しない"
        }
        val cap = maxPerAuthor?.let { "（1人最大${it}件）" } ?: ""
        return "$target を$action$cap"
    }
}

/** The active prompt tuning: rules plus where they came from. */
@Serializable
data class FeedTuningState(
    val summaryJa: String = "",
    val sourcePrompt: String = "",
    val rules: List<FeedTuningRule> = emptyList(),
    val updatedAtMs: Long = 0L,
    /** 0 = no expiry. */
    val expiresAtMs: Long = 0L,
) {
    fun isActive(nowMs: Long): Boolean =
        rules.isNotEmpty() && (expiresAtMs == 0L || nowMs < expiresAtMs)

    fun describeJa(nowMs: Long): List<String> = buildList {
        if (summaryJa.isNotBlank()) add(summaryJa)
        rules.forEach { add(it.describeJa()) }
        if (expiresAtMs > 0L) {
            val remainHours = ((expiresAtMs - nowMs).coerceAtLeast(0L) / 3_600_000L)
            add("あと約${remainHours}時間で自動解除")
        } else if (rules.isNotEmpty()) {
            add("期限なし（プロンプトで期間変更・解除できます）")
        }
    }
}

/** Structured reply the tuning model must return. */
@Serializable
data class FeedTuningReply(
    val summaryJa: String = "",
    val rules: List<FeedTuningRule> = emptyList(),
    val durationHours: Int? = null,
    val clearAll: Boolean = false,
)

/**
 * Prompt -> structured tuning -> deterministic ranking adjustment.
 *
 * This is a user operation on the timeline, separate from the settings
 * assistant: the model only interprets the instruction into rules; it
 * never sees posts, settings, or secrets, and applying the rules is
 * pure on-device ranking. Safety-hidden / BLOCKED posts are already
 * excluded by [FeedRankingEngine.rankForHuman] before tuning applies,
 * so tuning can never resurrect them.
 */
object FeedPromptTuning {

    const val MAX_RULES = 8
    const val MAX_KEYWORDS_PER_RULE = 12
    const val HEAD_WINDOW = 50

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encode(state: FeedTuningState): String = json.encodeToString(state)

    fun decode(raw: String?): FeedTuningState? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<FeedTuningState>(raw) }.getOrNull()
    }

    fun systemPrompt(): String = """
        あなたはSNSのおすすめタイムラインの表示調整を解釈する係です。
        ユーザーの指示を、投稿の表示ルールに変換してJSONだけを返してください。説明文は不要です。

        出力JSON:
        {"summaryJa":"調整内容の一言要約","durationHours":null,"clearAll":false,
         "rules":[{"keywords":["コーヒー"],"categories":["食事"],"authorHandles":[],
                   "mode":"BOOST","strength":0.5,"targetSharePercent":10,"everyN":null,
                   "maxPerAuthor":null,"onlyWithImage":false,"minEngagement":null,
                   "recencyHours":null}]}

        mode: BOOST=多めに表示, SUPPRESS=少なめに表示, ONLY=それだけ表示, EXCLUDE=表示しない
        categories は次の固定カテゴリーからだけ選ぶ: ${PostCategories.ALL.joinToString(", ")}
        keywords は投稿本文や話題タグに含まれそうな語を具体的に複数入れる（類義語・関連語も）。
        頻度の目安: 「たまに/たまーに」=targetSharePercent 5〜10、「少し多め」=20〜30、
        「半分くらい」=50、「ほとんど/大半」=70〜90、「N件に1件」=everyNにN。
        「だけ/のみ」=ONLY、「見せない/消して/除外」=EXCLUDE、「減らして/少なめ」=SUPPRESS。
        期間:「今日だけ」=24、「3日間」=72、「1週間」=168、「1か月」=720のように durationHours へ時間数で入れる。
        期間の指定がなければ null（期限なしで永久に有効）。「ずっと/永久に/期限なし」も null。
        現在の調整の期間だけを変える指示でも全ルールを返し、durationHours を新しい期間にする（永久化は null）。
        「リセット/元に戻して/解除/やめて」は clearAll=true、rulesは空。
        strength は 0.0〜1.0。曖昧な指示でも最も自然な解釈でルール化し、質問で返さない。
        ルールは最大${MAX_RULES}件。設定変更や投稿生成はしない。表示調整だけ。
    """.trimIndent()

    fun userPrompt(
        instruction: String,
        current: FeedTuningState?,
        nowMs: Long = System.currentTimeMillis(),
    ): String = buildString {
        if (current != null && current.rules.isNotEmpty()) {
            appendLine("現在の調整: ${current.summaryJa}")
            current.rules.forEach { appendLine("- ${it.describeJa()}") }
            if (current.expiresAtMs > 0L) {
                val remainHours = ((current.expiresAtMs - nowMs).coerceAtLeast(0L) / 3_600_000L)
                appendLine("現在の期間: あと約${remainHours}時間で自動解除")
            } else {
                appendLine("現在の期間: 期限なし")
            }
            appendLine("新しい指示は現在の調整への追加・変更として解釈し、結果の全ルールを返してください。")
            appendLine()
        }
        append("指示: ")
        append(instruction.take(1000))
    }

    /** Parses and clamps a model reply; null when nothing usable came back. */
    fun parseReply(text: String, sourcePrompt: String, nowMs: Long): FeedTuningState? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val reply = runCatching {
            json.decodeFromString<FeedTuningReply>(text.substring(start, end + 1))
        }.getOrNull() ?: return null
        if (reply.clearAll) {
            return FeedTuningState(
                summaryJa = "調整を解除しました",
                sourcePrompt = sourcePrompt,
                rules = emptyList(),
                updatedAtMs = nowMs,
            )
        }
        val rules = reply.rules.take(MAX_RULES).mapNotNull { sanitize(it) }
        if (rules.isEmpty()) return null
        val duration = reply.durationHours?.coerceIn(1, 24 * 30)
        return FeedTuningState(
            summaryJa = reply.summaryJa.take(120),
            sourcePrompt = sourcePrompt.take(1000),
            rules = rules,
            updatedAtMs = nowMs,
            expiresAtMs = duration?.let { nowMs + it * 3_600_000L } ?: 0L,
        )
    }

    private fun sanitize(rule: FeedTuningRule): FeedTuningRule? {
        val keywords = rule.keywords.map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 40 }
            .distinct().take(MAX_KEYWORDS_PER_RULE)
        val categories = rule.categories.filter { PostCategories.isValid(it) }.distinct()
        val handles = rule.authorHandles.map { it.trim().removePrefix("@") }
            .filter { it.isNotEmpty() && it.length <= 40 }.distinct().take(12)
        if (keywords.isEmpty() && categories.isEmpty() && handles.isEmpty() &&
            !rule.onlyWithImage && rule.minEngagement == null && rule.recencyHours == null
        ) {
            return null
        }
        return rule.copy(
            keywords = keywords,
            categories = categories,
            authorHandles = handles,
            strength = rule.strength.coerceIn(0.0, 1.0),
            targetSharePercent = rule.targetSharePercent?.coerceIn(1, 100),
            everyN = rule.everyN?.coerceIn(1, 100),
            maxPerAuthor = rule.maxPerAuthor?.coerceIn(1, 20),
            minEngagement = rule.minEngagement?.coerceIn(0, 10000),
            recencyHours = rule.recencyHours?.coerceIn(1, 24 * 30),
        )
    }

    /**
     * Applies the tuning to an already-ranked For You list: ONLY/EXCLUDE
     * filter, BOOST/SUPPRESS shift scores, then target-share rules
     * interleave matching posts into the head at roughly the requested
     * frequency, and per-author caps thin out repeats.
     */
    fun apply(ranked: List<ScoredPost>, state: FeedTuningState?, nowMs: Long): List<ScoredPost> {
        if (state == null || !state.isActive(nowMs) || ranked.isEmpty()) return ranked
        var result = ranked
        for (rule in state.rules) {
            result = when (rule.mode) {
                FeedTuningMode.ONLY -> result.filter { matches(rule, it, nowMs) }
                FeedTuningMode.EXCLUDE -> result.filterNot { matches(rule, it, nowMs) }
                FeedTuningMode.BOOST, FeedTuningMode.SUPPRESS -> {
                    val delta = (0.6 + 2.4 * rule.strength) *
                        if (rule.mode == FeedTuningMode.BOOST) 1.0 else -1.0
                    result.map { scored ->
                        if (matches(rule, scored, nowMs)) {
                            scored.copy(score = scored.score + delta)
                        } else {
                            scored
                        }
                    }.sortedByDescending { it.score }
                }
            }
            rule.maxPerAuthor?.let { cap ->
                val counts = mutableMapOf<String, Int>()
                result = result.filter { scored ->
                    if (!matches(rule, scored, nowMs)) return@filter true
                    val count = counts.getOrDefault(scored.post.authorId, 0)
                    if (count >= cap) {
                        false
                    } else {
                        counts[scored.post.authorId] = count + 1
                        true
                    }
                }
            }
        }
        for (rule in state.rules) {
            val share = rule.effectiveSharePercent ?: continue
            if (rule.mode != FeedTuningMode.BOOST) continue
            result = interleaveShare(result, rule, share, nowMs)
        }
        return result
    }

    private fun matches(rule: FeedTuningRule, scored: ScoredPost, nowMs: Long): Boolean =
        rule.matches(scored.post, scored.analysis, scored.author, scored.matchedTopics, nowMs)

    /**
     * Reorders the head so matching posts occupy roughly [sharePercent]
     * of the first [HEAD_WINDOW] slots, evenly spaced. Matching posts
     * beyond the head are pulled up; surplus matching posts sink below
     * the head instead of flooding it.
     */
    private fun interleaveShare(
        ranked: List<ScoredPost>,
        rule: FeedTuningRule,
        sharePercent: Int,
        nowMs: Long,
    ): List<ScoredPost> {
        val matching = ranked.filter { matches(rule, it, nowMs) }
        val others = ranked.filterNot { matches(rule, it, nowMs) }
        if (matching.isEmpty() || others.isEmpty()) return ranked
        val headSize = minOf(HEAD_WINDOW, ranked.size)
        val desiredInHead = (headSize * sharePercent / 100.0).toInt()
            .coerceIn(0, minOf(headSize, matching.size))
        val result = mutableListOf<ScoredPost>()
        val matchQueue = ArrayDeque(matching)
        val otherQueue = ArrayDeque(others)
        var placedMatching = 0
        while (result.size < headSize) {
            val slot = result.size + 1
            val shouldPlaceMatching = placedMatching < desiredInHead &&
                matchQueue.isNotEmpty() &&
                (otherQueue.isEmpty() ||
                    placedMatching + 1 <= slot * sharePercent / 100.0 ||
                    headSize - result.size <= desiredInHead - placedMatching)
            if (shouldPlaceMatching) {
                result.add(matchQueue.removeFirst())
                placedMatching++
            } else if (otherQueue.isNotEmpty()) {
                result.add(otherQueue.removeFirst())
            } else {
                break
            }
        }
        result.addAll(otherQueue)
        result.addAll(matchQueue)
        return result
    }

    /**
     * How many matching posts are missing for the tuning to feel real.
     * Used by the optional backfill generation: when an ONLY / high-share
     * rule matches almost nothing, fresh posts on that topic are
     * generated (backdated) so the timeline is not empty.
     */
    fun shortage(
        posts: List<PostEntity>,
        analysesByPostId: Map<String, PostAnalysisEntity>,
        accountsById: Map<String, AccountEntity>,
        topicsOf: (PostEntity) -> List<String>,
        state: FeedTuningState?,
        nowMs: Long,
    ): List<FeedTuningRule> {
        if (state == null || !state.isActive(nowMs)) return emptyList()
        val visible = posts.filter { !it.isHiddenBySafety && it.replyToPostId == null }
        return state.rules.filter { rule ->
            val share = rule.effectiveSharePercent
            val wantsMany = rule.mode == FeedTuningMode.ONLY ||
                (rule.mode == FeedTuningMode.BOOST && (share ?: 0) >= 20)
            if (!wantsMany) return@filter false
            val matched = visible.count { post ->
                val author = accountsById[post.authorId] ?: return@count false
                rule.matches(post, analysesByPostId[post.id], author, topicsOf(post), nowMs)
            }
            val desired = when {
                rule.mode == FeedTuningMode.ONLY -> 8
                share != null -> (HEAD_WINDOW * share / 100).coerceAtLeast(3)
                else -> 3
            }
            matched < desired
        }
    }

    /** Topic hint handed to backfill generation for one rule. */
    fun backfillTopicHint(rule: FeedTuningRule): String = buildList {
        addAll(rule.keywords)
        addAll(rule.categories)
    }.joinToString("・").ifBlank { "日常" }
}
