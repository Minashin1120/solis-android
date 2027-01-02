package com.solis.sns.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.solis.sns.BuildConfig
import com.solis.sns.SolisAppContainer
import com.solis.sns.core.time.TimeContext
import com.solis.sns.data.DataCategory
import com.solis.sns.data.export.ExportPasswordRequiredException
import com.solis.sns.data.export.ImportMode
import com.solis.sns.data.export.WrongExportPasswordException
import com.solis.sns.data.llm.LlmMessage
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.ProviderPresetInfo
import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.AnalysisStatus
import com.solis.sns.data.local.entity.BookmarkEntity
import com.solis.sns.data.local.entity.FollowEntity
import com.solis.sns.data.local.entity.LikeEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.AlgorithmWeightVersionEntity
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
import com.solis.sns.data.local.entity.SeenPostEntity
import com.solis.sns.data.local.entity.SettingsChatMessageEntity
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.InteractionEventType
import com.solis.sns.domain.algorithm.InteractionSnapshot
import com.solis.sns.domain.algorithm.ScoredPost
import com.solis.sns.domain.algorithm.FeedPromptTuning
import com.solis.sns.domain.algorithm.FeedTuningState
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.SafetyBlockHistory
import com.solis.sns.domain.safety.SafetyAppealOutcomeType
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.safety.ReportOutcomeType
import com.solis.sns.domain.settings.SettingDanger
import com.solis.sns.domain.settings.SettingValue
import com.solis.sns.domain.analytics.ApiLimitStatus
import com.solis.sns.domain.analytics.ApiLimitStatusBuilder
import com.solis.sns.domain.analytics.ApiUsageAnalytics
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.domain.algorithm.RankingWeights
import com.solis.sns.domain.algorithm.SelfImprovementResult
import com.solis.sns.domain.algorithm.WeightSafetyGuard
import com.solis.sns.domain.settings.SettingsChangeProposal
import com.solis.sns.domain.settings.SettingsChatActionProposal
import com.solis.sns.domain.settings.SettingsChatActionType
import com.solis.sns.domain.settings.SettingsChatPending
import com.solis.sns.domain.settings.SettingsChangeValidator
import com.solis.sns.domain.settings.SettingsChatProtocol
import com.solis.sns.domain.settings.SettingsDocument
import com.solis.sns.domain.settings.SettingsInputSanitizer
import com.solis.sns.domain.settings.ExtendedApply
import com.solis.sns.domain.settings.ExtendedSettings
import com.solis.sns.domain.settings.SettingsRegistry
import com.solis.sns.domain.settings.SettingsSnapshot
import com.solis.sns.domain.settings.ValidatedChange
import com.solis.sns.domain.simulation.InstantResponderPolicy
import com.solis.sns.domain.simulation.SimulationWorker
import com.solis.sns.domain.update.AppRelease
import com.solis.sns.domain.update.AppUpdateUiState
import com.solis.sns.domain.update.ReleaseHistoryUiState
import com.solis.sns.mcp.IssuedMcpToken
import com.solis.sns.mcp.McpForegroundService
import com.solis.sns.mcp.McpNetworkStatus
import com.solis.sns.mcp.McpRelayProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

class SolisViewModel(
    val container: SolisAppContainer,
) : ViewModel() {

    private val db = container.database
    private val json = Json { ignoreUnknownKeys = true }

    val settings = container.preferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, SolisSettings())

    val ownerAccount = db.accountDao().observeHumanOwner()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val accounts = db.accountDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val posts = db.postDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val analyses = db.postAnalysisDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val follows = db.engagementDao().observeAllFollows()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val likes = db.engagementDao().observeAllLikes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val bookmarks = db.engagementDao().observeAllBookmarks()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Safety flags for every author kind, for the notifications tab appeal UI. */
    val safetyFlags = db.safetyFlagDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Full route-block history with on-device detail (assistant-blacklisted). */
    val routeBlockHistory = db.routeBlockHistoryDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Post reports with AI-review verdicts (moderation history, assistant-blacklisted). */
    val postReports = db.postReportDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _appealingFlagIds = MutableStateFlow<Set<String>>(emptySet())
    val appealingFlagIds: StateFlow<Set<String>> = _appealingFlagIds.asStateFlow()

    /** Owner-visible notifications only (external-agent mention rows are filtered out in SQL). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val ownerNotifications: StateFlow<List<NotificationEntity>> =
        ownerAccount.flatMapLatest { owner ->
            db.engagementDao().observeNotificationsForOwner(owner?.id)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val providers = db.llmConfigDao().observeProviders()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val models = db.llmConfigDao().observeModels()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val roleAssignments = db.llmConfigDao().observeRoleAssignments()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val searchHistory = db.searchHistoryDao().observeRecent()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val weightVersions = db.algorithmDao().observeWeightVersions()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val topicAffinities = db.algorithmDao().observeTopicAffinities()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val authorAffinities = db.algorithmDao().observeAuthorAffinities()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val notInterestedPosts = db.algorithmDao().observeNotInterestedPosts()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * Posts the owner has already seen in the For You feed. They are
     * permanently excluded from future For You ranking (the on-screen
     * list keeps its membership until pull-to-refresh, like every other
     * ranking input). Residents keep their own seen sets in the same
     * table; only the owner's is observed here.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val ownerSeenPostIds: StateFlow<Set<String>> =
        ownerAccount.flatMapLatest { owner ->
            if (owner == null) {
                kotlinx.coroutines.flow.flowOf(emptyList())
            } else {
                db.algorithmDao().observeSeenPostIds(owner.id)
            }
        }.map { it.toSet() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Lightweight boolean for HomeScreen empty-state copy without allocating the full seen set on every scroll. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val hasOwnerSeenPosts: StateFlow<Boolean> =
        ownerAccount.flatMapLatest { owner ->
            if (owner == null) {
                kotlinx.coroutines.flow.flowOf(false)
            } else {
                db.algorithmDao().observeHasSeenPosts(owner.id)
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Incremented on reset/import so UI trackers (e.g. SeenVisibilityTracker) reset too. */
    private val _feedSessionGeneration = MutableStateFlow(0)
    val feedSessionGeneration: StateFlow<Int> = _feedSessionGeneration.asStateFlow()

    /**
     * Posts replaced with a not-interested placeholder card in the For You
     * feed until the user undoes or pulls to refresh. Session-scoped only:
     * the persisted suppression penalty (decaying, never a hard exclusion)
     * governs ranking after refresh and on later launches.
     */
    private val _hiddenNotInterestedPostIds = MutableStateFlow<Set<String>>(emptySet())
    val hiddenNotInterestedPostIds: StateFlow<Set<String>> =
        _hiddenNotInterestedPostIds.asStateFlow()

    private val notInterestedSnapshots = mutableMapOf<String, InteractionSnapshot>()
    private val pendingUndoNotInterestedPostIds = mutableSetOf<String>()

    // Per-session guards so scrolling past / reopening the same post does
    // not farm repeated dwell or detail-open signals.
    private val detailOpenRecordedPostIds: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())
    private val seenRecordedPostIds: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())
    private val longDwellRecordedPostIds: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())
    private val shortDwellRecordedPostIds: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    val apiUsageLogs = db.apiUsageDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Current daily/provider budget-limit state for analytics and provider screens. */
    fun currentApiLimitStatus(
        logs: List<ApiUsageLogEntity>,
        providers: List<LlmProviderEntity>,
        settings: SolisSettings,
    ): ApiLimitStatus = ApiLimitStatusBuilder.build(
        logs = logs,
        providers = providers,
        todayDateKey = container.clock.todayDateKey(),
        nowEpochMs = container.clock.nowMs(),
        dailyCallLimit = settings.dailyApiCallLimit,
        settingsChatBudgetSeparated = settings.settingsChatBudgetSeparated,
        settingsChatDailyCallLimit = settings.settingsChatDailyCallLimit,
    )

    /**
     * Self-heal stale budget pauses (paused below 100% of a limit). Called
     * when the API cost analytics screen opens; a 30-minute periodic worker
     * covers the background case.
     */
    fun healStaleBudgetPauses() {
        viewModelScope.launch {
            runCatching { container.quotaManager.healStaleBudgetPauses() }
        }
    }

    // Settings assistant and feed-tuning chat share the chat table;
    // roles separate the two conversations.
    val settingsChatMessages = db.settingsChatDao().observeAll()
        .map { messages -> messages.filter { it.role == "user" || it.role == "assistant" } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val feedTuningChatMessages = db.settingsChatDao().observeAll()
        .map { messages ->
            messages.filter { it.role == "tuning_user" || it.role == "tuning_assistant" }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpTokens = db.mcpDao().observeTokens()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpAgentKeys = db.mcpDao().observeAgentKeys()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpAuditLogs = db.mcpDao().observeAuditLogs()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpServerState = container.mcpServer.state
    val mcpRelayState = container.mcpRelayClient.state

    // Last computed home feed per tab, kept here so returning from
    // compose/reply shows the previous list immediately and the For You
    // tab keeps its exact order until the user pulls to refresh.
    private val _homeFeedCache = MutableStateFlow<Map<Int, List<ScoredPost>>>(emptyMap())
    val homeFeedCache: StateFlow<Map<Int, List<ScoredPost>>> = _homeFeedCache.asStateFlow()

    fun updateHomeFeedCache(tab: Int, items: List<ScoredPost>) {
        _homeFeedCache.value = _homeFeedCache.value + (tab to items)
    }

    fun clearNotInterestedPlaceholders() {
        _hiddenNotInterestedPostIds.value = emptySet()
    }

    private val _isRunningCycle = MutableStateFlow(false)
    val isRunningCycle: StateFlow<Boolean> = _isRunningCycle.asStateFlow()

    private val _isSettingsChatSending = MutableStateFlow(false)
    val isSettingsChatSending: StateFlow<Boolean> = _isSettingsChatSending.asStateFlow()

    val currentVersionName: String = BuildConfig.VERSION_NAME
    val currentVersionCode: Int = BuildConfig.VERSION_CODE

    val appUpdateState: StateFlow<AppUpdateUiState> = container.appUpdateManager.state
    val appUpdateDialogVisible: StateFlow<Boolean> = container.appUpdateManager.dialogVisible
    val releaseHistoryState: StateFlow<ReleaseHistoryUiState> =
        container.appUpdateManager.releaseHistoryState

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _lastIssuedMcpToken = MutableStateFlow<IssuedMcpToken?>(null)
    val lastIssuedMcpToken: StateFlow<IssuedMcpToken?> = _lastIssuedMcpToken.asStateFlow()

    private val _deviceInstanceId = MutableStateFlow("")
    val deviceInstanceId: StateFlow<String> = _deviceInstanceId.asStateFlow()

    private val _mcpNetworkStatus = MutableStateFlow<McpNetworkStatus?>(null)
    val mcpNetworkStatus: StateFlow<McpNetworkStatus?> = _mcpNetworkStatus.asStateFlow()

    private val _mcpRelaySecretConfigured = MutableStateFlow(false)
    val mcpRelaySecretConfigured: StateFlow<Boolean> = _mcpRelaySecretConfigured.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _deviceInstanceId.value = container.mcpAuthManager.getOrCreateInstanceId()
            _mcpRelaySecretConfigured.value = container.preferences.hasMcpRelaySecret()
            refreshMcpNetworkStatus()
        }
        viewModelScope.launch {
            container.appUpdateManager.messages.collect { msg ->
                showMessage(msg)
            }
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun clearLastIssuedMcpToken() {
        _lastIssuedMcpToken.value = null
    }

    fun showMessage(msg: String) {
        _statusMessage.value = msg
    }

    fun updateSettings(transform: (SolisSettings) -> SolisSettings) {
        viewModelScope.launch(Dispatchers.IO) {
            val prev = container.preferences.current()
            container.preferences.update(transform)
            val next = container.preferences.current()
            applySettingsSideEffects(prev, next)
            _mcpRelaySecretConfigured.value = container.preferences.hasMcpRelaySecret()
        }
    }

    private fun applySettingsSideEffects(prev: SolisSettings, next: SolisSettings) {
        if (next.onboardingCompleted && (
                prev.activityPace != next.activityPace ||
                    prev.globalSimulationPaused != next.globalSimulationPaused ||
                    prev.allowBackgroundOnMobileData != next.allowBackgroundOnMobileData
                )
        ) {
            SimulationWorker.schedule(container.appContext, next)
        }
        if (prev.mcpServerEnabled != next.mcpServerEnabled) {
            if (next.mcpServerEnabled) {
                McpForegroundService.start(container.appContext)
            } else {
                McpForegroundService.stop(container.appContext)
                container.mcpServer.stop("停止中")
                container.mcpRelayClient.stop()
            }
        }
        val mcpEndpointChanged = prev.mcpBindMode != next.mcpBindMode ||
            prev.mcpPort != next.mcpPort ||
            prev.mcpRelayUrl != next.mcpRelayUrl
        if (prev.mcpServerEnabled == next.mcpServerEnabled && mcpEndpointChanged && next.mcpServerEnabled) {
            // Restart/reconfigure the running foreground service so the server rebinds to the new interface/port.
            McpForegroundService.start(container.appContext)
        }
        if (mcpEndpointChanged || prev.mcpServerEnabled != next.mcpServerEnabled) {
            refreshMcpNetworkStatus()
        }
        if (!prev.appUpdateAutoCheckEnabled && next.appUpdateAutoCheckEnabled) {
            container.appUpdateManager.maybeAutoCheck(isLaunch = true)
        }
    }

    /**
     * Applies a single setting through the registry so the settings screen and assistant stay aligned.
     * CONFIRM / DANGEROUS settings are refused unless [confirmedDanger] is true after an explicit UI dialog.
     */
    fun applySettingValue(key: String, value: SettingValue, confirmedDanger: Boolean = false): Boolean {
        val descriptor = SettingsRegistry.byKey(key) ?: return false
        if (descriptor.danger != SettingDanger.NORMAL && !confirmedDanger) {
            showMessage("「${descriptor.nameJa}」を変更するには確認が必要です")
            return false
        }
        if (key == "mcpServerEnabled" && value is SettingValue.Bool) {
            return setMcpServerEnabled(value.value, confirmedDanger = true)
        }
        updateSettings { current -> descriptor.apply(current, value) }
        return true
    }

    // --- Settings Assistant Chat ---

    fun selectSettingsChatModel(modelConfigId: String?) {
        updateSettings { it.copy(settingsChatModelConfigId = modelConfigId) }
    }

    // --- Feed prompt tuning (timeline operation, not settings) ---

    private val _isFeedPromptSending = MutableStateFlow(false)
    val isFeedPromptSending: StateFlow<Boolean> = _isFeedPromptSending.asStateFlow()

    /** Interpreted tuning awaiting the owner's confirm/cancel. */
    private val _pendingFeedTuning = MutableStateFlow<FeedTuningState?>(null)
    val pendingFeedTuning: StateFlow<FeedTuningState?> = _pendingFeedTuning.asStateFlow()

    private val _isFeedBackfillRunning = MutableStateFlow(false)
    val isFeedBackfillRunning: StateFlow<Boolean> = _isFeedBackfillRunning.asStateFlow()

    fun selectFeedPromptModel(modelConfigId: String?) {
        updateSettings { it.copy(feedPromptModelConfigId = modelConfigId) }
    }

    /**
     * Sends the owner's instruction to the model chosen in settings and
     * holds the interpreted rules as a pending proposal. Nothing changes
     * until [applyPendingFeedTuning]; the model sees only the instruction
     * (each prompt rewrites interests, past tuning is not fed back),
     * never posts or settings.
     */
    fun submitFeedPrompt(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || !_isFeedPromptSending.compareAndSet(expect = false, update = true)) {
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (SettingsInputSanitizer.containsLikelySecret(text)) {
                    showMessage("APIキーらしき文字列が含まれているため送信しませんでした")
                    return@launch
                }
                val current = container.preferences.current()
                val modelConfigId = current.feedPromptModelConfigId
                if (modelConfigId.isNullOrBlank()) {
                    showMessage("プロンプト調整で使うモデルが未選択です（設定→アルゴリズム）")
                    return@launch
                }
                val active = (container.interactionTracker.explicitTuningState()
                    ?: FeedPromptTuning.decode(current.feedTuningJson))
                    ?.takeIf { it.isActive(container.clock.nowMs()) }
                db.settingsChatDao().insert(
                    SettingsChatMessageEntity(
                        id = UUID.randomUUID().toString(),
                        role = "tuning_user",
                        text = text,
                        createdAt = container.clock.nowMs(),
                    ),
                )
                // Personal state the chat may answer questions about:
                // learned interests, explicit rules, current weights.
                // The general algorithm mechanism is not included.
                val personalContext = buildString {
                    val affinities = db.algorithmDao().getAllTopicAffinities()
                        .filter { it.topic != FeedPromptTuning.EXPLICIT_PROFILE_KEY }
                    val liked = affinities.filter { it.positiveScore > it.negativeScore }
                        .sortedByDescending { it.positiveScore }.take(15)
                    val disliked = affinities.filter { it.negativeScore > it.positiveScore }
                        .sortedByDescending { it.negativeScore }.take(15)
                    appendLine("好きな対象: " + liked.joinToString("、") {
                        "${com.solis.sns.domain.algorithm.PersonalizationProfile.displayLabel(it.topic)}(+${"%.2f".format(it.positiveScore)}/-${"%.2f".format(it.negativeScore)})"
                    }.ifBlank { "なし" })
                    appendLine("嫌いな対象: " + disliked.joinToString("、") {
                        "${com.solis.sns.domain.algorithm.PersonalizationProfile.displayLabel(it.topic)}(+${"%.2f".format(it.positiveScore)}/-${"%.2f".format(it.negativeScore)})"
                    }.ifBlank { "なし" })
                    val weights = container.selfImprovementEngine.getActiveWeights()
                    appendLine(
                        "現在の重み: ユーモア${weights.humor} 議論性${weights.controversy} " +
                            "創作性${weights.creativity} 会話${weights.conversational} " +
                            "共感${weights.relatability} 情報量${weights.informativeness} " +
                            "品質${weights.qualityScore} 深さ${weights.depth} " +
                            "好み一致${weights.topicAffinity} 著者${weights.authorAffinity} " +
                            "反応数${weights.socialEngagement} 新しさ${weights.freshness} " +
                            "探索率${weights.explorationRate}",
                    )
                    appendLine(
                        "興味なし記録: ${db.algorithmDao().getAllNotInterestedPosts().size}件",
                    )
                }
                val result = container.llmRouter.completeForFeedPrompt(
                    modelConfigId = modelConfigId,
                    request = LlmRequest(
                        messages = listOf(
                            LlmMessage(role = "system", text = FeedPromptTuning.systemPrompt()),
                            LlmMessage(
                                role = "user",
                                text = FeedPromptTuning.userPrompt(text, active, personalContext = personalContext),
                            ),
                        ),
                        maxTokens = 1200,
                        temperature = 0.2,
                        expectJson = true,
                        fastTask = true,
                    ),
                    settings = current,
                )
                val answer = FeedPromptTuning.parseAnswer(result.response.text)
                val parsed = if (answer == null) {
                    FeedPromptTuning.parseReply(
                        text = result.response.text,
                        sourcePrompt = text,
                        nowMs = container.clock.nowMs(),
                        current = active,
                    )
                } else {
                    null
                }
                when {
                    answer != null -> db.settingsChatDao().insert(
                        SettingsChatMessageEntity(
                            id = UUID.randomUUID().toString(),
                            role = "tuning_assistant",
                            text = answer,
                            modelLabel = result.label,
                            createdAt = container.clock.nowMs(),
                        ),
                    )
                    parsed != null -> {
                        _pendingFeedTuning.value = parsed
                        db.settingsChatDao().insert(
                            SettingsChatMessageEntity(
                                id = UUID.randomUUID().toString(),
                                role = "tuning_assistant",
                                text = if (parsed.rules.isEmpty()) {
                                    "調整を解除して通常のおすすめに戻します。"
                                } else {
                                    parsed.describeJa(container.clock.nowMs())
                                        .joinToString("\n") { "・$it" }
                                },
                                modelLabel = result.label,
                                pendingChangesJson = FeedPromptTuning.encode(parsed),
                                createdAt = container.clock.nowMs(),
                            ),
                        )
                    }
                    else -> showMessage("調整内容を解釈できませんでした。言い方を変えて試してください")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage("プロンプト調整に失敗しました: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                _isFeedPromptSending.value = false
            }
        }
    }

    fun applyPendingFeedTuning() {
        val pending = _pendingFeedTuning.value ?: return
        _pendingFeedTuning.value = null
        // Explicit tuning is written into the interest profile; the old
        // settings JSON is cleared so the profile is the single store.
        viewModelScope.launch(Dispatchers.IO) {
            container.interactionTracker.applyExplicitTuning(pending, accounts.value)
            // The tuning is also mixed into resident personas afterwards
            // as new interests / dislikes.
            container.personaEvolution.applyTuning(
                pending, accounts.value, container.clock.nowMs(),
            )
        }
        updateSettings { it.copy(feedTuningJson = "") }
        if (pending.rules.isNotEmpty()) {
            showMessage("おすすめの調整を適用しました")
            maybeBackfillFeedPosts(pending)
        } else {
            showMessage("おすすめの調整を解除しました")
        }
    }

    fun discardPendingFeedTuning() {
        _pendingFeedTuning.value = null
    }

    /** Applies the tuning proposal attached to a chat message. */
    fun applyFeedTuningMessage(messageId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val message = db.settingsChatDao().getById(messageId) ?: return@launch
            val pending = FeedPromptTuning.decode(message.pendingChangesJson) ?: return@launch
            container.interactionTracker.applyExplicitTuning(pending, accounts.value)
            container.personaEvolution.applyTuning(
                pending, accounts.value, container.clock.nowMs(),
            )
            db.settingsChatDao().insert(message.copy(pendingChangesJson = null))
            updateSettings { it.copy(feedTuningJson = "") }
            if (pending.rules.isNotEmpty()) {
                maybeBackfillFeedPosts(pending)
            }
        }
    }

    fun discardFeedTuningMessage(messageId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val message = db.settingsChatDao().getById(messageId) ?: return@launch
            db.settingsChatDao().insert(message.copy(pendingChangesJson = null))
        }
    }

    fun clearFeedTuningChatHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            db.settingsChatDao().deleteTuningChat()
        }
    }

    fun clearFeedTuning() {
        viewModelScope.launch(Dispatchers.IO) {
            container.interactionTracker.clearExplicitTuning()
        }
        updateSettings { it.copy(feedTuningJson = "") }
        showMessage("おすすめの調整を解除しました")
    }

    /**
     * When the tuning matches too few existing posts, generate fresh ones
     * on the missing topics and stamp them in the past (within the
     * configured lookback) so the timeline reads as if they had been
     * there. Normal budget/safety pipeline; debug mode shows the marker
     * in the model label. Controlled from settings (on/off, count, range).
     */
    private fun maybeBackfillFeedPosts(state: FeedTuningState) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = container.preferences.current()
            if (!current.feedBackfillEnabled || current.feedBackfillMaxPerAdjustment <= 0) {
                return@launch
            }
            if (!_isFeedBackfillRunning.compareAndSet(expect = false, update = true)) {
                return@launch
            }
            try {
                val nowMs = container.clock.nowMs()
                val allPosts = posts.value
                val analysesById = analyses.value.associateBy { it.postId }
                val accountsById = accounts.value.associateBy { it.id }
                val missing = FeedPromptTuning.shortage(
                    posts = allPosts,
                    analysesByPostId = analysesById,
                    accountsById = accountsById,
                    topicsOf = { post ->
                        container.feedRankingEngine.parseTopics(
                            analysesById[post.id]?.topicsJson,
                        )
                    },
                    state = state,
                    nowMs = nowMs,
                )
                if (missing.isEmpty()) return@launch
                val authors = accounts.value
                    .filter { !it.isHumanOwner && !it.isExternalAgent && !it.isMuted && !it.isBlocked }
                    .shuffled()
                if (authors.isEmpty()) return@launch
                val surrounding = allPosts
                    .filter { !it.isHiddenBySafety && it.replyToPostId == null }
                    .sortedByDescending { it.createdAt }
                    .take(20)
                val lookbackMs = current.feedBackfillLookbackHours * 3_600_000L
                var generated = 0
                var authorIndex = 0
                while (generated < current.feedBackfillMaxPerAdjustment) {
                    val rule = missing[generated % missing.size]
                    val author = authors[authorIndex % authors.size]
                    authorIndex++
                    val backdateMs = if (lookbackMs <= 900_000L) {
                        lookbackMs
                    } else {
                        900_000L + kotlin.random.Random.nextLong(lookbackMs - 900_000L)
                    }
                    val post = runCatching {
                        container.aiContentGenerator.generateOriginalPost(
                            author = author,
                            surroundingPosts = surrounding,
                            topTrends = emptyList(),
                            deferredSearchKeyword = null,
                            settings = current,
                            topicHint = FeedPromptTuning.backfillTopicHint(rule),
                            createdAtOverrideMs = nowMs - backdateMs,
                        )
                    }.getOrNull()
                    if (post == null) break
                    generated++
                }
            } finally {
                _isFeedBackfillRunning.value = false
            }
        }
    }

    fun clearSettingsChatHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            db.settingsChatDao().deleteSettingsChat()
        }
    }

    /**
     * Snapshot of everything visible on the settings/detail screens except
     * blacklisted secrets and ban-risk content (see SettingsBlacklist).
     * The settings assistant references and changes settings from this.
     */
    private suspend fun buildSettingsSnapshot(current: SolisSettings): SettingsSnapshot {
        val netStatus = container.mcpNetworkMonitor.evaluate(current.mcpBindMode)
        val serverState = container.mcpServer.state.value
        val relayState = container.mcpRelayClient.state.value
        val allAccounts = db.accountDao().getAll()
        return SettingsSnapshot(
            providers = db.llmConfigDao().getAllProviders(),
            models = db.llmConfigDao().getAllModels(),
            assignments = db.llmConfigDao().getAllRoleAssignments(),
            weightVersions = db.algorithmDao().getAllWeightVersions(),
            topicAffinities = db.algorithmDao().getAllTopicAffinities(),
            notInterestedCount = db.algorithmDao().getAllNotInterestedPosts().size,
            ownerSeenPostCount = allAccounts.firstOrNull { it.isHumanOwner }
                ?.let { db.algorithmDao().getSeenPostIds(it.id).size } ?: 0,
            mcpTokens = db.mcpDao().getAllTokens(),
            mcpKeys = db.mcpDao().getAllAgentKeys(),
            mcpAudits = db.mcpDao().getRecentAuditLogs(15),
            accountHandles = allAccounts.associate { it.id to it.handle },
            aiResidentCount = allAccounts.count { !it.isHumanOwner && !it.isExternalAgent },
            appVersionName = currentVersionName,
            appVersionCode = currentVersionCode,
            mcpServerStatus = serverState.statusMessage,
            mcpEndpointUrl = serverState.endpointUrl,
            // Relay phase/message and secret presence only: the secret
            // itself is blacklisted and never enters the snapshot.
            mcpRelayStatus = relayState.phase.name +
                (relayState.message?.let { ": $it" } ?: "") +
                if (relayState.retryAttempt > 0) {
                    "（再接続${relayState.retryAttempt}回目・約" +
                        "${(relayState.reconnectDelayMs + 999) / 1000}秒後）"
                } else {
                    ""
                },
            mcpRelaySecretConfigured = container.preferences.hasMcpRelaySecret(),
            mcpAuditTotalCount = db.mcpDao().countAuditLogs(),
            mcpAuditStatusCounts = db.mcpDao().auditStatusCounts()
                .associate { it.status to it.count.toInt() },
            mcpNetworkWarning = netStatus.warningMessage,
            tailscaleIp = netStatus.tailscaleIp,
            lanWifiIp = netStatus.lanWifiIp,
        )
    }

    /** Executes validated dynamic (database-backed) setting changes. */
    private suspend fun applyExtendedChanges(changes: List<ValidatedChange.Proposed>) {
        val extended = changes.filter { it.extendedApply != null }
        if (extended.isEmpty()) return
        val now = container.clock.nowMs()
        // Role assignments: merge mode/models/fallback per role.
        val roleChanges = extended.filter {
            it.extendedApply is ExtendedApply.RoleModels ||
                it.extendedApply is ExtendedApply.RoleMode ||
                it.extendedApply is ExtendedApply.RoleFallback
        }
        val roles = roleChanges.map {
            when (val apply = it.extendedApply) {
                is ExtendedApply.RoleModels -> apply.role
                is ExtendedApply.RoleMode -> apply.role
                is ExtendedApply.RoleFallback -> apply.role
                else -> ""
            }
        }.distinct()
        for (role in roles) {
            var assignment = db.llmConfigDao().getRoleAssignment(role)
                ?: ModelRoleAssignmentEntity(role = role, updatedAt = now)
            for (change in roleChanges) {
                when (val apply = change.extendedApply) {
                    is ExtendedApply.RoleModels -> if (apply.role == role) {
                        val ids = (change.newValue as SettingValue.StringListVal).values
                        assignment = assignment.copy(
                            selectedModelConfigIdsJson = json.encodeToString(
                                kotlinx.serialization.builtins.ListSerializer(
                                    kotlinx.serialization.serializer<String>(),
                                ),
                                ids,
                            ),
                        )
                    }
                    is ExtendedApply.RoleMode -> if (apply.role == role) {
                        assignment = assignment.copy(
                            selectionMode = (change.newValue as SettingValue.EnumVal).value,
                        )
                    }
                    is ExtendedApply.RoleFallback -> if (apply.role == role) {
                        assignment = assignment.copy(
                            fallbackPolicy = (change.newValue as SettingValue.EnumVal).value,
                        )
                    }
                    else -> Unit
                }
            }
            db.llmConfigDao().upsertRoleAssignment(assignment.copy(updatedAt = now))
        }
        // Algorithm weights: one new guarded version for all weight fields.
        val weightChanges = extended.filter { it.extendedApply is ExtendedApply.AlgorithmWeight }
        if (weightChanges.isNotEmpty()) {
            val active = container.selfImprovementEngine.ensureInitialWeights()
            val currentWeights = runCatching {
                json.decodeFromString<RankingWeights>(active.weightsJson)
            }.getOrDefault(RankingWeights())
            var proposed = currentWeights
            for (change in weightChanges) {
                val field = (change.extendedApply as ExtendedApply.AlgorithmWeight).field
                proposed = ExtendedSettings.withWeight(
                    proposed, field, (change.newValue as SettingValue.DoubleVal).value,
                )
            }
            val guarded = WeightSafetyGuard.guard(currentWeights, proposed)
            val nextVersion =
                (db.algorithmDao().getAllWeightVersions().maxOfOrNull { it.version } ?: 1) + 1
            db.algorithmDao().upsertWeightVersion(
                AlgorithmWeightVersionEntity(
                    version = nextVersion,
                    weightsJson = json.encodeToString(guarded),
                    rationale = "設定アシスタントから手動変更",
                    metricsSnapshotJson = "{}",
                    isActive = true,
                    createdAt = now,
                ),
            )
            db.algorithmDao().activateWeightVersion(nextVersion)
        }
        for (change in extended) {
            when (val apply = change.extendedApply) {
                is ExtendedApply.RoleModels, is ExtendedApply.RoleMode,
                is ExtendedApply.RoleFallback, is ExtendedApply.AlgorithmWeight -> Unit
                is ExtendedApply.AlgorithmRollback -> {
                    val version = (change.newValue as SettingValue.EnumVal).value.toIntOrNull()
                    if (version != null) container.selfImprovementEngine.rollbackToVersion(version)
                }
                is ExtendedApply.SettingsChatModel -> {
                    val id = (change.newValue as SettingValue.EnumVal).value
                    container.preferences.update {
                        it.copy(settingsChatModelConfigId = if (id == "NONE") null else id)
                    }
                }
                is ExtendedApply.FeedPromptModel -> {
                    val id = (change.newValue as SettingValue.EnumVal).value
                    container.preferences.update {
                        it.copy(feedPromptModelConfigId = if (id == "NONE") null else id)
                    }
                }
                is ExtendedApply.ReportReviewModel -> {
                    val id = (change.newValue as SettingValue.EnumVal).value
                    container.preferences.update {
                        it.copy(reportReviewModelConfigId = if (id == "NONE") null else id)
                    }
                }
                is ExtendedApply.ModerationFallbackModel -> {
                    val id = (change.newValue as SettingValue.EnumVal).value
                    container.preferences.update {
                        it.copy(moderationFallbackModelConfigId = if (id == "NONE") null else id)
                    }
                }
                is ExtendedApply.ProviderEnabled -> db.llmConfigDao().getProviderById(apply.providerId)
                    ?.let {
                        db.llmConfigDao().upsertProvider(
                            it.copy(isEnabled = (change.newValue as SettingValue.Bool).value),
                        )
                    }
                is ExtendedApply.ProviderDisplayName -> db.llmConfigDao().getProviderById(apply.providerId)
                    ?.let {
                        db.llmConfigDao().upsertProvider(
                            it.copy(displayName = (change.newValue as SettingValue.StringVal).value),
                        )
                    }
                is ExtendedApply.ProviderBaseUrl -> db.llmConfigDao().getProviderById(apply.providerId)
                    ?.let {
                        db.llmConfigDao().upsertProvider(
                            it.copy(baseUrl = (change.newValue as SettingValue.StringVal).value),
                        )
                    }
                is ExtendedApply.ProviderTokenLimit -> db.llmConfigDao().getProviderById(apply.providerId)
                    ?.let {
                        val v = (change.newValue as SettingValue.IntVal).value
                        db.llmConfigDao().upsertProvider(
                            it.copy(tokenLimit = if (v == 0) null else v.toLong()),
                        )
                        container.quotaManager.healStaleBudgetPauses()
                    }
                is ExtendedApply.ProviderCostLimit -> db.llmConfigDao().getProviderById(apply.providerId)
                    ?.let {
                        val v = (change.newValue as SettingValue.DoubleVal).value
                        db.llmConfigDao().upsertProvider(
                            it.copy(costLimitUsd = if (v == 0.0) null else v),
                        )
                        container.quotaManager.healStaleBudgetPauses()
                    }
                is ExtendedApply.ProviderPauseHours -> db.llmConfigDao().getProviderById(apply.providerId)
                    ?.let {
                        db.llmConfigDao().upsertProvider(
                            it.copy(
                                budgetPauseDurationMinutes =
                                    (change.newValue as SettingValue.IntVal).value * 60,
                            ),
                        )
                        container.quotaManager.healStaleBudgetPauses()
                    }
                is ExtendedApply.ProviderResume -> db.llmConfigDao().getProviderById(apply.providerId)
                    ?.let {
                        db.llmConfigDao().upsertProvider(
                            it.copy(circuitBrokenReason = null, isEnabled = true),
                        )
                    }
                is ExtendedApply.ProviderDelete -> {
                    db.llmConfigDao().deleteModelsForProvider(apply.providerId)
                    db.llmConfigDao().deleteProvider(apply.providerId)
                }
                is ExtendedApply.ModelEnabled -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(isEnabled = (change.newValue as SettingValue.Bool).value),
                        )
                    }
                is ExtendedApply.ModelDisplayName -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(displayName = (change.newValue as SettingValue.StringVal).value),
                        )
                    }
                is ExtendedApply.ModelId -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(modelId = (change.newValue as SettingValue.StringVal).value),
                        )
                    }
                is ExtendedApply.ModelSupportsVision -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(supportsVision = (change.newValue as SettingValue.Bool).value),
                        )
                    }
                is ExtendedApply.ModelDisableThinking -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(
                                disableThinkingForFastTasks =
                                    (change.newValue as SettingValue.Bool).value,
                            ),
                        )
                    }
                is ExtendedApply.ModelInputPrice -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(
                                inputPricePerMillionUsd =
                                    (change.newValue as SettingValue.DoubleVal).value,
                            ),
                        )
                    }
                is ExtendedApply.ModelOutputPrice -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(
                                outputPricePerMillionUsd =
                                    (change.newValue as SettingValue.DoubleVal).value,
                            ),
                        )
                    }
                is ExtendedApply.ModelImagePrice -> db.llmConfigDao().getModelById(apply.modelId)
                    ?.let {
                        db.llmConfigDao().upsertModel(
                            it.copy(
                                pricePerImageUsd =
                                    (change.newValue as SettingValue.DoubleVal).value,
                            ),
                        )
                    }
                is ExtendedApply.McpTokenRevoke -> container.mcpAuthManager.revokeToken(apply.tokenId)
                is ExtendedApply.McpKeyRevoke -> container.mcpAuthManager.revokeAgentKey(apply.keyId)
                is ExtendedApply.McpTokenScopes -> db.mcpDao().getById(apply.tokenId)?.let {
                    db.mcpDao().upsertToken(it.copy(scopesJson = scopesJsonOf(change)))
                }
                is ExtendedApply.McpTokenRateLimit -> db.mcpDao().getById(apply.tokenId)?.let {
                    db.mcpDao().upsertToken(
                        it.copy(rateLimitPerMin = (change.newValue as SettingValue.IntVal).value),
                    )
                }
                is ExtendedApply.McpTokenWriteRateLimit -> db.mcpDao().getById(apply.tokenId)?.let {
                    db.mcpDao().upsertToken(
                        it.copy(writeRateLimitPerMin = (change.newValue as SettingValue.IntVal).value),
                    )
                }
                is ExtendedApply.McpTokenDailyPostLimit -> db.mcpDao().getById(apply.tokenId)?.let {
                    db.mcpDao().upsertToken(
                        it.copy(dailyPostLimit = (change.newValue as SettingValue.IntVal).value),
                    )
                }
                is ExtendedApply.McpKeyScopes -> db.mcpDao().getAgentKeyById(apply.keyId)?.let {
                    db.mcpDao().upsertAgentKey(it.copy(scopesJson = scopesJsonOf(change)))
                }
                is ExtendedApply.McpKeyRateLimit -> db.mcpDao().getAgentKeyById(apply.keyId)?.let {
                    db.mcpDao().upsertAgentKey(
                        it.copy(rateLimitPerMin = (change.newValue as SettingValue.IntVal).value),
                    )
                }
                is ExtendedApply.McpKeyWriteRateLimit -> db.mcpDao().getAgentKeyById(apply.keyId)?.let {
                    db.mcpDao().upsertAgentKey(
                        it.copy(writeRateLimitPerMin = (change.newValue as SettingValue.IntVal).value),
                    )
                }
                is ExtendedApply.McpKeyDailyPostLimit -> db.mcpDao().getAgentKeyById(apply.keyId)?.let {
                    db.mcpDao().upsertAgentKey(
                        it.copy(dailyPostLimit = (change.newValue as SettingValue.IntVal).value),
                    )
                }
                null -> Unit
            }
        }
    }

    private fun scopesJsonOf(change: ValidatedChange.Proposed): String =
        if ((change.newValue as SettingValue.EnumVal).value == "read_write") {
            "[\"read\",\"write\"]"
        } else {
            "[\"read\"]"
        }

    fun sendSettingsChatMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || !_isSettingsChatSending.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch(Dispatchers.IO) {
            val chatDao = db.settingsChatDao()
            val now = container.clock.nowMs()
            try {
                if (SettingsInputSanitizer.containsLikelySecret(text)) {
                    insertAssistantChatMessage(
                        chatDao = chatDao,
                        text = "APIキーやトークンのような秘密情報らしい文字列が含まれていたため、送信せず履歴にも保存しませんでした。秘密情報は入力しないでください。",
                        modelLabel = null,
                        pendingChanges = emptyList(),
                        afterMs = now,
                    )
                    return@launch
                }
                val current = container.preferences.current()
                val modelConfigId = current.settingsChatModelConfigId
                if (modelConfigId.isNullOrBlank()) {
                    insertAssistantChatMessage(
                        chatDao = chatDao,
                        text = "設定アシスタントで使うモデルが選択されていません。画面上部のモデル選択から登録済みモデルを選んでください。",
                        modelLabel = null,
                        pendingChanges = emptyList(),
                        afterMs = now,
                    )
                    return@launch
                }
                val safeText = SettingsInputSanitizer.redact(text)
                chatDao.insert(
                    SettingsChatMessageEntity(
                        id = "settings_chat_${UUID.randomUUID()}",
                        role = "user",
                        text = safeText,
                        createdAt = now,
                    ),
                )
                val history = chatDao.getLatest(30)
                // Message order is cache-shaped: the large fixed system
                // prompt (instructions + settings reference) comes first and
                // never changes between turns, then the variable current
                // values, then the append-only conversation history. Provider
                // prefix caches can therefore reuse the fixed part; see
                // SettingsDocument.
                // Cost aggregates (no API keys / prompts) so the assistant can
                // answer fee questions from recorded data instead of guessing.
                val usageLogs = db.apiUsageDao().getAll()
                val allProviders = db.llmConfigDao().getAllProviders()
                val costSummary = ApiUsageAnalytics.summaryTextForAssistant(
                    result = ApiUsageAnalytics.aggregate(
                        logs = usageLogs,
                        providerNames = allProviders.associate { it.id to it.displayName },
                    ),
                    todayDateKey = container.clock.todayDateKey(),
                    limitStatus = currentApiLimitStatus(usageLogs, allProviders, current),
                )
                // Moderation aggregates only (counts by status/category/
                // source/outcome): moderation detail is blacklisted, so
                // never a body, reason, score, author, blocked content, or
                // refusal/circuit-breaker reason.
                val moderationSummary = SafetyBlockHistory.assistantSummary(
                    flags = db.safetyFlagDao().getAll(),
                    usageLogs = usageLogs,
                    routeBlocks = db.routeBlockHistoryDao().getAll(),
                    reports = db.postReportDao().getAll(),
                )
                // Everything visible on the settings/detail screens except
                // blacklisted secrets and ban-risk content.
                val snapshot = buildSettingsSnapshot(current)
                val extendedDescriptors = ExtendedSettings.descriptors(snapshot, current)
                val extendedReference = ExtendedSettings.buildReferenceText(
                    snapshot, current, extendedDescriptors,
                )
                val messages = buildList {
                    add(LlmMessage(role = "system", text = SettingsDocument.buildSystemPrompt()))
                    add(
                        LlmMessage(
                            role = "user",
                            text = SettingsDocument.buildCurrentValues(
                                current,
                                TimeContext.currentLine(container.clock.nowMs(), container.clock.zoneId()),
                                extendedReference,
                            ),
                        ),
                    )
                    add(LlmMessage(role = "user", text = costSummary))
                    add(LlmMessage(role = "user", text = moderationSummary))
                    history.forEach { m ->
                        val role = if (m.role == "user") "user" else "assistant"
                        add(LlmMessage(role = role, text = SettingsInputSanitizer.redact(m.text)))
                    }
                }
                val request = LlmRequest(
                    messages = messages,
                    // Reasoning models count reasoning tokens toward this
                    // budget, so leave headroom beyond the visible JSON reply.
                    maxTokens = 3072,
                    temperature = 0.3,
                    expectJson = true,
                    cacheStablePrefix = true,
                    // Effort is resolved by the router from the user's
                    // global / settings-assistant effort setting.
                )
                val result = container.llmRouter.completeForSettingsChat(
                    modelConfigId = modelConfigId,
                    request = request,
                    settings = current,
                )
                val reply = SettingsChatProtocol.parseReply(result.response.text)
                val validated = SettingsChangeValidator.validateAll(
                    proposals = reply.changes,
                    descriptors = SettingsRegistry.descriptors,
                    current = current,
                    extended = extendedDescriptors,
                )
                val valid = validated.filterIsInstance<ValidatedChange.Proposed>()
                val rejected = validated.filterIsInstance<ValidatedChange.Rejected>()
                val pendingProposals = valid
                    .map { SettingsChatProtocol.proposalOf(it.descriptor.key, it.newValue) }
                    .distinctBy { it.key }
                val (validActions, rejectedActions) =
                    SettingsChatProtocol.validateActions(reply.actions)
                val baseMessage = SettingsInputSanitizer.redact(
                    reply.message.ifBlank {
                        when {
                            validActions.isNotEmpty() -> "アクションを実行します。確認カードで適用してください。"
                            pendingProposals.isNotEmpty() -> "設定変更を提案します。"
                            else -> "了解しました。"
                        }
                    },
                )
                val rejectedNote = buildString {
                    if (rejected.isNotEmpty()) {
                        append("\n\n検証できなかった変更:\n")
                        append(rejected.joinToString("\n") { "- ${it.key}: ${it.reason}" })
                    }
                    if (rejectedActions.isNotEmpty()) {
                        append("\n\n実行できないアクション:\n")
                        append(rejectedActions.joinToString("\n") { "- $it" })
                    }
                }
                insertAssistantChatMessage(
                    chatDao = chatDao,
                    text = baseMessage + rejectedNote,
                    modelLabel = result.label,
                    pendingChanges = pendingProposals,
                    pendingActions = validActions,
                    afterMs = now,
                )
            } catch (e: Exception) {
                insertAssistantChatMessage(
                    chatDao = chatDao,
                    text = SettingsInputSanitizer.redact(
                        "設定アシスタントの呼び出しに失敗しました: ${e.message ?: e.javaClass.simpleName}",
                    ),
                    modelLabel = null,
                    pendingChanges = emptyList(),
                    afterMs = now,
                )
            } finally {
                _isSettingsChatSending.value = false
            }
        }
    }

    private suspend fun insertAssistantChatMessage(
        chatDao: com.solis.sns.data.local.dao.SettingsChatDao,
        text: String,
        modelLabel: String?,
        pendingChanges: List<SettingsChangeProposal>,
        afterMs: Long,
        pendingActions: List<SettingsChatActionProposal> = emptyList(),
    ) {
        val latest = chatDao.getLatest(1).lastOrNull()?.createdAt ?: 0L
        val createdAt = maxOf(container.clock.nowMs(), afterMs + 1L, latest + 1L)
        chatDao.insert(
            SettingsChatMessageEntity(
                id = "settings_chat_${UUID.randomUUID()}",
                role = "assistant",
                text = text,
                modelLabel = modelLabel,
                pendingChangesJson = if (pendingChanges.isNotEmpty() || pendingActions.isNotEmpty()) {
                    SettingsChatProtocol.encodePending(
                        SettingsChatPending(changes = pendingChanges, actions = pendingActions),
                    )
                } else {
                    null
                },
                createdAt = createdAt,
            ),
        )
    }

    fun applySettingsChatPendingChanges(messageId: String, confirmedDanger: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val chatDao = db.settingsChatDao()
            val message = chatDao.getById(messageId) ?: return@launch
            val pending = SettingsChatProtocol.decodePending(message.pendingChangesJson)
            val proposals = pending.changes
            val (actions, _) = SettingsChatProtocol.validateActions(pending.actions)
            if (proposals.isEmpty() && actions.isEmpty()) return@launch
            val current = container.preferences.current()
            val snapshot = buildSettingsSnapshot(current)
            val validated = SettingsChangeValidator.validateAll(
                proposals = proposals,
                descriptors = SettingsRegistry.descriptors,
                current = current,
                extended = ExtendedSettings.descriptors(snapshot, current),
            )
            val valid = validated.filterIsInstance<ValidatedChange.Proposed>()
            val rejected = validated.filterIsInstance<ValidatedChange.Rejected>()
            if (SettingsChangeValidator.requiresConfirmation(valid) && !confirmedDanger) {
                showMessage("危険度が「要確認」以上の変更には確認が必要です")
                return@launch
            }
            if (valid.isNotEmpty()) {
                container.preferences.update { latest ->
                    SettingsChangeValidator.applyAll(latest, valid)
                }
                val next = container.preferences.current()
                applySettingsSideEffects(current, next)
                applyExtendedChanges(valid)
            }
            chatDao.insert(message.copy(pendingChangesJson = null))
            // Actions run only after this explicit user confirmation, with
            // the settings as they stand after any confirmed changes above.
            // The engine itself enforces its gates (minimum signals etc.) and
            // reports why it skipped; settings are never adjusted to force it.
            val actionResults = actions.map { action ->
                when (action.type) {
                    SettingsChatActionType.RUN_SELF_IMPROVEMENT -> {
                        val settingsNow = container.preferences.current()
                        when (val r = container.selfImprovementEngine
                            .optimizeWithReport(settingsNow, force = true)) {
                            is SelfImprovementResult.Applied -> buildString {
                                appendLine("自己改善を実行しました（v${r.version}、行動ログ${r.signalCount}件）。")
                                appendLine("診断: ${r.rationale}")
                                if (r.weightChanges.isNotEmpty()) {
                                    appendLine("重みの主な変化:")
                                    r.weightChanges.forEach { appendLine("- $it") }
                                } else {
                                    appendLine("重みに目立った変化はありませんでした。")
                                }
                            }.trim()
                            is SelfImprovementResult.Skipped ->
                                "自己改善は実行しませんでした: ${r.reason}"
                            is SelfImprovementResult.Failed ->
                                "自己改善に失敗しました: ${r.reason}"
                        }
                    }
                    else -> "実行できないアクションです: ${action.type}"
                }
            }
            val resultText = buildString {
                if (valid.isNotEmpty()) {
                    appendLine("設定を適用しました:")
                    valid.forEach { change ->
                        appendLine(
                            "- ${change.descriptor.nameJa}: " +
                                "${change.descriptor.formatValue(change.currentValue)} → " +
                                change.descriptor.formatValue(change.newValue),
                        )
                    }
                }
                if (rejected.isNotEmpty()) {
                    if (isNotEmpty()) appendLine()
                    appendLine("適用できなかった項目:")
                    rejected.forEach { appendLine("- ${it.key}: ${it.reason}") }
                }
                actionResults.forEach { actionText ->
                    if (isNotEmpty()) appendLine()
                    appendLine(actionText)
                }
                if (isEmpty()) append("適用できる変更がありませんでした。")
            }.trim()
            insertAssistantChatMessage(
                chatDao = chatDao,
                text = resultText,
                modelLabel = null,
                pendingChanges = emptyList(),
                afterMs = message.createdAt,
            )
        }
    }

    fun discardSettingsChatPendingChanges(messageId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val chatDao = db.settingsChatDao()
            val message = chatDao.getById(messageId) ?: return@launch
            if (message.pendingChangesJson.isNullOrBlank()) return@launch
            chatDao.insert(message.copy(pendingChangesJson = null))
            insertAssistantChatMessage(
                chatDao = chatDao,
                text = "変更案・アクションを破棄しました（設定は変更されていません）。",
                modelLabel = null,
                pendingChanges = emptyList(),
                afterMs = message.createdAt,
            )
        }
    }

    // --- Onboarding ---

    fun acceptTermsAndAge() {
        updateSettings {
            it.copy(
                acceptedTosVersion = SolisSettings.CURRENT_TOS_VERSION,
                confirmedAge18Plus = true,
            )
        }
    }

    fun createOrUpdateOwnerAccount(displayName: String, handleRaw: String, bio: String, onDone: () -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanName = displayName.trim().ifBlank { "オーナー" }.take(32)
            val cleanHandle = handleRaw.trim()
                .lowercase()
                .replace(Regex("[^a-z0-9_]"), "_")
                .trim('_')
                .ifBlank { "owner" }
                .take(20)
            val existing = db.accountDao().getHumanOwner()
            val entity = if (existing != null) {
                existing.copy(displayName = cleanName, handle = cleanHandle, bio = bio.trim().take(160))
            } else {
                AccountEntity(
                    id = "human_owner_${UUID.randomUUID()}",
                    handle = cleanHandle,
                    displayName = cleanName,
                    bio = bio.trim().take(160),
                    avatarColorHex = "#0F1419",
                    avatarPattern = "RING",
                    isHumanOwner = true,
                    createdAt = container.clock.nowMs(),
                )
            }
            db.accountDao().upsert(entity)
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch(Dispatchers.IO) {
            container.roleRoutingManager.ensureRecommendedDefaults(forceOverwrite = false)
            container.selfImprovementEngine.ensureInitialWeights()
            container.preferences.update { it.copy(onboardingCompleted = true) }
            val current = container.preferences.current()
            SimulationWorker.schedule(container.appContext, current)
        }
    }

    // --- Posting & Engagement ---

    fun publishHumanPost(
        context: Context,
        content: String,
        photoUris: List<Uri>,
        replyToPostId: String? = null,
        quoteOfPostId: String? = null,
        onDone: () -> Unit = {},
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val owner = db.accountDao().getHumanOwner() ?: return@launch
            val trimmed = content.trim()
            if (trimmed.isBlank() && photoUris.isEmpty()) return@launch
            val savedPaths = photoUris.take(4).mapNotNull { uri ->
                runCatching { container.mediaStorage.saveHumanPhotoFromUri(context, uri).absolutePath }.getOrNull()
            }
            val now = container.clock.nowMs()
            val parent = replyToPostId?.let { db.postDao().getById(it) }
            if (replyToPostId != null && (parent == null || parent.isHiddenBySafety)) {
                showMessage("返信先の投稿が見つかりません")
                withContext(Dispatchers.Main) { onDone() }
                return@launch
            }
            val quoted = quoteOfPostId?.let { db.postDao().getById(it) }
            if (quoteOfPostId != null && (quoted == null || quoted.isHiddenBySafety)) {
                showMessage("引用元の投稿が見つかりません")
                withContext(Dispatchers.Main) { onDone() }
                return@launch
            }
            val currentSettings = container.preferences.current()
            // The human owner goes through the same pre-publish safety check
            // as AI/MCP posts. A flagged post is stored safety-hidden with a
            // flag notification (appealable), never silently dropped, and no
            // mentions/reply counts/analysis are applied while it is hidden.
            val imageInputs = savedPaths.take(currentSettings.maxVisionImagesPerPost.coerceIn(1, 4))
                .mapNotNull { path ->
                    container.mediaStorage.prepareForVisionBase64(path, maxDimension = 1024)
                        ?.let { (mime, b64) -> LlmImageInput(mime, b64) }
                }
            val safetyCheck = container.safetyFlagService.check(trimmed, imageInputs)
            val post = PostEntity(
                id = "human_post_${UUID.randomUUID()}",
                authorId = owner.id,
                content = trimmed,
                imageUri = savedPaths.firstOrNull(),
                imageUrisJson = json.encodeToString(savedPaths),
                replyToPostId = parent?.id,
                quoteOfPostId = quoted?.id,
                rootThreadPostId = parent?.let { it.rootThreadPostId ?: it.id },
                threadDepth = parent?.let { it.threadDepth + 1 } ?: 0,
                analysisStatus = if (safetyCheck.allowed) {
                    AnalysisStatus.PENDING
                } else {
                    AnalysisStatus.SKIPPED_SAFETY
                },
                isHiddenBySafety = !safetyCheck.allowed,
                createdAt = now,
            )
            db.postDao().upsert(post)
            if (!safetyCheck.allowed) {
                container.safetyFlagService.recordFlag(
                    post = post,
                    author = owner,
                    category = safetyCheck.category ?: "MODERATION",
                    reason = safetyCheck.reason ?: "安全検査で検出",
                    source = safetyCheck.source ?: "MODERATION",
                    check = safetyCheck,
                )
                showMessage("安全フラグが付き、投稿は非表示になりました。通知画面から異議申し立てできます")
                withContext(Dispatchers.Main) { onDone() }
                return@launch
            }
            val mentioned = container.mentionService.recordMentions(
                post, owner, currentSettings.snsOsNotificationsEnabled,
            )
            if (quoted != null) {
                db.postDao().incrementQuoteCount(quoted.id, 1)
                container.interactionTracker.record(
                    postId = quoted.id,
                    authorId = quoted.authorId,
                    eventType = InteractionEventType.QUOTE,
                    settings = currentSettings,
                )
            }
            if (parent != null) {
                db.postDao().incrementReplyCount(parent.id, 1)
                container.interactionTracker.record(
                    postId = parent.id,
                    authorId = parent.authorId,
                    eventType = InteractionEventType.REPLY,
                    settings = currentSettings,
                )
            }
            withContext(Dispatchers.Main) { onDone() }

            // Instant responders (rare fixed trait, active hours only) may
            // reply within roughly ten seconds. Scheduled before analysis
            // so analysis latency does not eat the window; the engine
            // enforces trait, active hours, cap, cooldown, budget, safety.
            launch {
                delay(InstantResponderPolicy.MIN_DELAY_MS)
                runCatching {
                    container.simulationEngine.processInstantOwnerPostReaction(
                        postId = post.id,
                        settings = container.preferences.current(),
                    )
                }
                runCatching {
                    container.simulationEngine.processPendingMentions(
                        settings = container.preferences.current(),
                        forceDue = true,
                        instantOnly = true,
                    )
                }
            }
            // Analyze asynchronously in background (never blocks posting)
            runCatching { container.postAnalysisService.analyzePost(post, currentSettings) }
            // Mentions and replies to a resident are priority events:
            // short delay, then high-probability AI reply.
            val parentAuthor = parent?.let { db.accountDao().getById(it.authorId) }
            val replyToResident = parentAuthor != null &&
                !parentAuthor.isHumanOwner && !parentAuthor.isExternalAgent
            if (replyToResident ||
                mentioned.any { !it.isHumanOwner && !it.isExternalAgent }
            ) {
                launch {
                    delay(30_000L)
                    runCatching {
                        container.simulationEngine.processPendingMentions(
                            settings = container.preferences.current(),
                            forceDue = true,
                        )
                    }
                }
            }
        }
    }

    fun toggleLike(post: PostEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val owner = db.accountDao().getHumanOwner() ?: return@launch
            val already = db.engagementDao().isLiked(owner.id, post.id)
            if (already) {
                val removed = db.engagementDao().deleteLike(owner.id, post.id)
                if (removed > 0) {
                    db.postDao().incrementLikeCount(post.id, -1)
                    container.interactionTracker.record(
                        postId = post.id,
                        authorId = post.authorId,
                        eventType = InteractionEventType.UNLIKE,
                        settings = container.preferences.current(),
                    )
                }
            } else {
                db.engagementDao().insertLike(LikeEntity(owner.id, post.id, container.clock.nowMs()))
                db.postDao().incrementLikeCount(post.id, 1)
                container.interactionTracker.record(
                    postId = post.id,
                    authorId = post.authorId,
                    eventType = InteractionEventType.LIKE,
                    settings = container.preferences.current(),
                )
            }
        }
    }

    fun toggleBookmark(post: PostEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val existing = db.engagementDao().getAllBookmarks().any { it.postId == post.id }
            if (existing) {
                db.engagementDao().deleteBookmark(post.id)
                container.interactionTracker.record(
                    postId = post.id,
                    authorId = post.authorId,
                    eventType = InteractionEventType.UNBOOKMARK,
                    settings = container.preferences.current(),
                )
            } else {
                db.engagementDao().upsertBookmark(BookmarkEntity(post.id, container.clock.nowMs()))
                container.interactionTracker.record(
                    postId = post.id,
                    authorId = post.authorId,
                    eventType = InteractionEventType.BOOKMARK,
                    settings = container.preferences.current(),
                )
            }
        }
    }

    fun repostAsHuman(post: PostEntity) {
        if (post.isHiddenBySafety) return
        viewModelScope.launch(Dispatchers.IO) {
            val owner = db.accountDao().getHumanOwner() ?: return@launch
            // Re-check: the post may have been flagged after it was rendered.
            val current = db.postDao().getById(post.id)
            if (current == null || current.isHiddenBySafety) return@launch
            if (db.postDao().countRepostsByAuthor(post.id, owner.id) > 0) {
                showMessage("すでにリポスト済みです")
                return@launch
            }
            val rp = PostEntity(
                id = "human_repost_${UUID.randomUUID()}",
                authorId = owner.id,
                content = post.content,
                repostOfPostId = post.id,
                analysisStatus = AnalysisStatus.DONE,
                createdAt = container.clock.nowMs(),
            )
            db.postDao().upsert(rp)
            db.postDao().incrementRepostCount(post.id, 1)
            container.interactionTracker.record(
                postId = post.id,
                authorId = post.authorId,
                eventType = InteractionEventType.REPOST,
                settings = container.preferences.current(),
            )
            showMessage("リポストしました")
        }
    }

    fun toggleFollow(targetAccountId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val owner = db.accountDao().getHumanOwner() ?: return@launch
            if (owner.id == targetAccountId) return@launch
            if (db.engagementDao().isFollowing(owner.id, targetAccountId)) {
                db.engagementDao().deleteFollow(owner.id, targetAccountId)
                container.interactionTracker.record(
                    postId = "",
                    authorId = targetAccountId,
                    eventType = InteractionEventType.UNFOLLOW,
                    settings = container.preferences.current(),
                )
            } else {
                db.engagementDao().insertFollow(FollowEntity(owner.id, targetAccountId, container.clock.nowMs()))
                container.interactionTracker.record(
                    postId = "",
                    authorId = targetAccountId,
                    eventType = InteractionEventType.FOLLOW,
                    settings = container.preferences.current(),
                )
            }
        }
    }

    fun toggleMute(accountId: String, currentlyMuted: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.accountDao().setMuted(accountId, !currentlyMuted)
            if (!currentlyMuted) {
                container.interactionTracker.record(
                    postId = "",
                    authorId = accountId,
                    eventType = InteractionEventType.MUTE,
                    settings = container.preferences.current(),
                )
            }
        }
    }

    fun toggleBlock(accountId: String, currentlyBlocked: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.accountDao().setBlocked(accountId, !currentlyBlocked)
            if (!currentlyBlocked) {
                container.interactionTracker.record(
                    postId = "",
                    authorId = accountId,
                    eventType = InteractionEventType.BLOCK,
                    settings = container.preferences.current(),
                )
            }
        }
    }

    fun deleteNonHumanAccount(accountId: String, onDone: () -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val target = db.accountDao().getById(accountId) ?: return@launch
            if (target.isHumanOwner) {
                showMessage("オーナーアカウントは削除できません")
                return@launch
            }
            db.deleteNonHumanAccountCascade(accountId)
            showMessage("${target.displayName} を完全削除しました")
            withContext(Dispatchers.Main) { onDone() }
        }
    }

    fun recordDwellTime(post: PostEntity, dwellMs: Long) {
        val cur = settings.value
        if (!cur.dwellTimeLearningEnabled) return
        if (post.authorId == ownerAccount.value?.id) return
        // Under 600ms the card was barely composed; 600ms..1.5s is the
        // "glanced and scrolled past" weak negative, recorded once per post
        // per session. Longer dwell is positive evidence, also once per
        // session, and is not blocked by an earlier short pass.
        val isShortPass = dwellMs < 1_500L
        if (isShortPass) {
            if (dwellMs < 600L || !shortDwellRecordedPostIds.add(post.id)) return
        } else if (!longDwellRecordedPostIds.add(post.id)) {
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            container.interactionTracker.record(
                postId = post.id,
                authorId = post.authorId,
                eventType = InteractionEventType.DWELL,
                settings = cur,
                dwellTimeMs = dwellMs,
            )
        }
    }

    /**
     * Fresh owner seen set read straight from the DB at ranking time, so
     * the initial For You load can never race the [ownerSeenPostIds]
     * flow's first emission and re-recommend seen posts.
     */
    suspend fun fetchOwnerSeenPostIds(): Set<String> {
        val ownerId = ownerAccount.value?.id
            ?: db.accountDao().getHumanOwner()?.id
            ?: return emptySet()
        return db.algorithmDao().getSeenPostIds(ownerId).toSet()
    }

    /**
     * Records For You impressions that met the seen threshold (see
     * SeenPostPolicy): these posts never enter the owner's recommended
     * candidates again. Unlike dwell learning this is not gated by the
     * dwell setting and includes the owner's own posts — anything shown
     * in For You counts as seen. The visible list is not reshuffled;
     * exclusion applies from the next pull-to-refresh / launch.
     */
    fun markRecommendedSeen(posts: List<PostEntity>) {
        val ownerId = ownerAccount.value?.id ?: return
        val fresh = posts.filter { seenRecordedPostIds.add(it.id) }
        if (fresh.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            db.algorithmDao().insertSeenPosts(
                fresh.map { post ->
                    SeenPostEntity(
                        viewerId = ownerId,
                        postId = post.id,
                        authorId = post.authorId,
                        seenAt = nowMs,
                    )
                },
            )
        }
    }

    /** Detail-open is a mild positive signal, once per post per session. */
    fun recordDetailOpen(post: PostEntity) {
        if (post.authorId == ownerAccount.value?.id) return
        if (!detailOpenRecordedPostIds.add(post.id)) return
        viewModelScope.launch(Dispatchers.IO) {
            container.interactionTracker.record(
                postId = post.id,
                authorId = post.authorId,
                eventType = InteractionEventType.DETAIL_OPEN,
                settings = container.preferences.current(),
            )
        }
    }

    /**
     * Records an explicit not-interested verdict: strong negative profile
     * update plus a decaying exposure/diffusion suppression row. The post is
     * replaced in place with a not-interested card on For You until the user
     * undoes or pulls to refresh; [undoNotInterested] restores the exact
     * pre-tap profile from the snapshot.
     */
    fun markNotInterested(post: PostEntity) {
        if (post.authorId == ownerAccount.value?.id) return
        _hiddenNotInterestedPostIds.value = _hiddenNotInterestedPostIds.value + post.id
        synchronized(notInterestedSnapshots) {
            pendingUndoNotInterestedPostIds.remove(post.id)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val snapshot = container.interactionTracker.record(
                postId = post.id,
                authorId = post.authorId,
                eventType = InteractionEventType.NOT_INTERESTED,
                settings = container.preferences.current(),
            )
            if (snapshot != null) {
                val undoneWhileInFlight = synchronized(notInterestedSnapshots) {
                    if (pendingUndoNotInterestedPostIds.remove(post.id)) {
                        true
                    } else {
                        notInterestedSnapshots[post.id] = snapshot
                        false
                    }
                }
                if (undoneWhileInFlight) {
                    container.interactionTracker.undoNotInterested(snapshot)
                }
            }
        }
    }

    fun undoNotInterested(postId: String) {
        _hiddenNotInterestedPostIds.value = _hiddenNotInterestedPostIds.value - postId
        val snapshot = synchronized(notInterestedSnapshots) {
            val existing = notInterestedSnapshots.remove(postId)
            if (existing == null) {
                pendingUndoNotInterestedPostIds.add(postId)
            }
            existing
        } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            container.interactionTracker.undoNotInterested(snapshot)
        }
    }


    // --- Post reports (report button + AI review) ---

    /** Post/author the report dialog is open for, if any. */
    data class ReportTarget(val post: PostEntity, val author: AccountEntity)

    private val _reportTarget = MutableStateFlow<ReportTarget?>(null)
    val reportTarget: StateFlow<ReportTarget?> = _reportTarget.asStateFlow()

    private val _isSubmittingReport = MutableStateFlow(false)
    val isSubmittingReport: StateFlow<Boolean> = _isSubmittingReport.asStateFlow()

    fun openReport(post: PostEntity, author: AccountEntity) {
        if (author.id == ownerAccount.value?.id) {
            showMessage("自分の投稿は通報できません（AI報告は住民があなたを通報する形で起きます）")
            return
        }
        _reportTarget.value = ReportTarget(post, author)
    }

    fun dismissReport() {
        if (!_isSubmittingReport.value) _reportTarget.value = null
    }

    /** Files the owner's report; the AI review runs immediately when possible. */
    fun submitReport(category: String) {
        val target = _reportTarget.value ?: return
        if (!_isSubmittingReport.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val owner = db.accountDao().getHumanOwner()
                if (owner == null) {
                    showMessage("オーナーアカウントが見つかりません")
                    return@launch
                }
                val outcome = container.reportService.submitReport(
                    reporter = owner,
                    post = target.post,
                    category = category,
                    settings = container.preferences.current(),
                    isHumanTriggered = true,
                )
                showMessage(outcome.message)
                if (outcome.type != ReportOutcomeType.REJECTED) {
                    _reportTarget.value = null
                }
            } catch (e: Exception) {
                showMessage("通報に失敗しました: ${e.message}")
            } finally {
                _isSubmittingReport.value = false
            }
        }
    }

    fun selectReportReviewModel(modelConfigId: String?) {
        updateSettings { it.copy(reportReviewModelConfigId = modelConfigId) }
    }

    fun selectModerationFallbackModel(modelConfigId: String?) {
        updateSettings { it.copy(moderationFallbackModelConfigId = modelConfigId) }
    }

    /** Appeal a safety flag from the notifications tab (any author kind). */
    fun appealSafetyFlag(flagId: String) {
        if (flagId in _appealingFlagIds.value) return
        _appealingFlagIds.value = _appealingFlagIds.value + flagId
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val settings = container.preferences.current()
                val result = container.safetyFlagService.appeal(
                    flagId = flagId,
                    osNotificationsEnabled = settings.snsOsNotificationsEnabled,
                )
                showMessage(result.message)
                if (result.type == SafetyAppealOutcomeType.OVERTURNED) {
                    result.post?.let { post ->
                        if (post.analysisStatus == AnalysisStatus.PENDING) {
                            runCatching {
                                container.postAnalysisService.analyzePost(
                                    post,
                                    container.preferences.current(),
                                )
                            }
                        }
                    }
                }
            } finally {
                _appealingFlagIds.value = _appealingFlagIds.value - flagId
            }
        }
    }

    fun markNotificationsRead() {
        viewModelScope.launch(Dispatchers.IO) {
            val ownerId = db.accountDao().getHumanOwner()?.id
            db.engagementDao().markOwnerNotificationsRead(ownerId)
        }
    }

    // --- Simulation ---

    fun runSimulationCycleNow() {
        if (_isRunningCycle.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _isRunningCycle.value = true
            try {
                val report = container.simulationEngine.runCycle(manualTrigger = true)
                val summary = buildString {
                    append("AIサイクル完了: ")
                    append("新規住人 ${report.accountsCreated} / ")
                    append("投稿 ${report.postsCreated} / ")
                    append("返信 ${report.repliesCreated} / ")
                    append("リポスト ${report.repostsCreated} / 引用 ${report.quotesCreated} / ")
                    append("分析 ${report.pendingAnalyzed} / 通報 ${report.reportsCreated}")
                    if (report.timedOut) append("（時間上限で途中終了）")
                }
                showMessage(summary)
            } catch (e: Exception) {
                showMessage("AIサイクルエラー: ${e.message}")
            } finally {
                _isRunningCycle.value = false
            }
        }
    }

    fun checkForegroundCatchUp() {
        viewModelScope.launch(Dispatchers.IO) {
            val current = container.preferences.current()
            if (!current.onboardingCompleted || current.globalSimulationPaused) return@launch
            val activeProviders = db.llmConfigDao().getAllProviders()
                .filter { it.isEnabled && it.circuitBrokenReason == null && it.encryptedApiKey.isNotBlank() }
            if (activeProviders.isEmpty()) return@launch
            val elapsedMs = container.clock.nowMs() - current.lastSimulationEpochMs
            if (current.lastSimulationEpochMs > 0L && elapsedMs >= com.solis.sns.domain.simulation.ActivityPacePolicy.spec(current.activityPace).intervalMinutes * 60 * 1000L) {
                runCatching { container.simulationEngine.runCycle(manualTrigger = false) }
            }
        }
    }

    // --- Search History (Instant Local Search + Deferred Topic Gen Only) ---

    fun saveSearchHistory(rawQuery: String) {
        val trimmed = rawQuery.trim()
        if (trimmed.length < 2) return
        viewModelScope.launch(Dispatchers.IO) {
            val normalized = OutputSafetyFilter.normalize(trimmed).lowercase()
            val safe = OutputSafetyFilter.isSafeSearchQuery(trimmed)
            val existing = db.searchHistoryDao().getByNormalized(normalized)
            val now = container.clock.nowMs()
            val entry = if (existing != null) {
                existing.copy(
                    query = trimmed,
                    searchCount = existing.searchCount + 1,
                    lastSearchedAt = now,
                    isSafeForTopic = safe,
                )
            } else {
                SearchHistoryEntity(
                    id = "sh_${UUID.randomUUID()}",
                    query = trimmed,
                    normalizedQuery = normalized,
                    searchCount = 1,
                    lastSearchedAt = now,
                    isSafeForTopic = safe,
                )
            }
            db.searchHistoryDao().upsert(entry)
        }
    }

    fun deleteSearchHistory(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.searchHistoryDao().deleteById(id)
        }
    }

    fun clearAllSearchHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            db.searchHistoryDao().deleteAll()
        }
    }

    // --- LLM Providers, Models, Quotas & 8-Role Routing ---

    fun saveProviderFromPreset(
        preset: ProviderPresetInfo,
        apiKeyPlain: String,
        customBaseUrl: String? = null,
        customDisplayName: String? = null,
        onResult: (Boolean, String) -> Unit = { _, _ -> },
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val url = (customBaseUrl?.takeIf { it.isNotBlank() } ?: preset.defaultBaseUrl).trim()
            val validation = ProviderSafetyPolicy.validateEndpointUrl(preset.providerType, url)
            if (!validation.isValid) {
                withContext(Dispatchers.Main) { onResult(false, validation.errorMessage ?: "不正なURLです") }
                return@launch
            }
            val now = container.clock.nowMs()
            val providerId = if (preset.providerType == ProviderType.OPENAI_COMPATIBLE) {
                "custom_${UUID.randomUUID().toString().take(8)}"
            } else {
                "prov_${preset.providerType.lowercase()}"
            }
            val encrypted = if (apiKeyPlain.isNotBlank()) container.cipher.encrypt(apiKeyPlain.trim()) else ""
            val existing = db.llmConfigDao().getProviderById(providerId)
            val entity = LlmProviderEntity(
                id = providerId,
                providerType = preset.providerType,
                displayName = customDisplayName?.takeIf { it.isNotBlank() } ?: preset.displayName,
                baseUrl = url,
                encryptedApiKey = encrypted.ifBlank { existing?.encryptedApiKey.orEmpty() },
                isEnabled = true,
                tokenLimit = existing?.tokenLimit,
                costLimitUsd = existing?.costLimitUsd,
                budgetPauseDurationMinutes = existing?.budgetPauseDurationMinutes ?: 1440,
                budgetPausedUntilEpochMs = existing?.budgetPausedUntilEpochMs,
                budgetWindowStartEpochMs = existing?.budgetWindowStartEpochMs ?: now,
                circuitBrokenReason = null,
                createdAt = existing?.createdAt ?: now,
            )
            db.llmConfigDao().upsertProvider(entity)

            val existingModels = db.llmConfigDao().getModelsForProvider(providerId).map { it.modelId }.toSet()
            val newModels = preset.models
                .filter { it.modelId !in existingModels }
                .map { spec -> spec.toEntity(providerId) }
            if (newModels.isNotEmpty()) {
                db.llmConfigDao().upsertModels(newModels)
            }
            container.roleRoutingManager.ensureRecommendedDefaults(forceOverwrite = false)
            showMessage("${entity.displayName} を保存しました")
            withContext(Dispatchers.Main) { onResult(true, "${entity.displayName} を保存しました") }
        }
    }

    fun addCustomModel(
        providerId: String,
        modelId: String,
        displayName: String,
        supportsVision: Boolean,
        supportsImageGeneration: Boolean,
    ) {
        val cleanId = modelId.trim()
        if (cleanId.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val entity = LlmModelConfigEntity(
                id = "${providerId}__${cleanId.replace("/", "_")}",
                providerId = providerId,
                modelId = cleanId,
                displayName = displayName.trim().ifBlank { cleanId },
                modelCapability = if (supportsImageGeneration) ModelCapability.IMAGE_GENERATION else ModelCapability.TEXT_VISION,
                supportsVision = supportsVision,
                isEnabled = true,
                isPreset = false,
            )
            db.llmConfigDao().upsertModel(entity)
            showMessage("モデル $cleanId を追加しました")
        }
    }

    fun updateProvider(provider: LlmProviderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            db.llmConfigDao().upsertProvider(provider)
        }
    }

    fun setProviderEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.llmConfigDao().setProviderEnabled(providerId, enabled)
            if (enabled) {
                runCatching { container.quotaManager.healStaleBudgetPauses() }
            }
        }
    }

    fun resumeCircuitBrokenProvider(providerId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.llmConfigDao().setProviderEnabled(providerId, true)
            runCatching { container.quotaManager.healStaleBudgetPauses() }
        }
    }

    fun updateProviderBudget(
        providerId: String,
        tokenLimit: Long?,
        costLimitUsd: Double?,
        budgetPauseDurationMinutes: Int,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val fresh = db.llmConfigDao().getProviderById(providerId) ?: return@launch
            db.llmConfigDao().upsertProvider(
                fresh.copy(
                    tokenLimit = tokenLimit?.takeIf { it > 0L },
                    costLimitUsd = costLimitUsd?.takeIf { it > 0.0 },
                    budgetPauseDurationMinutes = budgetPauseDurationMinutes.coerceAtLeast(60),
                ),
            )
            runCatching { container.quotaManager.healStaleBudgetPauses() }
        }
    }

    fun deleteProvider(providerId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.llmConfigDao().deleteModelsForProvider(providerId)
            db.llmConfigDao().deleteProvider(providerId)
            showMessage("プロバイダーを削除しました")
        }
    }

    fun updateModel(model: LlmModelConfigEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            db.llmConfigDao().upsertModel(model)
        }
    }

    fun testProviderConnection(provider: LlmProviderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val model = db.llmConfigDao().getModelsForProvider(provider.id)
                .firstOrNull { it.modelCapability == ModelCapability.TEXT_VISION }
            if (model == null) {
                showMessage("テスト可能なテキストモデルがありません")
                return@launch
            }
            val plainKey = runCatching { container.cipher.decrypt(provider.encryptedApiKey) }.getOrNull().orEmpty()
            val result = container.llmRouter.testConnection(provider, plainKey, model)
            showMessage(if (result.isSuccess) "接続成功: ${provider.displayName} (${model.modelId})" else "接続失敗: ${result.exceptionOrNull()?.message}")
        }
    }

    fun updateRoleAssignment(assignment: ModelRoleAssignmentEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            db.llmConfigDao().upsertRoleAssignment(assignment)
        }
    }

    fun resetRoleAssignmentsToRecommended() {
        viewModelScope.launch(Dispatchers.IO) {
            container.roleRoutingManager.ensureRecommendedDefaults(forceOverwrite = true)
            showMessage("全8ロールをおすすめ初期値にリセットしました")
        }
    }

    // --- MCP Server ---

    fun refreshMcpNetworkStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val mode = container.preferences.current().mcpBindMode
            _mcpNetworkStatus.value = container.mcpNetworkMonitor.evaluate(mode)
        }
    }

    fun setMcpServerEnabled(enabled: Boolean, confirmedDanger: Boolean = false): Boolean {
        if (!confirmedDanger) {
            showMessage("MCPサーバーの変更には確認が必要です")
            return false
        }
        viewModelScope.launch(Dispatchers.IO) {
            container.preferences.update { it.copy(mcpServerEnabled = enabled) }
            if (enabled) {
                McpForegroundService.start(container.appContext)
            } else {
                McpForegroundService.stop(container.appContext)
                container.mcpServer.stop("停止中")
                container.mcpRelayClient.stop()
            }
            refreshMcpNetworkStatus()
        }
        return true
    }

    /**
     * Saves the relay URL (plain setting) and, when supplied, the shared relay
     * secret (encrypted on-device only). The secret is never included in
     * exports or the settings assistant. Restarts the relay connection if the
     * server is currently enabled in RELAY mode.
     */
    fun saveMcpRelaySettings(urlInput: String, secretInput: String) {
        val trimmedUrl = urlInput.trim()
        val urlError = McpRelayProtocol.validateRelayUrl(trimmedUrl)
        if (urlError != null) {
            showMessage(urlError)
            return
        }
        val trimmedSecret = secretInput.trim()
        if (trimmedSecret.isNotEmpty()) {
            McpRelayProtocol.validateRelaySecret(trimmedSecret)?.let { error ->
                showMessage(error)
                return
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val prefs = container.preferences
            val hadSecret = prefs.hasMcpRelaySecret()
            val prev = prefs.current()
            // Update the URL first so AppPreferences can drop a secret bound to
            // a different relay origin before a new secret is stored.
            prefs.update { it.copy(mcpRelayUrl = trimmedUrl) }
            if (trimmedSecret.isNotEmpty()) {
                prefs.setMcpRelaySecret(trimmedSecret)
            }
            val next = prefs.current()
            val secretCleared = trimmedSecret.isEmpty() &&
                hadSecret &&
                !prefs.hasMcpRelaySecret()
            applySettingsSideEffects(prev, next)
            _mcpRelaySecretConfigured.value = prefs.hasMcpRelaySecret()
            if (next.mcpServerEnabled && next.mcpBindMode == McpBindMode.RELAY) {
                McpForegroundService.start(container.appContext)
            }
            showMessage(
                if (secretCleared) {
                    "リレーURLを変更したため、リレーシークレットを再入力してください"
                } else {
                    "MCPリレー設定を保存しました"
                },
            )
        }
    }

    fun regenerateDeviceInstanceId() {
        viewModelScope.launch(Dispatchers.IO) {
            _deviceInstanceId.value = container.mcpAuthManager.regenerateInstanceId()
            showMessage("Device Instance ID を再発行しました（既存クライアントの設定更新が必要です）")
        }
    }

    fun issueMcpAgentToken(agentName: String, handle: String, bio: String, expiresInDays: Int?) {
        viewModelScope.launch(Dispatchers.IO) {
            val s = container.preferences.current()
            if (s.mcpBindMode == McpBindMode.RELAY || s.mcpBindMode == McpBindMode.TAILNET_SIGNED) {
                showMessage("署名認証モードではBearerトークンを使用できません。Ed25519公開鍵を登録してください")
                return@launch
            }
            val net = container.mcpNetworkMonitor.evaluate(s.mcpBindMode)
            val endpointUrl = if (s.mcpBindMode == McpBindMode.RELAY) {
                McpRelayProtocol.agentEndpointUrl(s.mcpRelayUrl) ?: "<RELAY_ENDPOINT>/mcp"
            } else {
                val host = net.bindAddress ?: when (s.mcpBindMode) {
                    McpBindMode.LOCALHOST_ONLY -> "127.0.0.1"
                    McpBindMode.VPN_ONLY -> net.tailscaleIp ?: "<TAILSCALE_IP>"
                    McpBindMode.LAN_WIFI -> net.lanWifiIp ?: "<LAN_WIFI_IP>"
                    McpBindMode.TAILNET_SIGNED -> net.tailscaleIp ?: "<TAILSCALE_IP>"
                    McpBindMode.RELAY -> "<RELAY_HOST>"
                }
                "http://$host:${s.mcpPort}/mcp"
            }
            val issued = container.mcpAuthManager.issueAgentToken(
                agentName = agentName,
                handleInput = handle,
                bio = bio,
                endpointUrlForSnippet = endpointUrl,
                expiresInDays = expiresInDays,
            )
            _lastIssuedMcpToken.value = issued
        }
    }

    fun revokeMcpToken(tokenId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.mcpAuthManager.revokeToken(tokenId)
            showMessage("トークンを失効しました（過去の投稿はタイムラインに残ります）")
        }
    }

    fun registerMcpAgentKey(
        agentName: String,
        handle: String,
        bio: String,
        publicKeyInput: String,
        allowWrite: Boolean,
        existingAccountId: String?,
        expiresInDays: Int?,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                container.mcpAuthManager.registerAgentKey(
                    agentName = agentName,
                    handleInput = handle,
                    bio = bio,
                    publicKeyInput = publicKeyInput,
                    scopes = if (allowWrite) setOf("read", "write") else setOf("read"),
                    existingAccountId = existingAccountId,
                    expiresInDays = expiresInDays,
                )
            }.onSuccess { registered ->
                showMessage(
                    "公開鍵を登録しました（@${registered.account.handle} / " +
                        "Agent ID: ${registered.entity.id}）",
                )
            }.onFailure { err ->
                showMessage(err.message ?: "公開鍵の登録に失敗しました")
            }
        }
    }

    fun revokeMcpAgentKey(keyId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.mcpAuthManager.revokeAgentKey(keyId)
            showMessage("公開鍵を失効しました（過去の投稿はタイムラインに残ります）")
        }
    }

    // --- Algorithm Insight ---

    fun rollbackAlgorithmVersion(version: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            if (container.selfImprovementEngine.rollbackToVersion(version)) {
                showMessage("アルゴリズムを v$version にロールバックしました")
            }
        }
    }

    fun runAlgorithmOptimizeNow() {
        viewModelScope.launch(Dispatchers.IO) {
            when (val r = container.selfImprovementEngine
                .optimizeWithReport(container.preferences.current(), force = true)) {
                is SelfImprovementResult.Applied ->
                    showMessage("アルゴリズムを v${r.version} に更新しました")
                is SelfImprovementResult.Skipped -> showMessage(r.reason)
                is SelfImprovementResult.Failed -> showMessage(r.reason)
            }
        }
    }

    // --- Data Export / Import & Resets ---

    /**
     * Exports the selected [categories] as a password-encrypted backup.
     * Encryption is mandatory; the password array is wiped here and never
     * stored or sent anywhere.
     */
    fun exportAllData(
        context: Context,
        destUri: Uri,
        password: CharArray,
        categories: Set<DataCategory> = DataCategory.ALL,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                runCatching {
                    context.contentResolver.openOutputStream(destUri)?.use { out ->
                        container.dataExportManager.exportZip(out, password, categories)
                    } ?: error("出力先を開けませんでした")
                }.onSuccess {
                    showMessage(
                        "暗号化エクスポートしました（${categories.size}カテゴリ。" +
                            "パスワードを忘れると復元できません）",
                    )
                }.onFailure {
                    showMessage("エクスポート失敗: ${it.message}")
                }
            } finally {
                password.fill('\u0000')
            }
        }
    }

    /** Reports whether the picked import file is a password-encrypted backup. */
    fun checkImportEncrypted(context: Context, srcUri: Uri, onResult: (Boolean) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val encrypted = runCatching {
                context.contentResolver.openInputStream(srcUri)?.use { inp ->
                    container.dataExportManager.isEncryptedExport(inp)
                } ?: false
            }.getOrDefault(false)
            withContext(Dispatchers.Main) { onResult(encrypted) }
        }
    }

    fun importAllData(
        context: Context,
        srcUri: Uri,
        mode: ImportMode,
        password: CharArray? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                runCatching {
                    context.contentResolver.openInputStream(srcUri)?.use { inp ->
                        container.dataExportManager.importZip(inp, mode, password)
                    } ?: error("入力ファイルを開けませんでした")
                }.onSuccess { summary ->
                    _deviceInstanceId.value = container.mcpAuthManager.getOrCreateInstanceId()
                    _mcpRelaySecretConfigured.value = container.preferences.hasMcpRelaySecret()
                    clearSessionFeedState()
                    showMessage("インポート完了: アカウント ${summary.accountsImported} / 投稿 ${summary.postsImported} / 画像 ${summary.mediaFilesRestored}")
                }.onFailure {
                    showMessage(
                        when (it) {
                            is WrongExportPasswordException ->
                                "インポート失敗: パスワードが違うか、ファイルが壊れています"
                            is ExportPasswordRequiredException ->
                                "インポート失敗: このファイルはパスワードで暗号化されています"
                            else -> "インポート失敗: ${it.message}"
                        },
                    )
                }
            } finally {
                password?.fill('\u0000')
            }
        }
    }

    /** Drops in-memory feed/session state so no topic residue survives a reset. */
    private fun clearSessionFeedState() {
        _homeFeedCache.value = emptyMap()
        _hiddenNotInterestedPostIds.value = emptySet()
        synchronized(notInterestedSnapshots) {
            notInterestedSnapshots.clear()
            pendingUndoNotInterestedPostIds.clear()
        }
        detailOpenRecordedPostIds.clear()
        seenRecordedPostIds.clear()
        longDwellRecordedPostIds.clear()
        shortDwellRecordedPostIds.clear()
        _feedSessionGeneration.value = _feedSessionGeneration.value + 1
    }

    /**
     * Erases only the selected [categories]. Selecting every category is
     * the factory reset: owner account, preferences, and MCP state are
     * wiped too. Media files follow [DataCategory.POSTS_MEDIA]; preferences
     * follow [DataCategory.APP_SETTINGS]; the relay secret follows
     * [DataCategory.SECRETS] (or app settings, which clears everything).
     */
    fun resetSelectedData(categories: Set<DataCategory>) {
        if (categories.isEmpty()) return
        val factoryReset = categories.containsAll(DataCategory.ALL)
        viewModelScope.launch(Dispatchers.IO) {
            if (factoryReset ||
                DataCategory.SECRETS in categories ||
                DataCategory.APP_SETTINGS in categories
            ) {
                McpForegroundService.stop(container.appContext)
                container.mcpServer.stop("停止中")
                container.mcpRelayClient.stop()
            }
            db.resetCategories(categories, deleteOwner = factoryReset)
            if (DataCategory.POSTS_MEDIA in categories) {
                container.mediaStorage.clearAllMedia()
            }
            if (DataCategory.ALGORITHM_LEARNING in categories) {
                container.selfImprovementEngine.ensureInitialWeights()
                if (DataCategory.APP_SETTINGS !in categories) {
                    container.preferences.update { it.copy(feedTuningJson = "") }
                }
            }
            val resetAppSettings = DataCategory.APP_SETTINGS in categories
            val resetSecrets = DataCategory.SECRETS in categories
            when {
                resetAppSettings && resetSecrets -> {
                    container.preferences.resetAllPreferences()
                    _mcpRelaySecretConfigured.value = false
                    _deviceInstanceId.value = container.mcpAuthManager.getOrCreateInstanceId()
                }
                resetAppSettings -> {
                    container.preferences.resetAppSettingsOnly()
                }
                resetSecrets -> {
                    container.preferences.clearMcpRelaySecret()
                    _mcpRelaySecretConfigured.value = false
                    _deviceInstanceId.value = container.preferences.regenerateDeviceInstanceId()
                }
            }
            clearSessionFeedState()
            showMessage(
                if (factoryReset) {
                    "全データを完全初期化しました"
                } else {
                    "選択した${categories.size}カテゴリを初期化しました"
                },
            )
        }
    }

    fun resetSocialDataKeepKeys() = resetSelectedData(DataCategory.SNS_RESET)

    fun factoryResetAll() = resetSelectedData(DataCategory.ALL)


    // --- In-app updates (GitHub Releases) ---

    /** Called from MainActivity.onCreate on a fresh launch (savedInstanceState == null). */
    fun maybeAutoCheckForAppUpdateOnLaunch() {
        container.appUpdateManager.maybeAutoCheck(isLaunch = true)
    }

    /** Called from MainActivity.onResume; throttled by the gate. */
    fun maybeAutoCheckForAppUpdateOnForeground() {
        container.appUpdateManager.maybeAutoCheck(isLaunch = false)
    }

    fun checkForAppUpdate(manual: Boolean = true) {
        container.appUpdateManager.checkForUpdate(manual = manual)
    }

    /** Records that the update dialog for [release] was actually shown. */
    fun markAppUpdateDialogShown(release: AppRelease) {
        container.appUpdateManager.markDialogShown(release)
    }

    /** Loads the GitHub Releases history for the settings update section. */
    fun loadReleaseHistory(force: Boolean = false) {
        container.appUpdateManager.loadReleaseHistory(force = force)
    }

    fun dismissAppUpdateDialog() {
        container.appUpdateManager.dismissDialog()
    }

    fun downloadAppUpdate() {
        container.appUpdateManager.downloadUpdate()
    }

    fun cancelAppUpdateDownload() {
        container.appUpdateManager.cancelDownload()
    }

    fun installDownloadedAppUpdate(context: Context) {
        container.appUpdateManager.installDownloadedUpdate(
            context = context,
        )
    }

    companion object {
        fun factory(container: SolisAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = SolisViewModel(container) as T
            }
    }
}
