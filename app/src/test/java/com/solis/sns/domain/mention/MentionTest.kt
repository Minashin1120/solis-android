package com.solis.sns.domain.mention

import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.MentionEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MentionTest {

    private lateinit var db: SolisDatabase
    private val clock = FakeClock(1_767_200_000_000L)

    private fun account(id: String, handle: String, human: Boolean = false, external: Boolean = false) =
        AccountEntity(
            id = id,
            handle = handle,
            displayName = handle,
            isHumanOwner = human,
            isExternalAgent = external,
            createdAt = clock.nowMs(),
        )

    @Before
    fun setUp() {
        db = SolisDatabase.createInMemory(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `parser finds mentions and ignores emails and unknown punctuation`() {
        val occurrences = MentionParser.findOccurrences(
            "やあ @Alice と ＠bob_2、メールは a@example.com、@@carol は対象外、@dave_ さん",
        )
        assertEquals(listOf("alice", "bob_2", "dave"), occurrences.map { it.handle })
    }

    @Test
    fun `resolve excludes author unknown handles duplicates and caps at five`() {
        val accounts = listOf(account("me", "me")) + (1..8).map { account("a$it", "user$it") }
        val content = "@me @ghost " + (1..8).joinToString(" ") { "@user$it" } + " @user1"
        val resolved = MentionParser.resolveMentionedAccounts(content, "me", accounts)
        assertEquals(
            listOf("user1", "user2", "user3", "user4", "user5"),
            resolved.map { it.handle },
        )
    }

    @Test
    fun `active query detects mention being typed at cursor`() {
        assertEquals("ali", MentionParser.activeQuery("やあ @ali", 7)?.query)
        assertEquals("", MentionParser.activeQuery("やあ @", 4)?.query)
        assertTrue(MentionParser.activeQuery("mail a@b", 8) == null)
    }

    @Test
    fun `candidates exclude author and blocked and match handle prefix`() {
        val accounts = listOf(
            account("me", "me"),
            account("a1", "alice"),
            account("a2", "alina"),
            account("a3", "bob"),
            account("a4", "alicia").copy(isBlocked = true),
        )
        assertEquals(
            listOf("alice", "alina"),
            MentionParser.candidates("ali", "me", accounts).map { it.handle },
        )
        // Empty query (just typed @) lists everyone except author/blocked.
        assertEquals(
            listOf("alice", "alina", "bob"),
            MentionParser.candidates("", "me", accounts).map { it.handle },
        )
    }

    @Test
    fun `reaction probability is high then decays with repeats and mass mentions`() {
        val base = MentionReactionPolicy.reactionProbability(1, 0, 0)
        assertEquals(0.85, base, 1e-9)
        assertTrue(MentionReactionPolicy.reactionProbability(1, 2, 0) < base)
        assertTrue(MentionReactionPolicy.reactionProbability(5, 0, 0) < base)
        assertEquals(0.0, MentionReactionPolicy.reactionProbability(1, 5, 0), 1e-9)
        assertEquals(0.0, MentionReactionPolicy.reactionProbability(1, 0, 3), 1e-9)
        assertFalse(MentionReactionPolicy.isDue(0L, 10_000L, forceDue = false))
        assertTrue(MentionReactionPolicy.isDue(0L, 30_000L, forceDue = false))
    }

    @Test
    fun `declined roll revisits later with decaying probability`() {
        val base = MentionReactionPolicy.reactionProbability(1, 0, 0, attempt = 0)
        assertEquals(base * 0.5, MentionReactionPolicy.reactionProbability(1, 0, 0, attempt = 1), 1e-9)
        assertEquals(base * 0.25, MentionReactionPolicy.reactionProbability(1, 0, 0, attempt = 2), 1e-9)
        // Caps still win on revisits.
        assertEquals(0.0, MentionReactionPolicy.reactionProbability(1, 5, 0, attempt = 1), 1e-9)

        val created = 1_000_000L
        val first = MentionReactionPolicy.revisitAtMs(created, created, attemptsSoFar = 0, randomFraction = 0.0)
        assertEquals(created + MentionReactionPolicy.REVISIT_MIN_DELAY_MS, first)
        val last = MentionReactionPolicy.revisitAtMs(created, created, attemptsSoFar = 1, randomFraction = 1.0)
        assertEquals(created + MentionReactionPolicy.REVISIT_MAX_DELAY_MS, last)
        // Attempts exhausted: no more revisits.
        assertEquals(
            null,
            MentionReactionPolicy.revisitAtMs(
                created, created,
                attemptsSoFar = MentionReactionPolicy.MAX_REVISITS,
                randomFraction = 0.5,
            ),
        )
        // A revisit that would land past the 24-hour expiry is dropped.
        assertEquals(
            null,
            MentionReactionPolicy.revisitAtMs(
                created,
                created + MentionReactionPolicy.EXPIRY_MS - 60_000L,
                attemptsSoFar = 0,
                randomFraction = 0.0,
            ),
        )
        assertTrue(MentionReactionPolicy.isRevisitPending(created + 60_000L, created))
        assertFalse(MentionReactionPolicy.isRevisitPending(created, created))
        assertFalse(MentionReactionPolicy.isRevisitPending(null, created))
    }

    @Test
    fun `service stores mentions and notifies owner and external agent only`() = runTest {
        val owner = account("owner", "owner", human = true)
        val ai = account("ai1", "ai_one")
        val agent = account("agent", "agent", external = true)
        listOf(owner, ai, agent).forEach { db.accountDao().insert(it) }
        val post = PostEntity(
            id = "p1",
            authorId = ai.id,
            content = "@owner @agent @ai_one @ghost 見てる？",
            createdAt = clock.nowMs(),
        )
        db.postDao().upsert(post)
        val service = MentionService(
            accountDao = db.accountDao(),
            postDao = db.postDao(),
            mentionDao = db.mentionDao(),
            engagementDao = db.engagementDao(),
            notificationHelper = null,
            clock = clock,
        )
        val mentioned = service.recordMentions(post, ai, osNotificationsEnabled = false)
        assertEquals(listOf("owner", "agent"), mentioned.map { it.handle })
        assertEquals(2, db.mentionDao().getByPostId("p1").size)
        val notifications = db.engagementDao().getAllNotifications()
        assertEquals(2, notifications.size)
        assertTrue(notifications.all { it.type == "MENTION" })
        assertEquals(setOf("owner", "agent"), notifications.map { it.recipientAccountId }.toSet())

        // Reposts never re-notify.
        val repost = post.copy(id = "rp1", authorId = agent.id, repostOfPostId = "p1")
        db.postDao().upsert(repost)
        assertTrue(service.recordMentions(repost, agent, false).isEmpty())
        assertEquals(2, db.engagementDao().getAllNotifications().size)
    }

    @Test
    fun `reply to a resident queues them even without a mention`() = runTest {
        val owner = account("owner", "owner", human = true)
        val ai = account("ai1", "ai_one")
        val otherAi = account("ai2", "ai_two")
        listOf(owner, ai, otherAi).forEach { db.accountDao().insert(it) }
        val parent = PostEntity(
            id = "parent",
            authorId = ai.id,
            content = "今日はいい天気",
            createdAt = clock.nowMs(),
        )
        db.postDao().upsert(parent)
        val service = MentionService(
            accountDao = db.accountDao(),
            postDao = db.postDao(),
            mentionDao = db.mentionDao(),
            engagementDao = db.engagementDao(),
            notificationHelper = null,
            clock = clock,
        )

        // Owner reply without @handle: parent author is queued as REPLY,
        // and is not reported as an explicit mention.
        val reply = PostEntity(
            id = "reply1",
            authorId = owner.id,
            content = "ほんとだね",
            replyToPostId = parent.id,
            rootThreadPostId = parent.id,
            threadDepth = 1,
            createdAt = clock.nowMs(),
        )
        db.postDao().upsert(reply)
        assertTrue(service.recordMentions(reply, owner, false).isEmpty())
        val queued = db.mentionDao().getByPostId(reply.id)
        assertEquals(1, queued.size)
        assertEquals(ai.id, queued.single().mentionedAccountId)
        assertEquals("REPLY", queued.single().kind)
        assertFalse(queued.single().isReactionProcessed)
        // No notification row for the queued resident.
        assertTrue(db.engagementDao().getAllNotifications().isEmpty())

        // Explicit mention of the parent author stays a single MENTION row.
        val mentionReply = reply.copy(id = "reply2", content = "@ai_one ほんとだね")
        db.postDao().upsert(mentionReply)
        assertEquals(
            listOf("ai_one"),
            service.recordMentions(mentionReply, owner, false).map { it.handle },
        )
        val mentionQueued = db.mentionDao().getByPostId(mentionReply.id)
        assertEquals(1, mentionQueued.size)
        assertEquals("MENTION", mentionQueued.single().kind)

        // AI-to-AI reply queues the parent author the same way.
        val aiReply = reply.copy(id = "reply3", authorId = otherAi.id, content = "だね")
        db.postDao().upsert(aiReply)
        service.recordMentions(aiReply, otherAi, false)
        assertEquals("REPLY", db.mentionDao().getByPostId(aiReply.id).single().kind)

        // Self-reply and replies to the human owner are not queued.
        val selfReply = reply.copy(id = "reply4", authorId = ai.id, content = "追記")
        db.postDao().upsert(selfReply)
        service.recordMentions(selfReply, ai, false)
        assertTrue(db.mentionDao().getByPostId(selfReply.id).isEmpty())

        val ownerPost = PostEntity(
            id = "owner_post",
            authorId = owner.id,
            content = "やあ",
            createdAt = clock.nowMs(),
        )
        db.postDao().upsert(ownerPost)
        val toOwner = reply.copy(
            id = "reply5",
            authorId = ai.id,
            content = "やあ",
            replyToPostId = ownerPost.id,
            rootThreadPostId = ownerPost.id,
        )
        db.postDao().upsert(toOwner)
        service.recordMentions(toOwner, ai, false)
        assertTrue(db.mentionDao().getByPostId(toOwner.id).isEmpty())
    }

    @Test
    fun `cascade delete removes mentions written inside deleted account posts`() = runTest {
        val owner = account("owner", "owner", human = true)
        val aiA = account("ai_a", "ai_a")
        val aiB = account("ai_b", "ai_b")
        listOf(owner, aiA, aiB).forEach { db.accountDao().insert(it) }
        val post = PostEntity(
            id = "post_by_ai_a",
            authorId = aiA.id,
            content = "@ai_b 見て",
            createdAt = clock.nowMs(),
        )
        db.postDao().upsert(post)
        val service = MentionService(
            accountDao = db.accountDao(),
            postDao = db.postDao(),
            mentionDao = db.mentionDao(),
            engagementDao = db.engagementDao(),
            notificationHelper = null,
            clock = clock,
        )
        val mentioned = service.recordMentions(post, aiA, osNotificationsEnabled = false)
        assertEquals(listOf("ai_b"), mentioned.map { it.handle })
        assertEquals(1, db.mentionDao().getByPostId(post.id).size)

        assertTrue(db.deleteNonHumanAccountCascade(aiA.id))
        assertTrue(db.mentionDao().getByPostId(post.id).isEmpty())
        assertTrue(db.mentionDao().getAll().isEmpty())
    }

    @Test
    fun `unprocessed mention query is not capped at twenty entries`() = runTest {
        val ai = account("ai1", "ai_one")
        db.accountDao().insert(ai)
        db.mentionDao().insertAllIgnore(
            (1..25).map { i ->
                MentionEntity(
                    postId = "post_$i",
                    mentionedAccountId = ai.id,
                    createdAt = i.toLong(),
                )
            },
        )
        assertEquals(25, db.mentionDao().getAllUnprocessed().size)
    }

    @Test
    fun `agent notifications exclude self reply rows but keep safety flag notices`() = runTest {
        val owner = account("owner", "owner", human = true)
        val agent = account("agent", "agent", external = true)
        listOf(owner, agent).forEach { db.accountDao().insert(it) }
        val now = clock.nowMs()
        db.postDao().upsert(PostEntity("agent_post", agent.id, "エージェントの投稿", createdAt = now))
        db.postDao().upsert(PostEntity("owner_post", owner.id, "所有者の投稿", createdAt = now))
        db.engagementDao().insertNotifications(
            listOf(
                // Legacy self REPLY row: actor is the agent, target post is also authored by the agent, recipient NULL.
                NotificationEntity(
                    id = "legacy_self_reply",
                    type = "REPLY",
                    actorAccountId = agent.id,
                    recipientAccountId = null,
                    targetPostId = "agent_post",
                    createdAt = now + 1,
                ),
                // Safety flag notices intentionally use actor == recipient and must stay visible.
                NotificationEntity(
                    id = "agent_safety_flag",
                    type = "SAFETY_FLAG",
                    actorAccountId = agent.id,
                    recipientAccountId = agent.id,
                    targetPostId = "agent_post",
                    createdAt = now + 2,
                ),
                // Owner-targeted reply row is not addressed to the agent.
                NotificationEntity(
                    id = "owner_reply",
                    type = "REPLY",
                    actorAccountId = agent.id,
                    recipientAccountId = owner.id,
                    targetPostId = "owner_reply_post",
                    createdAt = now + 3,
                ),
            ),
        )
        val agentVisible = db.engagementDao().getNotificationsForAccount(agent.id, limit = 20)
        assertEquals(listOf("agent_safety_flag"), agentVisible.map { it.id })
        val ownerVisible = db.engagementDao().observeNotificationsForOwner(owner.id).first()
        assertEquals(
            setOf("legacy_self_reply", "owner_reply", "agent_safety_flag"),
            ownerVisible.map { it.id }.toSet(),
        )
    }

    @Test
    fun `owner notification fetch and read marking exclude external agent recipients`() = runTest {
        val owner = account("owner", "owner", human = true)
        val agent = account("agent", "agent", external = true)
        listOf(owner, agent).forEach { db.accountDao().insert(it) }
        val now = clock.nowMs()
        db.engagementDao().insertNotifications(
            listOf(
                NotificationEntity(
                    id = "legacy_reaction",
                    type = "LIKE",
                    actorAccountId = agent.id,
                    recipientAccountId = null,
                    createdAt = now,
                ),
                NotificationEntity(
                    id = "owner_mention",
                    type = "MENTION",
                    actorAccountId = agent.id,
                    recipientAccountId = owner.id,
                    targetPostId = "p1",
                    createdAt = now + 1,
                ),
                NotificationEntity(
                    id = "agent_mention",
                    type = "MENTION",
                    actorAccountId = owner.id,
                    recipientAccountId = agent.id,
                    targetPostId = "p2",
                    createdAt = now + 2,
                ),
            ),
        )

        val ownerVisible = db.engagementDao().observeNotificationsForOwner(owner.id).first()
        assertEquals(setOf("legacy_reaction", "owner_mention"), ownerVisible.map { it.id }.toSet())

        db.engagementDao().markOwnerNotificationsRead(owner.id)
        val all = db.engagementDao().getAllNotifications().associateBy { it.id }
        assertTrue(all.getValue("legacy_reaction").isRead)
        assertTrue(all.getValue("owner_mention").isRead)
        assertFalse(all.getValue("agent_mention").isRead)

        val agentVisible = db.engagementDao().getNotificationsForAccount(agent.id, limit = 10)
        assertEquals(listOf("agent_mention"), agentVisible.map { it.id })
    }
}
