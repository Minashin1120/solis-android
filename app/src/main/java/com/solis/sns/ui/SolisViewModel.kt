package com.solis.sns.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.solis.sns.BuildConfig
import com.solis.sns.SolisAppContainer
import com.solis.sns.core.time.TimeContext
import com.solis.sns.core.update.AppUpdateInstallResult
import com.solis.sns.core.update.AppUpdateInstaller
import com.solis.sns.data.export.ImportMode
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
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.NotificationEntity
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
import com.solis.sns.data.local.entity.SettingsChatMessageEntity
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.InteractionEventType
import com.solis.sns.domain.algorithm.InteractionSnapshot
import com.solis.sns.domain.algorithm.ScoredPost
import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.SafetyBlockHistory
import com.solis.sns.domain.safety.SafetyAppealOutcomeType
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.settings.SettingDanger
import com.solis.sns.domain.settings.SettingValue
import com.solis.sns.domain.analytics.ApiLimitStatus
import com.solis.sns.domain.analytics.ApiLimitStatusBuilder
import com.solis.sns.domain.analytics.ApiUsageAnalytics
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.domain.algorithm.SelfImprovementResult
import com.solis.sns.domain.settings.SettingsChangeProposal
import com.solis.sns.domain.settings.SettingsChatActionProposal
import com.solis.sns.domain.settings.SettingsChatActionType
import com.solis.sns.domain.settings.SettingsChatPending
import com.solis.sns.domain.settings.SettingsChangeValidator
import com.solis.sns.domain.settings.SettingsChatProtocol
import com.solis.sns.domain.settings.SettingsDocument
import com.solis.sns.domain.settings.SettingsInputSanitizer
import com.solis.sns.domain.settings.SettingsRegistry
import com.solis.sns.domain.settings.ValidatedChange
import com.solis.sns.domain.simulation.InstantResponderPolicy
import com.solis.sns.domain.simulation.SimulationWorker
import com.solis.sns.domain.update.AppUpdateAutoCheckGate
import com.solis.sns.domain.update.AppVersion
import com.solis.sns.ui.settings.AppUpdateUiState
import com.solis.sns.mcp.IssuedMcpToken
import com.solis.sns.mcp.McpForegroundService
import com.solis.sns.mcp.McpNetworkStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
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
     * Posts hidden from the For You feed for this session after a
     * not-interested tap. Session-scoped only: the persisted suppression
     * penalty (decaying, never a hard exclusion) governs later launches.
     */
    private val _hiddenNotInterestedPostIds = MutableStateFlow<Set<String>>(emptySet())
    val hiddenNotInterestedPostIds: StateFlow<Set<String>> =
        _hiddenNotInterestedPostIds.asStateFlow()

    private val notInterestedSnapshots = mutableMapOf<String, InteractionSnapshot>()

    // Per-session guards so scrolling past / reopening the same post does
    // not farm repeated dwell or detail-open signals.
    private val detailOpenRecordedPostIds = mutableSetOf<String>()
    private val longDwellRecordedPostIds = mutableSetOf<String>()
    private val shortDwellRecordedPostIds = mutableSetOf<String>()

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

    val settingsChatMessages = db.settingsChatDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpTokens = db.mcpDao().observeTokens()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpAgentKeys = db.mcpDao().observeAgentKeys()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpAuditLogs = db.mcpDao().observeAuditLogs()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpServerState = container.mcpServer.state

    // Last computed home feed per tab, kept here so returning from
    // compose/reply shows the previous list immediately instead of a
    // loading state while the feed is recomputed.
    var homeFeedCache: Map<Int, List<ScoredPost>> = emptyMap()

    private val _isRunningCycle = MutableStateFlow(false)
    val isRunningCycle: StateFlow<Boolean> = _isRunningCycle.asStateFlow()

    private val _isSettingsChatSending = MutableStateFlow(false)
    val isSettingsChatSending: StateFlow<Boolean> = _isSettingsChatSending.asStateFlow()

    val currentVersionName: String = BuildConfig.VERSION_NAME
    val currentVersionCode: Int = BuildConfig.VERSION_CODE

    private val _appUpdateState = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
    val appUpdateState: StateFlow<AppUpdateUiState> = _appUpdateState.asStateFlow()

    private var appUpdateJob: Job? = null

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _lastIssuedMcpToken = MutableStateFlow<IssuedMcpToken?>(null)
    val lastIssuedMcpToken: StateFlow<IssuedMcpToken?> = _lastIssuedMcpToken.asStateFlow()

    private val _deviceInstanceId = MutableStateFlow("")
    val deviceInstanceId: StateFlow<String> = _deviceInstanceId.asStateFlow()

    private val _mcpNetworkStatus = MutableStateFlow<McpNetworkStatus?>(null)
    val mcpNetworkStatus: StateFlow<McpNetworkStatus?> = _mcpNetworkStatus.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _deviceInstanceId.value = container.mcpAuthManager.getOrCreateInstanceId()
            refreshMcpNetworkStatus()
        }
        maybeAutoCheckForAppUpdateOnProcessStart()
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
            }
        }
        val mcpEndpointChanged = prev.mcpBindMode != next.mcpBindMode || prev.mcpPort != next.mcpPort
        if (prev.mcpServerEnabled == next.mcpServerEnabled && mcpEndpointChanged && next.mcpServerEnabled) {
            // Restart/reconfigure the running foreground service so the server rebinds to the new interface/port.
            McpForegroundService.start(container.appContext)
        }
        if (mcpEndpointChanged || prev.mcpServerEnabled != next.mcpServerEnabled) {
            refreshMcpNetworkStatus()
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

    fun clearSettingsChatHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            db.settingsChatDao().deleteAll()
        }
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
                // source): never a flagged post body, reason, or author.
                val moderationSummary = SafetyBlockHistory.assistantSummary(
                    flags = db.safetyFlagDao().getAll(),
                    usageLogs = usageLogs,
                )
                val messages = buildList {
                    add(LlmMessage(role = "system", text = SettingsDocument.buildSystemPrompt()))
                    add(
                        LlmMessage(
                            role = "user",
                            text = SettingsDocument.buildCurrentValues(
                                current,
                                TimeContext.currentLine(container.clock.nowMs(), container.clock.zoneId()),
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
            val validated = SettingsChangeValidator.validateAll(
                proposals = proposals,
                descriptors = SettingsRegistry.descriptors,
                current = current,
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
                )
                showMessage("安全フラグが付き、投稿は非表示になりました。通知画面から異議申し立てできます")
                withContext(Dispatchers.Main) { onDone() }
                return@launch
            }
            val mentioned = container.mentionService.recordMentions(
                post, owner, currentSettings.snsOsNotificationsEnabled,
            )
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
     * hidden from For You for the rest of the session; [undoNotInterested]
     * restores the exact pre-tap profile from the snapshot.
     */
    fun markNotInterested(post: PostEntity) {
        if (post.authorId == ownerAccount.value?.id) return
        _hiddenNotInterestedPostIds.value = _hiddenNotInterestedPostIds.value + post.id
        viewModelScope.launch(Dispatchers.IO) {
            val snapshot = container.interactionTracker.record(
                postId = post.id,
                authorId = post.authorId,
                eventType = InteractionEventType.NOT_INTERESTED,
                settings = container.preferences.current(),
            )
            if (snapshot != null) {
                synchronized(notInterestedSnapshots) {
                    notInterestedSnapshots[post.id] = snapshot
                }
            }
        }
    }

    fun undoNotInterested(postId: String) {
        _hiddenNotInterestedPostIds.value = _hiddenNotInterestedPostIds.value - postId
        val snapshot = synchronized(notInterestedSnapshots) {
            notInterestedSnapshots.remove(postId)
        } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            container.interactionTracker.undoNotInterested(snapshot)
        }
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
                    append("リポスト ${report.repostsCreated} / ")
                    append("分析 ${report.pendingAnalyzed}")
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
            if (current.lastSimulationEpochMs > 0L && elapsedMs >= 30 * 60 * 1000L) {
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
            }
            refreshMcpNetworkStatus()
        }
        return true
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
            val net = container.mcpNetworkMonitor.evaluate(s.mcpBindMode)
            val host = net.bindAddress ?: when (s.mcpBindMode) {
                McpBindMode.LOCALHOST_ONLY -> "127.0.0.1"
                McpBindMode.VPN_ONLY -> net.tailscaleIp ?: "<TAILSCALE_IP>"
                McpBindMode.LAN_WIFI -> net.lanWifiIp ?: "<LAN_WIFI_IP>"
                McpBindMode.TAILNET_SIGNED -> net.tailscaleIp ?: "<TAILSCALE_IP>"
            }
            val issued = container.mcpAuthManager.issueAgentToken(
                agentName = agentName,
                handleInput = handle,
                bio = bio,
                endpointUrlForSnippet = "http://$host:${s.mcpPort}/mcp",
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

    fun exportAllData(context: Context, destUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    container.dataExportManager.exportZip(out)
                } ?: error("出力先を開けませんでした")
            }.onSuccess {
                showMessage("全データをエクスポートしました（APIキー・MCPトークンは除外）")
            }.onFailure {
                showMessage("エクスポート失敗: ${it.message}")
            }
        }
    }

    fun importAllData(context: Context, srcUri: Uri, mode: ImportMode) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(srcUri)?.use { inp ->
                    container.dataExportManager.importZip(inp, mode)
                } ?: error("入力ファイルを開けませんでした")
            }.onSuccess { summary ->
                showMessage("インポート完了: アカウント ${summary.accountsImported} / 投稿 ${summary.postsImported} / 画像 ${summary.mediaFilesRestored}")
            }.onFailure {
                showMessage("インポート失敗: ${it.message}")
            }
        }
    }

    /** Drops in-memory feed/session state so no topic residue survives a reset. */
    private fun clearSessionFeedState() {
        homeFeedCache = emptyMap()
        _hiddenNotInterestedPostIds.value = emptySet()
        synchronized(notInterestedSnapshots) { notInterestedSnapshots.clear() }
        detailOpenRecordedPostIds.clear()
        longDwellRecordedPostIds.clear()
        shortDwellRecordedPostIds.clear()
    }

    fun resetSocialDataKeepKeys() {
        viewModelScope.launch(Dispatchers.IO) {
            db.resetSocialData(preserveProvidersAndKeys = true)
            container.mediaStorage.clearAllMedia()
            container.selfImprovementEngine.ensureInitialWeights()
            clearSessionFeedState()
            showMessage("SNSデータを初期化しました（APIキー・モデル設定は保持）")
        }
    }

    fun factoryResetAll() {
        viewModelScope.launch(Dispatchers.IO) {
            McpForegroundService.stop(container.appContext)
            container.mcpServer.stop("停止中")
            db.resetSocialData(preserveProvidersAndKeys = false)
            container.mediaStorage.clearAllMedia()
            container.preferences.resetAllPreferences()
            clearSessionFeedState()
            _deviceInstanceId.value = container.mcpAuthManager.getOrCreateInstanceId()
            showMessage("全データを完全初期化しました")
        }
    }


    // --- In-app updates (GitHub Releases) ---

    /**
     * Automatic check for a cold start. The process-wide gate is claimed once
     * when the first ViewModel for this process is created, so merely
     * returning from the background (resume) or reopening settings does not
     * check again. The next process start checks again, with no time-based
     * throttle. Failures are silent.
     */
    private fun maybeAutoCheckForAppUpdateOnProcessStart() {
        if (!AppUpdateAutoCheckGate.processGate.tryClaim()) return
        if (_appUpdateState.value !is AppUpdateUiState.Idle) return
        if (appUpdateJob?.isActive == true) return
        // Read persisted preferences directly: the StateFlow starts from
        // defaults before DataStore has loaded, which would ignore the
        // user's automatic-check toggle.
        viewModelScope.launch(Dispatchers.IO) {
            val currentSettings = container.preferences.current()
            if (!currentSettings.appUpdateAutoCheckEnabled) return@launch
            if (_appUpdateState.value is AppUpdateUiState.Idle) {
                checkForAppUpdate(manual = false)
            }
        }
    }

    fun checkForAppUpdate(manual: Boolean = true) {
        if (appUpdateJob?.isActive == true) return
        val previous = _appUpdateState.value
        if (previous is AppUpdateUiState.Downloading) return
        _appUpdateState.value = AppUpdateUiState.Checking
        appUpdateJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val release = container.appUpdateClient.fetchLatestRelease()
                val checkedAt = container.clock.nowMs()
                val currentVersion = AppVersion.parse(currentVersionName)
                _appUpdateState.value = if (currentVersion != null && release.version > currentVersion) {
                    AppUpdateUiState.Available(release)
                } else {
                    AppUpdateUiState.UpToDate(release, checkedAt)
                }
            } catch (error: CancellationException) {
                _appUpdateState.value = previous
                throw error
            } catch (error: Exception) {
                _appUpdateState.value = if (manual) {
                    AppUpdateUiState.Failed(
                        message = error.message ?: "更新確認に失敗しました",
                        release = (previous as? AppUpdateUiState.Available)?.release
                            ?: (previous as? AppUpdateUiState.ReadyToInstall)?.release
                            ?: (previous as? AppUpdateUiState.Failed)?.release,
                        downloadedApkFile = (previous as? AppUpdateUiState.ReadyToInstall)?.apkFile
                            ?: (previous as? AppUpdateUiState.Failed)?.downloadedApkFile,
                    )
                } else {
                    AppUpdateUiState.Idle
                }
            }
        }
    }

    fun downloadAppUpdate() {
        if (appUpdateJob?.isActive == true) return
        val release = when (val state = _appUpdateState.value) {
            is AppUpdateUiState.Available -> state.release
            is AppUpdateUiState.Failed -> state.release ?: return
            else -> return
        }
        _appUpdateState.value = AppUpdateUiState.Downloading(release, 0L, release.apkAsset.sizeBytes)
        appUpdateJob = viewModelScope.launch(Dispatchers.IO) {
            var lastReportedBytes = 0L
            try {
                val updateDirectory = File(container.appContext.cacheDir, "updates")
                val apkFile = container.appUpdateClient.downloadAndVerify(
                    release = release,
                    destinationDirectory = updateDirectory,
                ) { downloadedBytes, totalBytes ->
                    if (downloadedBytes - lastReportedBytes >= APP_UPDATE_PROGRESS_STEP_BYTES ||
                        (totalBytes > 0 && downloadedBytes >= totalBytes)
                    ) {
                        lastReportedBytes = downloadedBytes
                        _appUpdateState.value = AppUpdateUiState.Downloading(
                            release = release,
                            downloadedBytes = downloadedBytes,
                            totalBytes = totalBytes,
                        )
                    }
                }
                _appUpdateState.value = AppUpdateUiState.ReadyToInstall(release, apkFile)
            } catch (error: CancellationException) {
                _appUpdateState.value = AppUpdateUiState.Available(release)
                throw error
            } catch (error: Exception) {
                _appUpdateState.value = AppUpdateUiState.Failed(
                    message = error.message ?: "APKのダウンロードに失敗しました",
                    release = release,
                )
            }
        }
    }

    fun cancelAppUpdateDownload() {
        if (_appUpdateState.value is AppUpdateUiState.Downloading) {
            appUpdateJob?.cancel()
        }
    }

    fun installDownloadedAppUpdate(context: Context) {
        val (release, apkFile) = when (val state = _appUpdateState.value) {
            is AppUpdateUiState.ReadyToInstall -> state.release to state.apkFile
            is AppUpdateUiState.Failed -> {
                val failedRelease = state.release ?: return
                val failedFile = state.downloadedApkFile ?: return
                failedRelease to failedFile
            }
            else -> return
        }
        viewModelScope.launch(Dispatchers.IO) {
            when (val result = AppUpdateInstaller.install(context.applicationContext, apkFile)) {
                AppUpdateInstallResult.Launched -> {
                    showMessage("インストーラーを開きました。画面の指示に従って更新してください")
                }
                AppUpdateInstallResult.PermissionRequired -> {
                    _appUpdateState.value = AppUpdateUiState.Failed(
                        message = "このアプリからAPKをインストールする許可が必要です。" +
                            "下のボタンからAndroidの設定で「不明なアプリのインストール」を許可してください",
                        release = release,
                        downloadedApkFile = apkFile,
                    )
                }
                is AppUpdateInstallResult.Failed -> {
                    _appUpdateState.value = AppUpdateUiState.Failed(
                        message = result.message,
                        release = release,
                        downloadedApkFile = apkFile,
                    )
                }
            }
        }
    }

    companion object {
        private const val APP_UPDATE_PROGRESS_STEP_BYTES = 256L * 1024L

        fun factory(container: SolisAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = SolisViewModel(container) as T
            }
    }
}
