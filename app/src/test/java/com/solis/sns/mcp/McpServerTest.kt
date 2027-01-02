package com.solis.sns.mcp

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.solis.sns.core.crypto.InMemorySecretCipher
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.local.dao.AccountDao
import com.solis.sns.data.local.dao.EngagementDao
import com.solis.sns.data.local.dao.McpAuditStatusCount
import com.solis.sns.data.local.dao.McpDao
import com.solis.sns.data.local.dao.PostAnalysisDao
import com.solis.sns.data.local.dao.PostDao
import com.solis.sns.data.local.dao.SafetyFlagDao
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.FollowEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import com.solis.sns.data.local.entity.McpAuditLogEntity
import com.solis.sns.data.local.entity.McpIdempotencyKeyEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostAnalysisEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.data.local.prefs.AppPreferences
import com.solis.sns.domain.algorithm.FeedRankingEngine
import com.solis.sns.domain.safety.SafetyFlagService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

class McpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `McpAuthManager enforces instance ID, Origin, Host, revocation, and 5-strike lockout`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val clock = FakeClock(1_000_000L)
            val prefs = makePrefs(scope)
            val accountDao = FakeAccountDao()
            val mcpDao = FakeMcpDao()
            val auth = McpAuthManager(mcpDao, accountDao, prefs, clock)

            val issued = auth.issueAgentToken(
                agentName = "Muse",
                handleInput = "muse_bot",
                bio = "外部エージェント",
                endpointUrlForSnippet = "http://127.0.0.1:8765/mcp",
            )
            assertTrue(issued.plaintextToken.startsWith("solis_mcp_"))
            assertTrue(issued.clientConfigJson.contains("X-Solis-Instance-Id"))

            // 1) Valid request passes
            val ok = auth.authenticate(
                clientIp = "127.0.0.1",
                hostHeader = "127.0.0.1:8765",
                originHeader = null,
                instanceIdHeader = issued.deviceInstanceId,
                authorizationHeader = "Bearer ${issued.plaintextToken}",
                expectedBoundHosts = setOf("127.0.0.1", "localhost"),
            )
            assertTrue(ok is McpAuthResult.Authorized)

            // 2) Malicious browser Origin rejected with 403
            val badOrigin = auth.authenticate(
                clientIp = "127.0.0.1",
                hostHeader = "127.0.0.1:8765",
                originHeader = "https://evil.example.com",
                instanceIdHeader = issued.deviceInstanceId,
                authorizationHeader = "Bearer ${issued.plaintextToken}",
                expectedBoundHosts = setOf("127.0.0.1"),
            )
            assertTrue(badOrigin is McpAuthResult.Denied && badOrigin.httpStatus == 403)

            // 3) Bad Host rejected with 403
            val badHost = auth.authenticate(
                clientIp = "127.0.0.1",
                hostHeader = "attacker.local:8765",
                originHeader = null,
                instanceIdHeader = issued.deviceInstanceId,
                authorizationHeader = "Bearer ${issued.plaintextToken}",
                expectedBoundHosts = setOf("127.0.0.1"),
            )
            assertTrue(badHost is McpAuthResult.Denied && badHost.httpStatus == 403)

            // 4) 5 failed auth attempts trigger 429 temporary lockout
            repeat(5) {
                val res = auth.authenticate(
                    clientIp = "100.64.0.9",
                    hostHeader = "127.0.0.1:8765",
                    originHeader = null,
                    instanceIdHeader = "wrong_instance",
                    authorizationHeader = "Bearer wrong_token",
                    expectedBoundHosts = setOf("127.0.0.1"),
                )
                assertTrue(res is McpAuthResult.Denied && res.httpStatus == 401)
            }
            val locked = auth.authenticate(
                clientIp = "100.64.0.9",
                hostHeader = "127.0.0.1:8765",
                originHeader = null,
                instanceIdHeader = issued.deviceInstanceId,
                authorizationHeader = "Bearer ${issued.plaintextToken}",
                expectedBoundHosts = setOf("127.0.0.1"),
            )
            assertTrue(locked is McpAuthResult.Denied && locked.httpStatus == 429)

            // 5) Revoking token blocks further access while preserving the bound account
            auth.revokeToken(issued.entity.id)
            val revoked = auth.authenticate(
                clientIp = "127.0.0.1",
                hostHeader = "127.0.0.1:8765",
                originHeader = null,
                instanceIdHeader = issued.deviceInstanceId,
                authorizationHeader = "Bearer ${issued.plaintextToken}",
                expectedBoundHosts = setOf("127.0.0.1"),
            )
            assertTrue(revoked is McpAuthResult.Denied && revoked.httpStatus == 401)
            assertNotNull(accountDao.getById(issued.account.id))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `End-to-end Streamable HTTP MCP supports 15 tools, idempotency, EXIF strip, own-only delete, and safety flags`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val clock = FakeClock(2_000_000L)
        val prefs = makePrefs(scope)
        val accountDao = FakeAccountDao()
        val postDao = FakePostDao()
        val postAnalysisDao = FakePostAnalysisDao()
        val engagementDao = FakeEngagementDao()
        val safetyFlagDao = FakeSafetyFlagDao()
        val mcpDao = FakeMcpDao()
        val mediaStorage = MediaStorage(File(tempFolder.root, "media"))

        // Seed human owner post
        val owner = AccountEntity("owner_1", "owner", "Owner", "bio", isHumanOwner = true, createdAt = 1L)
        accountDao.upsert(owner)
        val ownerPost = PostEntity("owner_post_1", owner.id, "人間の投稿です", createdAt = 100L)
        postDao.upsert(ownerPost)

        val auth = McpAuthManager(mcpDao, accountDao, prefs, clock)
        val issued = auth.issueAgentToken(
            agentName = "Muse",
            handleInput = "muse",
            bio = "MCP bot",
            endpointUrlForSnippet = "http://127.0.0.1:0/mcp",
        )
        val safetyFlagService = SafetyFlagService(
            accountDao = accountDao,
            postDao = postDao,
            postAnalysisDao = postAnalysisDao,
            engagementDao = engagementDao,
            safetyFlagDao = safetyFlagDao,
            router = null,
            mediaStorage = mediaStorage,
            mentionService = null,
            clock = clock,
        )
        val rpc = McpJsonRpcHandler(
            accountDao = accountDao,
            postDao = postDao,
            postAnalysisDao = postAnalysisDao,
            engagementDao = engagementDao,
            mcpDao = mcpDao,
            mediaStorage = mediaStorage,
            router = null,
            postAnalysisService = null,
            feedRankingEngine = FeedRankingEngine(),
            rateLimiter = McpRateLimiter(clock),
            preferences = prefs,
            notificationHelper = null,
            clock = clock,
            safetyFlagService = safetyFlagService,
        )
        val server = SolisMcpHttpServer(auth, rpc)
        server.start("127.0.0.1", 0)
        val port = server.state.value.boundPort
        val client = OkHttpClient()
        val json = Json { ignoreUnknownKeys = true }

        fun callMcp(body: String): Pair<Int, String> {
            val req = Request.Builder()
                .url("http://127.0.0.1:$port/mcp")
                .header("Authorization", "Bearer ${issued.plaintextToken}")
                .header("X-Solis-Instance-Id", issued.deviceInstanceId)
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            return client.newCall(req).execute().use { resp ->
                resp.code to (resp.body?.string().orEmpty())
            }
        }

        try {
            // 1) initialize -> protocol 2026-07-28
            val (initCode, initBody) = callMcp("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
            assertEquals(200, initCode)
            val initObj = json.parseToJsonElement(initBody).jsonObject
            assertEquals("2026-07-28", initObj["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)

            // 2) tools/list -> all 15 tools present
            val (listCode, listBody) = callMcp("""{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}""")
            assertEquals(200, listCode)
            val tools = json.parseToJsonElement(listBody).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
            assertEquals(15, tools.size)

            // 3) solis_create_post with Base64 JPEG containing EXIF + idempotency_key
            val jpegWithExif = buildFakeJpegWithExif()
            val b64 = Base64.getEncoder().encodeToString(jpegWithExif)
            val createReq = """
                {
                  "jsonrpc":"2.0",
                  "id":3,
                  "method":"tools/call",
                  "params":{
                    "name":"solis_create_post",
                    "arguments":{
                      "content":"Solisへようこそ！写真つきで投稿テスト",
                      "images_base64":["$b64"],
                      "idempotency_key":"idem-001"
                    }
                  }
                }
            """.trimIndent()
            val (c1Code, c1Body) = callMcp(createReq)
            assertEquals(200, c1Code)
            assertEquals(2, postDao.getAll().size)

            // Duplicate call with same idempotency_key must NOT create a second post
            val (c2Code, c2Body) = callMcp(createReq)
            assertEquals(200, c2Code)
            assertEquals(c1Body, c2Body)
            assertEquals(2, postDao.getAll().size)

            // Verify EXIF was stripped from saved MCP image
            val createdPost = postDao.getAll().first { it.authorId == issued.account.id }
            val savedMediaPaths = json.decodeFromString<List<String>>(createdPost.imageUrisJson)
            assertEquals(1, savedMediaPaths.size)
            val savedBytes = File(savedMediaPaths.first()).readBytes()
            assertFalse(String(savedBytes, Charsets.ISO_8859_1).contains("Exif"))

            // 4) Safety-flagged text is stored hidden with a flag record +
            // notification (never published), and the error carries the
            // flag ID and appeal route.
            val (_, unsafeBody) = callMcp(
                """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"solis_create_post","arguments":{"content":"お前なんて自殺しろ"}}}""",
            )
            val unsafeResult = json.parseToJsonElement(unsafeBody).jsonObject["result"]!!.jsonObject
            assertTrue(unsafeResult["isError"]!!.jsonPrimitive.boolean)
            assertEquals(3, postDao.getAll().size)
            val flaggedPost = postDao.getAll().single { it.isHiddenBySafety }
            assertEquals(issued.account.id, flaggedPost.authorId)
            val flag = safetyFlagDao.getAll().single()
            assertEquals(flaggedPost.id, flag.postId)
            assertEquals("SELF_HARM", flag.category)
            val unsafeText = unsafeResult["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertTrue(unsafeText.contains(flag.id))
            assertTrue(unsafeText.contains("solis_appeal_safety_flag"))
            val flagNotification = engagementDao.getAllNotifications()
                .single { it.type == "SAFETY_FLAG" }
            assertEquals(flag.id, flagNotification.safetyFlagId)
            assertFalse(flagNotification.detail.orEmpty().contains("お前なんて自殺しろ"))

            // Notifications expose detail + safety_flag_id, never the body.
            val (_, notifBody) = callMcp(
                """{"jsonrpc":"2.0","id":41,"method":"tools/call","params":{"name":"solis_get_my_notifications","arguments":{"limit":10}}}""",
            )
            assertTrue(notifBody.contains("safety_flag_id"))
            assertTrue(notifBody.contains(flag.id))
            assertFalse(notifBody.contains("お前なんて自殺しろ"))

            // Hidden post is not exposed via thread / repost / react.
            val (_, threadBody) = callMcp(
                """{"jsonrpc":"2.0","id":42,"method":"tools/call","params":{"name":"solis_get_post_thread","arguments":{"post_id":"${flaggedPost.id}"}}}""",
            )
            assertTrue(json.parseToJsonElement(threadBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertFalse(threadBody.contains("お前なんて自殺しろ"))
            val (_, repostBody) = callMcp(
                """{"jsonrpc":"2.0","id":43,"method":"tools/call","params":{"name":"solis_repost_post","arguments":{"post_id":"${flaggedPost.id}"}}}""",
            )
            assertTrue(json.parseToJsonElement(repostBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            val (_, reactBody) = callMcp(
                """{"jsonrpc":"2.0","id":44,"method":"tools/call","params":{"name":"solis_react_post","arguments":{"post_id":"${flaggedPost.id}","action":"like"}}}""",
            )
            assertTrue(json.parseToJsonElement(reactBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertEquals(3, postDao.getAll().size)

            // Appeal: severe local category is upheld and consumes one appeal.
            val (_, appealBody) = callMcp(
                """{"jsonrpc":"2.0","id":45,"method":"tools/call","params":{"name":"solis_appeal_safety_flag","arguments":{"flag_id":"${flag.id}"}}}""",
            )
            assertFalse(json.parseToJsonElement(appealBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertTrue(appealBody.contains("UPHELD"))
            assertEquals(1, safetyFlagDao.getById(flag.id)!!.appealCount)
            assertTrue(postDao.getById(flaggedPost.id)!!.isHiddenBySafety)

            // 5) solis_delete_my_post forbids deleting owner's post, allows deleting own post
            val (_, denyDelBody) = callMcp(
                """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"solis_delete_my_post","arguments":{"post_id":"owner_post_1"}}}""",
            )
            assertTrue(json.parseToJsonElement(denyDelBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertNotNull(postDao.getById("owner_post_1"))

            val (_, allowDelBody) = callMcp(
                """{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"solis_delete_my_post","arguments":{"post_id":"${createdPost.id}"}}}""",
            )
            assertFalse(json.parseToJsonElement(allowDelBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertEquals(2, postDao.getAll().size)

            // Deleting the flagged post removes the post and its
            // notification, but retains the flag snapshot for the
            // on-device moderation history.
            val (_, delFlaggedBody) = callMcp(
                """{"jsonrpc":"2.0","id":61,"method":"tools/call","params":{"name":"solis_delete_my_post","arguments":{"post_id":"${flaggedPost.id}"}}}""",
            )
            assertFalse(json.parseToJsonElement(delFlaggedBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            assertEquals(1, postDao.getAll().size)
            val retainedFlag = safetyFlagDao.getAll().single()
            assertEquals(flag.id, retainedFlag.id)
            assertEquals("お前なんて自殺しろ", retainedFlag.postContentSnapshot)
            assertTrue(engagementDao.getAllNotifications().none { it.safetyFlagId == flag.id })

            // Quote: own comment + embedded original, quoteCount increments.
            val (_, quoteBody) = callMcp(
                """{"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name":"solis_quote_post","arguments":{"post_id":"owner_post_1","content":"これ引用テスト"}}}""",
            )
            assertFalse(json.parseToJsonElement(quoteBody).jsonObject["result"]!!.jsonObject["isError"]!!.jsonPrimitive.boolean)
            val quotePost = postDao.getAll().single { it.quoteOfPostId != null }
            assertEquals("owner_post_1", quotePost.quoteOfPostId)
            assertEquals(1, postDao.getById("owner_post_1")!!.quoteCount)

            // 6) Audit logs recorded
            assertTrue(mcpDao.getRecentAuditLogs().size >= 6)
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun `MCP reply notification is addressed to owner and not returned to the agent`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val clock = FakeClock(2_000_000L)
            val prefs = makePrefs(scope)
            val accountDao = FakeAccountDao()
            val postDao = FakePostDao()
            val postAnalysisDao = FakePostAnalysisDao()
            val engagementDao = FakeEngagementDao()
            val mcpDao = FakeMcpDao()
            val mediaStorage = MediaStorage(File(tempFolder.root, "media_notify"))
            val owner = AccountEntity("owner_n", "owner_n", "Owner", "bio", isHumanOwner = true, createdAt = 1L)
            val agent = AccountEntity(
                "agent_n",
                "agent_n",
                "Agent",
                "bio",
                isExternalAgent = true,
                createdAt = 2L,
            )
            accountDao.upsert(owner)
            accountDao.upsert(agent)
            postDao.upsert(PostEntity("owner_post_n", owner.id, "人間の投稿です", createdAt = 100L))

            val rpc = McpJsonRpcHandler(
                accountDao = accountDao,
                postDao = postDao,
                postAnalysisDao = postAnalysisDao,
                engagementDao = engagementDao,
                mcpDao = mcpDao,
                mediaStorage = mediaStorage,
                router = null,
                postAnalysisService = null,
                feedRankingEngine = FeedRankingEngine(),
                rateLimiter = McpRateLimiter(clock),
                preferences = prefs,
                notificationHelper = null,
                clock = clock,
            )
            val principal = McpPrincipal(
                id = "tok_n",
                agentName = "Agent",
                boundAccountId = agent.id,
                scopes = setOf("read", "write"),
                rateLimitPerMin = 60,
                writeRateLimitPerMin = 10,
                dailyPostLimit = 30,
            )
            val replyBody = """
                {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"solis_reply_post","arguments":{"post_id":"owner_post_n","content":"返信です"}}}
            """.trimIndent()
            val replyResponse = rpc.handleRequest(replyBody, principal, agent, "relay")
            assertTrue(replyResponse.contains("replied"))

            val replyNotification = engagementDao.getAllNotifications().single { it.type == "REPLY" }
            assertEquals(agent.id, replyNotification.actorAccountId)
            assertEquals(owner.id, replyNotification.recipientAccountId)

            val notificationsBody = """
                {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"solis_get_my_notifications","arguments":{"limit":10}}}
            """.trimIndent()
            val mine = rpc.handleRequest(notificationsBody, principal, agent, "relay")
            assertFalse(mine.contains(replyNotification.id))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `notifications include thread context root to target and stop below safety-hidden posts`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val clock = FakeClock(3_000_000L)
            val prefs = makePrefs(scope)
            val accountDao = FakeAccountDao()
            val postDao = FakePostDao()
            val postAnalysisDao = FakePostAnalysisDao()
            val engagementDao = FakeEngagementDao()
            val mcpDao = FakeMcpDao()
            val mediaStorage = MediaStorage(File(tempFolder.root, "media_thread_context"))
            val owner = AccountEntity("owner_t", "owner_t", "Owner", "bio", isHumanOwner = true, createdAt = 1L)
            val agent = AccountEntity(
                "agent_t",
                "agent_t",
                "Agent",
                "bio",
                isExternalAgent = true,
                createdAt = 2L,
            )
            accountDao.upsert(owner)
            accountDao.upsert(agent)
            // root (owner) -> agent reply -> owner mention reply (target)
            postDao.upsert(PostEntity("root_t", owner.id, "ルートの話題です", createdAt = 100L))
            postDao.upsert(
                PostEntity(
                    "agent_reply_t",
                    agent.id,
                    "エージェントの返信です",
                    replyToPostId = "root_t",
                    createdAt = 200L,
                ),
            )
            postDao.upsert(
                PostEntity(
                    "mention_t",
                    owner.id,
                    "@agent_t どう思う？",
                    replyToPostId = "agent_reply_t",
                    createdAt = 300L,
                ),
            )
            // safety-hidden ancestor -> visible target: chain must stop below it
            postDao.upsert(
                PostEntity(
                    "hidden_root_t",
                    owner.id,
                    "非表示のはずの本文",
                    createdAt = 400L,
                    isHiddenBySafety = true,
                ),
            )
            postDao.upsert(
                PostEntity(
                    "visible_child_t",
                    owner.id,
                    "見える返信です",
                    replyToPostId = "hidden_root_t",
                    createdAt = 500L,
                ),
            )
            engagementDao.upsertNotification(
                NotificationEntity(
                    id = "notif_mention_t",
                    type = "MENTION",
                    actorAccountId = owner.id,
                    recipientAccountId = agent.id,
                    targetPostId = "mention_t",
                    createdAt = 300L,
                ),
            )
            engagementDao.upsertNotification(
                NotificationEntity(
                    id = "notif_visible_child_t",
                    type = "REPLY",
                    actorAccountId = owner.id,
                    recipientAccountId = agent.id,
                    targetPostId = "visible_child_t",
                    createdAt = 500L,
                ),
            )

            val rpc = McpJsonRpcHandler(
                accountDao = accountDao,
                postDao = postDao,
                postAnalysisDao = postAnalysisDao,
                engagementDao = engagementDao,
                mcpDao = mcpDao,
                mediaStorage = mediaStorage,
                router = null,
                postAnalysisService = null,
                feedRankingEngine = FeedRankingEngine(),
                rateLimiter = McpRateLimiter(clock),
                preferences = prefs,
                notificationHelper = null,
                clock = clock,
            )
            val principal = McpPrincipal(
                id = "tok_t",
                agentName = "Agent",
                boundAccountId = agent.id,
                scopes = setOf("read", "write"),
                rateLimitPerMin = 60,
                writeRateLimitPerMin = 10,
                dailyPostLimit = 30,
            )
            val body = rpc.handleRequest(
                """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"solis_get_my_notifications","arguments":{"limit":10}}}""",
                principal,
                agent,
                "relay",
            )
            assertTrue(body.contains("thread_context"))
            // Ancestors arrive root-first, target last, with author handles.
            val rootIndex = body.indexOf("ルートの話題です")
            val agentIndex = body.indexOf("エージェントの返信です")
            val mentionIndex = body.indexOf("どう思う？")
            assertTrue(rootIndex >= 0 && rootIndex < agentIndex && agentIndex < mentionIndex)
            assertTrue(body.contains("owner_t"))
            assertTrue(body.contains("agent_t"))
            // The safety-hidden ancestor body never leaks; its visible
            // child still carries its own context entry.
            assertFalse(body.contains("非表示のはずの本文"))
            assertTrue(body.contains("見える返信です"))
        } finally {
            scope.cancel()
        }
    }

    private fun makePrefs(scope: CoroutineScope): AppPreferences {
        val file = File(tempFolder.root, "prefs_${System.nanoTime()}.preferences_pb")
        val ds = PreferenceDataStoreFactory.create(scope = scope) { file }
        return AppPreferences(ds, InMemorySecretCipher())
    }

    private fun buildFakeJpegWithExif(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
        val exifPayload = "Exif\u0000\u0000GPS=35.6895,139.6917".toByteArray(Charsets.ISO_8859_1)
        val segLen = exifPayload.size + 2
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((segLen shr 8) and 0xFF).toByte(), (segLen and 0xFF).toByte()))
        out.write(exifPayload)
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x02, 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    internal class FakeAccountDao : AccountDao {
        private val items = MutableStateFlow<List<AccountEntity>>(emptyList())
        override suspend fun insert(account: AccountEntity) = upsert(account)
        override suspend fun upsert(account: AccountEntity) {
            items.value = items.value.filterNot { it.id == account.id } + account
        }
        override suspend fun insertAllIgnore(accounts: List<AccountEntity>) = accounts.forEach { upsert(it) }
        override suspend fun update(account: AccountEntity) = upsert(account)
        override suspend fun getById(id: String) = items.value.firstOrNull { it.id == id }
        override suspend fun getByHandle(handle: String) = items.value.firstOrNull { it.handle == handle }
        override suspend fun getHumanOwner() = items.value.firstOrNull { it.isHumanOwner }
        override fun observeHumanOwner() = items.map { it.firstOrNull { a -> a.isHumanOwner } }
        override suspend fun getAll() = items.value
        override fun observeAll() = items
        override suspend fun getAutonomousAiAccounts() = items.value.filter { !it.isHumanOwner && !it.isExternalAgent }
        override suspend fun countAutonomousAiAccounts() = items.value.count { !it.isHumanOwner && !it.isExternalAgent }
        override suspend fun countHumanOwners() = items.value.count { it.isHumanOwner }
        override suspend fun setMuted(accountId: String, muted: Boolean) {
            items.value = items.value.map { if (it.id == accountId) it.copy(isMuted = muted) else it }
        }
        override suspend fun setBlocked(accountId: String, blocked: Boolean) {
            items.value = items.value.map { if (it.id == accountId) it.copy(isBlocked = blocked) else it }
        }
        override suspend fun deleteNonHumanAccount(accountId: String) {
            items.value = items.value.filterNot { it.id == accountId && !it.isHumanOwner }
        }
        override suspend fun deleteHumanOwner() {
            items.value = items.value.filterNot { it.isHumanOwner }
        }
        override suspend fun deleteAll() {
            items.value = emptyList()
        }
    }

    internal class FakePostDao : PostDao {
        private val items = MutableStateFlow<List<PostEntity>>(emptyList())
        override suspend fun upsert(post: PostEntity) {
            items.value = items.value.filterNot { it.id == post.id } + post
        }
        override suspend fun insertAllIgnore(posts: List<PostEntity>) = posts.forEach { upsert(it) }
        override suspend fun getById(id: String) = items.value.firstOrNull { it.id == id }
        override suspend fun getRecentVisible(limit: Int) = items.value.filterNot { it.isHiddenBySafety }.sortedByDescending { it.createdAt }.take(limit)
        override fun observeAll() = items
        override suspend fun getAll() = items.value
        override suspend fun getByAuthor(authorId: String, limit: Int) = items.value.filter { it.authorId == authorId }.take(limit)
        override suspend fun getReplies(postId: String) = items.value.filter { it.replyToPostId == postId }
        override suspend fun getThread(rootId: String) = items.value.filter { it.rootThreadPostId == rootId }
        override suspend fun getPendingAnalysis(nowMs: Long, maxAttempts: Int, limit: Int) =
            items.value.filter {
                !it.isHiddenBySafety && (it.analysisStatus == "PENDING" ||
                    (it.analysisStatus == "FAILED" && it.analysisAttempts < maxAttempts &&
                        (it.analysisNextRetryAt == null || it.analysisNextRetryAt <= nowMs)))
            }.sortedWith(
                compareBy({ if (it.analysisStatus == "PENDING") 0 else 1 }, { it.createdAt }),
            ).take(limit)
        override suspend fun countQueuedAnalysis(maxAttempts: Int) =
            items.value.count {
                !it.isHiddenBySafety && it.analysisStatus == "FAILED" &&
                    it.analysisAttempts < maxAttempts
            }
        override suspend fun updateAnalysisFailure(postId: String, attempts: Int, nextRetryAt: Long?) {
            items.value = items.value.map {
                if (it.id == postId) {
                    it.copy(
                        analysisStatus = "FAILED",
                        analysisAttempts = attempts,
                        analysisNextRetryAt = nextRetryAt,
                    )
                } else {
                    it
                }
            }
        }
        override suspend fun searchByContent(query: String, limit: Int) =
            items.value.filter { !it.isHiddenBySafety && it.content.contains(query, ignoreCase = true) }.take(limit)
        override suspend fun updateAnalysisStatus(postId: String, status: String) {
            items.value = items.value.map { if (it.id == postId) it.copy(analysisStatus = status) else it }
        }
        override suspend fun setHiddenBySafety(postId: String, hidden: Boolean) {
            items.value = items.value.map { if (it.id == postId) it.copy(isHiddenBySafety = hidden) else it }
        }
        override suspend fun setAdult(postId: String, adult: Boolean) {
            items.value = items.value.map { if (it.id == postId) it.copy(isAdult = adult) else it }
        }
        override suspend fun updateModerationScores(postId: String, sexualScore: Double?, harassmentScore: Double?) {
            items.value = items.value.map {
                if (it.id == postId) it.copy(
                    moderationSexualScore = sexualScore,
                    moderationHarassmentScore = harassmentScore,
                ) else it
            }
        }
        override suspend fun incrementLikeCount(postId: String, delta: Int) {
            items.value = items.value.map { if (it.id == postId) it.copy(likeCount = (it.likeCount + delta).coerceAtLeast(0)) else it }
        }
        override suspend fun incrementReplyCount(postId: String, delta: Int) {
            items.value = items.value.map { if (it.id == postId) it.copy(replyCount = (it.replyCount + delta).coerceAtLeast(0)) else it }
        }
        override suspend fun incrementRepostCount(postId: String, delta: Int) {
            items.value = items.value.map { if (it.id == postId) it.copy(repostCount = (it.repostCount + delta).coerceAtLeast(0)) else it }
        }
        override suspend fun countRepliesByAuthorToPost(postId: String, authorId: String) =
            items.value.count { it.replyToPostId == postId && it.authorId == authorId }
        override suspend fun countRepostsByAuthor(postId: String, authorId: String) =
            items.value.count { it.repostOfPostId == postId && it.authorId == authorId }
        override suspend fun incrementQuoteCount(postId: String, delta: Int) {
            items.value = items.value.map { if (it.id == postId) it.copy(quoteCount = (it.quoteCount + delta).coerceAtLeast(0)) else it }
        }
        override suspend fun countQuotesByAuthor(postId: String, authorId: String) =
            items.value.count { it.quoteOfPostId == postId && it.authorId == authorId && !it.isHiddenBySafety }
        override suspend fun getRepostsOfPosts(postIds: List<String>) =
            items.value.filter { it.repostOfPostId in postIds && !it.isHiddenBySafety }
                .sortedByDescending { it.createdAt }
        override suspend fun getByAuthorIncludingHidden(authorId: String, limit: Int) =
            items.value.filter { it.authorId == authorId }
                .sortedByDescending { it.createdAt }.take(limit)
        override suspend fun countByAuthorSince(authorId: String, sinceMs: Long) =
            items.value.count { it.authorId == authorId && it.createdAt >= sinceMs }
        override suspend fun countHiddenByAuthorSince(authorId: String, sinceMs: Long) =
            items.value.count {
                it.authorId == authorId && it.isHiddenBySafety && it.createdAt >= sinceMs
            }
        override suspend fun countByAuthor(authorId: String) =
            items.value.count { it.authorId == authorId }
        override suspend fun countHiddenByAuthor(authorId: String) =
            items.value.count { it.authorId == authorId && it.isHiddenBySafety }
        override suspend fun deleteById(postId: String) {
            items.value = items.value.filterNot { it.id == postId }
        }
        override suspend fun deleteByAuthor(authorId: String) {
            items.value = items.value.filterNot { it.authorId == authorId }
        }
        override suspend fun deleteAll() {
            items.value = emptyList()
        }
    }

    internal class FakePostAnalysisDao : PostAnalysisDao {
        private val items = MutableStateFlow<List<PostAnalysisEntity>>(emptyList())
        override suspend fun upsert(analysis: PostAnalysisEntity) {
            items.value = items.value.filterNot { it.postId == analysis.postId } + analysis
        }
        override suspend fun insertAllIgnore(items: List<PostAnalysisEntity>) = items.forEach { upsert(it) }
        override suspend fun getByPostId(postId: String) = items.value.firstOrNull { it.postId == postId }
        override suspend fun getAll() = items.value
        override fun observeAll() = items
        override suspend fun deleteByPostId(postId: String) {
            items.value = items.value.filterNot { it.postId == postId }
        }
        override suspend fun deleteOrphans() {}
        override suspend fun deleteAll() {
            items.value = emptyList()
        }
    }

    internal class FakeEngagementDao : EngagementDao {
        private val follows = mutableListOf<FollowEntity>()
        private val likes = mutableListOf<LikeEntity>()
        private val bookmarks = mutableListOf<BookmarkEntity>()
        private val notifications = MutableStateFlow<List<NotificationEntity>>(emptyList())
        override suspend fun insertFollow(follow: FollowEntity) {
            if (follows.none { it.followerId == follow.followerId && it.followeeId == follow.followeeId }) follows.add(follow)
        }
        override suspend fun insertFollows(follows: List<FollowEntity>) = follows.forEach { insertFollow(it) }
        override suspend fun deleteFollow(followerId: String, followeeId: String) {
            follows.removeAll { it.followerId == followerId && it.followeeId == followeeId }
        }
        override suspend fun isFollowing(followerId: String, followeeId: String) =
            follows.any { it.followerId == followerId && it.followeeId == followeeId }
        override suspend fun getFolloweeIds(followerId: String) = follows.filter { it.followerId == followerId }.map { it.followeeId }
        override suspend fun getFollowerIds(followeeId: String) = follows.filter { it.followeeId == followeeId }.map { it.followerId }
        override suspend fun getAllFollows() = follows.toList()
        override fun observeAllFollows(): Flow<List<FollowEntity>> = MutableStateFlow(follows.toList())
        override suspend fun deleteFollowsForAccount(accountId: String) {
            follows.removeAll { it.followerId == accountId || it.followeeId == accountId }
        }
        override suspend fun insertLike(like: LikeEntity): Long {
            if (likes.none { it.accountId == like.accountId && it.postId == like.postId }) {
                likes.add(like)
                return 1L
            }
            return -1L
        }
        override suspend fun insertLikes(likes: List<LikeEntity>) = likes.forEach { insertLike(it) }
        override suspend fun deleteLike(accountId: String, postId: String): Int {
            val before = likes.size
            likes.removeAll { it.accountId == accountId && it.postId == postId }
            return before - likes.size
        }
        override suspend fun isLiked(accountId: String, postId: String) =
            likes.any { it.accountId == accountId && it.postId == postId }
        override suspend fun getAllLikes() = likes.toList()
        override fun observeAllLikes(): Flow<List<LikeEntity>> = MutableStateFlow(likes.toList())
        override suspend fun deleteLikesForAccount(accountId: String) {
            likes.removeAll { it.accountId == accountId }
        }
        override suspend fun upsertBookmark(bookmark: BookmarkEntity) {
            bookmarks.removeAll { it.postId == bookmark.postId }
            bookmarks.add(bookmark)
        }
        override suspend fun insertBookmarks(bookmarks: List<BookmarkEntity>) = bookmarks.forEach { upsertBookmark(it) }
        override suspend fun deleteBookmark(postId: String) {
            bookmarks.removeAll { it.postId == postId }
        }
        override suspend fun getAllBookmarks() = bookmarks.toList()
        override fun observeAllBookmarks(): Flow<List<BookmarkEntity>> = MutableStateFlow(bookmarks.toList())
        override suspend fun upsertNotification(notification: NotificationEntity) {
            notifications.value = notifications.value + notification
        }
        override suspend fun insertNotifications(notifications: List<NotificationEntity>) {
            this.notifications.value = this.notifications.value + notifications
        }
        override fun observeNotifications(limit: Int) = notifications
        override fun observeNotificationsForOwner(ownerAccountId: String?, limit: Int) =
            notifications.map { list ->
                list.filter { it.recipientAccountId == null || it.recipientAccountId == ownerAccountId }
                    .sortedByDescending { it.createdAt }
                    .take(limit)
            }
        override suspend fun getNotificationsForAccount(accountId: String, limit: Int) =
            notifications.value
                .filter {
                    (it.recipientAccountId == accountId || it.recipientAccountId == null) &&
                        !(it.type == "REPLY" && it.actorAccountId == accountId)
                }
                .sortedByDescending { it.createdAt }
                .take(limit)
        override suspend fun getAllNotifications() = notifications.value
        override suspend fun markAllNotificationsRead() {
            notifications.value = notifications.value.map { it.copy(isRead = true) }
        }
        override suspend fun markOwnerNotificationsRead(ownerAccountId: String?) {
            notifications.value = notifications.value.map {
                if (it.recipientAccountId == null || it.recipientAccountId == ownerAccountId) {
                    it.copy(isRead = true)
                } else {
                    it
                }
            }
        }
        override suspend fun deleteNotificationsByTargetPost(postId: String) {
            notifications.value = notifications.value.filterNot { it.targetPostId == postId }
        }
        override suspend fun deleteNotificationsByActor(accountId: String) {
            notifications.value = notifications.value.filterNot { it.actorAccountId == accountId }
        }
        override suspend fun deleteNotificationsByRecipient(accountId: String) {
            notifications.value = notifications.value.filterNot { it.recipientAccountId == accountId }
        }
        override suspend fun deleteAllFollows() = follows.clear()
        override suspend fun deleteAllLikes() = likes.clear()
        override suspend fun deleteAllBookmarks() = bookmarks.clear()
        override suspend fun deleteAllNotifications() {
            notifications.value = emptyList()
        }
    }

    internal class FakeSafetyFlagDao : SafetyFlagDao {
        private val items = MutableStateFlow<List<SafetyFlagEntity>>(emptyList())
        override suspend fun upsert(flag: SafetyFlagEntity) {
            items.value = items.value.filterNot { it.id == flag.id } + flag
        }
        override suspend fun insertAllIgnore(flags: List<SafetyFlagEntity>) =
            flags.forEach { f -> if (items.value.none { it.id == f.id }) upsert(f) }
        override suspend fun getById(id: String) = items.value.firstOrNull { it.id == id }
        override fun observeAll() = items
        override suspend fun getAll() = items.value.sortedByDescending { it.createdAt }
        override suspend fun getActiveForPost(postId: String) =
            items.value.filter { it.postId == postId && it.status != "OVERTURNED" }
                .maxByOrNull { it.createdAt }
        override suspend fun getOverturnedForPost(postId: String, category: String, source: String) =
            items.value.filter {
                it.postId == postId && it.category == category &&
                    it.source == source && it.status == "OVERTURNED"
            }.maxByOrNull { it.createdAt }
        override suspend fun getAllUnprocessedReactions() =
            items.value.filter { !it.isReactionProcessed && it.reactionEligible }
                .sortedBy { it.createdAt }
        override suspend fun markReactionProcessed(id: String, reactionPostId: String?, reactedAt: Long) {
            items.value = items.value.map {
                if (it.id == id) {
                    it.copy(
                        isReactionProcessed = true,
                        reactionPostId = reactionPostId,
                        reactedAt = reactedAt,
                        updatedAt = reactedAt,
                    )
                } else {
                    it
                }
            }
        }
        override suspend fun markReactionProcessedWithSnapshot(
            id: String,
            reactionPostId: String?,
            reactedAt: Long,
            authorDisplayName: String?,
            authorHandle: String?,
            postContent: String?,
            postCreatedAt: Long?,
        ) {
            items.value = items.value.map {
                if (it.id == id) {
                    it.copy(
                        isReactionProcessed = true,
                        reactionPostId = reactionPostId,
                        reactedAt = reactedAt,
                        updatedAt = reactedAt,
                        reactionAuthorDisplayNameSnapshot = authorDisplayName,
                        reactionAuthorHandleSnapshot = authorHandle,
                        reactionPostContentSnapshot = postContent,
                        reactionPostCreatedAtSnapshot = postCreatedAt,
                    )
                } else {
                    it
                }
            }
        }
        override suspend fun deleteByPostId(postId: String) {
            items.value = items.value.filterNot { it.postId == postId }
        }
        override suspend fun deleteForAccount(accountId: String) {
            items.value = items.value.filterNot { it.authorAccountId == accountId }
        }
        override suspend fun deleteAll() {
            items.value = emptyList()
        }
    }

    internal class FakeMcpDao : McpDao {
        private val tokens = MutableStateFlow<List<McpAgentTokenEntity>>(emptyList())
        private val agentKeys = MutableStateFlow<List<McpAgentKeyEntity>>(emptyList())
        private val audits = MutableStateFlow<List<McpAuditLogEntity>>(emptyList())
        private val idempotency = mutableMapOf<Pair<String, String>, McpIdempotencyKeyEntity>()
        override suspend fun upsertToken(token: McpAgentTokenEntity) {
            tokens.value = tokens.value.filterNot { it.id == token.id } + token
        }
        override fun observeTokens() = tokens
        override suspend fun getAllTokens() = tokens.value
        override suspend fun getByTokenHash(hash: String) = tokens.value.firstOrNull { it.tokenHashSha256 == hash }
        override suspend fun getById(id: String) = tokens.value.firstOrNull { it.id == id }
        override suspend fun revokeToken(id: String) {
            tokens.value = tokens.value.map { if (it.id == id) it.copy(isRevoked = true) else it }
        }
        override suspend fun updateLastUsed(id: String, usedAt: Long) {
            tokens.value = tokens.value.map { if (it.id == id) it.copy(lastUsedAtEpochMs = usedAt) else it }
        }
        override suspend fun deleteTokensForAccount(accountId: String) {
            tokens.value = tokens.value.filterNot { it.boundAccountId == accountId }
        }
        override suspend fun insertAuditLog(log: McpAuditLogEntity) {
            audits.value = listOf(log) + audits.value
        }
        override fun observeAuditLogs(limit: Int) = audits
        override suspend fun getRecentAuditLogs(limit: Int) = audits.value.take(limit)
        override suspend fun countAuditLogs() = audits.value.size
        override suspend fun auditStatusCounts() =
            audits.value.groupingBy { it.status }.eachCount()
                .map { (status, count) -> McpAuditStatusCount(status, count.toLong()) }
                .sortedByDescending { it.count }
        override suspend fun upsertIdempotencyKey(entry: McpIdempotencyKeyEntity) {
            idempotency[entry.agentTokenId to entry.idempotencyKey] = entry
        }
        override suspend fun getIdempotencyKey(tokenId: String, key: String) = idempotency[tokenId to key]
        override suspend fun purgeOldIdempotencyKeys(olderThanMs: Long) {
            idempotency.entries.removeAll { it.value.createdAt < olderThanMs }
        }
        override suspend fun upsertAgentKey(key: McpAgentKeyEntity) {
            agentKeys.value = agentKeys.value.filterNot { it.id == key.id } + key
        }
        override fun observeAgentKeys() = agentKeys
        override suspend fun getAllAgentKeys() = agentKeys.value
        override suspend fun getAgentKeyById(id: String) = agentKeys.value.firstOrNull { it.id == id }
        override suspend fun getAgentKeyByFingerprint(fingerprint: String) =
            agentKeys.value.firstOrNull { it.fingerprintSha256 == fingerprint }
        override suspend fun revokeAgentKey(id: String) {
            agentKeys.value = agentKeys.value.map { if (it.id == id) it.copy(isRevoked = true) else it }
        }
        override suspend fun updateAgentKeyLastUsed(id: String, usedAt: Long) {
            agentKeys.value = agentKeys.value.map { if (it.id == id) it.copy(lastUsedAtEpochMs = usedAt) else it }
        }
        override suspend fun deleteAgentKeysForAccount(accountId: String) {
            agentKeys.value = agentKeys.value.filterNot { it.boundAccountId == accountId }
        }
        override suspend fun deleteAllAgentKeys() {
            agentKeys.value = emptyList()
        }
        override suspend fun deleteAllTokens() {
            tokens.value = emptyList()
        }
        override suspend fun deleteAllAuditLogs() {
            audits.value = emptyList()
        }
        override suspend fun deleteAllIdempotencyKeys() = idempotency.clear()
    }
}
