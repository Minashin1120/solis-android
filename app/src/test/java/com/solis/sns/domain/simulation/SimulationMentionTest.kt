package com.solis.sns.domain.simulation

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.solis.sns.core.crypto.InMemorySecretCipher
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.time.FakeClock
import com.solis.sns.data.llm.ApiQuotaManager
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.llm.ModelRoleRoutingManager
import com.solis.sns.data.llm.provider.AnthropicProvider
import com.solis.sns.data.llm.provider.GeminiProvider
import com.solis.sns.data.llm.provider.ModerationService
import com.solis.sns.data.llm.provider.OpenAiCompatibleProvider
import com.solis.sns.data.llm.provider.IdeogramProvider
import com.solis.sns.data.llm.provider.XaiGrokProvider
import com.solis.sns.data.local.SolisDatabase
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.prefs.AppPreferences
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.AlgorithmSelfImprovementEngine
import com.solis.sns.domain.algorithm.FeedRankingEngine
import com.solis.sns.domain.algorithm.PostAnalysisService
import com.solis.sns.domain.mention.MentionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SimulationMentionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: SolisDatabase
    private lateinit var mediaStorage: MediaStorage
    private lateinit var prefs: AppPreferences
    private lateinit var prefsScope: CoroutineScope
    private val clock = FakeClock(1_767_200_000_000L)

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        db = SolisDatabase.createInMemory(context)
        mediaStorage = MediaStorage(File(tempFolder.newFolder(), "media"))
        prefsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefsFile = File(tempFolder.root, "prefs.preferences_pb")
        prefs = AppPreferences(
            PreferenceDataStoreFactory.create(scope = prefsScope) { prefsFile },
            InMemorySecretCipher(),
        )
    }

    @After
    fun tearDown() {
        prefsScope.cancel()
        db.close()
    }

    private fun mentionService() = MentionService(
        accountDao = db.accountDao(),
        postDao = db.postDao(),
        mentionDao = db.mentionDao(),
        engagementDao = db.engagementDao(),
        notificationHelper = null,
        clock = clock,
    )

    private fun buildEngine(random: Random = Random(0)): SimulationEngine {
        val http = OkHttpClient()
        val routing = ModelRoleRoutingManager(db.llmConfigDao(), clock)
        val router = LlmRouter(
            llmConfigDao = db.llmConfigDao(),
            roleRoutingManager = routing,
            quotaManager = ApiQuotaManager(db.llmConfigDao(), db.apiUsageDao(), clock),
            cipher = InMemorySecretCipher(),
            clock = clock,
            geminiProvider = GeminiProvider(http),
            anthropicProvider = AnthropicProvider(http),
            xaiGrokProvider = XaiGrokProvider(http),
            ideogramProvider = IdeogramProvider(http),
            openAiCompatibleProvider = OpenAiCompatibleProvider(http),
            moderationService = ModerationService(http),
        )
        val postAnalysisService = PostAnalysisService(
            postDao = db.postDao(),
            postAnalysisDao = db.postAnalysisDao(),
            accountDao = db.accountDao(),
            router = router,
            mediaStorage = mediaStorage,
            clock = clock,
        )
        val selfImprovement = AlgorithmSelfImprovementEngine(
            algorithmDao = db.algorithmDao(),
            postAnalysisDao = db.postAnalysisDao(),
            router = router,
            clock = clock,
        )
        val accountGenerator = AiAccountGenerator(
            accountDao = db.accountDao(),
            roleRoutingManager = routing,
            router = router,
            clock = clock,
        )
        val contentGenerator = AiContentGenerator(
            accountDao = db.accountDao(),
            postDao = db.postDao(),
            postAnalysisDao = db.postAnalysisDao(),
            engagementDao = db.engagementDao(),
            apiUsageDao = db.apiUsageDao(),
            router = router,
            mediaStorage = mediaStorage,
            aiImageGenerator = AiImageGenerator(router, mediaStorage),
            postAnalysisService = postAnalysisService,
            clock = clock,
            mentionService = mentionService(),
        )
        return SimulationEngine(
            accountDao = db.accountDao(),
            postDao = db.postDao(),
            postAnalysisDao = db.postAnalysisDao(),
            engagementDao = db.engagementDao(),
            mentionDao = db.mentionDao(),
            searchHistoryDao = db.searchHistoryDao(),
            preferences = prefs,
            feedRankingEngine = FeedRankingEngine(),
            postAnalysisService = postAnalysisService,
            selfImprovementEngine = selfImprovement,
            accountGenerator = accountGenerator,
            contentGenerator = contentGenerator,
            notificationHelper = null,
            clock = clock,
            random = random,
        )
    }

    @Test
    fun `pending mention processing is not blocked by more than twenty inactive resident mentions`() = runTest {
        val base = clock.nowMs()
        val owner = AccountEntity(
            id = "owner",
            handle = "owner",
            displayName = "Owner",
            isHumanOwner = true,
            createdAt = base,
        )
        val inactiveAi = AccountEntity(
            id = "ai_inactive",
            handle = "inactive_ai",
            displayName = "Inactive",
            activeHoursJson = "[]",
            createdAt = base,
        )
        val activeAi = AccountEntity(
            id = "ai_active",
            handle = "active_ai",
            displayName = "Active",
            activeHoursJson = "[${clock.currentHourOfDay()}]",
            createdAt = base,
        )
        listOf(owner, inactiveAi, activeAi).forEach { db.accountDao().insert(it) }

        val service = mentionService()
        clock.setMs(base - 120_000L)
        repeat(25) { i ->
            clock.advanceMs(1L)
            val post = PostEntity(
                id = "old_$i",
                authorId = owner.id,
                content = "@inactive_ai ping $i",
                createdAt = clock.nowMs(),
            )
            db.postDao().upsert(post)
            service.recordMentions(post, owner, osNotificationsEnabled = false)
        }
        clock.setMs(base)
        val activePost = PostEntity(
            id = "active_post",
            authorId = owner.id,
            content = "@active_ai hello",
            createdAt = clock.nowMs(),
        )
        db.postDao().upsert(activePost)
        service.recordMentions(activePost, owner, osNotificationsEnabled = false)
        clock.advanceMs(60_000L)

        val settings = SolisSettings(
            globalSimulationPaused = false,
            timeOfDaySyncEnabled = true,
        )
        // Probability roll declines: the active mention is not consumed
        // but scheduled for a later revisit, without needing a model.
        val neverReact = object : Random() {
            override fun nextBits(bitCount: Int): Int = (1 shl bitCount) - 1
        }
        val engine = buildEngine(neverReact)
        val created = engine.processPendingMentions(
            settings = settings,
            manualTrigger = false,
            forceDue = false,
            limit = 3,
        )
        assertEquals(0, created)
        val scheduled = db.mentionDao().getByPostId(activePost.id).single()
        assertFalse(scheduled.isReactionProcessed)
        assertEquals(1, scheduled.reactionAttempts)
        assertTrue((scheduled.nextReactionAt ?: 0L) > clock.nowMs())
        assertEquals(26, db.mentionDao().getAllUnprocessed().size)

        // Before the revisit time the row is not re-rolled, even on the
        // short-delay priority pass.
        engine.processPendingMentions(
            settings = settings,
            manualTrigger = false,
            forceDue = true,
            limit = 3,
        )
        assertEquals(1, db.mentionDao().getByPostId(activePost.id).single().reactionAttempts)

        // After the revisit time it is rolled again (declines again), and
        // once attempts are exhausted the row is finally consumed.
        val noSync = SolisSettings(globalSimulationPaused = false, timeOfDaySyncEnabled = false)
        clock.advanceMs(4 * 60 * 60 * 1000L)
        engine.processPendingMentions(settings = noSync, manualTrigger = false, forceDue = false, limit = 30)
        val second = db.mentionDao().getByPostId(activePost.id).single()
        assertFalse(second.isReactionProcessed)
        assertEquals(2, second.reactionAttempts)
        clock.advanceMs(4 * 60 * 60 * 1000L)
        engine.processPendingMentions(settings = noSync, manualTrigger = false, forceDue = false, limit = 30)
        assertTrue(db.mentionDao().getByPostId(activePost.id).single().isReactionProcessed)
    }

    @Test
    fun `reply reaction stays queued when generation fails`() = runTest {
        val base = clock.nowMs()
        val owner = AccountEntity(
            id = "owner",
            handle = "owner",
            displayName = "Owner",
            isHumanOwner = true,
            createdAt = base,
        )
        val ai = AccountEntity(
            id = "ai1",
            handle = "ai_one",
            displayName = "AI One",
            activeHoursJson = "[${clock.currentHourOfDay()}]",
            createdAt = base,
        )
        listOf(owner, ai).forEach { db.accountDao().insert(it) }
        val parent = PostEntity(
            id = "parent",
            authorId = ai.id,
            content = "今日はいい天気",
            createdAt = base,
        )
        db.postDao().upsert(parent)
        val reply = PostEntity(
            id = "reply1",
            authorId = owner.id,
            content = "ほんとだね",
            replyToPostId = parent.id,
            rootThreadPostId = parent.id,
            threadDepth = 1,
            createdAt = base,
        )
        db.postDao().upsert(reply)
        mentionService().recordMentions(reply, owner, osNotificationsEnabled = false)
        assertEquals("REPLY", db.mentionDao().getByPostId(reply.id).single().kind)
        clock.advanceMs(60_000L)

        // No provider is configured, so generation fails; the queue row
        // must survive for a later retry instead of being consumed.
        val alwaysReact = object : Random() {
            override fun nextBits(bitCount: Int): Int = 0
        }
        val created = buildEngine(alwaysReact).processPendingMentions(
            settings = SolisSettings(
                globalSimulationPaused = false,
                timeOfDaySyncEnabled = true,
            ),
            manualTrigger = false,
            forceDue = false,
            limit = 3,
        )
        assertEquals(0, created)
        assertFalse(db.mentionDao().getByPostId(reply.id).single().isReactionProcessed)
    }
}
