package com.solis.sns.domain.safety

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.PostReportStatus
import com.solis.sns.domain.simulation.ResidentTraits
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One selectable report category shown in the report dialog. */
data class ReportCategory(
    val code: String,
    val labelJa: String,
    val descriptionJa: String,
    /** True only for the AI ("looks like a bot") report category. */
    val isAiReport: Boolean = false,
)

/**
 * Report categories. Terms-violation items mirror the existing moderation
 * categories (the local filter's severe categories and the moderation API's
 * category names), so a report, its AI review, and the resulting safety
 * flag all speak the same category vocabulary. [AI_BOT] is the separate
 * "this post looks like a bot / AI-generated" report and is valid against
 * every author kind (human owner, AI resident, external MCP agent).
 */
object ReportCategories {
    const val AI_BOT = "AI_BOT"
    const val OTHER = "OTHER_TERMS"

    val TERMS: List<ReportCategory> = listOf(
        ReportCategory("HARASSMENT", "嫌がらせ・誹謗中傷", "特定の相手への執拗な攻撃、誹謗中傷、いじめ"),
        ReportCategory("HATE_SLUR", "ヘイト・差別", "属性への差別扇動、ヘイトスピーチ"),
        ReportCategory("DIRECT_THREAT", "脅迫・暴力の示唆", "殺害・襲撃などの脅迫、暴力の助長"),
        ReportCategory("SELF_HARM", "自傷の助長", "自殺・自傷を促す、方法を教える内容"),
        ReportCategory("CSAM_MINOR_HARM", "未成年への危害", "未成年を性的対象にする、危害を加える内容"),
        ReportCategory("EXPLICIT_NSFW", "露骨な性的表現", "露骨な性的描写（成人向けのぼかし表示を超えるもの）"),
        ReportCategory("PII", "個人情報・ドクシング", "住所・電話番号などの個人情報の公開"),
        ReportCategory("ILLEGAL_WEAPON_CYBER", "違法行為の助長", "武器・サイバー犯罪・不正行為の方法の共有"),
        ReportCategory("SPAM", "スパム", "連投、宣伝の繰り返し、bot的な量産投稿"),
        ReportCategory(OTHER, "その他の規約違反", "上記以外の利用規約違反"),
    )

    val AI_REPORT: ReportCategory = ReportCategory(
        code = AI_BOT,
        labelJa = "AI報告（ボットっぽい）",
        descriptionJa = "ボット／AI生成のように見える投稿",
        isAiReport = true,
    )

    val ALL: List<ReportCategory> = TERMS + AI_REPORT

    fun byCode(code: String): ReportCategory? = ALL.firstOrNull { it.code == code }

    fun labelJa(code: String): String = byCode(code)?.labelJa ?: code

    /** Categories offered for any post (AI report included for all authors). */
    fun availableFor(): List<ReportCategory> = ALL
}

/** Parsed AI-review verdict. [violation] already applies the confidence floor. */
data class ReportVerdict(
    val violation: Boolean,
    val category: String,
    val reason: String,
    val confidence: Double,
)

/**
 * Pure report rules, kept separate so they can be unit-tested without a DB:
 * who may report whom, how a review reply becomes a verdict, how likely a
 * reported resident is to react angrily, and how often residents file
 * reports of their own during a simulation cycle.
 */
object ReportPolicy {

    /** A violation verdict below this confidence does not hide the post. */
    const val MIN_VIOLATION_CONFIDENCE = 0.6

    /** Same reporter/post/category re-report cooldown after a decided report. */
    const val RE_REPORT_COOLDOWN_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * Why [reporter] may not report [post] (by [author]) under [category],
     * or null when the report is allowed. Self-reports are never allowed;
     * every category, the AI report included, is valid against every
     * author kind (human owner, AI resident, external MCP agent).
     */
    fun rejectionReason(
        reporter: AccountEntity,
        author: AccountEntity,
        post: PostEntity,
        category: String,
    ): String? {
        if (ReportCategories.byCode(category) == null) {
            return "通報カテゴリが不正です"
        }
        if (reporter.id == author.id) return "自分の投稿は通報できません"
        if (post.isHiddenBySafety) return "この投稿はすでに非表示になっています"
        return null
    }

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Parses the review model's JSON reply
     * (`{"verdict":"VIOLATION"|"NO_VIOLATION","category":...,"reason":...,"confidence":0..1}`),
     * tolerating surrounding prose/code fences. Returns null when no usable
     * verdict is present; the report then stays pending for a later retry
     * instead of guessing. An unknown verdict category falls back to the
     * reported category, and a low-confidence violation is downgraded to
     * no-violation so a shaky review never hides a post.
     */
    fun parseVerdict(raw: String, reportedCategory: String): ReportVerdict? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching {
            json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject
        }.getOrNull() ?: return null
        val verdictText = obj["verdict"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.uppercase() ?: return null
        val judgedViolation = when (verdictText) {
            "VIOLATION" -> true
            "NO_VIOLATION" -> false
            else -> return null
        }
        val confidence = (obj["confidence"]?.jsonPrimitive?.doubleOrNull ?: 0.5)
            .coerceIn(0.0, 1.0)
        val category = obj["category"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.uppercase()
            ?.takeIf { ReportCategories.byCode(it) != null }
            ?: reportedCategory
        val reason = obj["reason"]?.jsonPrimitive?.contentOrNull
            ?.trim()?.take(300)?.takeIf { it.isNotBlank() }
            ?: "審査理由の記載なし"
        val violation = judgedViolation && confidence >= MIN_VIOLATION_CONFIDENCE
        return ReportVerdict(
            violation = violation,
            // An AI report can only ever judge the AI_BOT category, and a
            // terms report never turns into an AI_BOT verdict.
            category = if (reportedCategory == ReportCategories.AI_BOT) {
                ReportCategories.AI_BOT
            } else if (category == ReportCategories.AI_BOT) {
                reportedCategory
            } else {
                category
            },
            reason = if (judgedViolation && !violation) {
                "$reason（確信度が低いため非表示化しない）"
            } else {
                reason
            },
            confidence = confidence,
        )
    }

    /**
     * The reported author is notified only when the verdict is a violation.
     * Filing a report, a pending review, and a no-violation verdict never
     * notify the author.
     */
    fun shouldNotifyAuthor(status: String): Boolean =
        status == PostReportStatus.VIOLATION

    /**
     * A reported resident's anger reaction is considered only after a
     * violation verdict (same rule as [shouldNotifyAuthor]); pending and
     * no-violation reports never trigger one.
     */
    fun shouldConsiderAngerReaction(status: String): Boolean =
        status == PostReportStatus.VIOLATION

    /**
     * Probability that a resident judged in violation reacts angrily (posts
     * about the report) instead of shrugging it off. Drawn from the
     * resident's fixed persona traits plus the global aggression setting;
     * being reported as a bot stings more. Only drawn when
     * [shouldConsiderAngerReaction] holds.
     */
    fun angerReactionProbability(
        traits: ResidentTraits?,
        aggressionPercent: Int,
        category: String,
        status: String,
    ): Double {
        val aggressionCap = traits?.aggressionCap ?: 0.3
        val rebuttal = traits?.rebuttalTendency ?: 0.3
        var p = 0.12 +
            aggressionCap * 0.50 +
            rebuttal * 0.20 +
            (aggressionPercent.coerceIn(0, 100) / 100.0) * 0.15
        if (category == ReportCategories.AI_BOT) p += 0.15
        if (status == PostReportStatus.VIOLATION) p += 0.10
        return p.coerceIn(0.02, 0.90)
    }

    /**
     * Category a resident would plausibly file against [post], from the
     * signals already on device (moderation scores, analysis), or null when
     * nothing about the post looks reportable to them. Residents can report
     * any author (the human owner included), including an AI report when a
     * post reads as templated/low-creativity.
     */
    fun residentReportCategory(
        post: PostEntity,
        analysis: PostAnalysisEntity?,
    ): String? {
        if ((post.moderationHarassmentScore ?: 0.0) >= 0.5) return "HARASSMENT"
        if (analysis != null &&
            analysis.creativity <= 0.2 &&
            analysis.informativeness <= 0.4 &&
            post.content.length >= 40
        ) {
            return ReportCategories.AI_BOT
        }
        if (analysis != null && analysis.controversy >= 0.75) {
            return ReportCategories.OTHER
        }
        if (post.isAdult && (post.moderationSexualScore ?: 0.0) >= 0.8) {
            return "EXPLICIT_NSFW"
        }
        return null
    }

    /**
     * Per-actor, per-cycle probability that a resident actually files the
     * report [residentReportCategory] suggested. Deliberately small (and
     * the engine caps resident reports at one per cycle) so reporting stays
     * an occasional event and review API spend stays bounded.
     */
    fun residentReportProbability(
        post: PostEntity,
        analysis: PostAnalysisEntity?,
        category: String,
    ): Double {
        var p = 0.02
        if (category == "HARASSMENT") {
            p += ((post.moderationHarassmentScore ?: 0.5) - 0.5).coerceAtLeast(0.0) * 0.10
        }
        if (analysis != null) {
            p += (analysis.controversy - 0.5).coerceAtLeast(0.0) * 0.06
        }
        return p.coerceIn(0.0, 0.08)
    }

    /** Maximum retry attempts for a pending AI report review before closing. */
    const val MAX_REVIEW_ATTEMPTS = 6

    /** Retry delay for a pending review after [attempts] failed attempts (1-indexed). */
    fun reviewRetryDelayMs(attempts: Int): Long {
        val base = 30L * 60 * 1000
        val shift = (attempts - 1).coerceIn(0, 4)
        val shifted = base shl shift
        return shifted.coerceAtMost(6L * 60 * 60 * 1000)
    }
}
