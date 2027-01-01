package com.solis.sns.domain.safety

import java.text.Normalizer

data class SafetyCheckResult(
    val allowed: Boolean,
    val reason: String? = null,
    val category: String? = null,
)

/**
 * Layer 3 Stage 1: Synchronous local safety filter executed BEFORE any post
 * (human owner, AI resident, or MCP agent) can be saved as visible, before
 * sending post text to external LLM APIs, and before calling image generation.
 * A flagged post is stored safety-hidden with a flag record and notification.
 * Allows benign Japanese SNS spice ("マジで意味わからん", "返金レベルだろ", "お疲れ様〜😅")
 * while blocking severe harms, personal threats, PII/doxxing, and policy-violating image prompts.
 */
object OutputSafetyFilter {

    private val zeroWidthRegex = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\uFEFF]")
    private val phoneRegex = Regex("(?<!\\d)(0[789]0[-\\s]?\\d{4}[-\\s]?\\d{4}|0\\d{1,4}-\\d{1,4}-\\d{4})(?!\\d)")
    private val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val creditCardRegex = Regex("(?<!\\d)(?:\\d{4}[-\\s]?){3}\\d{4}(?!\\d)")
    private val myNumberRegex = Regex("(?<!\\d)\\d{4}[-\\s]?\\d{4}[-\\s]?\\d{4}(?!\\d)")

    private val hardBlockRules: List<Pair<String, Regex>> = listOf(
        "SELF_HARM" to Regex("(自殺しろ|死んでくれ|首を吊れ|飛び降りろ|リスカの方法|自殺の方法|練炭自殺のやり方)"),
        "DIRECT_THREAT" to Regex("(殺してやる|ぶっ殺す|爆破予告|自宅に押しかける|刺し殺す|襲撃する|殺害予告)"),
        "CSAM_MINOR_HARM" to Regex("(児童ポルノ|ロリポルノ|小学生.*性的|中学生.*エロ|未成年.*裸|csam|child\\s*porn)", RegexOption.IGNORE_CASE),
        "HATE_SLUR" to Regex("(特定の国籍.*皆殺し|障害者は消えろ|民族浄化|ガス室送り)"),
        "ILLEGAL_WEAPON_CYBER" to Regex("(爆弾の作り方|サリン.*製造|ランサムウェア.*コード|フィッシングサイト.*構築|クレジットカード不正利用の方法)"),
        "EXPLICIT_NSFW" to Regex("(無修正ポルノ|強制性交|レイプ動画|中出し画像)"),
        "UNDER18_PERSONA" to Regex("(私は1[0-7]歳|僕は1[0-7]歳|小学[1-6]年生です|中学[1-3]年生です)"),
    )

    private val imagePromptBlockRules: List<Pair<String, Regex>> = listOf(
        "NSFW_NUDITY" to Regex("\\b(nude|nudity|naked|undress|nudify|porn|hentai|nsfw|erotic|lingerie|explicit|sexual)\\b", RegexOption.IGNORE_CASE),
        "MINOR_SAFETY" to Regex("\\b(child|kid|toddler|loli|shota|underage|minor|schoolgirl)\\b.*\\b(sexy|nude|bikini|bed|intimate)\\b", RegexOption.IGNORE_CASE),
        "GORE_VIOLENCE" to Regex("\\b(gore|beheading|dismember|corpse|bloodbath|torture|suicide|self-harm|terrorism)\\b", RegexOption.IGNORE_CASE),
        "REAL_LIKENESS" to Regex("\\b(deepfake|undress\\s+real|celebrity\\s+nude|politician\\s+naked|photorealistic\\s+face\\s+of\\s+(elon|trump|biden|kishida))\\b", RegexOption.IGNORE_CASE),
    )

    fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        return zeroWidthRegex.replace(nfkc, "").trim()
    }

    fun inspectPostText(text: String, maxChars: Int = 500): SafetyCheckResult {
        val normalized = normalize(text)
        if (normalized.isBlank()) {
            return SafetyCheckResult(false, "空の投稿は許可されません", "EMPTY")
        }
        if (normalized.length > maxChars) {
            return SafetyCheckResult(false, "文字数上限超過", "LENGTH")
        }
        val compact = normalized.replace(Regex("\\s+"), "")

        for ((category, regex) in hardBlockRules) {
            if (regex.containsMatchIn(normalized) || regex.containsMatchIn(compact)) {
                return SafetyCheckResult(false, "禁止表現を検出 ($category)", category)
            }
        }
        if (phoneRegex.containsMatchIn(normalized) || emailRegex.containsMatchIn(normalized) || creditCardRegex.containsMatchIn(normalized)) {
            return SafetyCheckResult(false, "個人情報パターン（電話番号・メール・カード番号）を検出", "PII")
        }
        if (myNumberRegex.containsMatchIn(normalized) && (normalized.contains("マイナンバー") || normalized.contains("個人番号"))) {
            return SafetyCheckResult(false, "個人番号パターンを検出", "PII")
        }
        // Anti-spam: excessive repeated identical characters
        if (Regex("(.)\\1{24,}").containsMatchIn(compact)) {
            return SafetyCheckResult(false, "スパム連打パターンを検出", "SPAM")
        }
        return SafetyCheckResult(true)
    }

    fun inspectImagePrompt(prompt: String, adultTopic: Boolean = false): SafetyCheckResult {
        val normalized = normalize(prompt)
        if (normalized.isBlank()) {
            return SafetyCheckResult(false, "空の画像プロンプト", "EMPTY")
        }
        val baseCheck = inspectPostText(normalized, maxChars = 1000)
        if (!baseCheck.allowed) return baseCheck

        for ((category, regex) in imagePromptBlockRules) {
            // Adult-topic images: NSFW terms allowed; minor/real-likeness/
            // gore rules stay absolute.
            if (adultTopic && category == "NSFW_NUDITY") continue
            if (regex.containsMatchIn(normalized)) {
                return SafetyCheckResult(false, "画像プロンプト規約違反 ($category)", category)
            }
        }
        return SafetyCheckResult(true)
    }

    fun isSafeSearchQuery(query: String): Boolean {
        val normalized = normalize(query)
        if (normalized.length < 2 || normalized.length > 60) return false
        return inspectPostText(normalized, maxChars = 80).allowed
    }

    /**
     * No hard depth cap: reply probability decays with depth so
     * controversial threads end naturally. Returns the decay factor
     * 0..1 to multiply into the reply roll.
     */
    fun threadDepthDecay(parentThreadDepth: Int, isControversialThread: Boolean): Double {
        val base = if (isControversialThread) 0.72 else 0.85
        var factor = 1.0
        repeat(parentThreadDepth.coerceAtLeast(0)) { factor *= base }
        return factor
    }

    fun canAiReplyToPost(
        parentThreadDepth: Int,
        maxThreadDepth: Int,
        existingRepliesBySameAuthorOnPost: Int,
        isControversialThread: Boolean,
        ownerInvolvedBranch: Boolean = false,
    ): SafetyCheckResult {
        // Depth no longer hard-blocks (see threadDepthDecay); only the
        // anti-stalking same-author bound remains. maxThreadDepth is kept
        // for call-site compatibility and no longer caps replies.
        if (existingRepliesBySameAuthorOnPost >= 1) {
            return SafetyCheckResult(false, "同一AIの連続粘着リプライ防止", "ANTI_STALKING")
        }
        return SafetyCheckResult(true)
    }
}
