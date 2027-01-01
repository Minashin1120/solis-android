package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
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
    /** 0 = no expiry; each accumulated rule keeps its own duration. */
    val expiresAtMs: Long = 0L,
) {
    fun isActive(nowMs: Long): Boolean = expiresAtMs == 0L || nowMs < expiresAtMs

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
            val engagement = post.likeCount + post.replyCount + post.repostCount + post.quoteCount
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

    fun describeJa(nowMs: Long = System.currentTimeMillis()): String {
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
        val expiry = if (expiresAtMs == 0L) {
            "（期限なし）"
        } else {
            val remainingMs = expiresAtMs - nowMs
            when {
                remainingMs <= 0 -> "（期限切れ）"
                remainingMs < 3_600_000L ->
                    "（期限付き: あと約${(remainingMs / 60_000L).coerceAtLeast(1)}分）"
                remainingMs < 86_400_000L ->
                    "（期限付き: あと約${remainingMs / 3_600_000L}時間）"
                else -> "（期限付き: あと約${remainingMs / 86_400_000L}日）"
            }
        }
        return "$target を$action$cap$expiry"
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
    /** Rules still in effect; accumulated rules expire individually. */
    fun activeRules(nowMs: Long): List<FeedTuningRule> = rules.filter { it.isActive(nowMs) }

    fun isActive(nowMs: Long): Boolean = activeRules(nowMs).isNotEmpty()

    /**
     * Confirmation text: only what the owner just entered. Accumulated
     * rules stay in effect behind the scenes and are not listed.
     */
    fun describeJa(nowMs: Long): List<String> =
        listOf(summaryJa.ifBlank { sourcePrompt }).filter { it.isNotBlank() }
}

/** Structured reply the tuning model must return. */
@Serializable
data class FeedTuningReply(
    val summaryJa: String = "",
    val rules: List<FeedTuningRule> = emptyList(),
    val durationHours: Int? = null,
    val clearAll: Boolean = false,
    /** Indexes (as listed in the prompt) of existing rules to remove. */
    val removeRuleIndexes: List<Int> = emptyList(),
    /** Answer to a question about the owner's own interest state. */
    val answerJa: String = "",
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
    const val MAX_TOTAL_RULES = 24
    const val MAX_KEYWORDS_PER_RULE = 12
    const val HEAD_WINDOW = 50

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encode(state: FeedTuningState): String = json.encodeToString(state)

    /**
     * Guidance steering future resident generation toward boosted topics
     * (probabilistically, share-aware) and away from suppressed ones.
     * Resident browsing interests stay persona-based; only generation
     * is steered.
     */
    fun generationGuidance(
        state: FeedTuningState?,
        nowMs: Long,
        roll: Double,
    ): String? {
        val rules = state?.activeRules(nowMs).orEmpty()
        if (rules.isEmpty()) return null
        val lines = mutableListOf<String>()
        val boost = rules.filter {
            it.mode == FeedTuningMode.BOOST || it.mode == FeedTuningMode.ONLY
        }
        val suppress = rules.filter {
            it.mode == FeedTuningMode.SUPPRESS || it.mode == FeedTuningMode.EXCLUDE
        }
        for (rule in boost) {
            val topics = (rule.keywords + rule.categories).distinct()
            if (topics.isEmpty()) continue
            val probability = rule.effectiveSharePercent?.div(100.0)
                ?: (0.25 + 0.55 * rule.strength).coerceIn(0.0, 0.9)
            if (roll < probability) {
                lines += "今回は「${topics.joinToString("・")}」に自然に触れる投稿にしてください。あなたの言葉で。"
            }
        }
        for (rule in suppress) {
            val topics = (rule.keywords + rule.categories).distinct()
            if (topics.isEmpty()) continue
            lines += "「${topics.joinToString("・")}」の話題は避けてください。"
        }
        return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    /**
     * Explicit tuning lives inside the interest profile itself: one
     * reserved row in the topic-affinity table carries the accumulated
     * rules, and applying a rule also writes explicit evidence into the
     * keyword/category/author affinity rows it targets. There is no
     * separate tuning store anymore (the old settings JSON is only read
     * as a legacy fallback until the next adjustment migrates it).
     */
    const val EXPLICIT_PROFILE_KEY = "__explicit_tuning__"

    fun stateFromProfile(rows: List<UserTopicAffinityEntity>): FeedTuningState? =
        rows.firstOrNull { it.topic == EXPLICIT_PROFILE_KEY }
            ?.let { decode(it.eventCountsJson) }

    fun explicitProfileRow(state: FeedTuningState, nowMs: Long): UserTopicAffinityEntity =
        UserTopicAffinityEntity(
            topic = EXPLICIT_PROFILE_KEY,
            score = 0.0,
            interactionCount = state.rules.size,
            updatedAt = nowMs,
            eventCountsJson = encode(state),
        )

    fun decode(raw: String?): FeedTuningState? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<FeedTuningState>(raw) }.getOrNull()
    }

    fun systemPrompt(): String = """
        あなたはSNSのおすすめタイムラインの表示調整を解釈する係です。
        ユーザーの指示は既存の調整への追加・変更、または自分の興味・調整・重みの現状についての質問です。
        調整の指示は新しい表示ルールに変換してください。
        自分の興味・調整・重みの現状についての質問には、渡された現状データだけをもとに answerJa で答え、rulesは空にしてください。
        疑問形（「〜は？」「〜されてますか」「どうなってる」「今はないの？」「期限付きのものは」など、現状を尋ねる文）は必ず質問として扱い、調整ルールを作らないでください。期間の語（「1時間だけ」など）が含まれていても、疑問形なら質問です。既存ルールの期限は一覧の括弧内に書かれているので、それをもとに答えてください。
        アルゴリズム全体の仕組み・設計・数式についての質問には答えず、answerJaで「自分の興味や調整の現状なら答えられます」と短く案内してください。
        既存ルールはそのまま残ります（あなたが再出力する必要はありません）。
        既存ルールの取り消しを求められた場合だけ、その番号を removeRuleIndexes に入れてください。
        JSONだけを返してください。説明文は不要です。

        出力JSON:
        {"summaryJa":"調整内容の一言要約","durationHours":null,"clearAll":false,"removeRuleIndexes":[],"answerJa":"",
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
        期間:「1時間だけ」=1、「今日だけ」=24、「3日間」=72、「1週間」=168、「1か月」=720のように durationHours へ時間数で入れる。
        期間の指定がなければ null（期限なしで永久に有効）。「ずっと/永久に/期限なし」も null。
        「リセット/元に戻して/全部解除」は clearAll=true、rulesは空。
        特定の話題の調整だけやめる場合は、その既存ルールの番号を removeRuleIndexes に入れる。
        strength は 0.0〜1.0。曖昧な指示でも最も自然な解釈でルール化し、質問で返さない。
        ルールは最大${MAX_RULES}件。設定変更や投稿生成はしない。表示調整だけ。
    """.trimIndent()

    fun userPrompt(
        instruction: String,
        current: FeedTuningState?,
        nowMs: Long = System.currentTimeMillis(),
        personalContext: String = "",
    ): String {
        val existing = current?.activeRules(nowMs).orEmpty()
        val existingText = if (existing.isEmpty()) {
            "既存ルール: なし"
        } else {
            "既存ルール:\n" + existing.mapIndexed { i, rule -> "$i: ${rule.describeJa(nowMs)}" }
                .joinToString("\n")
        }
        val contextText = if (personalContext.isBlank()) "" else "\n現状データ:\n$personalContext"
        return "$existingText$contextText\n指示・質問: " + instruction.take(1000)
    }

    /** Extracts an answerJa reply (question about own state), if present. */
    fun parseAnswer(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val reply = runCatching {
            json.decodeFromString<FeedTuningReply>(text.substring(start, end + 1))
        }.getOrNull() ?: return null
        if (reply.rules.isNotEmpty() || reply.clearAll) return null
        return reply.answerJa.trim().takeIf { it.isNotEmpty() }?.take(2000)
    }

    /** Parses and clamps a model reply; null when nothing usable came back. */
    fun parseReply(
        text: String,
        sourcePrompt: String,
        nowMs: Long,
        current: FeedTuningState? = null,
    ): FeedTuningState? {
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
        val duration = reply.durationHours?.coerceIn(1, 24 * 30)
        val newRules = reply.rules.take(MAX_RULES).mapNotNull { sanitize(it) }
            .map { it.copy(expiresAtMs = duration?.let { d -> nowMs + d * 3_600_000L } ?: 0L) }
        if (newRules.isEmpty() && reply.removeRuleIndexes.isEmpty()) return null
        // Accumulate: existing rules stay unless explicitly removed or
        // replaced by a new rule with the same selector.
        val existing = current?.activeRules(nowMs).orEmpty()
            .filterIndexed { index, _ -> index !in reply.removeRuleIndexes }
        fun selectorKey(rule: FeedTuningRule): String =
            (rule.keywords.map { it.lowercase() }.sorted() +
                rule.categories.sorted() +
                rule.authorHandles.map { it.lowercase() }.sorted()).joinToString("|")
        val newKeys = newRules.map { selectorKey(it) }.toSet()
        val merged = (existing.filter { selectorKey(it) !in newKeys } + newRules)
            .takeLast(MAX_TOTAL_RULES)
        if (merged.isEmpty()) {
            return FeedTuningState(
                summaryJa = "調整を解除しました",
                sourcePrompt = sourcePrompt,
                rules = emptyList(),
                updatedAtMs = nowMs,
            )
        }
        if (newRules.isEmpty() && reply.removeRuleIndexes.isEmpty()) return null
        return FeedTuningState(
            summaryJa = reply.summaryJa.take(120),
            sourcePrompt = sourcePrompt.take(1000),
            rules = merged,
            updatedAtMs = nowMs,
            expiresAtMs = merged.map { it.expiresAtMs }.filter { it > 0 }.maxOrNull() ?: 0L,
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
        for (rule in state.activeRules(nowMs)) {
            result = when (rule.mode) {
                FeedTuningMode.ONLY -> result.filter { matches(rule, it, nowMs) }
                FeedTuningMode.EXCLUDE -> result.filterNot { matches(rule, it, nowMs) }
                FeedTuningMode.BOOST, FeedTuningMode.SUPPRESS -> {
                    val delta = (1.5 + 4.5 * rule.strength) *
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
        for (rule in state.activeRules(nowMs)) {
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
        return state.activeRules(nowMs).filter { rule ->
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
