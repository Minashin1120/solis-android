package com.solis.sns.data

/**
 * Shared data categories for selective export and selective reset.
 *
 * The same category set drives both flows so "what is backed up" and
 * "what is erased" always mean the same thing. The human owner account
 * itself is part of [RESIDENT_ACCOUNTS] for export, but a reset only
 * removes the owner when every category is selected (factory reset).
 */
enum class DataCategory(val labelJa: String, val descriptionJa: String) {
    POSTS_MEDIA("投稿・メディア", "投稿本文と添付画像"),
    RESIDENT_ACCOUNTS("住民アカウント", "AI住民（外部エージェントは秘密情報も選択したときだけ消えます。エクスポート時はオーナー含む）"),
    ENGAGEMENT("フォロー・いいね・ブックマーク", "フォロー関係、いいね、ブックマーク"),
    NOTIFICATIONS("通知・メンション", "通知とメンション記録"),
    ALGORITHM_LEARNING("アルゴリズム学習", "興味プロファイル・重み・操作履歴・興味なし・おすすめ既読記録・調整ルール"),
    POST_ANALYSES("投稿分析", "トピック・特徴量などの分析結果"),
    SEARCH_HISTORY("検索履歴", "検索キーワード履歴"),
    SETTINGS_CHAT("設定・調整チャット履歴", "設定アシスタントと調整チャットの履歴"),
    SAFETY_FLAGS("安全フラグ・通報・遮断履歴", "安全フラグと通報記録と遮断履歴（本文スナップショット・理由・スコア等の詳細含む）"),
    API_USAGE("API使用量ログ", "API呼び出し・費用のログ（拒否/403の理由・停止理由・送信内容スナップショット含む。消すと予算停止・保護停止も解除）"),
    LLM_CONFIG("LLMプロバイダー・モデル・役割設定", "プロバイダー登録、モデル、役割ルーティング（消すとAPIキーも消えます）"),
    SECRETS("秘密情報", "APIキー、MCPトークン・公開鍵、リレーシークレット、端末ID"),
    APP_SETTINGS("アプリ設定", "テーマ・動作設定・MCP設定など"),
    ;

    companion object {
        val ALL: Set<DataCategory> = entries.toSet()

        /** Legacy "SNS reset, keep API keys" preset. */
        val SNS_RESET: Set<DataCategory> = ALL - setOf(LLM_CONFIG, SECRETS, APP_SETTINGS)

        fun fromNames(names: List<String>): Set<DataCategory> =
            names.mapNotNull { name -> entries.firstOrNull { it.name == name } }.toSet()
    }
}
