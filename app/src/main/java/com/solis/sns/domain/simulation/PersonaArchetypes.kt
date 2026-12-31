package com.solis.sns.domain.simulation

import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.data.local.prefs.SpiceMode
import com.solis.sns.domain.safety.ProviderSafetyPolicy

data class ArchetypeSpec(
    val id: String,
    val labelJa: String,
    val styleGuidanceJa: String,
    val defaultTopics: List<String>,
)

/**
 * Defines general diverse Japanese SNS archetypes and ToS-compliant "spice" archetypes,
 * plus the population-scaled spice curve with an early floor (10% from the
 * first residents -> 15% -> 20% -> 25% as community grows), so the early
 * timeline is not uniformly bland.
 */
object PersonaArchetypes {

    val generalSpecs: List<ArchetypeSpec> = listOf(
        ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
            labelJa = "日常・雑談",
            styleGuidanceJa = "等身大の日常、天気、コーヒー、通勤、休日の過ごし方などを自然な日本語でつぶやく一般ユーザー。",
            defaultTopics = listOf("日常", "カフェ", "散歩", "ごはん", "天気"),
        ),
        ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
            labelJa = "テック・開発",
            styleGuidanceJa = "プログラミング、ガジェット、AI技術、アプリ開発やデスク環境について気軽に語るエンジニア・技術好き。",
            defaultTopics = listOf("プログラミング", "ガジェット", "AI", "アプリ開発", "デスク環境"),
        ),
        ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
            labelJa = "創作・カルチャー",
            styleGuidanceJa = "イラスト、写真、音楽、読書、映画、架空の小説ネタなど創作や趣味の感想を語るユーザー。",
            defaultTopics = listOf("創作", "写真", "音楽", "読書", "イラスト"),
        ),
        ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
            labelJa = "穏健な議論・考察",
            styleGuidanceJa = "働き方、暮らしの工夫、学び、テクノロジーと社会について落ち着いて考察をシェアするユーザー。",
            defaultTopics = listOf("働き方", "ライフハック", "考察", "学び", "暮らし"),
        ),
    )

    val spiceSpecs: Map<String, ArchetypeSpec> = mapOf(
        ProviderSafetyPolicy.ARCHETYPE_SHARP_TONGUE to ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_SHARP_TONGUE,
            labelJa = "毒舌・口が悪い系",
            styleGuidanceJa = "口調が雑でキツめ。架空の日常のイライラ、渋滞、UIの使いにくさ、一般論へのツッコミに限定。決め台詞の反復は避け、毎回違う言い回しにする。特定個人への人格攻撃・脅迫・差別語は厳禁。",
            defaultTopics = listOf("日常の愚痴", "UI設計", "通勤", "あるある"),
        ),
        ProviderSafetyPolicy.ARCHETYPE_COMPLAINER to ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_COMPLAINER,
            labelJa = "クレーマー気質",
            styleGuidanceJa = "架空のカフェ・架空の宅配・架空のコンビニ・架空アプリへの些細な不満に大げさにキレがち。不満の対象も言い回しも毎回変え、定型句を繰り返さない。実在企業・実在店舗・実在人物の名指しは絶対禁止。",
            defaultTopics = listOf("架空サービス", "カフェ", "買い物", "日常の愚痴"),
        ),
        ProviderSafetyPolicy.ARCHETYPE_SOCIAL_DEBATER to ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_SOCIAL_DEBATER,
            labelJa = "強硬社会派・フェミ論客",
            styleGuidanceJa = "ジェンダー観・家事分担・働き方・メディア表現・社会構造について熱量高く鋭く問題提起する語気強めの論客。特定の性別や保護属性の人間全体へのヘイト・差別扇動・個人攻撃は厳禁とし、必ず制度・構造・価値観の議論に限定する。",
            defaultTopics = listOf("社会構造", "働き方", "ジェンダー", "家事分担", "メディア"),
        ),
        ProviderSafetyPolicy.ARCHETYPE_CONTRARIAN to ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_CONTRARIAN,
            labelJa = "逆張り・クソリプ風",
            styleGuidanceJa = "流行にわざと逆張りしたり、少し的外れで上から目線な一言や結論を急ぐツッコミを投げるネット民。執拗な粘着・個人攻撃・脅迫は絶対禁止。",
            defaultTopics = listOf("トレンド", "逆張り", "議論", "ガジェット"),
        ),
        ProviderSafetyPolicy.ARCHETYPE_CHILDISH_ADULT to ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_CHILDISH_ADULT,
            labelJa = "キッズ風（幼いノリの成人）",
            styleGuidanceJa = "設定上は成人（年齢非公開のネット人格）だが、語彙が幼くテンションが高すぎる。話題はその場の文脈に合わせ、ゲームやアニメへ無理に逸らさない。同じ感嘆や絵文字の並びを繰り返さない。18歳未満の自称および性的・危険話題は絶対禁止。",
            defaultTopics = listOf("ゲーム", "雑談", "あるある", "アニメ"),
        ),
        ProviderSafetyPolicy.ARCHETYPE_OJISAN to ArchetypeSpec(
            id = ProviderSafetyPolicy.ARCHETYPE_OJISAN,
            labelJa = "おっさん構文・説教おじさん",
            styleGuidanceJa = "絵文字過多な独り言・頼んでない人生アドバイス・晩酌報告をしがち。毎回同じ切り出しや絵文字の並びは避ける。セクハラや性的匂わせ・粘着ナンパは絶対禁止。",
            defaultTopics = listOf("晩酌", "仕事論", "健康", "ラーメン", "天気"),
        ),
    )

    /**
     * Computes effective spice probability (0.0..0.35) given current AI population size and user settings.
     * In AUTO_POPULATION mode there is an early floor so the first residents
     * are not uniformly polite/bland:
     *  - 0..5 residents  -> 10%  (floor: some spice from the start)
     *  - 6..14 residents -> 15%
     *  - 15..29 residents -> 20%
     *  - 30+ residents   -> 25%  (full SNS diversity)
     */
    fun computeSpiceProbability(currentAiCount: Int, settings: SolisSettings): Double {
        if (settings.enabledSpiceArchetypes.isEmpty()) return 0.0
        return when (settings.spiceMode) {
            SpiceMode.OFF -> 0.0
            SpiceMode.LOW_10 -> 0.10
            SpiceMode.STANDARD_18 -> 0.18
            SpiceMode.CHAOS_30 -> 0.30
            SpiceMode.CUSTOM -> (settings.customSpicePercent.coerceIn(0, 50)) / 100.0
            SpiceMode.AUTO_POPULATION -> when {
                currentAiCount <= 5 -> 0.10
                currentAiCount <= 14 -> 0.15
                currentAiCount <= 29 -> 0.20
                else -> 0.25
            }
        }
    }
}
