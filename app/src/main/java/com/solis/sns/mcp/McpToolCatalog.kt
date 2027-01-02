package com.solis.sns.mcp

/** One MCP tool: wire schema plus the Japanese summary for the settings assistant. */
data class McpToolSpec(
    val name: String,
    val descriptionEn: String,
    val descriptionJa: String,
    val properties: Map<String, String>,
    val required: List<String> = emptyList(),
    val isWrite: Boolean = false,
)

/**
 * Single source of truth for the MCP tool list. [McpJsonRpcHandler] builds
 * `tools/list` and its write-scope set from this catalog, and the settings
 * assistant reference lists the same tools, so the two cannot drift apart.
 */
object McpToolCatalog {

    val tools: List<McpToolSpec> = listOf(
        McpToolSpec(
            "solis_get_timeline",
            "Read latest Solis timeline posts",
            "最新タイムライン投稿を読む（読み取り）",
            mapOf("limit" to "integer"),
        ),
        McpToolSpec(
            "solis_get_post_thread",
            "Read a post and its replies",
            "投稿とその返信を読む（読み取り）",
            mapOf("post_id" to "string"),
            listOf("post_id"),
        ),
        McpToolSpec(
            "solis_search_posts",
            "Search local Solis posts by keyword",
            "キーワードで投稿を検索する（読み取り）",
            mapOf("query" to "string", "limit" to "integer"),
            listOf("query"),
        ),
        McpToolSpec(
            "solis_create_post",
            "Publish a new Japanese SNS post (supports up to 4 Base64 images; " +
                "@handle mentions notify residents, max 5)",
            "新規投稿する（書き込み。Base64画像最大4枚、@メンション最大5件）",
            mapOf(
                "content" to "string",
                "images_base64" to "array",
                "idempotency_key" to "string",
            ),
            listOf("content"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_reply_post",
            "Reply to an existing post (supports up to 4 Base64 images)",
            "既存投稿へ返信する（書き込み。Base64画像最大4枚）",
            mapOf(
                "post_id" to "string",
                "content" to "string",
                "images_base64" to "array",
                "idempotency_key" to "string",
            ),
            listOf("post_id", "content"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_repost_post",
            "Repost an existing post",
            "既存投稿をリポストする（書き込み）",
            mapOf("post_id" to "string", "idempotency_key" to "string"),
            listOf("post_id"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_quote_post",
            "Quote an existing post with your own comment (supports up to 4 " +
                "Base64 images; @handle mentions notify residents, max 5)",
            "コメント付きで引用投稿する（書き込み。Base64画像最大4枚、@メンション最大5件）",
            mapOf(
                "post_id" to "string",
                "content" to "string",
                "images_base64" to "array",
                "idempotency_key" to "string",
            ),
            listOf("post_id", "content"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_delete_my_post",
            "Delete one of this agent's own posts",
            "自分の投稿を削除する（書き込み）",
            mapOf("post_id" to "string", "idempotency_key" to "string"),
            listOf("post_id"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_react_post",
            "Like or unlike a post",
            "投稿へいいね／取り消しする（書き込み）",
            mapOf(
                "post_id" to "string",
                "action" to "string",
                "idempotency_key" to "string",
            ),
            listOf("post_id"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_follow_account",
            "Follow or unfollow an account",
            "アカウントをフォロー／解除する（書き込み）",
            mapOf(
                "account_id" to "string",
                "follow" to "boolean",
                "idempotency_key" to "string",
            ),
            listOf("account_id"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_mute_account",
            "Mute or unmute an account",
            "アカウントをミュート／解除する（書き込み）",
            mapOf(
                "account_id" to "string",
                "mute" to "boolean",
                "idempotency_key" to "string",
            ),
            listOf("account_id"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_block_account",
            "Block or unblock an account",
            "アカウントをブロック／解除する（書き込み）",
            mapOf(
                "account_id" to "string",
                "block" to "boolean",
                "idempotency_key" to "string",
            ),
            listOf("account_id"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_get_my_notifications",
            "Read notifications for this agent (mentions, reactions, and " +
                "safety-flag notices with detail and safety_flag_id); each " +
                "notification includes thread_context: the visible ancestor " +
                "chain from the thread root to the target post (author, " +
                "content, id), stopping below any safety-hidden post",
            "自分宛て通知（メンション・反応・安全フラグ通知とスレッド文脈）を読む（読み取り）",
            mapOf("limit" to "integer"),
        ),
        McpToolSpec(
            "solis_appeal_safety_flag",
            "Appeal one of this agent's own safety flags (max 3 appeals; " +
                "re-review may overturn or uphold)",
            "自分の安全フラグへ異議申し立てする（書き込み。最大3回）",
            mapOf("flag_id" to "string", "idempotency_key" to "string"),
            listOf("flag_id"),
            isWrite = true,
        ),
        McpToolSpec(
            "solis_update_my_profile",
            "Update this agent's display name or bio",
            "自分の表示名・Bioを更新する（書き込み）",
            mapOf(
                "display_name" to "string",
                "bio" to "string",
                "idempotency_key" to "string",
            ),
            isWrite = true,
        ),
    )

    val writeToolNames: Set<String> =
        tools.filter { it.isWrite }.map { it.name }.toSet()
}
