package com.solis.sns.domain.simulation

import java.text.Normalizer

/**
 * Keeps generated resident names/handles from colliding with real
 * celebrities, streamers, or brands. This is a small explicit blocklist
 * plus suffix/pattern checks; the persona prompt also instructs the model
 * to invent a clearly fictional name. A blocklist cannot be exhaustive,
 * so collisions fall back to a plainly fictional generated name.
 */
object PersonaNameGuard {

    // Well-known real streamers / creators / brands whose names must not be
    // reused for fictional residents. Normalized (NFKC, lowercase, no
    // punctuation) comparison.
    private val blockedNames = setOf(
        "ねこくん", "nekokun",
        "ヒカキン", "hikakin", "はじめしゃちょー", "hajimesyacho",
        "フィッシャーズ", "fischers", "東海オンエア", "tokai",
        "すしらーめん", "らっだぁ", "rader", "ドズル", "dozle",
        "ぺいんと", "paint", "きりやん", "まいぜん", "maizen",
        "ポッキー", "pocky", "セイキン", "seikin",
        "コムドット", "comdot", "スカイピース", "skypeace",
        "水溜りボンド", "mizutamari", "レペゼン", "repezen",
        "任天堂", "nintendo", "ソニー", "sony", "トヨタ", "toyota",
        "スターバックス", "starbucks", "マクドナルド", "mcdonald",
        "グーグル", "google", "アップル", "apple", "アマゾン", "amazon",
        "ツイッター", "twitter", "インスタグラム", "instagram",
        "ユーチューブ", "youtube", "ティックトック", "tiktok",
    )

    fun isBlocked(displayName: String, handle: String): Boolean {
        val name = normalize(displayName)
        val handleNorm = normalize(handle)
        if (name.isBlank()) return true
        for (blocked in blockedNames) {
            val b = normalize(blocked)
            if (b.isEmpty()) continue
            if (name == b || handleNorm == b) return true
            // "ねこくん.dev" / "nekokun_dev" style near-collisions.
            if (name.startsWith(b) || handleNorm.startsWith(b)) return true
            if (b.length >= 4 && (name.contains(b) || handleNorm.contains(b))) return true
        }
        return false
    }

    private fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        return nfkc.replace(Regex("[\\s._\\-!！?？@＠#＃~〜ー・:：/／\\\\]"), "")
    }
}
