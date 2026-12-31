package com.solis.sns.domain.algorithm

/**
 * Fixed category taxonomy layered on top of free-text topic tags, in the
 * spirit of SimClusters communities: affinity is learned per category so
 * ranking generalizes beyond exact tag matches. Categories are stored in
 * topicsJson with a "cat:" prefix, so no schema migration is needed.
 */
object PostCategories {

    val ALL: List<String> = listOf(
        "日常", "食事", "仕事", "学校", "テック", "ゲーム", "アニメ・漫画",
        "音楽", "スポーツ", "天気・季節", "買い物", "旅行", "健康",
        "社会・ニュース", "創作", "動物", "恋愛・人間関係", "お金",
        "愚痴・不満", "ユーモア", "考察・議論", "その他",
    )

    private val keywordHints: Map<String, List<String>> = mapOf(
        "食事" to listOf("ごはん", "ラーメン", "カフェ", "コーヒー", "料理", "食べ", "飲み", "晩酌", "コンビニ飯"),
        "仕事" to listOf("仕事", "会社", "残業", "会議", "上司", "通勤", "在宅", "転職"),
        "テック" to listOf("プログラミング", "コード", "アプリ", "ガジェット", "ai", "開発", "パソコン", "スマホ", "キーボード"),
        "ゲーム" to listOf("ゲーム", "ランク", "ガチャ", "ボス", "ステージ", "プレイ"),
        "アニメ・漫画" to listOf("アニメ", "漫画", "マンガ", "推し", "声優"),
        "音楽" to listOf("音楽", "曲", "ライブ", "歌", "ギター", "ピアノ"),
        "スポーツ" to listOf("サッカー", "野球", "筋トレ", "ランニング", "試合"),
        "天気・季節" to listOf("天気", "雨", "暑い", "寒い", "桜", "雪"),
        "買い物" to listOf("買った", "買い物", "セール", "注文", "届いた"),
        "旅行" to listOf("旅行", "温泉", "ホテル", "飛行機", "観光"),
        "健康" to listOf("眠い", "寝不足", "頭痛", "病院", "疲れた", "風邪"),
        "社会・ニュース" to listOf("社会", "政治", "ニュース", "制度", "ジェンダー", "働き方"),
        "創作" to listOf("イラスト", "写真", "小説", "描いた", "創作", "読書", "映画"),
        "動物" to listOf("猫", "犬", "ペット", "鳥"),
        "お金" to listOf("給料", "節約", "投資", "値上げ", "返金", "料金"),
        "愚痴・不満" to listOf("だるい", "むかつく", "最悪", "クレーム", "不満", "イライラ"),
        "ユーモア" to listOf("www", "笑", "ボケ", "ネタ"),
        "考察・議論" to listOf("考察", "議論", "と思う", "本質", "構造"),
    )

    fun isValid(category: String): Boolean = category in ALL

    fun tag(category: String): String = "cat:$category"

    fun categoryOfTag(tag: String): String? =
        tag.removePrefix("cat:").takeIf { tag.startsWith("cat:") && it in ALL }

    /** Keyword-based fallback classification when analysis has no categories. */
    fun classify(topics: List<String>, content: String): List<String> {
        val haystack = (topics.joinToString(" ") + " " + content).lowercase()
        val matched = keywordHints.entries
            .filter { (_, keywords) -> keywords.any { haystack.contains(it.lowercase()) } }
            .map { it.key }
        return matched.take(3).ifEmpty { listOf("日常") }
    }

    fun promptFragment(): String =
        "categories: 次の固定カテゴリーから1〜3個選ぶ: ${ALL.joinToString(", ")}"
}
