package com.solis.sns.domain.simulation

import kotlin.math.abs
import kotlin.random.Random

enum class PostType(val labelJa: String, val guidanceJa: String) {
    MONOLOGUE("独り言", "誰に向けたでもない、その場の独り言。結論や教訓は付けない"),
    GRUMBLE("愚痴", "小さな不満や疲れをそのまま吐く。解決策や前向きなまとめは不要"),
    TSUKKOMI("ツッコミ", "何かへの短いツッコミ一言。説明しすぎない"),
    QUESTION("質問", "素朴な疑問を投げかける。答えを自分で解説しない"),
    PROVOKE("煽り気味の一言", "少し挑発的な一言。ただし特定個人への攻撃にはしない"),
    REACTION("リアクション", "出来事への素直な反応。感想だけで終わってよい"),
    SMALL_TALK("日常報告", "今していること・食べたもの・天気など具体的な日常の一場面"),
    JOKE("ボケ・ネタ", "軽いボケや言葉遊び。オチの解説はしない"),
    ADULT("成人話題", "成人同士の架空の成人話題・下ネタ。実在人物や未成年には触れない"),
}

enum class SpeechRegister(val labelJa: String, val guidanceJa: String) {
    CASUAL("常体（タメ口）", "敬語は使わず常体で。SNSの素の文体"),
    MIXED("常体ベースでたまに丁寧", "基本は常体、語尾だけ少し柔らかく"),
    POLITE("丁寧語", "この住民は丁寧語が癖。ただし堅いビジネス敬語にはしない"),
}

data class PostStylePlan(
    val type: PostType,
    val register: SpeechRegister,
    val minChars: Int,
    val maxChars: Int,
    val allowHashtag: Boolean,
    val voiceGuidanceJa: String,
) {
    fun promptFragment(): String = buildString {
        appendLine("今回の投稿タイプ: ${type.labelJa}（${type.guidanceJa}）")
        appendLine("口調: ${register.labelJa}（${register.guidanceJa}）")
        appendLine("長さ: ${minChars}〜${maxChars}文字程度。短くてよい。長文の議論・説教・まとめ・教訓で締めない。")
        appendLine("この住民固有の癖: $voiceGuidanceJa")
        if (allowHashtag) {
            appendLine("ハッシュタグは付けても1個まで。無理に付けない。")
        } else {
            appendLine("ハッシュタグは付けない。")
        }
        appendLine("「みなさん」「〜しましょう」「大切です」のような説教・呼びかけ・総括は禁止。AIやモデルであることへの言及、謝罪文、対応できない旨の文は絶対に出力しない。")
    }
}

/**
 * Plans per-post style so residents do not collapse into one polite,
 * long-form, hashtag-heavy template. Casual register is the default;
 * polite speech is a per-persona minority trait. Voice quirks are derived
 * deterministically from the account id, so two residents of the same
 * archetype still sound different, and one resident stays consistent.
 */
object PostStylePlanner {

    // Weighted post-type distribution (percent).
    private val typeWeights: List<Pair<PostType, Int>> = listOf(
        PostType.MONOLOGUE to 24,
        PostType.SMALL_TALK to 20,
        PostType.GRUMBLE to 14,
        PostType.REACTION to 14,
        PostType.TSUKKOMI to 10,
        PostType.QUESTION to 8,
        PostType.JOKE to 6,
        PostType.PROVOKE to 4,
    )

    private val endings = listOf(
        "語尾は「〜だわ」「〜なんだよな」系を好む",
        "語尾は短く切る（体言止め多め）",
        "語尾に「…」をたまに付ける",
        "語尾は「〜じゃん」「〜でしょ」系を好む",
        "句読点少なめで一息に書く",
        "改行を入れて二行に分けることが多い",
        "語尾は「〜かも」「〜気がする」系でぼかす",
        "感嘆符をたまに使うが絵文字はほぼ使わない",
    )
    private val emojiHabits = listOf(
        "絵文字は使わない",
        "絵文字は稀に1個だけ",
        "顔文字をたまに使う",
        "絵文字は使わず「笑」「w」をたまに使う",
    )
    private val firstPersons = listOf("一人称は「俺」", "一人称は「私」", "一人称は「僕」", "一人称はほぼ省略する", "一人称は「うち」")

    fun voiceGuidanceFor(accountId: String): String {
        val h = abs(accountId.hashCode())
        return listOf(
            endings[h % endings.size],
            emojiHabits[(h / 7) % emojiHabits.size],
            firstPersons[(h / 49) % firstPersons.size],
        ).joinToString("。") + "。定型の決め台詞や毎回同じ言い回しは使わない"
    }

    /** Polite register is a minority, fixed per persona (about 15%). */
    fun registerFor(accountId: String, archetypeCategory: String): SpeechRegister {
        if (archetypeCategory.startsWith("SPICE_")) return SpeechRegister.CASUAL
        return when (abs(accountId.hashCode()) % 20) {
            0, 1, 2 -> SpeechRegister.POLITE
            3, 4, 5 -> SpeechRegister.MIXED
            else -> SpeechRegister.CASUAL
        }
    }

    fun plan(
        accountId: String,
        archetypeCategory: String,
        isReply: Boolean,
        random: Random,
        aggressionPercent: Int = 30,
        aggressionCap: Double = 0.5,
        adultTopic: Boolean = false,
    ): PostStylePlan {
        val type = if (adultTopic) PostType.ADULT else pickType(random, aggressionPercent, aggressionCap)
        // Length distribution: mostly short, occasionally medium, rarely long.
        val (minChars, maxChars) = when (random.nextInt(100)) {
            in 0..44 -> 8 to 45
            in 45..79 -> 30 to 90
            in 80..94 -> 70 to 140
            else -> 120 to 200
        }
        // Hashtags are rare and persona-dependent (about 1 in 12 residents, 15% of their posts).
        val hashtagPersona = abs(accountId.hashCode()) % 12 == 0
        val allowHashtag = hashtagPersona && random.nextInt(100) < 15
        return PostStylePlan(
            type = if (isReply && type == PostType.SMALL_TALK) PostType.REACTION else type,
            register = registerFor(accountId, archetypeCategory),
            minChars = minChars,
            maxChars = if (isReply) minOf(maxChars, 140) else maxChars,
            allowHashtag = allowHashtag,
            voiceGuidanceJa = voiceGuidanceFor(accountId),
        )
    }

    private fun pickType(random: Random, aggressionPercent: Int = 30, aggressionCap: Double = 0.5): PostType {
        return pickWeighted(random, aggressionPercent, aggressionCap)
    }

    private fun pickWeighted(random: Random, aggressionPercent: Int, aggressionCap: Double): PostType {
        // Aggression slider x resident cap boosts provoke/tsukkomi/grumble.
        val boost = (aggressionPercent.coerceIn(0, 100) / 100.0) * aggressionCap.coerceIn(0.0, 1.0)
        val weights = typeWeights.map { (type, w) ->
            val factor = when (type) {
                PostType.PROVOKE -> 1.0 + 4.0 * boost
                PostType.TSUKKOMI -> 1.0 + 2.0 * boost
                PostType.GRUMBLE -> 1.0 + 1.5 * boost
                else -> 1.0
            }
            type to (w * factor).toInt().coerceAtLeast(1)
        }
        var roll = random.nextInt(weights.sumOf { it.second })
        for ((type, weight) in weights) {
            if (roll < weight) return type
            roll -= weight
        }
        return PostType.MONOLOGUE
    }
}
