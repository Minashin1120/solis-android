package com.solis.sns.data.llm

import com.solis.sns.core.crypto.SecretCipher
import com.solis.sns.core.time.Clock
import com.solis.sns.data.llm.provider.AnthropicProvider
import com.solis.sns.data.llm.provider.GeminiProvider
import com.solis.sns.data.llm.provider.IdeogramProvider
import com.solis.sns.data.llm.provider.ModerationResult
import com.solis.sns.data.llm.provider.ModerationService
import com.solis.sns.data.llm.provider.OpenAiCompatibleProvider
import com.solis.sns.data.llm.provider.XaiGrokProvider
import com.solis.sns.data.local.dao.ApiUsageDao
import com.solis.sns.data.local.dao.LlmConfigDao
import com.solis.sns.data.local.dao.RouteBlockHistoryDao
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.RouteBlockHistoryEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.safety.ProviderSafetyPolicy

data class RoutedLlmResult(
    val response: LlmResponse,
    val provider: LlmProviderEntity,
    val model: LlmModelConfigEntity,
) {
    val label: String get() = "${provider.displayName}/${model.modelId}"
}

data class RoutedImageResult(
    val response: ImageGenResponse,
    val provider: LlmProviderEntity,
    val model: LlmModelConfigEntity,
) {
    val label: String get() = "${provider.displayName}/${model.modelId}"
}

/**
 * Unified LLM / Image / Moderation router with:
 * - Full 8-role routing via ModelRoleRoutingManager
 * - Concurrency-safe budget reservation via ApiQuotaManager
 * - Strict 1-Strike Circuit Breaker: immediately pauses a provider on a single 401/403 or safety/policy refusal
 */
class LlmRouter(
    private val llmConfigDao: LlmConfigDao,
    private val roleRoutingManager: ModelRoleRoutingManager,
    private val quotaManager: ApiQuotaManager,
    private val cipher: SecretCipher,
    private val clock: Clock,
    private val geminiProvider: GeminiProvider,
    private val anthropicProvider: AnthropicProvider,
    private val xaiGrokProvider: XaiGrokProvider,
    private val ideogramProvider: IdeogramProvider,
    private val openAiCompatibleProvider: OpenAiCompatibleProvider,
    private val moderationService: ModerationService,
    private val onCircuitBreakerTripped: (providerName: String, reason: String) -> Unit = { _, _ -> },
    private val routeBlockHistoryDao: RouteBlockHistoryDao? = null,
    private val onRouteBlocked: (route: String, targetLabel: String, category: String) -> Unit = { _, _, _ -> },
    /** For moderation-API 401/403 and connection-test refusal history rows. */
    private val apiUsageDao: ApiUsageDao? = null,
    /** User-configured fallback moderation model ID (used when primary moderation fails). */
    private val moderationFallbackModelIdProvider: suspend () -> String? = { null },
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun completeForRole(
        role: String,
        request: LlmRequest,
        settings: SolisSettings,
        preferredModelConfigId: String? = null,
        requiredArchetype: String = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
        requireVision: Boolean = false,
        isHumanTriggered: Boolean = false,
    ): RoutedLlmResult {
        val excludedProviderIds = mutableSetOf<String>()
        var lastBudgetError: LlmCallException.BudgetExceeded? = null
        while (true) {
            val target = roleRoutingManager.resolveForRole(
                role = role,
                preferredModelConfigId = preferredModelConfigId,
                requiredArchetype = requiredArchetype,
                requireVision = requireVision,
                excludeRouteBlockedFamilies = request.excludeRouteBlockedFamilies,
                excludeProviderIds = excludedProviderIds,
            ) ?: run {
                if (lastBudgetError != null) throw lastBudgetError
                if (request.excludeRouteBlockedFamilies) {
                    recordRouteBlock(
                        route = role,
                        targetLabel = "adult-topic",
                        category = "ADULT_TOPIC",
                        score = null,
                        outcome = "SKIPPED",
                        reason = "成人話題のためOpenAI系/Anthropic系を除外したが、" +
                            "利用可能な代替モデルがなく生成をスキップした",
                        contentSnapshot = requestSnapshot(request),
                        contentImageCount = requestImageCount(request),
                        contentMetadata = requestMetadata(request),
                        moderationCheckedByApi = false,
                    )
                }
                throw LlmCallException.NoAvailableModel("役割 $role に利用可能な稼働中モデルがありません")
            }

            val gated = gateRouteBlocked(
                role = role,
                target = target,
                request = request,
                requiredArchetype = requiredArchetype,
                requireVision = requireVision,
                excludeProviderIds = excludedProviderIds,
            )
            try {
                return executeTextCall(
                    target = gated,
                    purpose = role,
                    request = request,
                    settings = settings,
                    isHumanTriggered = isHumanTriggered,
                )
            } catch (e: LlmCallException.BudgetExceeded) {
                if (!e.isProviderScoped) throw e
                lastBudgetError = e
                val added = excludedProviderIds.add(gated.provider.id) or
                    excludedProviderIds.add(target.provider.id)
                if (!added) throw e
            }
        }
    }

    /**
     * Premise specification: content past light NSFW (sexual >= 0.5) or
     * rough abuse (harassment >= 0.5), and unchecked content, never goes
     * to OpenAI/Anthropic-family APIs (OpenRouter upstream included).
     * Generation is skipped; other routes reroute to another provider or
     * stop. Settings/algorithm chats never pass through here.
     */
    private suspend fun gateRouteBlocked(
        role: String,
        target: ResolvedModelTarget,
        request: LlmRequest,
        requiredArchetype: String,
        requireVision: Boolean,
        routeLabel: String = role,
        excludeProviderIds: Set<String> = emptySet(),
    ): ResolvedModelTarget {
        if (!ProviderSafetyPolicy.isRouteBlockedFamily(target.provider.providerType, target.model.modelId)) {
            return target
        }
        val userText = request.messages.filter { it.role != "system" }
            .joinToString("\n") { it.text }
        val images = request.messages.flatMap { it.images }
        val mod = moderateIfConfigured(userText, images)
        if (!mod.routeBlocked) return target
        val category = mod.routeBlockCategory ?: "UNCHECKED"
        val label = "${target.provider.displayName}/${target.model.modelId}"
        val isGeneration = role == ModelRole.POST_GENERATION_GENERAL ||
            role == ModelRole.POST_GENERATION_SPICE
        if (isGeneration) {
            recordRouteBlock(
                route = routeLabel,
                targetLabel = label,
                category = category,
                score = mod.routeBlockScore,
                outcome = "SKIPPED",
                target = target,
                reason = routeBlockReason(category, mod),
                contentSnapshot = requestSnapshot(request),
                contentImageCount = images.size,
                contentMetadata = requestMetadata(request),
                moderation = mod,
            )
            throw LlmCallException.NoAvailableModel(
                "遮断対象コンテンツのため生成をスキップしました ($category)",
            )
        }
        val alternative = roleRoutingManager.resolveForRole(
            role = role,
            requiredArchetype = requiredArchetype,
            requireVision = requireVision,
            excludeRouteBlockedFamilies = true,
            excludeProviderIds = excludeProviderIds,
        )?.takeIf {
            !ProviderSafetyPolicy.isRouteBlockedFamily(it.provider.providerType, it.model.modelId)
        }
        if (alternative == null) {
            recordRouteBlock(
                route = routeLabel,
                targetLabel = label,
                category = category,
                score = mod.routeBlockScore,
                outcome = "STOPPED",
                target = target,
                reason = routeBlockReason(category, mod) + " / 代替プロバイダーなし",
                contentSnapshot = requestSnapshot(request),
                contentImageCount = images.size,
                contentMetadata = requestMetadata(request),
                moderation = mod,
            )
            throw LlmCallException.NoAvailableModel(
                "遮断対象コンテンツの代替プロバイダーがないため停止しました ($category)",
            )
        }
        recordRouteBlock(
            route = routeLabel,
            targetLabel = label,
            category = category,
            score = mod.routeBlockScore,
            outcome = "REROUTED",
            target = target,
            alternative = alternative,
            reason = routeBlockReason(category, mod),
            contentSnapshot = requestSnapshot(request),
            contentImageCount = images.size,
            contentMetadata = requestMetadata(request),
            moderation = mod,
        )
        return alternative
    }

    private suspend fun recordRouteBlock(
        route: String,
        targetLabel: String,
        category: String,
        score: Double?,
        outcome: String,
        target: ResolvedModelTarget? = null,
        alternative: ResolvedModelTarget? = null,
        reason: String? = null,
        contentSnapshot: String? = null,
        contentImageCount: Int? = null,
        contentMetadata: String? = null,
        moderation: ModerationResult? = null,
        moderationCheckedByApi: Boolean? = moderation?.checkedByApi,
    ) {
        runCatching {
            routeBlockHistoryDao?.insert(
                RouteBlockHistoryEntity(
                    id = UUID.randomUUID().toString(),
                    route = route,
                    targetLabel = targetLabel,
                    category = category,
                    score = score,
                    outcome = outcome,
                    createdAt = clock.nowMs(),
                    targetProviderId = target?.provider?.id,
                    targetProviderType = target?.provider?.providerType,
                    targetProviderName = target?.provider?.displayName,
                    targetModelId = target?.model?.modelId,
                    alternativeLabel = alternative?.let {
                        "${it.provider.displayName}/${it.model.modelId}"
                    },
                    alternativeProviderId = alternative?.provider?.id,
                    alternativeProviderType = alternative?.provider?.providerType,
                    alternativeProviderName = alternative?.provider?.displayName,
                    alternativeModelId = alternative?.model?.modelId,
                    reason = reason,
                    contentSnapshot = contentSnapshot,
                    contentImageCount = contentImageCount,
                    contentMetadata = contentMetadata,
                    sexualScore = moderation?.categoryScores?.get("sexual"),
                    harassmentScore = moderation?.categoryScores?.get("harassment"),
                    categoryScoresJson = moderation?.categoryScores
                        ?.takeIf { it.isNotEmpty() }?.let { json.encodeToString(it) },
                    flaggedCategoriesJson = moderation?.flaggedCategories
                        ?.takeIf { it.isNotEmpty() }?.let { json.encodeToString(it) },
                    moderationProviderModelLabel = moderation?.providerModelLabel,
                    moderationCheckedByApi = moderationCheckedByApi,
                ),
            )
        }
        onRouteBlocked(route, targetLabel, category)
    }

    private fun routeBlockReason(category: String, mod: ModerationResult): String =
        when (category) {
            "UNCHECKED" ->
                "モデレーションで判定できなかったためfail-closedで遮断" +
                    (mod.reason?.let { "（$it）" } ?: "")
            else -> {
                val score = mod.categoryScores[category]
                "Moderation $category スコア" +
                    (score?.let { " ${"%.4f".format(it)}" } ?: "") +
                    " が遮断しきい値0.5以上のためOpenAI系/Anthropic系へ送らなかった"
            }
        }

    /** Full role-labelled request text for on-device history snapshots. */
    private fun requestSnapshot(request: LlmRequest): String =
        request.messages.joinToString("\n\n") { message ->
            "[${message.role}]\n${message.text}" +
                if (message.images.isNotEmpty()) {
                    "\n（添付画像${message.images.size}枚: " +
                        message.images.joinToString(", ") { it.mimeType } + "）"
                } else {
                    ""
                }
        }

    private fun requestImageCount(request: LlmRequest): Int =
        request.messages.sumOf { it.images.size }

    private fun requestMetadata(request: LlmRequest): String =
        "メッセージ${request.messages.size}件" +
            "（${request.messages.joinToString(", ") { it.role }}）" +
            " / 画像${requestImageCount(request)}枚" +
            " / maxTokens=${request.maxTokens} / temperature=${request.temperature}" +
            " / expectJson=${request.expectJson} / fastTask=${request.fastTask}" +
            " / excludeRouteBlockedFamilies=${request.excludeRouteBlockedFamilies}"

    /**
     * Settings assistant call: uses a user-selected registered model directly (no role routing)
     * while still passing through the shared budget / 1-strike circuit-breaker pipeline. When the
     * assistant uses a dedicated budget ([SolisSettings.settingsChatBudgetSeparated]) its daily
     * limit is scoped to [ApiPurpose.SETTINGS_CHAT] and excluded from the shared SNS limit.
     */
    suspend fun completeForSettingsChat(
        modelConfigId: String,
        request: LlmRequest,
        settings: SolisSettings,
    ): RoutedLlmResult = completeForSelectedModel(
        modelConfigId = modelConfigId,
        request = request,
        settings = settings,
        purpose = ApiPurpose.SETTINGS_CHAT,
    )

    /**
     * Feed prompt-tuning call: same selected-model pipeline as the
     * settings assistant (shared budget, 1-strike breaker), recorded
     * under its own purpose. The tuning itself is a timeline operation,
     * not a settings change; only the model choice lives in settings.
     */
    suspend fun completeForFeedPrompt(
        modelConfigId: String,
        request: LlmRequest,
        settings: SolisSettings,
    ): RoutedLlmResult = completeForSelectedModel(
        modelConfigId = modelConfigId,
        request = request,
        settings = settings,
        purpose = ApiPurpose.FEED_PROMPT_TUNING,
    )

    /**
     * Report-review call: the model chosen in settings
     * ([SolisSettings.reportReviewModelConfigId]), or the post-text-analysis
     * role model when none is chosen. Unlike the settings/feed-prompt
     * selected-model calls, the reported post body enters this prompt, so
     * the route-block gate always applies: content past light NSFW / rough
     * abuse (sexual/harassment score >= 0.5, fail-closed when unjudgeable)
     * is never sent to an OpenAI/Anthropic-family review model — it reroutes
     * to another provider, or throws [LlmCallException.NoAvailableModel]
     * and the report stays pending. A report with images requires a
     * vision-capable review model; otherwise it stays pending instead of
     * judging images the model cannot see.
     */
    suspend fun completeForReportReview(
        request: LlmRequest,
        settings: SolisSettings,
        isHumanTriggered: Boolean = false,
    ): RoutedLlmResult {
        val hasImages = request.messages.any { it.images.isNotEmpty() }
        val selectedId = settings.reportReviewModelConfigId?.takeIf { it.isNotBlank() }
        if (selectedId != null) {
            val target = resolveSelectedModel(selectedId).also { resolved ->
                if (hasImages && !resolved.model.supportsVision) {
                    throw LlmCallException.NoAvailableModel(
                        "画像付き投稿の通報審査にはVision対応の審査モデルが必要です" +
                            "（設定でVision対応モデルを選んでください）",
                    )
                }
            }
            val gated = gateRouteBlocked(
                role = ModelRole.POST_TEXT_ANALYSIS,
                target = target,
                request = request,
                requiredArchetype = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
                requireVision = hasImages,
                routeLabel = ApiPurpose.REPORT_REVIEW,
            )
            if (hasImages && !gated.model.supportsVision) {
                throw LlmCallException.NoAvailableModel(
                    "画像付き投稿の通報審査にはVision対応の審査モデルが必要です" +
                        "（設定でVision対応モデルを選んでください）",
                )
            }
            return executeTextCall(
                target = gated,
                purpose = ApiPurpose.REPORT_REVIEW,
                request = request,
                settings = settings,
                isHumanTriggered = isHumanTriggered,
            )
        }

        val excludedProviderIds = mutableSetOf<String>()
        var lastBudgetError: LlmCallException.BudgetExceeded? = null
        while (true) {
            val target = roleRoutingManager.resolveForRole(
                role = ModelRole.POST_TEXT_ANALYSIS,
                requireVision = hasImages,
                excludeProviderIds = excludedProviderIds,
            ) ?: run {
                if (lastBudgetError != null) throw lastBudgetError
                throw LlmCallException.NoAvailableModel(
                    if (hasImages) {
                        "画像付き投稿の通報審査に使えるVision対応モデルがありません" +
                            "（設定でVision対応の審査モデルを選ぶか、投稿分析にVision対応モデルを割り当ててください）"
                    } else {
                        "通報審査に使えるモデルがありません（設定で審査モデルを選ぶか、投稿分析モデルを割り当ててください）"
                    },
                )
            }
            val gated = gateRouteBlocked(
                role = ModelRole.POST_TEXT_ANALYSIS,
                target = target,
                request = request,
                requiredArchetype = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
                requireVision = hasImages,
                routeLabel = ApiPurpose.REPORT_REVIEW,
                excludeProviderIds = excludedProviderIds,
            )
            if (hasImages && !gated.model.supportsVision) {
                throw LlmCallException.NoAvailableModel(
                    "画像付き投稿の通報審査にはVision対応の審査モデルが必要です" +
                        "（設定でVision対応モデルを選んでください）",
                )
            }
            try {
                return executeTextCall(
                    target = gated,
                    purpose = ApiPurpose.REPORT_REVIEW,
                    request = request,
                    settings = settings,
                    isHumanTriggered = isHumanTriggered,
                )
            } catch (e: LlmCallException.BudgetExceeded) {
                if (!e.isProviderScoped) throw e
                lastBudgetError = e
                val added = excludedProviderIds.add(gated.provider.id) or
                    excludedProviderIds.add(target.provider.id)
                if (!added) throw e
            }
        }
    }

    private suspend fun completeForSelectedModel(
        modelConfigId: String,
        request: LlmRequest,
        settings: SolisSettings,
        purpose: String,
    ): RoutedLlmResult {
        val target = resolveSelectedModel(modelConfigId)
        val separated = purpose == ApiPurpose.SETTINGS_CHAT &&
            settings.settingsChatBudgetSeparated
        return executeTextCall(
            target = target,
            purpose = purpose,
            request = request,
            settings = settings,
            isHumanTriggered = true,
            purposeKey = if (separated) ApiPurpose.SETTINGS_CHAT else null,
            purposeDailyLimit = if (separated) settings.settingsChatDailyCallLimit else null,
        )
    }

    private suspend fun resolveSelectedModel(modelConfigId: String): ResolvedModelTarget {
        val model = llmConfigDao.getModelById(modelConfigId)
            ?: throw LlmCallException.NoAvailableModel("選択されたモデルが見つかりません")
        if (!model.isEnabled) {
            throw LlmCallException.NoAvailableModel("選択されたモデルは無効化されています")
        }
        if (model.modelCapability != ModelCapability.TEXT_VISION) {
            throw LlmCallException.NoAvailableModel("選択されたモデルはテキスト会話に対応していません")
        }
        val provider = llmConfigDao.getProviderById(model.providerId)
            ?: throw LlmCallException.NoAvailableModel("選択されたモデルのプロバイダーが見つかりません")
        if (!provider.isEnabled || provider.circuitBrokenReason != null) {
            throw LlmCallException.NoAvailableModel("選択されたモデルのプロバイダーは停止中です")
        }
        if (provider.encryptedApiKey.isBlank()) {
            throw LlmCallException.NoAvailableModel("選択されたモデルのプロバイダーにAPIキーが設定されていません")
        }
        return ResolvedModelTarget(provider, model)
    }

    suspend fun generateImageForRole(
        request: ImageGenRequest,
        settings: SolisSettings,
    ): RoutedImageResult {
        val excludedProviderIds = mutableSetOf<String>()
        var lastBudgetError: LlmCallException.BudgetExceeded? = null
        var target: ResolvedModelTarget
        var reservation: BudgetReservation
        while (true) {
            val initialTarget = roleRoutingManager.resolveForRole(
                role = ModelRole.IMAGE_GENERATION,
                excludeRouteBlockedFamilies = request.adultTopic,
                excludeProviderIds = excludedProviderIds,
            ) ?: run {
                if (lastBudgetError != null) throw lastBudgetError
                if (request.adultTopic) {
                    recordRouteBlock(
                        route = ModelRole.IMAGE_GENERATION,
                        targetLabel = "adult-topic",
                        category = "ADULT_TOPIC",
                        score = null,
                        outcome = "STOPPED",
                        reason = "成人話題のためOpenAI系/Anthropic系を除外したが、" +
                            "利用可能な画像生成モデルがなく停止した",
                        contentSnapshot = request.prompt,
                        contentImageCount = 0,
                        contentMetadata = imageRequestMetadata(request),
                        moderationCheckedByApi = false,
                    )
                }
                throw LlmCallException.NoAvailableModel("画像生成役割に利用可能なモデルがありません")
            }
            var resolvedTarget = initialTarget
            if (ProviderSafetyPolicy.isRouteBlockedFamily(resolvedTarget.provider.providerType, resolvedTarget.model.modelId)) {
                val mod = moderateIfConfigured(request.prompt)
                if (mod.routeBlocked) {
                    val label = "${resolvedTarget.provider.displayName}/${resolvedTarget.model.modelId}"
                    val alternative = roleRoutingManager.resolveForRole(
                        role = ModelRole.IMAGE_GENERATION,
                        excludeRouteBlockedFamilies = true,
                        excludeProviderIds = excludedProviderIds,
                    )?.takeIf {
                        !ProviderSafetyPolicy.isRouteBlockedFamily(it.provider.providerType, it.model.modelId)
                    }
                    val category = mod.routeBlockCategory ?: "UNCHECKED"
                    if (alternative == null) {
                        recordRouteBlock(
                            route = ModelRole.IMAGE_GENERATION,
                            targetLabel = label,
                            category = category,
                            score = mod.routeBlockScore,
                            outcome = "STOPPED",
                            target = resolvedTarget,
                            reason = routeBlockReason(category, mod) + " / 代替プロバイダーなし",
                            contentSnapshot = request.prompt,
                            contentImageCount = 0,
                            contentMetadata = imageRequestMetadata(request),
                            moderation = mod,
                        )
                        throw LlmCallException.NoAvailableModel("遮断対象のため画像生成を停止しました")
                    }
                    recordRouteBlock(
                        route = ModelRole.IMAGE_GENERATION,
                        targetLabel = label,
                        category = category,
                        score = mod.routeBlockScore,
                        outcome = "REROUTED",
                        target = resolvedTarget,
                        alternative = alternative,
                        reason = routeBlockReason(category, mod),
                        contentSnapshot = request.prompt,
                        contentImageCount = 0,
                        contentMetadata = imageRequestMetadata(request),
                        moderation = mod,
                    )
                    resolvedTarget = alternative
                }
            }

            val estimate = TokenEstimator.estimateImageGeneration(resolvedTarget.model, request.prompt)
            when (
                val res = quotaManager.reserveBudget(
                    provider = resolvedTarget.provider,
                    estimate = estimate,
                    dailyGlobalCallLimit = settings.dailyApiCallLimit,
                    humanReservePercent = settings.humanReservePercent,
                    isHumanTriggered = false,
                    excludePurpose = if (settings.settingsChatBudgetSeparated) ApiPurpose.SETTINGS_CHAT else null,
                )
            ) {
                is ReservationResult.Approved -> {
                    target = resolvedTarget
                    reservation = res.reservation
                    break
                }
                is ReservationResult.Rejected -> {
                    val err = LlmCallException.BudgetExceeded(res.reason, isProviderScoped = res.isProviderScoped)
                    if (!res.isProviderScoped) throw err
                    lastBudgetError = err
                    val added = excludedProviderIds.add(resolvedTarget.provider.id) or
                        excludedProviderIds.add(initialTarget.provider.id)
                    if (!added) throw err
                }
            }
        }

        val apiKey = cipher.decrypt(target.provider.encryptedApiKey)

        val startMs = clock.nowMs()
        try {
            val client = resolveImageClient(target.provider.providerType)
                ?: throw LlmCallException.ProviderError("${target.provider.displayName} は画像生成APIに未対応です")
            val response = client.generateImage(target.provider, apiKey, target.model, request)
            quotaManager.settleReservation(
                reservation = reservation,
                model = target.model,
                purpose = ModelRole.IMAGE_GENERATION,
                usage = response.usage,
                latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                success = true,
            )
            return RoutedImageResult(response, target.provider, target.model)
        } catch (e: LlmCallException) {
            val latency = (clock.nowMs() - startMs).coerceAtLeast(0L)
            quotaManager.settleReservation(
                reservation = reservation,
                model = target.model,
                purpose = ModelRole.IMAGE_GENERATION,
                usage = LlmUsage(),
                latencyMs = latency,
                success = false,
                safetyBlocked = e.isSafetyOrPolicyRefusal,
                httpStatus = e.httpStatus,
                failureKind = refusalFailureKind(e),
                refusalReason = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    e.message
                } else {
                    null
                },
                circuitBreakerReason = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    e.message ?: "認証または安全拒否"
                } else {
                    null
                },
                contentSnapshot = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    request.prompt
                } else {
                    null
                },
                contentImageCount = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) 0 else null,
                contentMetadata = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    imageRequestMetadata(request)
                } else {
                    null
                },
            )
            if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                tripCircuitBreakerOnce(target.provider, e.message ?: "認証または安全拒否")
            }
            throw e
        } catch (e: Throwable) {
            quotaManager.releaseReservation(reservation)
            throw e
        }
    }

    suspend fun moderateIfConfigured(
        text: String,
        images: List<LlmImageInput> = emptyList(),
    ): ModerationResult {
        val primary = roleRoutingManager.resolveForRole(role = ModelRole.SAFETY_MODERATION)
        var primaryResult: ModerationResult? = null
        if (primary != null) {
            val result = runModerationAttempt(primary, text, images)
            if (result.checkedByApi) return result
            primaryResult = result
        }

        val fallback = resolveModerationFallback(
            excludeModelId = primary?.model?.id,
            excludeProviderId = primary?.provider?.id,
        )
        if (fallback != null) {
            val fallbackResult = runModerationAttempt(fallback, text, images)
            if (fallbackResult.checkedByApi) return fallbackResult
            return primaryResult ?: fallbackResult
        }

        return primaryResult ?: ModerationResult(
            allowed = true,
            checkedByApi = false,
            reason = "モデレーションAPI未設定",
        )
    }

    private suspend fun runModerationAttempt(
        target: ResolvedModelTarget,
        text: String,
        images: List<LlmImageInput>,
    ): ModerationResult {
        val apiKey = runCatching { cipher.decrypt(target.provider.encryptedApiKey) }.getOrNull()
        val result = moderationService.moderate(
            provider = target.provider,
            apiKey = apiKey,
            model = target.model,
            text = text,
            images = images,
        )
        if (result.httpStatus == 401 || result.httpStatus == 403) {
            val refusalReason = result.failureReason ?: result.reason ?: "HTTP ${result.httpStatus}"
            // 1-Strike Circuit Breaker: immediately pause the moderation
            // provider on 401/403 so we never keep hitting a revoked/blocked key.
            recordApiRefusalLog(
                provider = target.provider,
                model = target.model,
                purpose = ModelRole.SAFETY_MODERATION,
                httpStatus = result.httpStatus,
                failureKind = "MODERATION_API_ERROR",
                refusalReason = refusalReason,
                contentSnapshot = text,
                contentImageCount = images.size,
                contentMetadata = "モデレーション判定モデル=${result.providerModelLabel ?: "不明"}" +
                    " / 画像${images.size}枚" +
                    if (images.isNotEmpty()) {
                        "（${images.joinToString(", ") { it.mimeType }}）"
                    } else {
                        ""
                    },
            )
            tripCircuitBreakerOnce(target.provider, refusalReason)
        }
        return result
    }

    private suspend fun resolveModerationFallback(
        excludeModelId: String?,
        excludeProviderId: String?,
    ): ResolvedModelTarget? {
        val configuredId = runCatching { moderationFallbackModelIdProvider() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (configuredId != null && configuredId != excludeModelId) {
            val model = llmConfigDao.getModelById(configuredId)
            var provider = model?.let { llmConfigDao.getProviderById(it.providerId) }
            val pausedProvider = provider
            if (pausedProvider?.budgetPausedUntilEpochMs != null) {
                val healed = runCatching { quotaManager.healStaleBudgetPauses() }.getOrDefault(0)
                if (healed > 0) {
                    provider = llmConfigDao.getProviderById(pausedProvider.id)
                }
            }
            val now = clock.nowMs()
            if (model != null &&
                model.isEnabled &&
                model.modelCapability == ModelCapability.MODERATION &&
                provider != null &&
                provider.id != excludeProviderId &&
                provider.isEnabled &&
                provider.circuitBrokenReason == null &&
                // Free OpenAI Moderation stays usable during a budget pause
                // (see ModelRoleRoutingManager); protection stops still apply.
                (provider.providerType == ProviderType.OPENAI ||
                    provider.budgetPausedUntilEpochMs == null ||
                    provider.budgetPausedUntilEpochMs <= now) &&
                provider.encryptedApiKey.isNotBlank()
            ) {
                return ResolvedModelTarget(provider, model)
            }
        }
        val autoFallback = roleRoutingManager.resolveForRole(
            role = ModelRole.SAFETY_MODERATION,
            excludeProviderIds = setOfNotNull(excludeProviderId),
        ) ?: return null
        if (autoFallback.model.id == excludeModelId || autoFallback.provider.id == excludeProviderId) {
            return null
        }
        return autoFallback
    }

    suspend fun testConnection(
        provider: LlmProviderEntity,
        plainApiKey: String,
        model: LlmModelConfigEntity,
    ): Result<String> {
        val testRequest = LlmRequest(
            messages = listOf(LlmMessage(role = "user", text = "OKとだけ返答してください。")),
            maxTokens = 16,
            temperature = 0.0,
            fastTask = true,
        )
        return try {
            val validation = ProviderSafetyPolicy.validateEndpointUrl(
                provider.providerType, provider.baseUrl,
            )
            require(validation.isValid) { validation.errorMessage ?: "不正なURLです" }
            if (provider.providerType == ProviderType.IDEOGRAM) {
                // Image-only provider: dry_run price quote, no generation/billing.
                Result.success(ideogramProvider.testConnection(provider, plainApiKey, model))
            } else {
                val client = resolveTextClient(provider.providerType)
                val resp = client.complete(
                    provider = provider,
                    apiKey = plainApiKey,
                    model = model,
                    request = testRequest,
                )
                Result.success("接続成功 (${resp.modelId}: ${resp.text.take(30)})")
            }
        } catch (e: LlmCallException) {
            if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                recordApiRefusalLog(
                    provider = provider,
                    model = model,
                    purpose = "CONNECTION_TEST",
                    httpStatus = e.httpStatus,
                    failureKind = "CONNECTION_TEST_REFUSAL",
                    refusalReason = e.message,
                    contentSnapshot = requestSnapshot(testRequest),
                    contentImageCount = 0,
                    contentMetadata = "接続テスト / " + requestMetadata(testRequest),
                )
            }
            Result.failure(e)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private suspend fun executeTextCall(
        target: ResolvedModelTarget,
        purpose: String,
        request: LlmRequest,
        settings: SolisSettings,
        isHumanTriggered: Boolean,
        purposeKey: String? = null,
        purposeDailyLimit: Int? = null,
    ): RoutedLlmResult {
        val apiKey = cipher.decrypt(target.provider.encryptedApiKey)
        val estimate = TokenEstimator.estimateRequest(target.model, request)
        val reservation = when (
            val res = quotaManager.reserveBudget(
                provider = target.provider,
                estimate = estimate,
                dailyGlobalCallLimit = settings.dailyApiCallLimit,
                humanReservePercent = settings.humanReservePercent,
                isHumanTriggered = isHumanTriggered,
                purposeKey = purposeKey,
                purposeDailyLimit = purposeDailyLimit,
                excludePurpose = if (purposeKey == null && settings.settingsChatBudgetSeparated) {
                    ApiPurpose.SETTINGS_CHAT
                } else {
                    null
                },
            )
        ) {
            is ReservationResult.Approved -> res.reservation
            is ReservationResult.Rejected -> throw LlmCallException.BudgetExceeded(
                res.reason,
                isProviderScoped = res.isProviderScoped,
            )
        }

        // Resolve the user's global / per-purpose reasoning effort unless the
        // caller pinned an explicit level for this call.
        val effectiveRequest = if (request.effort != null) {
            request
        } else {
            val purposeBucket = if (purpose == ApiPurpose.SETTINGS_CHAT) {
                LlmEffortPurpose.SETTINGS_CHAT
            } else {
                LlmEffortResolver.purposeForRole(purpose)
            }
            request.copy(effort = LlmEffortResolver.resolve(settings, purposeBucket))
        }

        val startMs = clock.nowMs()
        try {
            val client = resolveTextClient(target.provider.providerType)
            val response = client.complete(target.provider, apiKey, target.model, effectiveRequest)
            quotaManager.settleReservation(
                reservation = reservation,
                model = target.model,
                purpose = purpose,
                usage = response.usage,
                latencyMs = (clock.nowMs() - startMs).coerceAtLeast(0L),
                success = true,
            )
            return RoutedLlmResult(response, target.provider, target.model)
        } catch (e: LlmCallException) {
            val latency = (clock.nowMs() - startMs).coerceAtLeast(0L)
            quotaManager.settleReservation(
                reservation = reservation,
                model = target.model,
                purpose = purpose,
                usage = LlmUsage(),
                latencyMs = latency,
                success = false,
                safetyBlocked = e.isSafetyOrPolicyRefusal,
                httpStatus = e.httpStatus,
                failureKind = refusalFailureKind(e),
                refusalReason = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    e.message
                } else {
                    null
                },
                circuitBreakerReason = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    e.message ?: "認証または安全ポリシー拒否"
                } else {
                    null
                },
                contentSnapshot = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    requestSnapshot(effectiveRequest)
                } else {
                    null
                },
                contentImageCount = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    requestImageCount(effectiveRequest)
                } else {
                    null
                },
                contentMetadata = if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                    requestMetadata(effectiveRequest)
                } else {
                    null
                },
            )
            // 1-Strike Circuit Breaker: immediately pause provider on a single 401/403 or safety refusal
            if (e.isAuthFailure || e.isSafetyOrPolicyRefusal) {
                tripCircuitBreakerOnce(target.provider, e.message ?: "認証または安全ポリシー拒否")
            }
            throw e
        } catch (e: Throwable) {
            quotaManager.releaseReservation(reservation)
            throw e
        }
    }

    private fun refusalFailureKind(e: LlmCallException): String? = when {
        e.isSafetyOrPolicyRefusal -> "SAFETY_OR_POLICY_REFUSAL"
        e.isAuthFailure -> "AUTH_OR_FORBIDDEN"
        else -> null
    }

    private fun imageRequestMetadata(request: ImageGenRequest): String =
        "画像生成プロンプト / 生成画像1枚要求" +
            " / aspectRatio=${request.aspectRatio} / resolution=${request.resolution}" +
            " / quality=${request.quality} / adultTopic=${request.adultTopic}"

    /** History row for refusals that never went through budget settlement. */
    private suspend fun recordApiRefusalLog(
        provider: LlmProviderEntity,
        model: LlmModelConfigEntity,
        purpose: String,
        httpStatus: Int?,
        failureKind: String,
        refusalReason: String?,
        contentSnapshot: String?,
        contentImageCount: Int?,
        contentMetadata: String?,
    ) {
        runCatching {
            apiUsageDao?.insert(
                ApiUsageLogEntity(
                    id = UUID.randomUUID().toString(),
                    dateKey = clock.todayDateKey(),
                    providerId = provider.id,
                    providerType = provider.providerType,
                    providerName = provider.displayName,
                    modelId = model.modelId,
                    purpose = purpose,
                    success = false,
                    safetyBlocked = false,
                    createdAt = clock.nowMs(),
                    httpStatus = httpStatus,
                    failureKind = failureKind,
                    refusalReason = refusalReason,
                    contentSnapshot = contentSnapshot,
                    contentImageCount = contentImageCount,
                    contentMetadata = contentMetadata,
                ),
            )
        }
    }

    private suspend fun tripCircuitBreakerOnce(provider: LlmProviderEntity, reason: String) {
        val compactReason = reason.take(240)
        llmConfigDao.tripCircuitBreaker(provider.id, compactReason)
        onCircuitBreakerTripped(provider.displayName, compactReason)
    }

    private fun resolveTextClient(providerType: String): LlmProviderClient = when (providerType) {
        ProviderType.GEMINI -> geminiProvider
        ProviderType.ANTHROPIC -> anthropicProvider
        ProviderType.XAI_GROK -> xaiGrokProvider
        ProviderType.IDEOGRAM -> ideogramProvider
        else -> openAiCompatibleProvider
    }

    private fun resolveImageClient(providerType: String): ImageGenProviderClient? = when (providerType) {
        ProviderType.XAI_GROK -> xaiGrokProvider
        ProviderType.IDEOGRAM -> ideogramProvider
        else -> null
    }
}
