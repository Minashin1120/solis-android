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
        mentionDao = db.mentionDao(),
        engagementDao = db.engagementDao(),
        notificationHelper = null,
        clock = clock,
    )

    private fun buildEngine(): SimulationEngine {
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
            random = Random(0),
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
        val created = buildEngine().processPendingMentions(
            settings = settings,
            manualTrigger = false,
            forceDue = false,
            limit = 3,
        )
        assertEquals(0, created)
        assertTrue(db.mentionDao().getByPostId(activePost.id).single().isReactionProcessed)
        assertEquals(25, db.mentionDao().getAllUnprocessed().size)
    }
}
