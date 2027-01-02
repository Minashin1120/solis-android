package com.solis.sns.domain.settings

import com.solis.sns.data.llm.ProviderPresets
import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.AlgorithmWeightVersionEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import com.solis.sns.data.local.entity.McpAuditLogEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.RoleFallbackPolicy
import com.solis.sns.data.local.entity.RoleSelectionMode
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.algorithm.PersonalizationProfile
import com.solis.sns.domain.algorithm.RankingWeights
import kotlinx.serialization.json.Json

/**
 * Dynamic settings that cannot be static [SettingsRegistry] descriptors
 * because their options/current values come from the database: per-role
 * model assignments, providers and their budgets, individual models,
 * algorithm weights, and MCP agent metadata.
 *
 * Blacklist-default-allow (see [SettingsBlacklist]): everything shown on
 * the settings / detail screens is referenceable and changeable from the
 * settings chat unless blacklisted. Secrets (API keys, tokens, private
 * keys, instance IDs) and all moderation detail (safety-flag bodies,
 * reasons, scores and targets; route-block content; refusal and
 * circuit-breaker reasons) are never included here; moderation stays
 * aggregate counts only via the existing summary.
 */

/** How an extended change is applied once the user confirms the diff card. */
sealed class ExtendedApply {
    data class RoleModels(val role: String) : ExtendedApply()
    data class RoleMode(val role: String) : ExtendedApply()
    data class RoleFallback(val role: String) : ExtendedApply()
    data class ProviderEnabled(val providerId: String) : ExtendedApply()
    data class ProviderDisplayName(val providerId: String) : ExtendedApply()
    data class ProviderBaseUrl(val providerId: String) : ExtendedApply()
    data class ProviderTokenLimit(val providerId: String) : ExtendedApply()
    data class ProviderCostLimit(val providerId: String) : ExtendedApply()
    data class ProviderPauseHours(val providerId: String) : ExtendedApply()
    data class ProviderResume(val providerId: String) : ExtendedApply()
    data class ProviderDelete(val providerId: String) : ExtendedApply()
    data class ModelEnabled(val modelId: String) : ExtendedApply()
    data class ModelDisplayName(val modelId: String) : ExtendedApply()
    data class ModelId(val modelId: String) : ExtendedApply()
    data class ModelSupportsVision(val modelId: String) : ExtendedApply()
    data class ModelDisableThinking(val modelId: String) : ExtendedApply()
    data class ModelInputPrice(val modelId: String) : ExtendedApply()
    data class ModelOutputPrice(val modelId: String) : ExtendedApply()
    data class ModelImagePrice(val modelId: String) : ExtendedApply()
    data class AlgorithmWeight(val field: String) : ExtendedApply()
    object AlgorithmRollback : ExtendedApply()
    data class McpTokenRevoke(val tokenId: String) : ExtendedApply()
    data class McpTokenScopes(val tokenId: String) : ExtendedApply()
    data class McpTokenRateLimit(val tokenId: String) : ExtendedApply()
    data class McpTokenWriteRateLimit(val tokenId: String) : ExtendedApply()
    data class McpTokenDailyPostLimit(val tokenId: String) : ExtendedApply()
    data class McpKeyRevoke(val keyId: String) : ExtendedApply()
    data class McpKeyScopes(val keyId: String) : ExtendedApply()
    data class McpKeyRateLimit(val keyId: String) : ExtendedApply()
    data class McpKeyWriteRateLimit(val keyId: String) : ExtendedApply()
    data class McpKeyDailyPostLimit(val keyId: String) : ExtendedApply()
    object SettingsChatModel : ExtendedApply()
    object FeedPromptModel : ExtendedApply()
    object ReportReviewModel : ExtendedApply()
}

/** One dynamic setting: a synthesized descriptor plus how to apply it. */
data class ExtendedSettingDescriptor(
    val descriptor: SettingDescriptor,
    val currentValue: SettingValue,
    val apply: ExtendedApply,
    /** Action-like changes (resume/delete/revoke) only make sense as true. */
    val requireTrue: Boolean = false,
)

/** Everything the extended descriptors/reference text are built from. */
data class SettingsSnapshot(
    val providers: List<LlmProviderEntity> = emptyList(),
    val models: List<LlmModelConfigEntity> = emptyList(),
    val assignments: List<ModelRoleAssignmentEntity> = emptyList(),
    val weightVersions: List<AlgorithmWeightVersionEntity> = emptyList(),
    val topicAffinities: List<UserTopicAffinityEntity> = emptyList(),
    val notInterestedCount: Int = 0,
    /** Owner For You seen-post records shown on the algorithm insight screen. */
    val ownerSeenPostCount: Int = 0,
    val mcpTokens: List<McpAgentTokenEntity> = emptyList(),
    val mcpKeys: List<McpAgentKeyEntity> = emptyList(),
    val mcpAudits: List<McpAuditLogEntity> = emptyList(),
    /** accountId -> handle, for MCP bound-account display. */
    val accountHandles: Map<String, String> = emptyMap(),
    val aiResidentCount: Int = 0,
    val appVersionName: String = "",
    val appVersionCode: Int = 0,
    val mcpServerStatus: String? = null,
    val mcpEndpointUrl: String? = null,
    val mcpNetworkWarning: String? = null,
    val tailscaleIp: String? = null,
    val lanWifiIp: String? = null,
)

object ExtendedSettings {

    private val json = Json { ignoreUnknownKeys = true }

    fun roleLabelJa(role: String): String = when (role) {
        ModelRole.POST_GENERATION_GENERAL -> "一般AI投稿・リプライ"
        ModelRole.POST_GENERATION_SPICE -> "スパイス系投稿"
        ModelRole.PERSONA_GENERATION -> "ペルソナ・アカウント生成"
        ModelRole.POST_TEXT_ANALYSIS -> "投稿テキスト分析"
        ModelRole.IMAGE_VISION_ANALYSIS -> "画像認識（Vision）"
        ModelRole.ALGORITHM_SELF_IMPROVEMENT -> "アルゴリズム自己改善"
        ModelRole.IMAGE_GENERATION -> "AI画像生成"
        ModelRole.SAFETY_MODERATION -> "安全チェック（モデレーション）"
        else -> role
    }

    private fun requiredCapability(role: String): String = when (role) {
        ModelRole.IMAGE_GENERATION -> ModelCapability.IMAGE_GENERATION
        ModelRole.SAFETY_MODERATION -> ModelCapability.MODERATION
        else -> ModelCapability.TEXT_VISION
    }

    /**
     * Models that may be assigned to [role]: registered, enabled, provider
     * enabled with a key and not circuit-broken, capability matching the
     * role (image generation needs an image model, moderation a moderation
     * model, vision analysis a vision-capable text model). DeepSeek-family
     * models are excluded from the spice role (provider policy).
     */
    fun eligibleModels(
        role: String,
        providers: List<LlmProviderEntity>,
        models: List<LlmModelConfigEntity>,
    ): List<LlmModelConfigEntity> {
        val activeProviderIds = providers
            .filter { it.isEnabled && it.circuitBrokenReason == null && it.encryptedApiKey.isNotBlank() }
            .map { it.id }
            .toSet()
        val providerById = providers.associateBy { it.id }
        return models.filter { model ->
            if (model.providerId !in activeProviderIds || !model.isEnabled) return@filter false
            if (model.modelCapability != requiredCapability(role)) return@filter false
            if (role == ModelRole.IMAGE_VISION_ANALYSIS && !model.supportsVision) return@filter false
            if (role == ModelRole.POST_GENERATION_SPICE) {
                val provider = providerById[model.providerId]
                val isDeepSeek = provider?.providerType == ProviderType.DEEPSEEK ||
                    model.modelId.lowercase().startsWith("deepseek/")
                if (isDeepSeek) return@filter false
            }
            true
        }
    }

    private fun modelLabel(
        model: LlmModelConfigEntity,
        providerById: Map<String, LlmProviderEntity>,
    ): String {
        val providerName = providerById[model.providerId]?.displayName ?: model.providerId
        return "$providerName / ${model.displayName} (${model.modelId})"
    }

    private fun parseModelIds(raw: String): List<String> =
        runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

    private fun descriptor(
        key: String,
        category: SettingCategory,
        nameJa: String,
        descriptionJa: String,
        type: SettingType,
        danger: SettingDanger,
        currentValue: SettingValue,
        options: List<SettingOption> = emptyList(),
        intRange: IntRange? = null,
        doubleRange: ClosedFloatingPointRange<Double>? = null,
        suffixJa: String = "",
    ): SettingDescriptor = SettingDescriptor(
        key = key,
        category = category,
        nameJa = nameJa,
        descriptionJa = descriptionJa,
        type = type,
        danger = danger,
        options = options,
        intRange = intRange,
        doubleRange = doubleRange,
        suffixJa = suffixJa,
        read = { currentValue },
        // Extended changes are applied by the ViewModel via ExtendedApply;
        // the SolisSettings snapshot itself is unchanged.
        apply = { settings, _ -> settings },
    )

    /** All dynamic descriptors for the current snapshot. */
    fun descriptors(
        snapshot: SettingsSnapshot,
        settings: SolisSettings,
    ): List<ExtendedSettingDescriptor> {
        val result = mutableListOf<ExtendedSettingDescriptor>()
        val providerById = snapshot.providers.associateBy { it.id }
        val assignmentByRole = snapshot.assignments.associateBy { it.role }

        // --- Settings-assistant model itself ---
        val chatModels = eligibleModels(
            ModelRole.POST_GENERATION_GENERAL, snapshot.providers, snapshot.models,
        )
        result += ExtendedSettingDescriptor(
            descriptor = descriptor(
                key = "settingsChatModelConfigId",
                category = SettingCategory.ASSISTANT,
                nameJa = "設定アシスタントで使うモデル",
                descriptionJa = "設定アシスタントの応答に使うテキストモデル。NONEで未選択",
                type = SettingType.ENUM,
                danger = SettingDanger.CONFIRM,
                currentValue = SettingValue.EnumVal(settings.settingsChatModelConfigId ?: "NONE"),
                options = listOf(SettingOption("NONE", "未選択")) +
                    chatModels.map { SettingOption(it.id, modelLabel(it, providerById)) },
            ),
            currentValue = SettingValue.EnumVal(settings.settingsChatModelConfigId ?: "NONE"),
            apply = ExtendedApply.SettingsChatModel,
        )

        // --- Feed prompt-tuning model (timeline operation, model chosen in settings) ---
        result += ExtendedSettingDescriptor(
            descriptor = descriptor(
                key = "feedPromptModelConfigId",
                category = SettingCategory.ALGORITHM,
                nameJa = "プロンプト調整で使うモデル",
                descriptionJa = "おすすめタイムラインのプロンプト調整の指示を解釈するテキストモデル。NONEで未選択。調整自体はタイムライン側の操作で、設定アシスタントとは別系統",
                type = SettingType.ENUM,
                danger = SettingDanger.CONFIRM,
                currentValue = SettingValue.EnumVal(settings.feedPromptModelConfigId ?: "NONE"),
                options = listOf(SettingOption("NONE", "未選択")) +
                    chatModels.map { SettingOption(it.id, modelLabel(it, providerById)) },
            ),
            currentValue = SettingValue.EnumVal(settings.feedPromptModelConfigId ?: "NONE"),
            apply = ExtendedApply.FeedPromptModel,
        )

        // --- Report-review model (AI review of post reports) ---
        result += ExtendedSettingDescriptor(
            descriptor = descriptor(
                key = "reportReviewModelConfigId",
                category = SettingCategory.MODERATION,
                nameJa = "通報審査で使うモデル",
                descriptionJa = "投稿通報（規約違反・AI報告）をAI審査するテキストモデル。NONEで未選択（未選択時は投稿テキスト分析の役割モデルを使う）。遮断対象コンテンツはOpenAI系/Anthropic系へ送らず、他プロバイダーへ迂回するか審査を保留する",
                type = SettingType.ENUM,
                danger = SettingDanger.CONFIRM,
                currentValue = SettingValue.EnumVal(settings.reportReviewModelConfigId ?: "NONE"),
                options = listOf(SettingOption("NONE", "未選択（投稿分析モデル）")) +
                    chatModels.map { SettingOption(it.id, modelLabel(it, providerById)) },
            ),
            currentValue = SettingValue.EnumVal(settings.reportReviewModelConfigId ?: "NONE"),
            apply = ExtendedApply.ReportReviewModel,
        )

        // --- Per-role model assignments (all 8 roles) ---
        for (role in ModelRole.ALL) {
            val label = roleLabelJa(role)
            val assignment = assignmentByRole[role]
            val eligible = eligibleModels(role, snapshot.providers, snapshot.models)
            val selectedIds = assignment?.let { parseModelIds(it.selectedModelConfigIdsJson) }.orEmpty()
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "roleModels.$role",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "用途別モデル割り当て「$label」のモデル",
                    descriptionJa = "「$label」に使うモデルの一覧（文字列配列）。" +
                        "用途に合う登録済み・有効なモデルだけ選択可能。空配列は自動（フォールバック方針に従う）",
                    type = SettingType.STRING_LIST,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.StringListVal(selectedIds),
                    options = eligible.map { SettingOption(it.id, modelLabel(it, providerById)) },
                ),
                currentValue = SettingValue.StringListVal(selectedIds),
                apply = ExtendedApply.RoleModels(role),
            )
            val modes = buildList {
                if (role == ModelRole.POST_GENERATION_GENERAL ||
                    role == ModelRole.POST_GENERATION_SPICE
                ) {
                    add(RoleSelectionMode.ASSIGNED_ACCOUNT_MODEL to "担当モデル優先")
                }
                add(RoleSelectionMode.RANDOM_POOL to "ランダム抽選")
                add(RoleSelectionMode.CHEAPEST_FIRST to "最安優先")
                add(RoleSelectionMode.ROUND_ROBIN_POOL to "順番切替")
                add(RoleSelectionMode.SINGLE to "固定1モデル")
                if (role == ModelRole.IMAGE_GENERATION ||
                    role == ModelRole.SAFETY_MODERATION
                ) {
                    add(RoleSelectionMode.DISABLED to "無効")
                }
            }
            val currentMode = assignment?.selectionMode ?: RoleSelectionMode.RANDOM_POOL
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "roleMode.$role",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "用途別モデル割り当て「$label」の選択方式",
                    descriptionJa = "「$label」のモデル選択方式",
                    type = SettingType.ENUM,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.EnumVal(currentMode),
                    options = modes.map { SettingOption(it.first, it.second) },
                ),
                currentValue = SettingValue.EnumVal(currentMode),
                apply = ExtendedApply.RoleMode(role),
            )
            val currentFallback =
                assignment?.fallbackPolicy ?: RoleFallbackPolicy.FALLBACK_ANY_ACTIVE
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "roleFallback.$role",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "用途別モデル割り当て「$label」のフォールバック",
                    descriptionJa = "選択モデルが使えないとき、他の有効モデルへ切り替えるか、その用途を止めるか",
                    type = SettingType.ENUM,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.EnumVal(currentFallback),
                    options = listOf(
                        SettingOption(RoleFallbackPolicy.FALLBACK_ANY_ACTIVE, "他の有効モデルへ切替"),
                        SettingOption(RoleFallbackPolicy.PAUSE_ROLE, "その用途を停止"),
                    ),
                ),
                currentValue = SettingValue.EnumVal(currentFallback),
                apply = ExtendedApply.RoleFallback(role),
            )
        }

        // --- Providers and budgets ---
        for (provider in snapshot.providers) {
            val name = provider.displayName
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "providerEnabled.${provider.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "プロバイダー「$name」を有効化",
                    descriptionJa = "プロバイダー「$name」(${provider.providerType}) の有効/無効",
                    type = SettingType.BOOLEAN,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.Bool(provider.isEnabled),
                ),
                currentValue = SettingValue.Bool(provider.isEnabled),
                apply = ExtendedApply.ProviderEnabled(provider.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "providerDisplayName.${provider.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "プロバイダー「$name」の表示名",
                    descriptionJa = "プロバイダーの表示名",
                    type = SettingType.STRING,
                    danger = SettingDanger.NORMAL,
                    currentValue = SettingValue.StringVal(provider.displayName),
                ),
                currentValue = SettingValue.StringVal(provider.displayName),
                apply = ExtendedApply.ProviderDisplayName(provider.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "providerBaseUrl.${provider.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "プロバイダー「$name」のベースURL",
                    descriptionJa = "APIのベースURL。変更するとAPIキーの送信先が変わるため要確認",
                    type = SettingType.STRING,
                    danger = SettingDanger.DANGEROUS,
                    currentValue = SettingValue.StringVal(provider.baseUrl),
                ),
                currentValue = SettingValue.StringVal(provider.baseUrl),
                apply = ExtendedApply.ProviderBaseUrl(provider.id),
            )
            val tokenLimit = (provider.tokenLimit ?: 0L).coerceIn(0L, 2_000_000_000L).toInt()
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "providerTokenLimit.${provider.id}",
                    category = SettingCategory.BUDGET,
                    nameJa = "プロバイダー「$name」のトークン上限",
                    descriptionJa = "予算ウィンドウ内のトークン上限。0は無制限",
                    type = SettingType.INT,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.IntVal(tokenLimit),
                    intRange = 0..2_000_000_000,
                    suffixJa = "トークン（0=無制限）",
                ),
                currentValue = SettingValue.IntVal(tokenLimit),
                apply = ExtendedApply.ProviderTokenLimit(provider.id),
            )
            val costLimit = provider.costLimitUsd ?: 0.0
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "providerCostLimitUsd.${provider.id}",
                    category = SettingCategory.BUDGET,
                    nameJa = "プロバイダー「$name」の金額上限",
                    descriptionJa = "予算ウィンドウ内の金額上限（USD）。0は無制限",
                    type = SettingType.DOUBLE,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.DoubleVal(costLimit),
                    doubleRange = 0.0..10000.0,
                    suffixJa = "USD（0=無制限）",
                ),
                currentValue = SettingValue.DoubleVal(costLimit),
                apply = ExtendedApply.ProviderCostLimit(provider.id),
            )
            val pauseHours = (provider.budgetPauseDurationMinutes / 60).coerceIn(1, 720)
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "providerBudgetPauseHours.${provider.id}",
                    category = SettingCategory.BUDGET,
                    nameJa = "プロバイダー「$name」の上限到達時の停止期間",
                    descriptionJa = "予算上限に達したときの自動停止期間",
                    type = SettingType.INT,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.IntVal(pauseHours),
                    intRange = 1..720,
                    suffixJa = "時間",
                ),
                currentValue = SettingValue.IntVal(pauseHours),
                apply = ExtendedApply.ProviderPauseHours(provider.id),
            )
            if (!provider.circuitBrokenReason.isNullOrBlank()) {
                result += ExtendedSettingDescriptor(
                    descriptor = descriptor(
                        key = "providerResume.${provider.id}",
                        category = SettingCategory.PROVIDERS,
                        nameJa = "プロバイダー「$name」の自動停止を解除して再開",
                        descriptionJa = "1ストライク保護で自動停止中のプロバイダーを再開します（trueで実行）",
                        type = SettingType.BOOLEAN,
                        danger = SettingDanger.DANGEROUS,
                        currentValue = SettingValue.Bool(false),
                    ),
                    currentValue = SettingValue.Bool(false),
                    apply = ExtendedApply.ProviderResume(provider.id),
                    requireTrue = true,
                )
            }
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "providerDelete.${provider.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "プロバイダー「$name」を削除",
                    descriptionJa = "プロバイダーとそのモデル登録を削除します（trueで実行、取り消し不可）",
                    type = SettingType.BOOLEAN,
                    danger = SettingDanger.DANGEROUS,
                    currentValue = SettingValue.Bool(false),
                ),
                currentValue = SettingValue.Bool(false),
                apply = ExtendedApply.ProviderDelete(provider.id),
                requireTrue = true,
            )
        }

        // --- Individual models ---
        for (model in snapshot.models) {
            val label = modelLabel(model, providerById)
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelEnabled.${model.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "モデル「$label」を有効化",
                    descriptionJa = "モデル個別の有効/無効（用途: ${model.modelCapability}）",
                    type = SettingType.BOOLEAN,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.Bool(model.isEnabled),
                ),
                currentValue = SettingValue.Bool(model.isEnabled),
                apply = ExtendedApply.ModelEnabled(model.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelDisplayName.${model.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "モデル「$label」の表示名",
                    descriptionJa = "モデルの表示名",
                    type = SettingType.STRING,
                    danger = SettingDanger.NORMAL,
                    currentValue = SettingValue.StringVal(model.displayName),
                ),
                currentValue = SettingValue.StringVal(model.displayName),
                apply = ExtendedApply.ModelDisplayName(model.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelId.${model.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "モデル「$label」のモデルID",
                    descriptionJa = "APIへ送るモデルID。誤ると呼び出しが失敗します",
                    type = SettingType.STRING,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.StringVal(model.modelId),
                ),
                currentValue = SettingValue.StringVal(model.modelId),
                apply = ExtendedApply.ModelId(model.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelSupportsVision.${model.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "モデル「$label」のVision対応",
                    descriptionJa = "画像認識（Vision）対応として扱うかどうか",
                    type = SettingType.BOOLEAN,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.Bool(model.supportsVision),
                ),
                currentValue = SettingValue.Bool(model.supportsVision),
                apply = ExtendedApply.ModelSupportsVision(model.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelDisableThinking.${model.id}",
                    category = SettingCategory.PROVIDERS,
                    nameJa = "モデル「$label」の短タスク思考削減",
                    descriptionJa = "短いタスクで思考を削減するかどうか",
                    type = SettingType.BOOLEAN,
                    danger = SettingDanger.NORMAL,
                    currentValue = SettingValue.Bool(model.disableThinkingForFastTasks),
                ),
                currentValue = SettingValue.Bool(model.disableThinkingForFastTasks),
                apply = ExtendedApply.ModelDisableThinking(model.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelInputPrice.${model.id}",
                    category = SettingCategory.BUDGET,
                    nameJa = "モデル「$label」の入力単価",
                    descriptionJa = "入力100万トークンあたりの推定単価（USD）",
                    type = SettingType.DOUBLE,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.DoubleVal(model.inputPricePerMillionUsd),
                    doubleRange = 0.0..1000.0,
                    suffixJa = "USD/1M",
                ),
                currentValue = SettingValue.DoubleVal(model.inputPricePerMillionUsd),
                apply = ExtendedApply.ModelInputPrice(model.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelOutputPrice.${model.id}",
                    category = SettingCategory.BUDGET,
                    nameJa = "モデル「$label」の出力単価",
                    descriptionJa = "出力100万トークンあたりの推定単価（USD）",
                    type = SettingType.DOUBLE,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.DoubleVal(model.outputPricePerMillionUsd),
                    doubleRange = 0.0..1000.0,
                    suffixJa = "USD/1M",
                ),
                currentValue = SettingValue.DoubleVal(model.outputPricePerMillionUsd),
                apply = ExtendedApply.ModelOutputPrice(model.id),
            )
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "modelImagePrice.${model.id}",
                    category = SettingCategory.BUDGET,
                    nameJa = "モデル「$label」の画像単価",
                    descriptionJa = "画像1枚あたりの推定単価（USD）",
                    type = SettingType.DOUBLE,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.DoubleVal(model.pricePerImageUsd),
                    doubleRange = 0.0..10.0,
                    suffixJa = "USD/枚",
                ),
                currentValue = SettingValue.DoubleVal(model.pricePerImageUsd),
                apply = ExtendedApply.ModelImagePrice(model.id),
            )
        }

        // --- Algorithm weights + rollback ---
        val activeVersion = snapshot.weightVersions.firstOrNull { it.isActive }
        val weights = activeVersion?.let {
            runCatching { json.decodeFromString<RankingWeights>(it.weightsJson) }.getOrNull()
        } ?: RankingWeights()
        for ((field, labelJa, range, value) in weightFields(weights)) {
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "algorithmWeight.$field",
                    category = SettingCategory.ALGORITHM,
                    nameJa = "ランキング重み「$labelJa」",
                    descriptionJa = "おすすめランキングの重み（$field）。安全ガードの範囲内に丸められ、新しい版として保存されます",
                    type = SettingType.DOUBLE,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.DoubleVal(value),
                    doubleRange = range,
                ),
                currentValue = SettingValue.DoubleVal(value),
                apply = ExtendedApply.AlgorithmWeight(field),
            )
        }
        if (snapshot.weightVersions.isNotEmpty()) {
            val current = (activeVersion?.version ?: snapshot.weightVersions.first().version).toString()
            result += ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "algorithmRollbackVersion",
                    category = SettingCategory.ALGORITHM,
                    nameJa = "アルゴリズム重みの版",
                    descriptionJa = "有効にする重みバージョン（ロールバック）",
                    type = SettingType.ENUM,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.EnumVal(current),
                    options = snapshot.weightVersions.map {
                        SettingOption(it.version.toString(), "Version ${it.version}")
                    },
                ),
                currentValue = SettingValue.EnumVal(current),
                apply = ExtendedApply.AlgorithmRollback,
            )
        }

        // --- MCP agent metadata (never tokens/keys themselves) ---
        for (token in snapshot.mcpTokens) {
            val name = token.agentName
            if (!token.isRevoked) {
                result += ExtendedSettingDescriptor(
                    descriptor = descriptor(
                        key = "mcpTokenRevoke.${token.id}",
                        category = SettingCategory.MCP,
                        nameJa = "MCPエージェント「$name」のトークンを失効",
                        descriptionJa = "外部エージェント「$name」のトークンを失効します（trueで実行）",
                        type = SettingType.BOOLEAN,
                        danger = SettingDanger.DANGEROUS,
                        currentValue = SettingValue.Bool(false),
                    ),
                    currentValue = SettingValue.Bool(false),
                    apply = ExtendedApply.McpTokenRevoke(token.id),
                    requireTrue = true,
                )
            }
            result += mcpLimitDescriptors(
                prefix = "mcpToken",
                id = token.id,
                name = name,
                scopesJson = token.scopesJson,
                rateLimitPerMin = token.rateLimitPerMin,
                writeRateLimitPerMin = token.writeRateLimitPerMin,
                dailyPostLimit = token.dailyPostLimit,
                scopesApply = ExtendedApply.McpTokenScopes(token.id),
                rateApply = ExtendedApply.McpTokenRateLimit(token.id),
                writeRateApply = ExtendedApply.McpTokenWriteRateLimit(token.id),
                dailyApply = ExtendedApply.McpTokenDailyPostLimit(token.id),
            )
        }
        for (key in snapshot.mcpKeys) {
            val name = key.agentName
            if (!key.isRevoked) {
                result += ExtendedSettingDescriptor(
                    descriptor = descriptor(
                        key = "mcpKeyRevoke.${key.id}",
                        category = SettingCategory.MCP,
                        nameJa = "MCP署名鍵「$name」を失効",
                        descriptionJa = "署名認証の公開鍵「$name」を失効します（trueで実行）",
                        type = SettingType.BOOLEAN,
                        danger = SettingDanger.DANGEROUS,
                        currentValue = SettingValue.Bool(false),
                    ),
                    currentValue = SettingValue.Bool(false),
                    apply = ExtendedApply.McpKeyRevoke(key.id),
                    requireTrue = true,
                )
            }
            result += mcpLimitDescriptors(
                prefix = "mcpKey",
                id = key.id,
                name = name,
                scopesJson = key.scopesJson,
                rateLimitPerMin = key.rateLimitPerMin,
                writeRateLimitPerMin = key.writeRateLimitPerMin,
                dailyPostLimit = key.dailyPostLimit,
                scopesApply = ExtendedApply.McpKeyScopes(key.id),
                rateApply = ExtendedApply.McpKeyRateLimit(key.id),
                writeRateApply = ExtendedApply.McpKeyWriteRateLimit(key.id),
                dailyApply = ExtendedApply.McpKeyDailyPostLimit(key.id),
            )
        }

        return result
    }

    private fun mcpLimitDescriptors(
        prefix: String,
        id: String,
        name: String,
        scopesJson: String,
        rateLimitPerMin: Int,
        writeRateLimitPerMin: Int,
        dailyPostLimit: Int,
        scopesApply: ExtendedApply,
        rateApply: ExtendedApply,
        writeRateApply: ExtendedApply,
        dailyApply: ExtendedApply,
    ): List<ExtendedSettingDescriptor> {
        val scopes = if (scopesJson.contains("write")) "read_write" else "read"
        return listOf(
            ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "$prefix" + "Scopes.$id",
                    category = SettingCategory.MCP,
                    nameJa = "MCPエージェント「$name」の権限",
                    descriptionJa = "読み取りのみか、書き込み（投稿・反応等）も許可するか",
                    type = SettingType.ENUM,
                    danger = SettingDanger.DANGEROUS,
                    currentValue = SettingValue.EnumVal(scopes),
                    options = listOf(
                        SettingOption("read", "読み取りのみ"),
                        SettingOption("read_write", "読み書き"),
                    ),
                ),
                currentValue = SettingValue.EnumVal(scopes),
                apply = scopesApply,
            ),
            ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "$prefix" + "RateLimit.$id",
                    category = SettingCategory.MCP,
                    nameJa = "MCPエージェント「$name」のレート上限",
                    descriptionJa = "1分あたりのリクエスト上限",
                    type = SettingType.INT,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.IntVal(rateLimitPerMin),
                    intRange = 1..10000,
                    suffixJa = "回/分",
                ),
                currentValue = SettingValue.IntVal(rateLimitPerMin),
                apply = rateApply,
            ),
            ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "$prefix" + "WriteRateLimit.$id",
                    category = SettingCategory.MCP,
                    nameJa = "MCPエージェント「$name」の書き込みレート上限",
                    descriptionJa = "1分あたりの書き込み上限",
                    type = SettingType.INT,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.IntVal(writeRateLimitPerMin),
                    intRange = 0..10000,
                    suffixJa = "回/分",
                ),
                currentValue = SettingValue.IntVal(writeRateLimitPerMin),
                apply = writeRateApply,
            ),
            ExtendedSettingDescriptor(
                descriptor = descriptor(
                    key = "$prefix" + "DailyPostLimit.$id",
                    category = SettingCategory.MCP,
                    nameJa = "MCPエージェント「$name」の1日投稿上限",
                    descriptionJa = "1日あたりの投稿上限",
                    type = SettingType.INT,
                    danger = SettingDanger.CONFIRM,
                    currentValue = SettingValue.IntVal(dailyPostLimit),
                    intRange = 0..10000,
                    suffixJa = "件/日",
                ),
                currentValue = SettingValue.IntVal(dailyPostLimit),
                apply = dailyApply,
            ),
        )
    }

    private data class WeightField(
        val field: String,
        val labelJa: String,
        val range: ClosedFloatingPointRange<Double>,
        val value: Double,
    )

    private fun weightFields(w: RankingWeights): List<WeightField> = listOf(
        WeightField("sentiment", "感情", -1.5..1.5, w.sentiment),
        WeightField("informativeness", "情報量", -0.5..2.0, w.informativeness),
        WeightField("humor", "ユーモア", 0.25..2.0, w.humor),
        WeightField("relatability", "共感", 0.30..2.0, w.relatability),
        WeightField("controversy", "論争性", 0.10..0.80, w.controversy),
        WeightField("creativity", "創造性", 0.25..2.0, w.creativity),
        WeightField("conversational", "会話性", 0.25..2.0, w.conversational),
        WeightField("depth", "深さ", -0.5..2.0, w.depth),
        WeightField("qualityScore", "品質", 0.20..2.5, w.qualityScore),
        WeightField("topicAffinity", "トピック親和性", 0.1..2.5, w.topicAffinity),
        WeightField("authorAffinity", "著者親和性", 0.1..2.5, w.authorAffinity),
        WeightField("socialEngagement", "エンゲージメント", 0.0..1.8, w.socialEngagement),
        WeightField("freshness", "鮮度", 0.1..2.0, w.freshness),
        WeightField("freshnessDecayLambdaPerHour", "鮮度減衰", 0.03..0.50, w.freshnessDecayLambdaPerHour),
        WeightField("explorationRate", "探索率", 0.08..0.45, w.explorationRate),
    )

    /** Applies one weight field change, returning the new weights. */
    fun withWeight(weights: RankingWeights, field: String, value: Double): RankingWeights =
        when (field) {
            "sentiment" -> weights.copy(sentiment = value)
            "informativeness" -> weights.copy(informativeness = value)
            "humor" -> weights.copy(humor = value)
            "relatability" -> weights.copy(relatability = value)
            "controversy" -> weights.copy(controversy = value)
            "creativity" -> weights.copy(creativity = value)
            "conversational" -> weights.copy(conversational = value)
            "depth" -> weights.copy(depth = value)
            "qualityScore" -> weights.copy(qualityScore = value)
            "topicAffinity" -> weights.copy(topicAffinity = value)
            "authorAffinity" -> weights.copy(authorAffinity = value)
            "socialEngagement" -> weights.copy(socialEngagement = value)
            "freshness" -> weights.copy(freshness = value)
            "freshnessDecayLambdaPerHour" -> weights.copy(freshnessDecayLambdaPerHour = value)
            "explorationRate" -> weights.copy(explorationRate = value)
            else -> weights
        }

    /**
     * Reference text for everything visible on the settings/detail screens
     * except blacklisted secrets and ban-risk content. This is the variable
     * part of the assistant prompt (options and current values change), so
     * it travels after the cache-stable system prompt.
     */
    fun buildReferenceText(
        snapshot: SettingsSnapshot,
        settings: SolisSettings,
        extended: List<ExtendedSettingDescriptor>,
    ): String = buildString {
        appendLine("# 詳細設定の参照情報（設定画面・詳細画面で見れるもの。機密と違反内容は除く）")
        if (snapshot.appVersionName.isNotBlank()) {
            appendLine("- アプリバージョン: ${snapshot.appVersionName} (${snapshot.appVersionCode})")
        }
        appendLine("- AI住人数: ${snapshot.aiResidentCount}/${settings.maxAiResidents}人")
        appendLine()
        // Explicit unset list: the per-descriptor current values below do show
        // NONE, but buried in the long key list the assistant answered "no
        // unset purpose" while the report-review model was unselected (it
        // falls back to the post-analysis model, which made it look set).
        // Enumerate every unselected model purpose up front so the answer is
        // a lookup, not a scan. Fallback does not make a purpose "set".
        appendLine("## 未設定・未選択のモデル用途")
        appendLine(
            "未設定・未選択のモデルや用途を聞かれたら、この一覧をそのまま列挙して答えること。" +
                "フォールバック先がある用途でも、専用モデルが未選択なら未設定として数える。" +
                "「未設定はない」と答えてよいのは、この一覧が「なし」の場合だけ。",
        )
        val unsetModelPurposes = buildList {
            if (settings.settingsChatModelConfigId.isNullOrBlank()) {
                add("- 設定アシスタントで使うモデル (settingsChatModelConfigId): 未選択（未設定）")
            }
            if (settings.feedPromptModelConfigId.isNullOrBlank()) {
                add("- プロンプト調整で使うモデル (feedPromptModelConfigId): 未選択（未設定）")
            }
            if (settings.reportReviewModelConfigId.isNullOrBlank()) {
                add(
                    "- 通報審査で使うモデル (reportReviewModelConfigId): 未選択（未設定。" +
                        "未選択時は投稿テキスト分析の役割モデルへフォールバック）",
                )
            }
            val assignmentByRoleForUnset = snapshot.assignments.associateBy { it.role }
            for (role in ModelRole.ALL) {
                val assignment = assignmentByRoleForUnset[role]
                val selected = assignment
                    ?.let { parseModelIds(it.selectedModelConfigIdsJson) }
                    .orEmpty()
                if (selected.isEmpty()) {
                    val disabled = assignment?.selectionMode == RoleSelectionMode.DISABLED
                    add(
                        "- 用途別モデル割り当て「${roleLabelJa(role)}」(roleModels.$role): " +
                            "未選択（未設定。自動／フォールバック方針に従う" +
                            if (disabled) "。選択方式は無効）" else "）",
                    )
                }
            }
        }
        if (unsetModelPurposes.isEmpty()) {
            appendLine("- なし（全用途にモデルが選択されています）")
        } else {
            unsetModelPurposes.forEach { appendLine(it) }
        }
        appendLine()
        appendLine("## 変更可能な詳細設定キー（changes にこのキーで提案する）")
        appendLine("文字列配列の値は JSON 配列で指定する。選択肢にない値は検証で弾かれる。")
        for (item in extended) {
            val d = item.descriptor
            appendLine("- `${d.key}`: ${d.nameJa}")
            appendLine("  - 説明: ${d.descriptionJa}")
            appendLine("  - 現在値: ${d.formatValue(item.currentValue)}")
            if (d.options.isNotEmpty()) {
                appendLine("  - 選択肢: " + d.options.joinToString(" / ") { "${it.value}=${it.labelJa}" })
            }
            d.intRange?.let { appendLine("  - 範囲: ${it.first}〜${it.last}") }
            d.doubleRange?.let { appendLine("  - 範囲: ${it.start}〜${it.endInclusive}") }
            appendLine(
                "  - 危険度: " + when (d.danger) {
                    SettingDanger.NORMAL -> "通常"
                    SettingDanger.CONFIRM -> "要確認"
                    SettingDanger.DANGEROUS -> "危険"
                },
            )
        }
        appendLine()
        appendLine("## プロバイダーとモデル（APIキーは含まない）")
        if (snapshot.providers.isEmpty()) appendLine("- 登録済みプロバイダーなし")
        val providerById = snapshot.providers.associateBy { it.id }
        for (provider in snapshot.providers) {
            appendLine(
                "- ${provider.displayName} (${provider.providerType}) ${provider.baseUrl} " +
                    "有効=${provider.isEnabled} 自動停止中=${!provider.circuitBrokenReason.isNullOrBlank()} " +
                    "予算: トークン${provider.tokenLimit?.toString() ?: "無制限"} / " +
                    "USD${provider.costLimitUsd?.toString() ?: "無制限"} / " +
                    "超過停止${provider.budgetPauseDurationMinutes / 60}時間",
            )
            snapshot.models.filter { it.providerId == provider.id }.forEach { model ->
                appendLine(
                    "  - ${model.displayName} (${model.modelId}) 用途=${model.modelCapability} " +
                        "有効=${model.isEnabled} Vision=${model.supportsVision} " +
                        "入力単価=${model.inputPricePerMillionUsd}USD/1M " +
                        "出力単価=${model.outputPricePerMillionUsd}USD/1M " +
                        "画像単価=${model.pricePerImageUsd}USD/枚",
                )
            }
        }
        appendLine()
        appendLine("## 登録可能なプロバイダープリセット（未登録でも存在する）")
        appendLine(
            "以下はアプリに実装済みで、設定画面のプロバイダー追加からAPIキーを登録すれば使える" +
                "プリセットの一覧。「未登録」はまだ登録されていないという意味で、存在しない・" +
                "未対応という意味ではない。未登録のプロバイダーやモデルについて聞かれたら、" +
                "存在しないと答えず、未登録であることと登録すれば使えることを案内する。" +
                "APIキーの入力はこのチャットからは代行できないため、設定画面での登録へ案内する。",
        )
        val registeredTypes = snapshot.providers.map { it.providerType }.toSet()
        for (preset in ProviderPresets.presets) {
            val status = if (preset.providerType in registeredTypes) "登録済み" else "未登録（登録可能）"
            appendLine(
                "- ${preset.displayName} (${preset.providerType}) 状態=$status " +
                    "既定URL=${preset.defaultBaseUrl}",
            )
            if (preset.models.isEmpty()) {
                appendLine("  - モデルは登録時に手動で追加する")
            } else {
                preset.models.forEach { spec ->
                    appendLine("  - ${spec.displayName} (${spec.modelId}) 用途=${spec.capability}")
                }
            }
        }
        appendLine()
        appendLine("## 用途別モデル割り当ての現在値")
        val assignmentByRole = snapshot.assignments.associateBy { it.role }
        val modelById = snapshot.models.associateBy { it.id }
        for (role in ModelRole.ALL) {
            val assignment = assignmentByRole[role]
            val selected = assignment?.let { parseModelIds(it.selectedModelConfigIdsJson) }.orEmpty()
                .map { id -> modelById[id]?.let { modelLabel(it, providerById) } ?: id }
            appendLine(
                "- ${roleLabelJa(role)}: 方式=${assignment?.selectionMode ?: RoleSelectionMode.RANDOM_POOL} " +
                    "モデル=${if (selected.isEmpty()) "未選択（自動）" else selected.joinToString("、")} " +
                    "フォールバック=${assignment?.fallbackPolicy ?: RoleFallbackPolicy.FALLBACK_ANY_ACTIVE}",
            )
        }
        appendLine()
        appendLine("## アルゴリズム")
        val activeVersion = snapshot.weightVersions.firstOrNull { it.isActive }
        appendLine("- 現在の重みバージョン: ${activeVersion?.version ?: 1}")
        appendLine("- 興味なし記録: ${snapshot.notInterestedCount}件")
        appendLine("- おすすめ既読記録: ${snapshot.ownerSeenPostCount}件（既読投稿はおすすめに再表示されません）")
        val topTopics = snapshot.topicAffinities
            .sortedByDescending { it.positiveScore + it.negativeScore }
            .take(15)
        if (topTopics.isNotEmpty()) {
            appendLine("- 学習済み興味プロファイル (Top ${topTopics.size}):")
            topTopics.forEach { topic ->
                appendLine(
                    "  - ${PersonalizationProfile.displayLabel(topic.topic)}: " +
                        "+${"%.2f".format(topic.positiveScore)} / " +
                        "-${"%.2f".format(topic.negativeScore)} (${topic.interactionCount}回)",
                )
            }
        }
        if (snapshot.weightVersions.isNotEmpty()) {
            appendLine("- 重み履歴:")
            snapshot.weightVersions.forEach { version ->
                appendLine(
                    "  - Version ${version.version}${if (version.isActive) "（有効）" else ""}: ${version.rationale}",
                )
            }
        }
        appendLine()
        appendLine("## MCP（トークン・鍵・Instance ID・リレーシークレットは含まない）")
        appendLine("- サーバー有効: ${settings.mcpServerEnabled} / バインド: ${settings.mcpBindMode} / ポート: ${settings.mcpPort}")
        appendLine("- リレーURL: ${settings.mcpRelayUrl.ifBlank { "未設定" }}")
        snapshot.mcpServerStatus?.let { appendLine("- サーバー状態: $it") }
        snapshot.mcpEndpointUrl?.let { appendLine("- エンドポイント: $it") }
        snapshot.mcpNetworkWarning?.let { appendLine("- ネットワーク警告: $it") }
        appendLine(
            "- 検出IP: Tailscale/VPN=${snapshot.tailscaleIp ?: "未接続"} / " +
                "LAN Wi-Fi=${snapshot.lanWifiIp ?: "未接続"}",
        )
        if (snapshot.mcpTokens.isEmpty()) appendLine("- 許可済み外部エージェント（トークン）: なし")
        snapshot.mcpTokens.forEach { token ->
            val handle = snapshot.accountHandles[token.boundAccountId]
            appendLine(
                "- トークン: ${token.agentName}${handle?.let { " (@$it)" } ?: ""} " +
                    "${if (token.isRevoked) "失効済み" else "有効"} 権限=${token.scopesJson} " +
                    "上限=${token.rateLimitPerMin}/分 書き込み=${token.writeRateLimitPerMin}/分 " +
                    "投稿=${token.dailyPostLimit}/日 有効期限=${token.expiresAtEpochMs?.toString() ?: "無期限"}",
            )
        }
        if (snapshot.mcpKeys.isEmpty()) appendLine("- 署名認証の公開鍵: なし")
        snapshot.mcpKeys.forEach { key ->
            val handle = snapshot.accountHandles[key.boundAccountId]
            appendLine(
                "- 署名鍵: ${key.agentName}${handle?.let { " (@$it)" } ?: ""} Agent ID=${key.id} " +
                    "${if (key.isRevoked) "失効済み" else "有効"} 権限=${key.scopesJson} " +
                    "上限=${key.rateLimitPerMin}/分 書き込み=${key.writeRateLimitPerMin}/分 " +
                    "投稿=${key.dailyPostLimit}/日 有効期限=${key.expiresAtEpochMs?.toString() ?: "無期限"}",
            )
        }
        if (snapshot.mcpAudits.isNotEmpty()) {
            appendLine("- 監査ログ（直近${snapshot.mcpAudits.size}件、接続元IPは除く）:")
            snapshot.mcpAudits.take(15).forEach { log ->
                appendLine("  - [${log.status}] ${log.toolName ?: log.method} (${log.latencyMs}ms)")
            }
        }
        appendLine()
        appendLine("## データ管理・利用規約")
        appendLine("- エクスポート/インポート/初期化はファイル選択やパスワード入力を伴うため、このチャットからは実行できない。設定画面のデータ管理へ案内する")
        appendLine("- 利用規約・プロバイダーポリシーは設定の「利用規約」画面で確認できる")
        appendLine("- モデレーション履歴の詳細（本文・理由・スコア・対象住民/投稿・遮断内容・拒否理由・サーキットブレーカー停止理由）はブラックリスト対象で渡されない。集計のみが別途与えられる")
    }.trimEnd()
}
