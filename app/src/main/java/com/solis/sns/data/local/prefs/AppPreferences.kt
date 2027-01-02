package com.solis.sns.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.solis.sns.core.crypto.CryptoUtils
import com.solis.sns.core.crypto.SecretCipher
import com.solis.sns.data.llm.LlmEffort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.solisDataStore: DataStore<Preferences> by preferencesDataStore(name = "solis_prefs")

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class SpiceMode { AUTO_POPULATION, OFF, LOW_10, STANDARD_18, CHAOS_30, CUSTOM }
enum class ActivityPace { RELAXED, NORMAL, LIVELY, VERY_LIVELY, HYPER }
enum class SearchTopicStrength { WEAK, MEDIUM, STRONG }
enum class McpBindMode { LOCALHOST_ONLY, VPN_ONLY, LAN_WIFI, TAILNET_SIGNED, RELAY }

data class SolisSettings(
    val acceptedTosVersion: Int = 0,
    val confirmedAge18Plus: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val debugMode: Boolean = false,
    /** Show who bookmarked a post in its engagement list; off keeps bookmarks private. */
    val showBookmarkersInEngagement: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Visual-only modern card UI refresh; off keeps the classic X-like UI unchanged. */
    val uiRefreshMode: Boolean = false,
    val globalSimulationPaused: Boolean = false,
    val activityPace: ActivityPace = ActivityPace.NORMAL,
    val maxAiResidents: Int = 50,
    val timeOfDaySyncEnabled: Boolean = true,
    val spiceMode: SpiceMode = SpiceMode.AUTO_POPULATION,
    val customSpicePercent: Int = 15,
    /** Aggression strength 0..100 (effect strength, not timeline share). */
    val aggressionPercent: Int = 30,
    /** Rebuttal-reaction strength 0..100, independent of aggression. */
    val rebuttalPercent: Int = 30,
    /** Adult-topic strength 0..100; 0 stops new adult generation only. */
    val nsfwPercent: Int = 0,
    /** Blur images on adult posts (body text is never blurred); off shows them as-is. */
    val adultImageBlurEnabled: Boolean = true,
    /** Share of new residents whose aggression cap can reach abusive level. */
    val abusiveResidentPercent: Int = 10,
    /** Max aggression level 0..3 (3 = quite rough abuse). */
    val maxAggressionLevel: Int = 3,
    val enabledSpiceArchetypes: Set<String> = DEFAULT_SPICE_ARCHETYPES,
    val aiBrowseForYouPercent: Int = 75,
    val aiBrowseFollowingPercent: Int = 15,
    val aiBrowseSearchPercent: Int = 10,
    val humanPostZeroReactionBaseRate: Double = 0.65,
    /** Resident reaction target is drawn from this many top browsed posts. */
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
    val searchTopicStrength: SearchTopicStrength = SearchTopicStrength.WEAK,
    val dailyApiCallLimit: Int = 120, // 0 = unlimited
    val humanReservePercent: Int = 20,
    val allowBackgroundOnMobileData: Boolean = false,
    val snsOsNotificationsEnabled: Boolean = true,
    val lastSimulationEpochMs: Long = 0L,
    val lastSelfImproveEpochMs: Long = 0L,
    val mcpServerEnabled: Boolean = false,
    val mcpBindMode: McpBindMode = McpBindMode.LOCALHOST_ONLY,
    val mcpPort: Int = 8765,
    /** Relay server URL (`wss://...`); the phone relay secret lives encrypted outside SolisSettings. */
    val mcpRelayUrl: String = "",
    val settingsChatBudgetSeparated: Boolean = false,
    val settingsChatDailyCallLimit: Int = DEFAULT_SETTINGS_CHAT_DAILY_CALL_LIMIT, // finite limit (only used when separated)
    val settingsChatModelConfigId: String? = null,
    /** Model that interprets timeline prompt tuning; chosen in settings. */
    val feedPromptModelConfigId: String? = null,
    /**
     * Model that reviews post reports; chosen in settings. Null falls back
     * to the post-text-analysis role model.
     */
    val reportReviewModelConfigId: String? = null,
    /**
     * Fallback moderation model used when the primary SAFETY_MODERATION model
     * fails (e.g. HTTP 401/403 1-strike pause or transport error). Null falls
     * back automatically to another enabled moderation model when available.
     */
    val moderationFallbackModelConfigId: String? = null,
    /** Active prompt-derived feed tuning (FeedTuningState JSON); user operation state. */
    val feedTuningJson: String = "",
    /** Generate backdated posts when a tuning matches too few existing posts. */
    val feedBackfillEnabled: Boolean = true,
    val feedBackfillMaxPerAdjustment: Int = 5,
    val feedBackfillLookbackHours: Int = 72,
    val appUpdateAutoCheckEnabled: Boolean = true,
    /** Last version announced by the automatic-check update dialog; the same version is not announced again. */
    val appUpdateLastNotifiedVersion: String = "",
    /** Global reasoning effort; per-purpose values below override it when not DEFAULT. */
    val llmEffortGlobal: LlmEffort = LlmEffort.DEFAULT,
    val llmEffortGeneration: LlmEffort = LlmEffort.DEFAULT,
    val llmEffortAnalysis: LlmEffort = LlmEffort.DEFAULT,
    val llmEffortSelfImprovement: LlmEffort = LlmEffort.DEFAULT,
    val llmEffortSettingsChat: LlmEffort = LlmEffort.DEFAULT,
) {
    companion object {
        const val CURRENT_TOS_VERSION = 1
        const val DEFAULT_SETTINGS_CHAT_DAILY_CALL_LIMIT = 30

        val DEFAULT_SPICE_ARCHETYPES = setOf(
            "SPICE_SHARP_TONGUE",
            "SPICE_COMPLAINER",
            "SPICE_SOCIAL_DEBATER",
            "SPICE_CONTRARIAN",
            "SPICE_CHILDISH_ADULT",
            "SPICE_OJISAN",
        )
    }
}

class AppPreferences(
    private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
) {
    constructor(context: Context, cipher: SecretCipher) : this(context.solisDataStore, cipher)

    val settingsFlow: Flow<SolisSettings> = dataStore.data.map { prefs ->
        SolisSettings(
            acceptedTosVersion = prefs[KEY_ACCEPTED_TOS] ?: 0,
            confirmedAge18Plus = prefs[KEY_AGE_18_PLUS] ?: false,
            onboardingCompleted = prefs[KEY_ONBOARDING_DONE] ?: false,
            debugMode = prefs[KEY_DEBUG_MODE] ?: false,
            showBookmarkersInEngagement = prefs[KEY_SHOW_BOOKMARKERS] ?: false,
            themeMode = runCatching { ThemeMode.valueOf(prefs[KEY_THEME_MODE] ?: ThemeMode.SYSTEM.name) }
                .getOrDefault(ThemeMode.SYSTEM),
            uiRefreshMode = prefs[KEY_UI_REFRESH_MODE] ?: false,
            globalSimulationPaused = prefs[KEY_GLOBAL_PAUSED] ?: false,
            activityPace = runCatching { ActivityPace.valueOf(prefs[KEY_ACTIVITY_PACE] ?: ActivityPace.NORMAL.name) }
                .getOrDefault(ActivityPace.NORMAL),
            maxAiResidents = prefs[KEY_MAX_AI_RESIDENTS] ?: 50,
            timeOfDaySyncEnabled = prefs[KEY_TIME_SYNC] ?: true,
            spiceMode = runCatching { SpiceMode.valueOf(prefs[KEY_SPICE_MODE] ?: SpiceMode.AUTO_POPULATION.name) }
                .getOrDefault(SpiceMode.AUTO_POPULATION),
            customSpicePercent = prefs[KEY_CUSTOM_SPICE_PERCENT] ?: 15,
            aggressionPercent = (prefs[KEY_AGGRESSION_PERCENT] ?: 30).coerceIn(0, 100),
            rebuttalPercent = (prefs[KEY_REBUTTAL_PERCENT] ?: 30).coerceIn(0, 100),
            nsfwPercent = (prefs[KEY_NSFW_PERCENT] ?: 0).coerceIn(0, 100),
            adultImageBlurEnabled = prefs[KEY_ADULT_IMAGE_BLUR] ?: true,
            abusiveResidentPercent = (prefs[KEY_ABUSIVE_RESIDENT_PERCENT] ?: 10).coerceIn(0, 100),
            maxAggressionLevel = (prefs[KEY_MAX_AGGRESSION_LEVEL] ?: 3).coerceIn(0, 3),
            enabledSpiceArchetypes = prefs[KEY_SPICE_ARCHETYPES]
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: SolisSettings.DEFAULT_SPICE_ARCHETYPES,
            aiBrowseForYouPercent = prefs[KEY_BROWSE_FOR_YOU] ?: 75,
            aiBrowseFollowingPercent = prefs[KEY_BROWSE_FOLLOWING] ?: 15,
            aiBrowseSearchPercent = prefs[KEY_BROWSE_SEARCH] ?: 10,
            humanPostZeroReactionBaseRate = prefs[KEY_ZERO_REACTION_RATE] ?: 0.65,
            aiReactionCandidateCount = prefs[KEY_REACTION_CANDIDATES] ?: 5,
            viralMaxRepliesPerPost = prefs[KEY_VIRAL_MAX_REPLIES] ?: 25,
            viralMaxRepostsPerPost = prefs[KEY_VIRAL_MAX_REPOSTS] ?: 30,
            maxThreadDepth = prefs[KEY_MAX_THREAD_DEPTH] ?: 4,
            maxVisionImagesPerPost = (prefs[KEY_MAX_VISION_IMAGES] ?: 4).coerceIn(1, 4),
            aiReadsHumanBio = prefs[KEY_AI_READS_HUMAN_BIO] ?: true,
            aiImagePostEnabled = prefs[KEY_AI_IMAGE_POST_ENABLED] ?: false,
            aiImagePostProbabilityPercent = (prefs[KEY_AI_IMAGE_POST_PROB] ?: 10).coerceIn(0, 100),
            dwellTimeLearningEnabled = prefs[KEY_DWELL_LEARNING] ?: true,
            selfImproveMinInteractions = (prefs[KEY_SELF_IMPROVE_MIN_EVENTS] ?: 20).coerceAtLeast(5),
            selfImproveIntervalHours = (prefs[KEY_SELF_IMPROVE_HOURS] ?: 24).coerceAtLeast(1),
            searchHistoryDeferredGenEnabled = prefs[KEY_SEARCH_DEFERRED_GEN] ?: true,
            searchTopicStrength = runCatching {
                SearchTopicStrength.valueOf(prefs[KEY_SEARCH_STRENGTH] ?: SearchTopicStrength.WEAK.name)
            }.getOrDefault(SearchTopicStrength.WEAK),
            dailyApiCallLimit = (prefs[KEY_DAILY_CALL_LIMIT] ?: 120).coerceAtLeast(0),
            humanReservePercent = (prefs[KEY_HUMAN_RESERVE_PERCENT] ?: 20).coerceIn(0, 50),
            allowBackgroundOnMobileData = prefs[KEY_BG_MOBILE_DATA] ?: false,
            snsOsNotificationsEnabled = prefs[KEY_SNS_NOTIFICATIONS] ?: true,
            lastSimulationEpochMs = prefs[KEY_LAST_SIM_MS] ?: 0L,
            lastSelfImproveEpochMs = prefs[KEY_LAST_IMPROVE_MS] ?: 0L,
            mcpServerEnabled = prefs[KEY_MCP_ENABLED] ?: false,
            mcpBindMode = runCatching {
                McpBindMode.valueOf(prefs[KEY_MCP_BIND_MODE] ?: McpBindMode.LOCALHOST_ONLY.name)
            }.getOrDefault(McpBindMode.LOCALHOST_ONLY),
            mcpPort = (prefs[KEY_MCP_PORT] ?: 8765).coerceIn(1024, 65535),
            mcpRelayUrl = prefs[KEY_MCP_RELAY_URL] ?: "",
            settingsChatBudgetSeparated = prefs[KEY_SETTINGS_CHAT_BUDGET_SEPARATED] ?: false,
            settingsChatDailyCallLimit = (prefs[KEY_SETTINGS_CHAT_DAILY_LIMIT]
                ?: SolisSettings.DEFAULT_SETTINGS_CHAT_DAILY_CALL_LIMIT).let { raw ->
                if (raw <= 0) SolisSettings.DEFAULT_SETTINGS_CHAT_DAILY_CALL_LIMIT else raw.coerceIn(1, 1000)
            },
            settingsChatModelConfigId = prefs[KEY_SETTINGS_CHAT_MODEL_ID],
            feedPromptModelConfigId = prefs[KEY_FEED_PROMPT_MODEL_ID],
            reportReviewModelConfigId = prefs[KEY_REPORT_REVIEW_MODEL_ID],
            moderationFallbackModelConfigId = prefs[KEY_MODERATION_FALLBACK_MODEL_ID],
            feedTuningJson = prefs[KEY_FEED_TUNING_JSON] ?: "",
            feedBackfillEnabled = prefs[KEY_FEED_BACKFILL_ENABLED] ?: true,
            feedBackfillMaxPerAdjustment = (prefs[KEY_FEED_BACKFILL_MAX] ?: 5).coerceIn(0, 20),
            feedBackfillLookbackHours = (prefs[KEY_FEED_BACKFILL_LOOKBACK] ?: 72).coerceIn(1, 720),
            appUpdateAutoCheckEnabled = prefs[KEY_APP_UPDATE_AUTO_CHECK] ?: true,
            appUpdateLastNotifiedVersion = prefs[KEY_APP_UPDATE_LAST_NOTIFIED_VERSION] ?: "",
            llmEffortGlobal = effortPref(prefs[KEY_LLM_EFFORT_GLOBAL]),
            llmEffortGeneration = effortPref(prefs[KEY_LLM_EFFORT_GENERATION]),
            llmEffortAnalysis = effortPref(prefs[KEY_LLM_EFFORT_ANALYSIS]),
            llmEffortSelfImprovement = effortPref(prefs[KEY_LLM_EFFORT_SELF_IMPROVEMENT]),
            llmEffortSettingsChat = effortPref(prefs[KEY_LLM_EFFORT_SETTINGS_CHAT]),
        )
    }

    suspend fun current(): SolisSettings = settingsFlow.first()

    suspend fun update(transform: (SolisSettings) -> SolisSettings) {
        val updated = transform(current())
        dataStore.edit { prefs ->
            val oldRelayUrl = prefs[KEY_MCP_RELAY_URL] ?: ""
            if (relayOriginKey(oldRelayUrl) != relayOriginKey(updated.mcpRelayUrl)) {
                // A stored relay secret is bound to its relay origin; never
                // reuse it against a different host after a URL change.
                prefs.remove(KEY_MCP_RELAY_SECRET_ENC)
            }
            prefs[KEY_ACCEPTED_TOS] = updated.acceptedTosVersion
            prefs[KEY_AGE_18_PLUS] = updated.confirmedAge18Plus
            prefs[KEY_ONBOARDING_DONE] = updated.onboardingCompleted
            prefs[KEY_DEBUG_MODE] = updated.debugMode
            prefs[KEY_SHOW_BOOKMARKERS] = updated.showBookmarkersInEngagement
            prefs[KEY_THEME_MODE] = updated.themeMode.name
            prefs[KEY_UI_REFRESH_MODE] = updated.uiRefreshMode
            prefs[KEY_GLOBAL_PAUSED] = updated.globalSimulationPaused
            prefs[KEY_ACTIVITY_PACE] = updated.activityPace.name
            prefs[KEY_MAX_AI_RESIDENTS] = updated.maxAiResidents
            prefs[KEY_TIME_SYNC] = updated.timeOfDaySyncEnabled
            prefs[KEY_SPICE_MODE] = updated.spiceMode.name
            prefs[KEY_CUSTOM_SPICE_PERCENT] = updated.customSpicePercent
            prefs[KEY_AGGRESSION_PERCENT] = updated.aggressionPercent.coerceIn(0, 100)
            prefs[KEY_REBUTTAL_PERCENT] = updated.rebuttalPercent.coerceIn(0, 100)
            prefs[KEY_NSFW_PERCENT] = updated.nsfwPercent.coerceIn(0, 100)
            prefs[KEY_ADULT_IMAGE_BLUR] = updated.adultImageBlurEnabled
            prefs[KEY_ABUSIVE_RESIDENT_PERCENT] = updated.abusiveResidentPercent.coerceIn(0, 100)
            prefs[KEY_MAX_AGGRESSION_LEVEL] = updated.maxAggressionLevel.coerceIn(0, 3)
            prefs[KEY_SPICE_ARCHETYPES] = updated.enabledSpiceArchetypes.joinToString(",")
            prefs[KEY_BROWSE_FOR_YOU] = updated.aiBrowseForYouPercent
            prefs[KEY_BROWSE_FOLLOWING] = updated.aiBrowseFollowingPercent
            prefs[KEY_BROWSE_SEARCH] = updated.aiBrowseSearchPercent
            prefs[KEY_ZERO_REACTION_RATE] = updated.humanPostZeroReactionBaseRate
            prefs[KEY_REACTION_CANDIDATES] = updated.aiReactionCandidateCount
            prefs[KEY_VIRAL_MAX_REPLIES] = updated.viralMaxRepliesPerPost
            prefs[KEY_VIRAL_MAX_REPOSTS] = updated.viralMaxRepostsPerPost
            prefs[KEY_MAX_THREAD_DEPTH] = updated.maxThreadDepth
            prefs[KEY_MAX_VISION_IMAGES] = updated.maxVisionImagesPerPost
            prefs[KEY_AI_READS_HUMAN_BIO] = updated.aiReadsHumanBio
            prefs[KEY_AI_IMAGE_POST_ENABLED] = updated.aiImagePostEnabled
            prefs[KEY_AI_IMAGE_POST_PROB] = updated.aiImagePostProbabilityPercent
            prefs[KEY_DWELL_LEARNING] = updated.dwellTimeLearningEnabled
            prefs[KEY_SELF_IMPROVE_MIN_EVENTS] = updated.selfImproveMinInteractions
            prefs[KEY_SELF_IMPROVE_HOURS] = updated.selfImproveIntervalHours
            prefs[KEY_SEARCH_DEFERRED_GEN] = updated.searchHistoryDeferredGenEnabled
            prefs[KEY_SEARCH_STRENGTH] = updated.searchTopicStrength.name
            prefs[KEY_DAILY_CALL_LIMIT] = updated.dailyApiCallLimit
            prefs[KEY_HUMAN_RESERVE_PERCENT] = updated.humanReservePercent
            prefs[KEY_BG_MOBILE_DATA] = updated.allowBackgroundOnMobileData
            prefs[KEY_SNS_NOTIFICATIONS] = updated.snsOsNotificationsEnabled
            prefs[KEY_LAST_SIM_MS] = updated.lastSimulationEpochMs
            prefs[KEY_LAST_IMPROVE_MS] = updated.lastSelfImproveEpochMs
            prefs[KEY_MCP_ENABLED] = updated.mcpServerEnabled
            prefs[KEY_MCP_BIND_MODE] = updated.mcpBindMode.name
            prefs[KEY_MCP_PORT] = updated.mcpPort
            prefs[KEY_MCP_RELAY_URL] = updated.mcpRelayUrl
            prefs[KEY_SETTINGS_CHAT_BUDGET_SEPARATED] = updated.settingsChatBudgetSeparated
            prefs[KEY_SETTINGS_CHAT_DAILY_LIMIT] = updated.settingsChatDailyCallLimit
            val settingsChatModelId = updated.settingsChatModelConfigId
            if (settingsChatModelId == null) {
                prefs.remove(KEY_SETTINGS_CHAT_MODEL_ID)
            } else {
                prefs[KEY_SETTINGS_CHAT_MODEL_ID] = settingsChatModelId
            }
            val feedPromptModelId = updated.feedPromptModelConfigId
            if (feedPromptModelId == null) {
                prefs.remove(KEY_FEED_PROMPT_MODEL_ID)
            } else {
                prefs[KEY_FEED_PROMPT_MODEL_ID] = feedPromptModelId
            }
            val reportReviewModelId = updated.reportReviewModelConfigId
            if (reportReviewModelId == null) {
                prefs.remove(KEY_REPORT_REVIEW_MODEL_ID)
            } else {
                prefs[KEY_REPORT_REVIEW_MODEL_ID] = reportReviewModelId
            }
            val moderationFallbackModelId = updated.moderationFallbackModelConfigId
            if (moderationFallbackModelId == null) {
                prefs.remove(KEY_MODERATION_FALLBACK_MODEL_ID)
            } else {
                prefs[KEY_MODERATION_FALLBACK_MODEL_ID] = moderationFallbackModelId
            }
            prefs[KEY_FEED_TUNING_JSON] = updated.feedTuningJson
            prefs[KEY_FEED_BACKFILL_ENABLED] = updated.feedBackfillEnabled
            prefs[KEY_FEED_BACKFILL_MAX] = updated.feedBackfillMaxPerAdjustment
            prefs[KEY_FEED_BACKFILL_LOOKBACK] = updated.feedBackfillLookbackHours
            prefs[KEY_APP_UPDATE_AUTO_CHECK] = updated.appUpdateAutoCheckEnabled
            prefs[KEY_APP_UPDATE_LAST_NOTIFIED_VERSION] = updated.appUpdateLastNotifiedVersion
            prefs[KEY_LLM_EFFORT_GLOBAL] = updated.llmEffortGlobal.name
            prefs[KEY_LLM_EFFORT_GENERATION] = updated.llmEffortGeneration.name
            prefs[KEY_LLM_EFFORT_ANALYSIS] = updated.llmEffortAnalysis.name
            prefs[KEY_LLM_EFFORT_SELF_IMPROVEMENT] = updated.llmEffortSelfImprovement.name
            prefs[KEY_LLM_EFFORT_SETTINGS_CHAT] = updated.llmEffortSettingsChat.name
        }
    }

    suspend fun getOrCreateDeviceInstanceId(): String {
        val existingEncrypted = dataStore.data.first()[KEY_DEVICE_INSTANCE_ID_ENC]
        if (!existingEncrypted.isNullOrBlank()) {
            return runCatching { cipher.decrypt(existingEncrypted) }.getOrElse {
                regenerateDeviceInstanceId()
            }
        }
        return regenerateDeviceInstanceId()
    }

    suspend fun regenerateDeviceInstanceId(): String {
        val fresh = CryptoUtils.generateInstanceId()
        val encrypted = cipher.encrypt(fresh)
        dataStore.edit { it[KEY_DEVICE_INSTANCE_ID_ENC] = encrypted }
        return fresh
    }

    /** Restores a Device Instance ID from a password-encrypted backup. */
    suspend fun restoreDeviceInstanceId(instanceId: String) {
        require(instanceId.isNotBlank()) { "Device Instance ID is blank" }
        dataStore.edit { it[KEY_DEVICE_INSTANCE_ID_ENC] = cipher.encrypt(instanceId) }
    }

    /**
     * Phone-side relay secret. Stored only in the encrypted on-device preference
     * (AndroidKeyStore cipher), never in SolisSettings; it is included only in
     * password-encrypted backups when [com.solis.sns.data.DataCategory.SECRETS]
     * is selected, and cleared when the relay URL origin changes.
     */
    suspend fun getMcpRelaySecret(): String {
        val encrypted = dataStore.data.first()[KEY_MCP_RELAY_SECRET_ENC] ?: return ""
        if (encrypted.isBlank()) return ""
        return runCatching { cipher.decrypt(encrypted) }.getOrDefault("")
    }

    suspend fun hasMcpRelaySecret(): Boolean = getMcpRelaySecret().isNotBlank()

    suspend fun setMcpRelaySecret(secret: String) {
        val trimmed = secret.trim()
        if (trimmed.isEmpty()) {
            clearMcpRelaySecret()
            return
        }
        val encrypted = cipher.encrypt(trimmed)
        dataStore.edit { it[KEY_MCP_RELAY_SECRET_ENC] = encrypted }
    }

    suspend fun clearMcpRelaySecret() {
        dataStore.edit { it.remove(KEY_MCP_RELAY_SECRET_ENC) }
    }

    private fun relayOriginKey(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return trimmed
        val scheme = uri.scheme?.lowercase() ?: return trimmed
        val host = uri.host?.lowercase() ?: return trimmed
        val port = when {
            uri.port != -1 -> uri.port
            scheme == "wss" -> 443
            else -> -1
        }
        return "$scheme://$host:$port"
    }

    suspend fun resetAllPreferences() {
        dataStore.edit { it.clear() }
    }

    /**
     * Resets app settings while preserving device-local secrets stored in the
     * same DataStore ([KEY_DEVICE_INSTANCE_ID_ENC], [KEY_MCP_RELAY_SECRET_ENC]).
     * Used when resetting [com.solis.sns.data.DataCategory.APP_SETTINGS]
     * without [com.solis.sns.data.DataCategory.SECRETS].
     */
    suspend fun resetAppSettingsOnly() {
        dataStore.edit { prefs ->
            val keptInstanceId = prefs[KEY_DEVICE_INSTANCE_ID_ENC]
            val keptRelaySecret = prefs[KEY_MCP_RELAY_SECRET_ENC]
            prefs.clear()
            if (keptInstanceId != null) prefs[KEY_DEVICE_INSTANCE_ID_ENC] = keptInstanceId
            if (keptRelaySecret != null) prefs[KEY_MCP_RELAY_SECRET_ENC] = keptRelaySecret
        }
    }

    companion object {
        private val KEY_ACCEPTED_TOS = intPreferencesKey("accepted_tos_version")
        private val KEY_AGE_18_PLUS = booleanPreferencesKey("confirmed_age_18_plus")
        private val KEY_ONBOARDING_DONE = booleanPreferencesKey("onboarding_completed")
        private val KEY_DEBUG_MODE = booleanPreferencesKey("debug_mode")
        private val KEY_SHOW_BOOKMARKERS = booleanPreferencesKey("show_bookmarkers_in_engagement")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_UI_REFRESH_MODE = booleanPreferencesKey("ui_refresh_mode")
        private val KEY_GLOBAL_PAUSED = booleanPreferencesKey("global_simulation_paused")
        private val KEY_ACTIVITY_PACE = stringPreferencesKey("activity_pace")
        private val KEY_MAX_AI_RESIDENTS = intPreferencesKey("max_ai_residents")
        private val KEY_TIME_SYNC = booleanPreferencesKey("time_of_day_sync")
        private val KEY_SPICE_MODE = stringPreferencesKey("spice_mode")
        private val KEY_CUSTOM_SPICE_PERCENT = intPreferencesKey("custom_spice_percent")
        private val KEY_AGGRESSION_PERCENT = intPreferencesKey("aggression_percent")
        private val KEY_REBUTTAL_PERCENT = intPreferencesKey("rebuttal_percent")
        private val KEY_NSFW_PERCENT = intPreferencesKey("nsfw_percent")
        private val KEY_ADULT_IMAGE_BLUR = booleanPreferencesKey("adult_image_blur_enabled")
        private val KEY_ABUSIVE_RESIDENT_PERCENT = intPreferencesKey("abusive_resident_percent")
        private val KEY_MAX_AGGRESSION_LEVEL = intPreferencesKey("max_aggression_level")
        private val KEY_SPICE_ARCHETYPES = stringPreferencesKey("enabled_spice_archetypes")
        private val KEY_BROWSE_FOR_YOU = intPreferencesKey("ai_browse_for_you_pct")
        private val KEY_BROWSE_FOLLOWING = intPreferencesKey("ai_browse_following_pct")
        private val KEY_BROWSE_SEARCH = intPreferencesKey("ai_browse_search_pct")
        private val KEY_ZERO_REACTION_RATE = doublePreferencesKey("human_zero_reaction_rate")
        private val KEY_REACTION_CANDIDATES = intPreferencesKey("ai_reaction_candidates")
        private val KEY_VIRAL_MAX_REPLIES = intPreferencesKey("viral_max_replies")
        private val KEY_VIRAL_MAX_REPOSTS = intPreferencesKey("viral_max_reposts")
        private val KEY_MAX_THREAD_DEPTH = intPreferencesKey("max_thread_depth")
        private val KEY_MAX_VISION_IMAGES = intPreferencesKey("max_vision_images")
        private val KEY_AI_READS_HUMAN_BIO = booleanPreferencesKey("ai_reads_human_bio")
        private val KEY_AI_IMAGE_POST_ENABLED = booleanPreferencesKey("ai_image_post_enabled")
        private val KEY_AI_IMAGE_POST_PROB = intPreferencesKey("ai_image_post_prob")
        private val KEY_DWELL_LEARNING = booleanPreferencesKey("dwell_time_learning")
        private val KEY_SELF_IMPROVE_MIN_EVENTS = intPreferencesKey("self_improve_min_events")
        private val KEY_SELF_IMPROVE_HOURS = intPreferencesKey("self_improve_hours")
        private val KEY_SEARCH_DEFERRED_GEN = booleanPreferencesKey("search_deferred_gen")
        private val KEY_SEARCH_STRENGTH = stringPreferencesKey("search_topic_strength")
        private val KEY_DAILY_CALL_LIMIT = intPreferencesKey("daily_api_call_limit")
        private val KEY_HUMAN_RESERVE_PERCENT = intPreferencesKey("human_reserve_percent")
        private val KEY_BG_MOBILE_DATA = booleanPreferencesKey("bg_mobile_data")
        private val KEY_SNS_NOTIFICATIONS = booleanPreferencesKey("sns_os_notifications")
        private val KEY_LAST_SIM_MS = longPreferencesKey("last_simulation_ms")
        private val KEY_LAST_IMPROVE_MS = longPreferencesKey("last_self_improve_ms")
        private val KEY_MCP_ENABLED = booleanPreferencesKey("mcp_server_enabled")
        private val KEY_MCP_BIND_MODE = stringPreferencesKey("mcp_bind_mode")
        private val KEY_MCP_PORT = intPreferencesKey("mcp_port")
        private val KEY_SETTINGS_CHAT_BUDGET_SEPARATED = booleanPreferencesKey("settings_chat_budget_separated")
        private val KEY_SETTINGS_CHAT_DAILY_LIMIT = intPreferencesKey("settings_chat_daily_call_limit")
        private val KEY_SETTINGS_CHAT_MODEL_ID = stringPreferencesKey("settings_chat_model_config_id")
        private val KEY_FEED_PROMPT_MODEL_ID = stringPreferencesKey("feed_prompt_model_config_id")
        private val KEY_REPORT_REVIEW_MODEL_ID = stringPreferencesKey("report_review_model_config_id")
        private val KEY_MODERATION_FALLBACK_MODEL_ID = stringPreferencesKey("moderation_fallback_model_config_id")
        private val KEY_FEED_TUNING_JSON = stringPreferencesKey("feed_tuning_json")
        private val KEY_FEED_BACKFILL_ENABLED = booleanPreferencesKey("feed_backfill_enabled")
        private val KEY_FEED_BACKFILL_MAX = intPreferencesKey("feed_backfill_max")
        private val KEY_FEED_BACKFILL_LOOKBACK = intPreferencesKey("feed_backfill_lookback_hours")
        private val KEY_APP_UPDATE_AUTO_CHECK = booleanPreferencesKey("app_update_auto_check")
        private val KEY_APP_UPDATE_LAST_NOTIFIED_VERSION = stringPreferencesKey("app_update_last_notified_version")
        private val KEY_DEVICE_INSTANCE_ID_ENC = stringPreferencesKey("device_instance_id_enc")
        private val KEY_MCP_RELAY_URL = stringPreferencesKey("mcp_relay_url")
        private val KEY_MCP_RELAY_SECRET_ENC = stringPreferencesKey("mcp_relay_secret_enc")
        private val KEY_LLM_EFFORT_GLOBAL = stringPreferencesKey("llm_effort_global")
        private val KEY_LLM_EFFORT_GENERATION = stringPreferencesKey("llm_effort_generation")
        private val KEY_LLM_EFFORT_ANALYSIS = stringPreferencesKey("llm_effort_analysis")
        private val KEY_LLM_EFFORT_SELF_IMPROVEMENT = stringPreferencesKey("llm_effort_self_improvement")
        private val KEY_LLM_EFFORT_SETTINGS_CHAT = stringPreferencesKey("llm_effort_settings_chat")

        private fun effortPref(raw: String?): LlmEffort =
            runCatching { LlmEffort.valueOf(raw ?: LlmEffort.DEFAULT.name) }
                .getOrDefault(LlmEffort.DEFAULT)
    }
}
