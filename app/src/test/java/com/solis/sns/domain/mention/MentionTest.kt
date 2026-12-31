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
