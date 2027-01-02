package com.solis.sns

import android.content.Context
import com.solis.sns.core.crypto.AndroidKeyStoreCrypto
import com.solis.sns.core.crypto.SecretCipher
import com.solis.sns.core.media.MediaStorage
import com.solis.sns.core.notification.SolisNotificationHelper
import com.solis.sns.core.time.Clock
import com.solis.sns.core.time.SystemClock
import com.solis.sns.core.update.AppUpdateManager
import com.solis.sns.data.export.DataExportManager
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
import com.solis.sns.data.local.prefs.AppPreferences
import com.solis.sns.data.update.GitHubAppUpdateClient
import com.solis.sns.domain.algorithm.AlgorithmSelfImprovementEngine
import com.solis.sns.domain.algorithm.FeedRankingEngine
import com.solis.sns.domain.algorithm.InteractionTracker
import com.solis.sns.domain.algorithm.PostAnalysisService
import com.solis.sns.domain.mention.MentionService
import com.solis.sns.domain.safety.ReportService
import com.solis.sns.domain.safety.SafetyFlagService
import com.solis.sns.domain.simulation.AiAccountGenerator
import com.solis.sns.domain.simulation.AiContentGenerator
import com.solis.sns.domain.simulation.AiImageGenerator
import com.solis.sns.domain.simulation.SimulationEngine
import com.solis.sns.mcp.McpAuthManager
import com.solis.sns.mcp.McpJsonRpcHandler
import com.solis.sns.mcp.McpNetworkMonitor
import com.solis.sns.mcp.McpRateLimiter
import com.solis.sns.mcp.McpRelayClient
import com.solis.sns.mcp.SolisMcpHttpServer
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Manual dependency-injection container holding all app-wide singletons.
 */
class SolisAppContainer(
    val appContext: Context,
) {
    val clock: Clock = SystemClock()
    val cipher: SecretCipher = AndroidKeyStoreCrypto()
    val preferences: AppPreferences = AppPreferences(appContext, cipher)
    val database: SolisDatabase = SolisDatabase.create(appContext)
    val mediaStorage: MediaStorage = MediaStorage(appContext)
    val notificationHelper: SolisNotificationHelper = SolisNotificationHelper(appContext)

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    val geminiProvider = GeminiProvider(httpClient)
    val anthropicProvider = AnthropicProvider(httpClient)
    val xaiGrokProvider = XaiGrokProvider(httpClient)
    val ideogramProvider = IdeogramProvider(httpClient)
    val openAiCompatibleProvider = OpenAiCompatibleProvider(httpClient)
    val moderationService = ModerationService(httpClient)

    val quotaManager = ApiQuotaManager(
        llmConfigDao = database.llmConfigDao(),
        apiUsageDao = database.apiUsageDao(),
        clock = clock,
    )

    val roleRoutingManager = ModelRoleRoutingManager(
        llmConfigDao = database.llmConfigDao(),
        clock = clock,
        onStaleBudgetPauseCheck = { quotaManager.healStaleBudgetPauses() },
    )

    val llmRouter = LlmRouter(
        llmConfigDao = database.llmConfigDao(),
        roleRoutingManager = roleRoutingManager,
        quotaManager = quotaManager,
        cipher = cipher,
        clock = clock,
        geminiProvider = geminiProvider,
        anthropicProvider = anthropicProvider,
        xaiGrokProvider = xaiGrokProvider,
        ideogramProvider = ideogramProvider,
        openAiCompatibleProvider = openAiCompatibleProvider,
        moderationService = moderationService,
        onCircuitBreakerTripped = { providerName, reason ->
            notificationHelper.notifySafetyAlert(
                title = "Solis 安全保護: $providerName を自動停止",
                body = "API保護のため $providerName を一時停止しました ($reason)",
            )
        },
        routeBlockHistoryDao = database.routeBlockHistoryDao(),
        apiUsageDao = database.apiUsageDao(),
        onRouteBlocked = { route, targetLabel, category ->
            notificationHelper.notifySafetyAlert(
                title = "Solis 遮断: $route",
                body = "$targetLabel へ送らず遮断しました ($category)。履歴は設定のモデレーション履歴で確認できます",
            )
        },
        moderationFallbackModelIdProvider = {
            preferences.current().moderationFallbackModelConfigId
        },
    )

    val feedRankingEngine = FeedRankingEngine()

    val mentionService = MentionService(
        accountDao = database.accountDao(),
        postDao = database.postDao(),
        mentionDao = database.mentionDao(),
        engagementDao = database.engagementDao(),
        notificationHelper = notificationHelper,
        clock = clock,
    )

    val safetyFlagService = SafetyFlagService(
        accountDao = database.accountDao(),
        postDao = database.postDao(),
        postAnalysisDao = database.postAnalysisDao(),
        engagementDao = database.engagementDao(),
        safetyFlagDao = database.safetyFlagDao(),
        router = llmRouter,
        mediaStorage = mediaStorage,
        mentionService = mentionService,
        clock = clock,
    )

    val reportService = ReportService(
        accountDao = database.accountDao(),
        postDao = database.postDao(),
        reportDao = database.postReportDao(),
        engagementDao = database.engagementDao(),
        safetyFlagService = safetyFlagService,
        router = llmRouter,
        mediaStorage = mediaStorage,
        notificationHelper = notificationHelper,
        clock = clock,
    ).also { service ->
        safetyFlagService.reportAppealReviewer = { flag, post, author, images ->
            service.reviewAppealForReportFlag(
                flag = flag,
                post = post,
                author = author,
                images = images,
                settings = preferences.current(),
            )
        }
    }

    val postAnalysisService = PostAnalysisService(
        postDao = database.postDao(),
        postAnalysisDao = database.postAnalysisDao(),
        accountDao = database.accountDao(),
        router = llmRouter,
        mediaStorage = mediaStorage,
        clock = clock,
        safetyFlagService = safetyFlagService,
        engagementDao = database.engagementDao(),
        notificationHelper = notificationHelper,
    )

    val interactionTracker = InteractionTracker(
        algorithmDao = database.algorithmDao(),
        postAnalysisDao = database.postAnalysisDao(),
        clock = clock,
    )

    val selfImprovementEngine = AlgorithmSelfImprovementEngine(
        algorithmDao = database.algorithmDao(),
        postAnalysisDao = database.postAnalysisDao(),
        postDao = database.postDao(),
        router = llmRouter,
        clock = clock,
    )

    val aiAccountGenerator = AiAccountGenerator(
        accountDao = database.accountDao(),
        roleRoutingManager = roleRoutingManager,
        router = llmRouter,
        clock = clock,
    )

    val aiImageGenerator = AiImageGenerator(
        router = llmRouter,
        mediaStorage = mediaStorage,
    )

    val aiContentGenerator = AiContentGenerator(
        accountDao = database.accountDao(),
        postDao = database.postDao(),
        postAnalysisDao = database.postAnalysisDao(),
        engagementDao = database.engagementDao(),
        apiUsageDao = database.apiUsageDao(),
        router = llmRouter,
        mediaStorage = mediaStorage,
        aiImageGenerator = aiImageGenerator,
        postAnalysisService = postAnalysisService,
        clock = clock,
        mentionService = mentionService,
        safetyFlagService = safetyFlagService,
    )

    val personaEvolution = com.solis.sns.domain.simulation.PersonaEvolution(
        accountDao = database.accountDao(),
    )

    val simulationEngine = SimulationEngine(
        accountDao = database.accountDao(),
        postDao = database.postDao(),
        postAnalysisDao = database.postAnalysisDao(),
        engagementDao = database.engagementDao(),
        mentionDao = database.mentionDao(),
        safetyFlagDao = database.safetyFlagDao(),
        postReportDao = database.postReportDao(),
        reportService = reportService,
        searchHistoryDao = database.searchHistoryDao(),
        algorithmDao = database.algorithmDao(),
        personaEvolution = personaEvolution,
        preferences = preferences,
        feedRankingEngine = feedRankingEngine,
        postAnalysisService = postAnalysisService,
        selfImprovementEngine = selfImprovementEngine,
        accountGenerator = aiAccountGenerator,
        contentGenerator = aiContentGenerator,
        notificationHelper = notificationHelper,
        clock = clock,
    )

    val dataExportManager = DataExportManager(
        db = database,
        mediaStorage = mediaStorage,
        clock = clock,
        cipher = cipher,
        preferences = preferences,
    )

    val mcpAuthManager = McpAuthManager(
        mcpDao = database.mcpDao(),
        accountDao = database.accountDao(),
        preferences = preferences,
        clock = clock,
    )

    val mcpRateLimiter = McpRateLimiter(clock)

    val mcpNetworkMonitor = McpNetworkMonitor(appContext)

    val mcpJsonRpcHandler = McpJsonRpcHandler(
        accountDao = database.accountDao(),
        postDao = database.postDao(),
        postAnalysisDao = database.postAnalysisDao(),
        engagementDao = database.engagementDao(),
        mentionDao = database.mentionDao(),
        mentionService = mentionService,
        mcpDao = database.mcpDao(),
        mediaStorage = mediaStorage,
        router = llmRouter,
        postAnalysisService = postAnalysisService,
        feedRankingEngine = feedRankingEngine,
        rateLimiter = mcpRateLimiter,
        preferences = preferences,
        notificationHelper = notificationHelper,
        clock = clock,
        safetyFlagService = safetyFlagService,
    )

    val appUpdateClient = GitHubAppUpdateClient(
        httpClient = httpClient,
        currentVersionName = BuildConfig.VERSION_NAME,
    )

    val appUpdateManager = AppUpdateManager(
        currentVersionName = BuildConfig.VERSION_NAME,
        clock = clock,
        fetchLatestRelease = { appUpdateClient.fetchLatestRelease() },
        fetchReleaseHistory = { appUpdateClient.fetchReleaseHistory() },
        downloadAndVerify = { release, dir, onProgress ->
            appUpdateClient.downloadAndVerify(release, dir, onProgress)
        },
        updateDirectoryProvider = { File(appContext.cacheDir, "updates") },
        isAutoCheckEnabled = { preferences.current().appUpdateAutoCheckEnabled },
        getLastNotifiedVersion = { preferences.current().appUpdateLastNotifiedVersion },
        setLastNotifiedVersion = { version ->
            preferences.update { it.copy(appUpdateLastNotifiedVersion = version) }
        },
    )

    val mcpServer = SolisMcpHttpServer(
        authManager = mcpAuthManager,
        rpcHandler = mcpJsonRpcHandler,
    )

    val mcpRelayClient = McpRelayClient(
        httpClient = httpClient,
        authManager = mcpAuthManager,
        rpcHandler = mcpJsonRpcHandler,
    )
}
