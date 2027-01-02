package com.solis.sns.data.export

import com.solis.sns.data.llm.LlmEffort
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import com.solis.sns.data.local.prefs.ActivityPace
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.data.local.prefs.SearchTopicStrength
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.data.local.prefs.SpiceMode
import com.solis.sns.data.local.prefs.ThemeMode
import kotlinx.serialization.Serializable

/**
 * Configuration/secret part of a backup. Present only inside the
 * password-encrypted export (`EncryptedExportCrypto`) when the LLM-config,
 * secrets, or app-settings category was selected; secret fields stay empty
 * unless the secrets category was selected.
 *
 * MCP bearer tokens are stored on-device as SHA-256 hashes only, so the
 * plaintext token cannot be exported — but restoring the hash (together with
 * the Device Instance ID) makes the token the agent already holds valid
 * again on the restored install. Registered Ed25519 public keys restore the
 * same way; the private key never enters Solis.
 */
@Serializable
data class ExportSecrets(
    val providers: List<ExportProvider> = emptyList(),
    val models: List<ExportModel> = emptyList(),
    val mcpTokens: List<ExportMcpToken> = emptyList(),
    val mcpAgentKeys: List<ExportMcpAgentKey> = emptyList(),
    val deviceInstanceId: String? = null,
    /** Phone-side relay secret; only ever inside the encrypted container. */
    val mcpRelaySecret: String = "",
    /** Active feed prompt tuning state; exported when ALGORITHM_LEARNING is selected. */
    val feedTuningJson: String? = null,
    val settings: ExportSettings? = null,
)

@Serializable
data class ExportProvider(
    val id: String,
    val providerType: String,
    val displayName: String,
    val baseUrl: String,
    /** Plaintext API key; only ever inside the encrypted container. */
    val apiKey: String,
    val isEnabled: Boolean = true,
    val tokenLimit: Long? = null,
    val costLimitUsd: Double? = null,
    val budgetPauseDurationMinutes: Int = 1440,
    val budgetPausedUntilEpochMs: Long? = null,
    val budgetWindowStartEpochMs: Long = 0L,
    val circuitBrokenReason: String? = null,
    val createdAt: Long,
) {
    fun toEntity(encryptedApiKey: String): LlmProviderEntity = LlmProviderEntity(
        id = id,
        providerType = providerType,
        displayName = displayName,
        baseUrl = baseUrl,
        encryptedApiKey = encryptedApiKey,
        isEnabled = isEnabled,
        tokenLimit = tokenLimit,
        costLimitUsd = costLimitUsd,
        budgetPauseDurationMinutes = budgetPauseDurationMinutes,
        budgetPausedUntilEpochMs = budgetPausedUntilEpochMs,
        budgetWindowStartEpochMs = budgetWindowStartEpochMs,
        circuitBrokenReason = circuitBrokenReason,
        createdAt = createdAt,
    )

    companion object {
        fun fromEntity(entity: LlmProviderEntity, apiKeyPlain: String): ExportProvider =
            ExportProvider(
                id = entity.id,
                providerType = entity.providerType,
                displayName = entity.displayName,
                baseUrl = entity.baseUrl,
                apiKey = apiKeyPlain,
                isEnabled = entity.isEnabled,
                tokenLimit = entity.tokenLimit,
                costLimitUsd = entity.costLimitUsd,
                budgetPauseDurationMinutes = entity.budgetPauseDurationMinutes,
                budgetPausedUntilEpochMs = entity.budgetPausedUntilEpochMs,
                budgetWindowStartEpochMs = entity.budgetWindowStartEpochMs,
                circuitBrokenReason = entity.circuitBrokenReason,
                createdAt = entity.createdAt,
            )
    }
}

@Serializable
data class ExportModel(
    val id: String,
    val providerId: String,
    val modelId: String,
    val displayName: String,
    val modelCapability: String,
    val supportsVision: Boolean = true,
    val disableThinkingForFastTasks: Boolean = true,
    val inputPricePerMillionUsd: Double = 0.5,
    val outputPricePerMillionUsd: Double = 1.5,
    val pricePerImageUsd: Double = 0.0,
    val isEnabled: Boolean = true,
    val isPreset: Boolean = true,
) {
    fun toEntity(): LlmModelConfigEntity = LlmModelConfigEntity(
        id = id,
        providerId = providerId,
        modelId = modelId,
        displayName = displayName,
        modelCapability = modelCapability,
        supportsVision = supportsVision,
        disableThinkingForFastTasks = disableThinkingForFastTasks,
        inputPricePerMillionUsd = inputPricePerMillionUsd,
        outputPricePerMillionUsd = outputPricePerMillionUsd,
        pricePerImageUsd = pricePerImageUsd,
        isEnabled = isEnabled,
        isPreset = isPreset,
    )

    companion object {
        fun fromEntity(entity: LlmModelConfigEntity): ExportModel = ExportModel(
            id = entity.id,
            providerId = entity.providerId,
            modelId = entity.modelId,
            displayName = entity.displayName,
            modelCapability = entity.modelCapability,
            supportsVision = entity.supportsVision,
            disableThinkingForFastTasks = entity.disableThinkingForFastTasks,
            inputPricePerMillionUsd = entity.inputPricePerMillionUsd,
            outputPricePerMillionUsd = entity.outputPricePerMillionUsd,
            pricePerImageUsd = entity.pricePerImageUsd,
            isEnabled = entity.isEnabled,
            isPreset = entity.isPreset,
        )
    }
}

@Serializable
data class ExportMcpToken(
    val id: String,
    val agentName: String,
    val boundAccountId: String,
    val tokenHashSha256: String,
    val tokenPrefix: String,
    val scopesJson: String,
    val rateLimitPerMin: Int,
    val writeRateLimitPerMin: Int,
    val dailyPostLimit: Int,
    val isRevoked: Boolean,
    val expiresAtEpochMs: Long? = null,
    val lastUsedAtEpochMs: Long? = null,
    val createdAt: Long,
) {
    fun toEntity(boundAccountId: String = this.boundAccountId): McpAgentTokenEntity =
        McpAgentTokenEntity(
            id = id,
            agentName = agentName,
            boundAccountId = boundAccountId,
            tokenHashSha256 = tokenHashSha256,
            tokenPrefix = tokenPrefix,
            scopesJson = scopesJson,
            rateLimitPerMin = rateLimitPerMin,
            writeRateLimitPerMin = writeRateLimitPerMin,
            dailyPostLimit = dailyPostLimit,
            isRevoked = isRevoked,
            expiresAtEpochMs = expiresAtEpochMs,
            lastUsedAtEpochMs = lastUsedAtEpochMs,
            createdAt = createdAt,
        )

    companion object {
        fun fromEntity(entity: McpAgentTokenEntity): ExportMcpToken = ExportMcpToken(
            id = entity.id,
            agentName = entity.agentName,
            boundAccountId = entity.boundAccountId,
            tokenHashSha256 = entity.tokenHashSha256,
            tokenPrefix = entity.tokenPrefix,
            scopesJson = entity.scopesJson,
            rateLimitPerMin = entity.rateLimitPerMin,
            writeRateLimitPerMin = entity.writeRateLimitPerMin,
            dailyPostLimit = entity.dailyPostLimit,
            isRevoked = entity.isRevoked,
            expiresAtEpochMs = entity.expiresAtEpochMs,
            lastUsedAtEpochMs = entity.lastUsedAtEpochMs,
            createdAt = entity.createdAt,
        )
    }
}

@Serializable
data class ExportMcpAgentKey(
    val id: String,
    val agentName: String,
    val boundAccountId: String,
    val publicKeyEd25519: String,
    val fingerprintSha256: String,
    val scopesJson: String,
    val rateLimitPerMin: Int,
    val writeRateLimitPerMin: Int,
    val dailyPostLimit: Int,
    val isRevoked: Boolean,
    val expiresAtEpochMs: Long? = null,
    val lastUsedAtEpochMs: Long? = null,
    val createdAt: Long,
) {
    fun toEntity(boundAccountId: String = this.boundAccountId): McpAgentKeyEntity =
        McpAgentKeyEntity(
            id = id,
            agentName = agentName,
            boundAccountId = boundAccountId,
            publicKeyEd25519 = publicKeyEd25519,
            fingerprintSha256 = fingerprintSha256,
            scopesJson = scopesJson,
            rateLimitPerMin = rateLimitPerMin,
            writeRateLimitPerMin = writeRateLimitPerMin,
            dailyPostLimit = dailyPostLimit,
            isRevoked = isRevoked,
            expiresAtEpochMs = expiresAtEpochMs,
            lastUsedAtEpochMs = lastUsedAtEpochMs,
            createdAt = createdAt,
        )

    companion object {
        fun fromEntity(entity: McpAgentKeyEntity): ExportMcpAgentKey = ExportMcpAgentKey(
            id = entity.id,
            agentName = entity.agentName,
            boundAccountId = entity.boundAccountId,
            publicKeyEd25519 = entity.publicKeyEd25519,
            fingerprintSha256 = entity.fingerprintSha256,
            scopesJson = entity.scopesJson,
            rateLimitPerMin = entity.rateLimitPerMin,
            writeRateLimitPerMin = entity.writeRateLimitPerMin,
            dailyPostLimit = entity.dailyPostLimit,
            isRevoked = entity.isRevoked,
            expiresAtEpochMs = entity.expiresAtEpochMs,
            lastUsedAtEpochMs = entity.lastUsedAtEpochMs,
            createdAt = entity.createdAt,
        )
    }
}

/** Serializable mirror of [SolisSettings] (enums as names). */
@Serializable
data class ExportSettings(
    val acceptedTosVersion: Int = 0,
    val confirmedAge18Plus: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val debugMode: Boolean = false,
    val showBookmarkersInEngagement: Boolean = false,
    val themeMode: String = ThemeMode.SYSTEM.name,
    val uiRefreshMode: Boolean = false,
    val globalSimulationPaused: Boolean = false,
    val activityPace: String = ActivityPace.NORMAL.name,
    val maxAiResidents: Int = 50,
    val timeOfDaySyncEnabled: Boolean = true,
    val spiceMode: String = SpiceMode.AUTO_POPULATION.name,
    val customSpicePercent: Int = 15,
    val aggressionPercent: Int = 30,
    val rebuttalPercent: Int = 30,
    val nsfwPercent: Int = 0,
    val adultImageBlurEnabled: Boolean = true,
    val abusiveResidentPercent: Int = 10,
    val maxAggressionLevel: Int = 3,
    val enabledSpiceArchetypes: List<String> = SolisSettings.DEFAULT_SPICE_ARCHETYPES.toList(),
    val aiBrowseForYouPercent: Int = 75,
    val aiBrowseFollowingPercent: Int = 15,
    val aiBrowseSearchPercent: Int = 10,
    val humanPostZeroReactionBaseRate: Double = 0.65,
    val aiReactionCandidateCount: Int = 5,
    val viralMaxRepliesPerPost: Int = 25,
    val viralMaxRepostsPerPost: Int = 30,
    val maxThreadDepth: Int = 4,
    val maxVisionImagesPerPost: Int = 4,
    val aiReadsHumanBio: Boolean = true,
    val aiImagePostEnabled: Boolean = false,
    val aiImagePostProbabilityPercent: Int = 10,
    val dwellTimeLearningEnabled: Boolean = true,
    val selfImproveMinInteractions: Int = 20,
    val selfImproveIntervalHours: Int = 24,
    val searchHistoryDeferredGenEnabled: Boolean = true,
    val searchTopicStrength: String = SearchTopicStrength.WEAK.name,
    val dailyApiCallLimit: Int = 120,
    val humanReservePercent: Int = 20,
    val allowBackgroundOnMobileData: Boolean = false,
    val snsOsNotificationsEnabled: Boolean = true,
    val lastSimulationEpochMs: Long = 0L,
    val lastSelfImproveEpochMs: Long = 0L,
    val mcpServerEnabled: Boolean = false,
    val mcpBindMode: String = McpBindMode.LOCALHOST_ONLY.name,
    val mcpPort: Int = 8765,
    /** Relay URL; the phone relay secret rides separately inside ExportSecrets when SECRETS is selected. */
    val mcpRelayUrl: String = "",
    val settingsChatBudgetSeparated: Boolean = false,
    val settingsChatDailyCallLimit: Int = SolisSettings.DEFAULT_SETTINGS_CHAT_DAILY_CALL_LIMIT,
    val settingsChatModelConfigId: String? = null,
    val feedPromptModelConfigId: String? = null,
    val reportReviewModelConfigId: String? = null,
    val moderationFallbackModelConfigId: String? = null,
    val feedTuningJson: String = "",
    val feedBackfillEnabled: Boolean = true,
    val feedBackfillMaxPerAdjustment: Int = 5,
    val feedBackfillLookbackHours: Int = 72,
    val appUpdateAutoCheckEnabled: Boolean = true,
    val appUpdateLastNotifiedVersion: String = "",
    val llmEffortGlobal: String = LlmEffort.DEFAULT.name,
    val llmEffortGeneration: String = LlmEffort.DEFAULT.name,
    val llmEffortAnalysis: String = LlmEffort.DEFAULT.name,
    val llmEffortSelfImprovement: String = LlmEffort.DEFAULT.name,
    val llmEffortSettingsChat: String = LlmEffort.DEFAULT.name,
) {
    fun toSettings(): SolisSettings = SolisSettings(
        acceptedTosVersion = acceptedTosVersion,
        confirmedAge18Plus = confirmedAge18Plus,
        onboardingCompleted = onboardingCompleted,
        debugMode = debugMode,
        showBookmarkersInEngagement = showBookmarkersInEngagement,
        themeMode = enumOrDefault(themeMode, ThemeMode.SYSTEM),
        uiRefreshMode = uiRefreshMode,
        globalSimulationPaused = globalSimulationPaused,
        activityPace = enumOrDefault(activityPace, ActivityPace.NORMAL),
        maxAiResidents = maxAiResidents,
        timeOfDaySyncEnabled = timeOfDaySyncEnabled,
        spiceMode = enumOrDefault(spiceMode, SpiceMode.AUTO_POPULATION),
        customSpicePercent = customSpicePercent,
        aggressionPercent = aggressionPercent.coerceIn(0, 100),
        rebuttalPercent = rebuttalPercent.coerceIn(0, 100),
        nsfwPercent = nsfwPercent.coerceIn(0, 100),
        adultImageBlurEnabled = adultImageBlurEnabled,
        abusiveResidentPercent = abusiveResidentPercent.coerceIn(0, 100),
        maxAggressionLevel = maxAggressionLevel.coerceIn(0, 3),
        enabledSpiceArchetypes = enabledSpiceArchetypes.toSet(),
        aiBrowseForYouPercent = aiBrowseForYouPercent,
        aiBrowseFollowingPercent = aiBrowseFollowingPercent,
        aiBrowseSearchPercent = aiBrowseSearchPercent,
        humanPostZeroReactionBaseRate = humanPostZeroReactionBaseRate,
        aiReactionCandidateCount = aiReactionCandidateCount.coerceIn(1, 20),
        viralMaxRepliesPerPost = viralMaxRepliesPerPost,
        viralMaxRepostsPerPost = viralMaxRepostsPerPost,
        maxThreadDepth = maxThreadDepth,
        maxVisionImagesPerPost = maxVisionImagesPerPost.coerceIn(1, 4),
        aiReadsHumanBio = aiReadsHumanBio,
        aiImagePostEnabled = aiImagePostEnabled,
        aiImagePostProbabilityPercent = aiImagePostProbabilityPercent.coerceIn(0, 100),
        dwellTimeLearningEnabled = dwellTimeLearningEnabled,
        selfImproveMinInteractions = selfImproveMinInteractions.coerceAtLeast(5),
        selfImproveIntervalHours = selfImproveIntervalHours.coerceAtLeast(1),
        searchHistoryDeferredGenEnabled = searchHistoryDeferredGenEnabled,
        searchTopicStrength = enumOrDefault(searchTopicStrength, SearchTopicStrength.WEAK),
        dailyApiCallLimit = dailyApiCallLimit.coerceAtLeast(0),
        humanReservePercent = humanReservePercent.coerceIn(0, 50),
        allowBackgroundOnMobileData = allowBackgroundOnMobileData,
        snsOsNotificationsEnabled = snsOsNotificationsEnabled,
        lastSimulationEpochMs = lastSimulationEpochMs,
        lastSelfImproveEpochMs = lastSelfImproveEpochMs,
        mcpServerEnabled = mcpServerEnabled,
        mcpBindMode = enumOrDefault(mcpBindMode, McpBindMode.LOCALHOST_ONLY),
        mcpPort = mcpPort.coerceIn(1024, 65535),
        mcpRelayUrl = mcpRelayUrl,
        settingsChatBudgetSeparated = settingsChatBudgetSeparated,
        settingsChatDailyCallLimit = if (settingsChatDailyCallLimit <= 0) {
            SolisSettings.DEFAULT_SETTINGS_CHAT_DAILY_CALL_LIMIT
        } else {
            settingsChatDailyCallLimit.coerceIn(1, 1000)
        },
        settingsChatModelConfigId = settingsChatModelConfigId,
        feedPromptModelConfigId = feedPromptModelConfigId,
        reportReviewModelConfigId = reportReviewModelConfigId,
        moderationFallbackModelConfigId = moderationFallbackModelConfigId,
        feedTuningJson = feedTuningJson,
        feedBackfillEnabled = feedBackfillEnabled,
        feedBackfillMaxPerAdjustment = feedBackfillMaxPerAdjustment.coerceIn(0, 20),
        feedBackfillLookbackHours = feedBackfillLookbackHours.coerceIn(1, 720),
        appUpdateAutoCheckEnabled = appUpdateAutoCheckEnabled,
        appUpdateLastNotifiedVersion = appUpdateLastNotifiedVersion,
        llmEffortGlobal = enumOrDefault(llmEffortGlobal, LlmEffort.DEFAULT),
        llmEffortGeneration = enumOrDefault(llmEffortGeneration, LlmEffort.DEFAULT),
        llmEffortAnalysis = enumOrDefault(llmEffortAnalysis, LlmEffort.DEFAULT),
        llmEffortSelfImprovement = enumOrDefault(llmEffortSelfImprovement, LlmEffort.DEFAULT),
        llmEffortSettingsChat = enumOrDefault(llmEffortSettingsChat, LlmEffort.DEFAULT),
    )

    companion object {
        fun fromSettings(settings: SolisSettings): ExportSettings = ExportSettings(
            acceptedTosVersion = settings.acceptedTosVersion,
            confirmedAge18Plus = settings.confirmedAge18Plus,
            onboardingCompleted = settings.onboardingCompleted,
            debugMode = settings.debugMode,
            showBookmarkersInEngagement = settings.showBookmarkersInEngagement,
            themeMode = settings.themeMode.name,
            uiRefreshMode = settings.uiRefreshMode,
            globalSimulationPaused = settings.globalSimulationPaused,
            activityPace = settings.activityPace.name,
            maxAiResidents = settings.maxAiResidents,
            timeOfDaySyncEnabled = settings.timeOfDaySyncEnabled,
            spiceMode = settings.spiceMode.name,
            customSpicePercent = settings.customSpicePercent,
            aggressionPercent = settings.aggressionPercent,
            rebuttalPercent = settings.rebuttalPercent,
            nsfwPercent = settings.nsfwPercent,
            adultImageBlurEnabled = settings.adultImageBlurEnabled,
            abusiveResidentPercent = settings.abusiveResidentPercent,
            maxAggressionLevel = settings.maxAggressionLevel,
            enabledSpiceArchetypes = settings.enabledSpiceArchetypes.toList(),
            aiBrowseForYouPercent = settings.aiBrowseForYouPercent,
            aiBrowseFollowingPercent = settings.aiBrowseFollowingPercent,
            aiBrowseSearchPercent = settings.aiBrowseSearchPercent,
            humanPostZeroReactionBaseRate = settings.humanPostZeroReactionBaseRate,
            aiReactionCandidateCount = settings.aiReactionCandidateCount,
            viralMaxRepliesPerPost = settings.viralMaxRepliesPerPost,
            viralMaxRepostsPerPost = settings.viralMaxRepostsPerPost,
            maxThreadDepth = settings.maxThreadDepth,
            maxVisionImagesPerPost = settings.maxVisionImagesPerPost,
            aiReadsHumanBio = settings.aiReadsHumanBio,
            aiImagePostEnabled = settings.aiImagePostEnabled,
            aiImagePostProbabilityPercent = settings.aiImagePostProbabilityPercent,
            dwellTimeLearningEnabled = settings.dwellTimeLearningEnabled,
            selfImproveMinInteractions = settings.selfImproveMinInteractions,
            selfImproveIntervalHours = settings.selfImproveIntervalHours,
            searchHistoryDeferredGenEnabled = settings.searchHistoryDeferredGenEnabled,
            searchTopicStrength = settings.searchTopicStrength.name,
            dailyApiCallLimit = settings.dailyApiCallLimit,
            humanReservePercent = settings.humanReservePercent,
            allowBackgroundOnMobileData = settings.allowBackgroundOnMobileData,
            snsOsNotificationsEnabled = settings.snsOsNotificationsEnabled,
            lastSimulationEpochMs = settings.lastSimulationEpochMs,
            lastSelfImproveEpochMs = settings.lastSelfImproveEpochMs,
            mcpServerEnabled = settings.mcpServerEnabled,
            mcpBindMode = settings.mcpBindMode.name,
            mcpPort = settings.mcpPort,
            mcpRelayUrl = settings.mcpRelayUrl,
            settingsChatBudgetSeparated = settings.settingsChatBudgetSeparated,
            settingsChatDailyCallLimit = settings.settingsChatDailyCallLimit,
            settingsChatModelConfigId = settings.settingsChatModelConfigId,
            feedPromptModelConfigId = settings.feedPromptModelConfigId,
            reportReviewModelConfigId = settings.reportReviewModelConfigId,
            moderationFallbackModelConfigId = settings.moderationFallbackModelConfigId,
            feedTuningJson = settings.feedTuningJson,
            feedBackfillEnabled = settings.feedBackfillEnabled,
            feedBackfillMaxPerAdjustment = settings.feedBackfillMaxPerAdjustment,
            feedBackfillLookbackHours = settings.feedBackfillLookbackHours,
            appUpdateAutoCheckEnabled = settings.appUpdateAutoCheckEnabled,
            appUpdateLastNotifiedVersion = settings.appUpdateLastNotifiedVersion,
            llmEffortGlobal = settings.llmEffortGlobal.name,
            llmEffortGeneration = settings.llmEffortGeneration.name,
            llmEffortAnalysis = settings.llmEffortAnalysis.name,
            llmEffortSelfImprovement = settings.llmEffortSelfImprovement.name,
            llmEffortSettingsChat = settings.llmEffortSettingsChat.name,
        )

        private inline fun <reified T : Enum<T>> enumOrDefault(name: String, fallback: T): T =
            runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
    }
}
