package com.solis.sns.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.solis.sns.SolisAppContainer
import com.solis.sns.data.export.ImportMode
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
import com.solis.sns.data.local.entity.PostEntity
import com.solis.sns.data.local.entity.SearchHistoryEntity
import com.solis.sns.data.local.prefs.McpBindMode
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.InteractionEventType
import com.solis.sns.domain.safety.OutputSafetyFilter
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import com.solis.sns.domain.simulation.SimulationWorker
import com.solis.sns.mcp.IssuedMcpToken
import com.solis.sns.mcp.McpForegroundService
import com.solis.sns.mcp.McpNetworkStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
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

    val notifications = db.engagementDao().observeNotifications()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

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

    val apiUsageLogs = db.apiUsageDao().observeRecent()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpTokens = db.mcpDao().observeTokens()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpAgentKeys = db.mcpDao().observeAgentKeys()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpAuditLogs = db.mcpDao().observeAuditLogs()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mcpServerState = container.mcpServer.state

    private val _isRunningCycle = MutableStateFlow(false)
    val isRunningCycle: StateFlow<Boolean> = _isRunningCycle.asStateFlow()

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
            if (next.onboardingCompleted && (
                    prev.activityPace != next.activityPace ||
                        prev.globalSimulationPaused != next.globalSimulationPaused ||
                        prev.allowBackgroundOnMobileData != next.allowBackgroundOnMobileData
                    )
            ) {
                SimulationWorker.schedule(container.appContext, next)
            }
            if (prev.mcpBindMode != next.mcpBindMode || prev.mcpPort != next.mcpPort) {
                refreshMcpNetworkStatus()
            }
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
            val post = PostEntity(
                id = "human_post_${UUID.randomUUID()}",
                authorId = owner.id,
                content = trimmed,
                imageUri = savedPaths.firstOrNull(),
                imageUrisJson = json.encodeToString(savedPaths),
                replyToPostId = parent?.id,
                rootThreadPostId = parent?.let { it.rootThreadPostId ?: it.id },
                threadDepth = parent?.let { it.threadDepth + 1 } ?: 0,
                analysisStatus = AnalysisStatus.PENDING,
                createdAt = now,
            )
            db.postDao().upsert(post)
            val currentSettings = container.preferences.current()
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

            // Analyze asynchronously in background (never blocks posting; never triggers instant AI reply)
            runCatching { container.postAnalysisService.analyzePost(post, currentSettings) }
        }
    }

    fun toggleLike(post: PostEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val owner = db.accountDao().getHumanOwner() ?: return@launch
            val already = db.engagementDao().isLiked(owner.id, post.id)
            if (already) {
                val removed = db.engagementDao().deleteLike(owner.id, post.id)
                if (removed > 0) db.postDao().incrementLikeCount(post.id, -1)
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
        viewModelScope.launch(Dispatchers.IO) {
            val owner = db.accountDao().getHumanOwner() ?: return@launch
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
            } else {
                db.engagementDao().insertFollow(FollowEntity(owner.id, targetAccountId, container.clock.nowMs()))
                container.interactionTracker.record(
                    postId = "",
                    authorId = targetAccountId,
                    eventType = InteractionEventType.LIKE,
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
        if (!cur.dwellTimeLearningEnabled || dwellMs < 4000L) return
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

    fun markNotificationsRead() {
        viewModelScope.launch(Dispatchers.IO) {
            db.engagementDao().markAllNotificationsRead()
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

    fun setMcpServerEnabled(enabled: Boolean) {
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
            val created = container.selfImprovementEngine.maybeOptimize(container.preferences.current(), force = true)
            showMessage(if (created != null) "アルゴリズムを v${created.version} に更新しました" else "未処理の行動ログが不足しているか、モデルが未設定です")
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

    fun resetSocialDataKeepKeys() {
        viewModelScope.launch(Dispatchers.IO) {
            db.resetSocialData(preserveProvidersAndKeys = true)
            container.mediaStorage.clearAllMedia()
            container.selfImprovementEngine.ensureInitialWeights()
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
            _deviceInstanceId.value = container.mcpAuthManager.getOrCreateInstanceId()
            showMessage("全データを完全初期化しました")
        }
    }

    companion object {
        fun factory(container: SolisAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = SolisViewModel(container) as T
            }
    }
}
