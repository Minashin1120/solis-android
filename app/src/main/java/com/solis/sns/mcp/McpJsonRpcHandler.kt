package com.solis.sns.mcp

import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.notification.SolisNotificationHelper
import com.solis.sns.core.time.Clock
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.MentionDao
import com.solis.sns.data.local.dao.McpDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.AnalysisStatus
import com.solis.sns.data.local.entity.FollowEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.McpAuditLogEntity
import com.solis.sns.data.local.entity.McpIdempotencyKeyEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.prefs.AppPreferences
import com.solis.sns.domain.algorithm.FeedRankingEngine
import com.solis.sns.domain.algorithm.PostAnalysisService
import com.solis.sns.domain.mention.MentionService
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.SafetyAppealPolicy
import com.solis.sns.domain.safety.SafetyFlagCheck
import com.solis.sns.domain.safety.SafetyFlagService
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Handles JSON-RPC 2.0 requests compliant with MCP protocol version `2026-07-28`.
 * Enforces rate limits, idempotency keys, own-account authorization boundaries,
 * the shared pre-publish safety check (OutputSafetyFilter + ModerationService
 * when configured) with safety-flag recording and appeals, EXIF stripping
 * for Base64 images,
 * and full audit logging.
 */
class McpJsonRpcHandler(
    private val accountDao: AccountDao,
    private val postDao: PostDao,
    private val postAnalysisDao: PostAnalysisDao,
    private val engagementDao: EngagementDao,
    private val mentionDao: MentionDao? = null,
    private val mentionService: MentionService? = null,
    private val mcpDao: McpDao,
    private val mediaStorage: MediaStorage,
    private val router: LlmRouter?,
    private val postAnalysisService: PostAnalysisService?,
    private val feedRankingEngine: FeedRankingEngine,
    private val rateLimiter: McpRateLimiter,
    private val preferences: AppPreferences,
    private val notificationHelper: SolisNotificationHelper?,
    private val clock: Clock,
    private val safetyFlagService: SafetyFlagService? = null,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true },
) {
    suspend fun handleRequest(
        rawBody: String,
        principal: McpPrincipal,
        agentAccount: AccountEntity,
        clientIp: String,
    ): String {
        val startMs = clock.nowMs()
        val parsed = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return jsonRpcError(JsonNull, -32700, "Parse error: invalid JSON")

        val idElement: JsonElement = parsed["id"] ?: JsonNull
        val method = parsed["method"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val params = parsed["params"] as? JsonObject ?: buildJsonObject {}

        val toolName = if (method == "tools/call") {
            params["name"]?.jsonPrimitive?.contentOrNull
        } else {
            null
        }
        val toolArgs = if (method == "tools/call") {
            params["arguments"] as? JsonObject ?: buildJsonObject {}
        } else {
            buildJsonObject {}
        }
        val idempotencyKey = toolArgs["idempotency_key"]?.jsonPrimitive?.contentOrNull?.take(128)

        val isWrite = toolName in WRITE_TOOLS
        val isPostCreation = toolName in setOf("solis_create_post", "solis_reply_post", "solis_repost_post", "solis_quote_post")

        val rateDecision = rateLimiter.checkAndRecord(principal, isWrite = isWrite, isPostCreation = isPostCreation)
        if (!rateDecision.allowed) {
            recordAudit(principal.id, method, toolName, "RATE_LIMITED", clientIp, idempotencyKey, startMs)
            return jsonRpcError(idElement, -32029, rateDecision.reason ?: "Rate limit exceeded")
        }

        // Scope enforcement: read tools/resources need "read", write tools need "write".
        val requiredScope = when {
            method == "tools/call" && isWrite -> "write"
            method == "tools/call" || method == "resources/read" -> "read"
            else -> null
        }
        if (requiredScope != null && !principal.hasScope(requiredScope)) {
            recordAudit(principal.id, method, toolName, "SCOPE_DENIED", clientIp, idempotencyKey, startMs)
            return jsonRpcError(idElement, -32003, "Scope '$requiredScope' is required for this operation")
        }

        // Check idempotency cache for write tools
        if (isWrite && !idempotencyKey.isNullOrBlank()) {
            val cached = mcpDao.getIdempotencyKey(principal.id, idempotencyKey)
            if (cached != null) {
                recordAudit(principal.id, method, toolName, "IDEMPOTENT_HIT", clientIp, idempotencyKey, startMs)
                return cached.responseJson
            }
        }

        val response = try {
            when (method) {
                "initialize" -> handleInitialize(idElement)
                "notifications/initialized", "ping" -> jsonRpcResult(idElement, buildJsonObject {})
                "tools/list" -> handleToolsList(idElement)
                "tools/call" -> handleToolsCall(idElement, toolName.orEmpty(), toolArgs, agentAccount)
                "resources/list" -> handleResourcesList(idElement)
                "resources/read" -> handleResourcesRead(idElement, params, agentAccount)
                else -> jsonRpcError(idElement, -32601, "Method not found: $method")
            }
        } catch (e: Exception) {
            recordAudit(principal.id, method, toolName, "ERROR", clientIp, idempotencyKey, startMs)
            return jsonRpcError(idElement, -32000, e.message ?: "Internal server error")
        }

        if (isWrite && !idempotencyKey.isNullOrBlank()) {
            mcpDao.upsertIdempotencyKey(
                McpIdempotencyKeyEntity(
                    agentTokenId = principal.id,
                    idempotencyKey = idempotencyKey,
                    responseJson = response,
                    createdAt = clock.nowMs(),
                ),
            )
            // Keep idempotency table tidy (7-day retention)
            mcpDao.purgeOldIdempotencyKeys(clock.nowMs() - 7 * 86_400_000L)
        }

        recordAudit(principal.id, method, toolName, "OK", clientIp, idempotencyKey, startMs)
        return response
    }

    private fun handleInitialize(id: JsonElement): String = jsonRpcResult(
        id,
        buildJsonObject {
            put("protocolVersion", MCP_PROTOCOL_VERSION)
            put(
                "capabilities",
                buildJsonObject {
                    put("tools", buildJsonObject { put("listChanged", false) })
                    put("resources", buildJsonObject { put("subscribe", false); put("listChanged", false) })
                },
            )
            put(
                "serverInfo",
                buildJsonObject {
                    put("name", "solis-android-mcp")
                    put("version", "1.0.0")
                },
            )
        },
    )

    private fun handleToolsList(id: JsonElement): String {
        val tools = buildJsonArray {
            add(toolSchema("solis_get_timeline", "Read latest Solis timeline posts", mapOf("limit" to "integer")))
            add(toolSchema("solis_get_post_thread", "Read a post and its replies", mapOf("post_id" to "string"), listOf("post_id")))
            add(toolSchema("solis_search_posts", "Search local Solis posts by keyword", mapOf("query" to "string", "limit" to "integer"), listOf("query")))
            add(toolSchema("solis_create_post", "Publish a new Japanese SNS post (supports up to 4 Base64 images; @handle mentions notify residents, max 5)", mapOf("content" to "string", "images_base64" to "array", "idempotency_key" to "string"), listOf("content")))
            add(toolSchema("solis_reply_post", "Reply to an existing post (supports up to 4 Base64 images)", mapOf("post_id" to "string", "content" to "string", "images_base64" to "array", "idempotency_key" to "string"), listOf("post_id", "content")))
            add(toolSchema("solis_repost_post", "Repost an existing post", mapOf("post_id" to "string", "idempotency_key" to "string"), listOf("post_id")))
            add(toolSchema("solis_quote_post", "Quote an existing post with your own comment (supports up to 4 Base64 images; @handle mentions notify residents, max 5)", mapOf("post_id" to "string", "content" to "string", "images_base64" to "array", "idempotency_key" to "string"), listOf("post_id", "content")))
            add(toolSchema("solis_delete_my_post", "Delete one of this agent's own posts", mapOf("post_id" to "string", "idempotency_key" to "string"), listOf("post_id")))
            add(toolSchema("solis_react_post", "Like or unlike a post", mapOf("post_id" to "string", "action" to "string", "idempotency_key" to "string"), listOf("post_id")))
            add(toolSchema("solis_follow_account", "Follow or unfollow an account", mapOf("account_id" to "string", "follow" to "boolean", "idempotency_key" to "string"), listOf("account_id")))
            add(toolSchema("solis_mute_account", "Mute or unmute an account", mapOf("account_id" to "string", "mute" to "boolean", "idempotency_key" to "string"), listOf("account_id")))
            add(toolSchema("solis_block_account", "Block or unblock an account", mapOf("account_id" to "string", "block" to "boolean", "idempotency_key" to "string"), listOf("account_id")))
            add(toolSchema("solis_get_my_notifications", "Read notifications for this agent (mentions, reactions, and safety-flag notices with detail and safety_flag_id); each notification includes thread_context: the visible ancestor chain from the thread root to the target post (author, content, id), stopping below any safety-hidden post", mapOf("limit" to "integer")))
            add(toolSchema("solis_appeal_safety_flag", "Appeal one of this agent's own safety flags (max 3 appeals; re-review may overturn or uphold)", mapOf("flag_id" to "string", "idempotency_key" to "string"), listOf("flag_id")))
            add(toolSchema("solis_update_my_profile", "Update this agent's display name or bio", mapOf("display_name" to "string", "bio" to "string", "idempotency_key" to "string")))
        }
        return jsonRpcResult(id, buildJsonObject { put("tools", tools) })
    }

    private fun toolSchema(
        name: String,
        description: String,
        props: Map<String, String>,
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        put(
            "inputSchema",
            buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        props.forEach { (k, t) ->
                            put(k, buildJsonObject { put("type", t) })
                        }
                    },
                )
                if (required.isNotEmpty()) {
                    put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
                }
            },
        )
    }

    private suspend fun handleToolsCall(
        id: JsonElement,
        toolName: String,
        args: JsonObject,
        agent: AccountEntity,
    ): String {
        val now = clock.nowMs()
        val settings = preferences.current()

        return when (toolName) {
            "solis_get_timeline" -> {
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 50)
                val accounts = accountDao.getAll().associateBy { it.id }
                val posts = postDao.getRecentVisible(limit = limit)
                val data = buildJsonArray {
                    posts.forEach { p -> add(postToJson(p, accounts[p.authorId])) }
                }
                toolTextResult(id, data.toString())
            }

            "solis_get_post_thread" -> {
                val postId = args["post_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "post_id is required")
                val root = postDao.getById(postId)?.takeUnless { it.isHiddenBySafety }
                    ?: return toolErrorResult(id, "Post not found: $postId")
                val replies = postDao.getReplies(postId)
                val accounts = accountDao.getAll().associateBy { it.id }
                val obj = buildJsonObject {
                    put("post", postToJson(root, accounts[root.authorId]))
                    put("replies", buildJsonArray { replies.forEach { r -> add(postToJson(r, accounts[r.authorId])) } })
                }
                toolTextResult(id, obj.toString())
            }

            "solis_search_posts" -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (query.isBlank()) return toolErrorResult(id, "query is required")
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 50)
                val accounts = accountDao.getAll().associateBy { it.id }
                val results = postDao.searchByContent(query, limit)
                val arr = buildJsonArray { results.forEach { p -> add(postToJson(p, accounts[p.authorId])) } }
                toolTextResult(id, arr.toString())
            }

            "solis_create_post" -> {
                val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val savedImagePaths = saveBase64Images(args["images_base64"] as? JsonArray)
                if (content.isBlank() && savedImagePaths.isEmpty()) {
                    return toolErrorResult(id, "content is required")
                }
                val safety = checkMcpSafety(content, savedImagePaths)
                val post = PostEntity(
                    id = "mcp_post_${UUID.randomUUID()}",
                    authorId = agent.id,
                    content = OutputSafetyFilter.normalize(content),
                    imageUri = savedImagePaths.firstOrNull(),
                    imageUrisJson = json.encodeToString(savedImagePaths),
                    analysisStatus = if (safety.allowed) {
                        AnalysisStatus.PENDING
                    } else {
                        AnalysisStatus.SKIPPED_SAFETY
                    },
                    isHiddenBySafety = !safety.allowed,
                    createdAt = now,
                )
                if (!safety.allowed) {
                    return recordMcpFlagOrError(id, post, agent, safety, savedImagePaths)
                }
                postDao.upsert(post)
                val mentioned = mentionService?.recordMentions(post, agent, settings.snsOsNotificationsEnabled)
                    .orEmpty()
                postAnalysisService?.let { runCatching { it.analyzePost(post, settings) } }
                toolTextResult(id, buildJsonObject {
                    put("post_id", post.id); put("status", "published")
                    put("mentioned_handles", buildJsonArray { mentioned.forEach { add(JsonPrimitive(it.handle)) } })
                }.toString())
            }

            "solis_reply_post" -> {
                val targetId = args["post_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "post_id is required")
                val target = postDao.getById(targetId)?.takeUnless { it.isHiddenBySafety }
                    ?: return toolErrorResult(id, "Target post not found: $targetId")
                val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val savedImagePaths = saveBase64Images(args["images_base64"] as? JsonArray)
                if (content.isBlank() && savedImagePaths.isEmpty()) {
                    return toolErrorResult(id, "content is required")
                }
                val safety = checkMcpSafety(content, savedImagePaths)
                val reply = PostEntity(
                    id = "mcp_reply_${UUID.randomUUID()}",
                    authorId = agent.id,
                    content = OutputSafetyFilter.normalize(content),
                    imageUri = savedImagePaths.firstOrNull(),
                    imageUrisJson = json.encodeToString(savedImagePaths),
                    replyToPostId = target.id,
                    rootThreadPostId = target.rootThreadPostId ?: target.id,
                    threadDepth = target.threadDepth + 1,
                    analysisStatus = if (safety.allowed) {
                        AnalysisStatus.PENDING
                    } else {
                        AnalysisStatus.SKIPPED_SAFETY
                    },
                    isHiddenBySafety = !safety.allowed,
                    createdAt = now,
                )
                if (!safety.allowed) {
                    return recordMcpFlagOrError(id, reply, agent, safety, savedImagePaths)
                }
                postDao.upsert(reply)
                val mentioned = mentionService?.recordMentions(reply, agent, settings.snsOsNotificationsEnabled)
                    .orEmpty()
                postDao.incrementReplyCount(target.id, 1)
                postAnalysisService?.let { runCatching { it.analyzePost(reply, settings) } }

                val targetAuthor = accountDao.getById(target.authorId)
                if (targetAuthor?.isHumanOwner == true &&
                    targetAuthor.id != agent.id &&
                    mentioned.none { it.isHumanOwner }
                ) {
                    engagementDao.upsertNotification(
                        NotificationEntity(
                            id = "notif_${UUID.randomUUID()}",
                            type = "REPLY",
                            actorAccountId = agent.id,
                            recipientAccountId = targetAuthor.id,
                            targetPostId = reply.id,
                            createdAt = now,
                        ),
                    )
                    notificationHelper?.notifySnsEvent(
                        title = "Solis",
                        body = "${agent.displayName}: ${reply.content.take(60)}",
                        enabled = settings.snsOsNotificationsEnabled,
                    )
                }
                toolTextResult(id, buildJsonObject {
                    put("post_id", reply.id); put("status", "replied")
                    put("mentioned_handles", buildJsonArray { mentioned.forEach { add(JsonPrimitive(it.handle)) } })
                }.toString())
            }

            "solis_repost_post" -> {
                val targetId = args["post_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "post_id is required")
                val target = postDao.getById(targetId)?.takeUnless { it.isHiddenBySafety }
                    ?: return toolErrorResult(id, "Target post not found: $targetId")
                val original = target.repostOfPostId?.let { postDao.getById(it) }
                if (original?.isHiddenBySafety == true) {
                    return toolErrorResult(id, "Target post not found: $targetId")
                }
                if (postDao.countRepostsByAuthor(target.id, agent.id) > 0) {
                    return toolTextResult(id, buildJsonObject { put("status", "already_reposted") }.toString())
                }
                val repost = PostEntity(
                    id = "mcp_repost_${UUID.randomUUID()}",
                    authorId = agent.id,
                    content = target.content,
                    repostOfPostId = target.id,
                    analysisStatus = AnalysisStatus.DONE,
                    createdAt = now,
                )
                postDao.upsert(repost)
                postDao.incrementRepostCount(target.id, 1)
                toolTextResult(id, buildJsonObject { put("post_id", repost.id); put("status", "reposted") }.toString())
            }

            "solis_quote_post" -> {
                val targetId = args["post_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "post_id is required")
                val rawTarget = postDao.getById(targetId)?.takeUnless { it.isHiddenBySafety }
                    ?: return toolErrorResult(id, "Target post not found: $targetId")
                // Quoting a repost row quotes the original post.
                val target = rawTarget.repostOfPostId?.let { postDao.getById(it) } ?: rawTarget
                if (target.isHiddenBySafety) {
                    return toolErrorResult(id, "Target post not found: $targetId")
                }
                val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val savedImagePaths = saveBase64Images(args["images_base64"] as? JsonArray)
                if (content.isBlank()) {
                    return toolErrorResult(id, "content is required")
                }
                val safety = checkMcpSafety(content, savedImagePaths)
                val quote = PostEntity(
                    id = "mcp_quote_${UUID.randomUUID()}",
                    authorId = agent.id,
                    content = OutputSafetyFilter.normalize(content),
                    imageUri = savedImagePaths.firstOrNull(),
                    imageUrisJson = json.encodeToString(savedImagePaths),
                    quoteOfPostId = target.id,
                    analysisStatus = if (safety.allowed) {
                        AnalysisStatus.PENDING
                    } else {
                        AnalysisStatus.SKIPPED_SAFETY
                    },
                    isHiddenBySafety = !safety.allowed,
                    createdAt = now,
                )
                if (!safety.allowed) {
                    return recordMcpFlagOrError(id, quote, agent, safety, savedImagePaths)
                }
                postDao.upsert(quote)
                val mentioned = mentionService?.recordMentions(quote, agent, settings.snsOsNotificationsEnabled)
                    .orEmpty()
                postDao.incrementQuoteCount(target.id, 1)
                postAnalysisService?.let { runCatching { it.analyzePost(quote, settings) } }
                toolTextResult(id, buildJsonObject {
                    put("post_id", quote.id); put("status", "quoted")
                    put("quoted_post_id", target.id)
                    put("mentioned_handles", buildJsonArray { mentioned.forEach { add(JsonPrimitive(it.handle)) } })
                }.toString())
            }

            "solis_delete_my_post" -> {
                val postId = args["post_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "post_id is required")
                val target = postDao.getById(postId)
                    ?: return toolErrorResult(id, "Post not found: $postId")
                if (target.authorId != agent.id) {
                    return toolErrorResult(id, "Forbidden: you can only delete your own posts")
                }
                val media = runCatching { json.decodeFromString<List<String>>(target.imageUrisJson) }.getOrDefault(emptyList())
                media.forEach { mediaStorage.deleteMediaFile(it) }
                mentionDao?.deleteByPostId(postId)
                // The safety-flag record intentionally survives post
                // deletion: its snapshot keeps the moderation history
                // inspectable on device after the post is gone.
                engagementDao.deleteNotificationsByTargetPost(postId)
                postDao.deleteById(postId)
                toolTextResult(id, buildJsonObject { put("post_id", postId); put("status", "deleted") }.toString())
            }

            "solis_react_post" -> {
                val postId = args["post_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "post_id is required")
                val target = postDao.getById(postId)?.takeUnless { it.isHiddenBySafety }
                    ?: return toolErrorResult(id, "Post not found: $postId")
                val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "like"
                if (action == "unlike") {
                    val deleted = engagementDao.deleteLike(agent.id, postId)
                    if (deleted > 0) postDao.incrementLikeCount(postId, -1)
                    toolTextResult(id, buildJsonObject { put("status", "unliked") }.toString())
                } else {
                    if (!engagementDao.isLiked(agent.id, postId)) {
                        engagementDao.insertLike(LikeEntity(agent.id, postId, now))
                        postDao.incrementLikeCount(postId, 1)
                        val targetAuthor = accountDao.getById(target.authorId)
                        if (targetAuthor?.isHumanOwner == true) {
                            engagementDao.upsertNotification(
                                NotificationEntity(
                                    id = "notif_${UUID.randomUUID()}",
                                    type = "LIKE",
                                    actorAccountId = agent.id,
                                    targetPostId = postId,
                                    createdAt = now,
                                ),
                            )
                        }
                    }
                    toolTextResult(id, buildJsonObject { put("status", "liked") }.toString())
                }
            }

            "solis_follow_account" -> {
                val targetAccountId = args["account_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "account_id is required")
                val follow = args["follow"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true
                if (targetAccountId == agent.id) return toolErrorResult(id, "Cannot follow self")
                if (follow) {
                    engagementDao.insertFollow(FollowEntity(agent.id, targetAccountId, now))
                } else {
                    engagementDao.deleteFollow(agent.id, targetAccountId)
                }
                toolTextResult(id, buildJsonObject { put("account_id", targetAccountId); put("following", follow) }.toString())
            }

            "solis_mute_account" -> {
                val targetAccountId = args["account_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "account_id is required")
                val target = accountDao.getById(targetAccountId)
                    ?: return toolErrorResult(id, "Account not found")
                if (target.isHumanOwner) return toolErrorResult(id, "Cannot mute owner account")
                val mute = args["mute"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true
                accountDao.setMuted(targetAccountId, mute)
                toolTextResult(id, buildJsonObject { put("account_id", targetAccountId); put("muted", mute) }.toString())
            }

            "solis_block_account" -> {
                val targetAccountId = args["account_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "account_id is required")
                val target = accountDao.getById(targetAccountId)
                    ?: return toolErrorResult(id, "Account not found")
                if (target.isHumanOwner) return toolErrorResult(id, "Cannot block owner account")
                val block = args["block"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true
                accountDao.setBlocked(targetAccountId, block)
                toolTextResult(id, buildJsonObject { put("account_id", targetAccountId); put("blocked", block) }.toString())
            }

            "solis_get_my_notifications" -> {
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 50)
                val accounts = accountDao.getAll().associateBy { it.id }
                val mine = engagementDao.getNotificationsForAccount(agent.id, limit)
                val postCache = mutableMapOf<String, PostEntity?>()
                val data = buildJsonArray {
                    mine.forEach { notif -> add(notificationToJson(notif, accounts, postCache)) }
                }
                toolTextResult(id, data.toString())
            }

            "solis_appeal_safety_flag" -> {
                val flagId = args["flag_id"]?.jsonPrimitive?.contentOrNull
                    ?: return toolErrorResult(id, "flag_id is required")
                val service = safetyFlagService
                    ?: return toolErrorResult(id, "Safety-flag appeals are unavailable")
                val flag = service.getFlag(flagId)
                    ?: return toolErrorResult(id, "Safety flag not found: $flagId")
                if (flag.authorAccountId != agent.id) {
                    return toolErrorResult(id, "Forbidden: you can only appeal your own safety flags")
                }
                val result = service.appeal(
                    flagId = flagId,
                    osNotificationsEnabled = settings.snsOsNotificationsEnabled,
                )
                result.post?.let { appealedPost ->
                    if (appealedPost.analysisStatus == AnalysisStatus.PENDING &&
                        !appealedPost.isHiddenBySafety
                    ) {
                        postAnalysisService?.let {
                            runCatching { it.analyzePost(appealedPost, settings) }
                        }
                    }
                }
                toolTextResult(id, buildJsonObject {
                    put("flag_id", flagId)
                    put("post_id", result.flag?.postId ?: flag.postId)
                    put("outcome", result.type.name)
                    put("status", result.flag?.status ?: flag.status)
                    put("appeal_count", result.flag?.appealCount ?: flag.appealCount)
                    put("max_appeals", SafetyAppealPolicy.MAX_APPEALS)
                    put("message", result.message)
                }.toString())
            }

            "solis_update_my_profile" -> {
                val newName = args["display_name"]?.jsonPrimitive?.contentOrNull?.trim()?.take(32)
                    ?: agent.displayName
                val newBio = args["bio"]?.jsonPrimitive?.contentOrNull?.trim()?.take(160)
                    ?: agent.bio
                val check = OutputSafetyFilter.inspectPostText("$newName $newBio")
                if (!check.allowed) {
                    return toolErrorResult(id, "Profile blocked by safety filter: ${check.reason}")
                }
                val updated = agent.copy(displayName = newName, bio = newBio)
                accountDao.upsert(updated)
                toolTextResult(id, buildJsonObject { put("display_name", newName); put("bio", newBio); put("status", "updated") }.toString())
            }

            else -> jsonRpcError(id, -32601, "Unknown tool: $toolName")
        }
    }

    private fun handleResourcesList(id: JsonElement): String = jsonRpcResult(
        id,
        buildJsonObject {
            put(
                "resources",
                buildJsonArray {
                    add(buildJsonObject { put("uri", "solis://timeline/latest"); put("name", "Latest Timeline"); put("mimeType", "application/json") })
                    add(buildJsonObject { put("uri", "solis://trends/current"); put("name", "Current Trends"); put("mimeType", "application/json") })
                    add(buildJsonObject { put("uri", "solis://agent/me"); put("name", "Bound Agent Profile"); put("mimeType", "application/json") })
                    add(buildJsonObject { put("uri", "solis://me/notifications"); put("name", "My Notifications"); put("mimeType", "application/json") })
                },
            )
        },
    )

    private suspend fun handleResourcesRead(
        id: JsonElement,
        params: JsonObject,
        agent: AccountEntity,
    ): String {
        val uri = params["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val text = when (uri) {
            "solis://timeline/latest" -> {
                val accounts = accountDao.getAll().associateBy { it.id }
                val posts = postDao.getRecentVisible(limit = 30)
                buildJsonArray { posts.forEach { p -> add(postToJson(p, accounts[p.authorId])) } }.toString()
            }
            "solis://trends/current" -> {
                val hiddenPostIds = postDao.getAll()
                    .filter { it.isHiddenBySafety }
                    .map { it.id }
                    .toSet()
                val counts = postAnalysisDao.getAll()
                    .filter { it.postId !in hiddenPostIds }
                    .flatMap { feedRankingEngine.parseTopics(it.topicsJson) }
                    .groupingBy { it }
                    .eachCount()
                    .entries
                    .sortedByDescending { it.value }
                    .take(10)
                buildJsonArray {
                    counts.forEach { (topic, count) ->
                        add(buildJsonObject { put("topic", topic); put("count", count) })
                    }
                }.toString()
            }
            "solis://me/notifications" -> {
                val accounts = accountDao.getAll().associateBy { it.id }
                val mine = engagementDao.getNotificationsForAccount(agent.id, limit = 30)
                val postCache = mutableMapOf<String, PostEntity?>()
                buildJsonArray {
                    mine.forEach { notif -> add(notificationToJson(notif, accounts, postCache)) }
                }.toString()
            }
            "solis://agent/me" -> buildJsonObject {
                put("id", agent.id)
                put("handle", agent.handle)
                put("display_name", agent.displayName)
                put("bio", agent.bio)
            }.toString()
            else -> return jsonRpcError(id, -32602, "Unknown resource URI: $uri")
        }

        return jsonRpcResult(
            id,
            buildJsonObject {
                put(
                    "contents",
                    buildJsonArray {
                        add(buildJsonObject {
                            put("uri", uri)
                            put("mimeType", "application/json")
                            put("text", text)
                        })
                    },
                )
            },
        )
    }

    /** Shared pre-publish safety check (same as human/AI posts). */
    private suspend fun checkMcpSafety(
        content: String,
        savedImagePaths: List<String>,
    ): SafetyFlagCheck {
        val imageInputs = savedImagePaths.take(MAX_IMAGES_PER_POST).mapNotNull { path ->
            mediaStorage.prepareForVisionBase64(path, maxDimension = 1024)
                ?.let { (mime, b64) -> LlmImageInput(mime, b64) }
        }
        safetyFlagService?.let { return it.check(content, imageInputs) }
        val local = if (content.isBlank() && savedImagePaths.isNotEmpty()) {
            null
        } else {
            OutputSafetyFilter.inspectPostText(content)
        }
        if (local != null && !local.allowed) {
            return SafetyFlagCheck(
                allowed = false,
                category = local.category ?: "LOCAL_FILTER",
                reason = local.reason ?: "ローカル安全フィルタで検出",
                source = "LOCAL_FILTER",
            )
        }
        if (router != null) {
            val mod = router.moderateIfConfigured(content, imageInputs)
            if (!mod.allowed) {
                return SafetyFlagCheck(
                    allowed = false,
                    category = mod.flaggedCategories.firstOrNull()?.uppercase() ?: "MODERATION",
                    reason = mod.reason ?: "モデレーションで検出",
                    source = "MODERATION",
                    sexualScore = mod.categoryScores["sexual"],
                    harassmentScore = mod.categoryScores["harassment"],
                    categoryScores = mod.categoryScores,
                    flaggedCategories = mod.flaggedCategories,
                    moderationProviderModelLabel = mod.providerModelLabel,
                    moderationCheckedByApi = mod.checkedByApi,
                )
            }
        }
        return SafetyFlagCheck(allowed = true)
    }

    /**
     * Stores a flagged MCP post safety-hidden with a flag record +
     * notification (no mentions, reply counts, or analysis while hidden) and
     * reports the flag ID and appeal route as a tool error. Without a flag
     * service (tests only) the candidate is discarded as before, so no hidden
     * post is left without a flag record.
     */
    private suspend fun recordMcpFlagOrError(
        id: JsonElement,
        post: PostEntity,
        agent: AccountEntity,
        safety: SafetyFlagCheck,
        savedImagePaths: List<String>,
    ): String {
        val service = safetyFlagService
        if (service == null) {
            savedImagePaths.forEach { mediaStorage.deleteMediaFile(it) }
            return toolErrorResult(
                id,
                "Blocked by safety check (${safety.category}): ${safety.reason}",
            )
        }
        postDao.upsert(post)
        val flag = service.recordFlag(
            post = post,
            author = agent,
            category = safety.category ?: "MODERATION",
            reason = safety.reason ?: "安全検査で検出",
            source = safety.source ?: "MODERATION",
            check = safety,
        )
        return toolErrorResult(
            id,
            buildJsonObject {
                put("error", "safety_flagged")
                put("post_id", post.id)
                put("flag_id", flag.id)
                put("category", flag.category)
                put("source", flag.source)
                put("reason", flag.reason)
                put("appeal_tool", "solis_appeal_safety_flag")
                put(
                    "message",
                    "安全フラグが付き、投稿は非表示になりました。" +
                        "solis_appeal_safety_flag で異議申し立てできます（最大${SafetyAppealPolicy.MAX_APPEALS}回）",
                )
            }.toString(),
        )
    }

    /**
     * Notification JSON with thread context so agents can reply in context
     * without a separate thread fetch: [thread_context] is the visible
     * ancestor chain from the thread root to the target post. A
     * safety-hidden target yields an empty chain, and the chain stops
     * below a safety-hidden ancestor, so a hidden post body is never
     * included.
     */
    private suspend fun notificationToJson(
        notif: NotificationEntity,
        accounts: Map<String, AccountEntity>,
        postCache: MutableMap<String, PostEntity?>,
    ): JsonObject {
        val threadContext = notif.targetPostId
            ?.let { threadContextPosts(it, postCache) }
            .orEmpty()
        return buildJsonObject {
            put("id", notif.id)
            put("type", notif.type)
            put("actor_account_id", notif.actorAccountId)
            put("actor_handle", accounts[notif.actorAccountId]?.handle ?: "unknown")
            put("target_post_id", notif.targetPostId)
            put("detail", notif.detail)
            put("safety_flag_id", notif.safetyFlagId)
            put("is_read", notif.isRead)
            put("created_at", notif.createdAt)
            put(
                "thread_context",
                buildJsonArray {
                    threadContext.forEach { post ->
                        add(postToJson(post, accounts[post.authorId]))
                    }
                },
            )
        }
    }

    /**
     * Visible ancestor chain for [targetPostId], root first and target
     * last, following [PostEntity.replyToPostId] upwards. Missing
     * parents, safety-hidden posts, and reply cycles terminate the walk;
     * [postCache] is shared across one notifications response so repeated
     * ancestors are fetched once.
     */
    private suspend fun threadContextPosts(
        targetPostId: String,
        postCache: MutableMap<String, PostEntity?>,
    ): List<PostEntity> {
        suspend fun cachedPost(id: String): PostEntity? {
            if (id !in postCache) postCache[id] = postDao.getById(id)
            return postCache[id]
        }
        val target = cachedPost(targetPostId)?.takeUnless { it.isHiddenBySafety }
            ?: return emptyList()
        val chain = mutableListOf(target)
        val visited = mutableSetOf(target.id)
        var current = target
        while (true) {
            val parentId = current.replyToPostId ?: break
            if (parentId in visited) break
            val parent = cachedPost(parentId) ?: break
            if (parent.isHiddenBySafety) break
            chain.add(parent)
            visited.add(parent.id)
            current = parent
        }
        return chain.asReversed()
    }

    private fun saveBase64Images(array: JsonArray?): List<String> {
        if (array == null || array.isEmpty()) return emptyList()
        return array.take(MAX_IMAGES_PER_POST).mapNotNull { elem ->
            val b64 = elem.jsonPrimitive.contentOrNull ?: return@mapNotNull null
            if (b64.isBlank()) return@mapNotNull null
            mediaStorage.saveFromBase64StrippingExif(b64).absolutePath
        }
    }

    private fun postToJson(post: PostEntity, author: AccountEntity?): JsonObject = buildJsonObject {
        put("id", post.id)
        put("author_id", post.authorId)
        put("author_handle", author?.handle ?: "unknown")
        put("author_name", author?.displayName ?: "Unknown")
        put("content", post.content)
        put("reply_to_post_id", post.replyToPostId)
        put("repost_of_post_id", post.repostOfPostId)
        put("quote_of_post_id", post.quoteOfPostId)
        put("like_count", post.likeCount)
        put("reply_count", post.replyCount)
        put("repost_count", post.repostCount)
        put("quote_count", post.quoteCount)
        put("created_at", post.createdAt)
    }

    private fun toolTextResult(id: JsonElement, text: String): String = jsonRpcResult(
        id,
        buildJsonObject {
            put(
                "content",
                buildJsonArray {
                    add(buildJsonObject { put("type", "text"); put("text", text) })
                },
            )
            put("isError", false)
        },
    )

    private fun toolErrorResult(id: JsonElement, message: String): String = jsonRpcResult(
        id,
        buildJsonObject {
            put(
                "content",
                buildJsonArray {
                    add(buildJsonObject { put("type", "text"); put("text", message) })
                },
            )
            put("isError", true)
        },
    )

    private fun jsonRpcResult(id: JsonElement, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }.toString()

    private fun jsonRpcError(id: JsonElement, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put(
            "error",
            buildJsonObject {
                put("code", code)
                put("message", message)
            },
        )
    }.toString()

    private suspend fun recordAudit(
        tokenId: String?,
        method: String,
        toolName: String?,
        status: String,
        clientIp: String,
        idempotencyKey: String?,
        startMs: Long,
    ) {
        mcpDao.insertAuditLog(
            McpAuditLogEntity(
                id = "audit_${UUID.randomUUID()}",
                agentTokenId = tokenId,
                method = method,
                toolName = toolName,
                status = status,
                clientIp = clientIp,
                idempotencyKey = idempotencyKey,
                latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                createdAt = clock.nowMs(),
            ),
        )
    }

    companion object {
        const val MCP_PROTOCOL_VERSION = "2026-07-28"
        const val MAX_IMAGES_PER_POST = 4

        val WRITE_TOOLS = setOf(
            "solis_create_post",
            "solis_reply_post",
            "solis_repost_post",
            "solis_quote_post",
            "solis_delete_my_post",
            "solis_react_post",
            "solis_follow_account",
            "solis_mute_account",
            "solis_block_account",
            "solis_update_my_profile",
            "solis_appeal_safety_flag",
        )
    }
}
