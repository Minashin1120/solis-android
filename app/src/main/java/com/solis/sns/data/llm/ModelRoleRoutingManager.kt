package com.solis.sns.data.llm

import com.solis.sns.core.time.Clock
import com.solis.sns.data.local.dao.LlmConfigDao
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.RoleFallbackPolicy
import com.solis.sns.data.local.entity.RoleSelectionMode
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

data class ResolvedModelTarget(
    val provider: LlmProviderEntity,
    val model: LlmModelConfigEntity,
)

/**
 * Full 8-role model routing manager.
 * Allows users to independently choose which models, selection strategy, and fallback policy
 * are used for every AI call site in Solis — both during onboarding setup and in Settings.
 */
class ModelRoleRoutingManager(
    private val llmConfigDao: LlmConfigDao,
    private val clock: Clock,
    private val random: Random = Random.Default,
    private val onStaleBudgetPauseCheck: (suspend () -> Int)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val roundRobinCounters = ConcurrentHashMap<String, AtomicInteger>()

    /**
     * Generates smart default assignments across all 8 roles based on registered providers/models.
     * Can be triggered automatically when a first provider is added or on-demand via "おすすめ自動割当".
     */
    suspend fun ensureRecommendedDefaults(forceOverwrite: Boolean = false) {
        val now = clock.nowMs()
        val providers = llmConfigDao.getAllProviders().associateBy { it.id }
        val allModels = llmConfigDao.getAllModels().filter { it.isEnabled && providers[it.providerId]?.isEnabled == true }

        val textModels = allModels
            .filter { it.modelCapability == ModelCapability.TEXT_VISION }
            .sortedBy { it.inputPricePerMillionUsd + it.outputPricePerMillionUsd }
        val visionModels = textModels.filter { it.supportsVision }
        val spiceSafeTextModels = textModels.filter { m ->
            val p = providers[m.providerId] ?: return@filter false
            ProviderSafetyPolicy.isArchetypeAllowed(p, m, ProviderSafetyPolicy.ARCHETYPE_SHARP_TONGUE)
        }
        val imageGenModels = allModels
            .filter { it.modelCapability == ModelCapability.IMAGE_GENERATION }
            .sortedBy { it.pricePerImageUsd }
        val moderationModels = allModels
            .filter { it.modelCapability == ModelCapability.MODERATION }
            .sortedBy { it.inputPricePerMillionUsd }

        val cheapestText = textModels.firstOrNull()
        val strongestText = textModels.lastOrNull()
        val cheapestVision = visionModels.firstOrNull() ?: cheapestText
        val affordablePool = textModels.take(3).map { it.id }

        val defaults = listOf(
            ModelRoleAssignmentEntity(
                role = ModelRole.POST_GENERATION_GENERAL,
                selectionMode = RoleSelectionMode.RANDOM_POOL,
                selectedModelConfigIdsJson = json.encodeToString(textModels.map { it.id }),
                fallbackPolicy = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
                updatedAt = now,
            ),
            ModelRoleAssignmentEntity(
                role = ModelRole.POST_GENERATION_SPICE,
                selectionMode = RoleSelectionMode.RANDOM_POOL,
                selectedModelConfigIdsJson = json.encodeToString(spiceSafeTextModels.map { it.id }),
                fallbackPolicy = RoleFallbackPolicy.PAUSE_ROLE,
                updatedAt = now,
            ),
            ModelRoleAssignmentEntity(
                role = ModelRole.PERSONA_GENERATION,
                selectionMode = RoleSelectionMode.RANDOM_POOL,
                selectedModelConfigIdsJson = json.encodeToString(affordablePool),
                fallbackPolicy = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
                updatedAt = now,
            ),
            ModelRoleAssignmentEntity(
                role = ModelRole.POST_TEXT_ANALYSIS,
                selectionMode = RoleSelectionMode.CHEAPEST_FIRST,
                selectedModelConfigIdsJson = json.encodeToString(listOfNotNull(cheapestText?.id)),
                fallbackPolicy = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
                updatedAt = now,
            ),
            ModelRoleAssignmentEntity(
                role = ModelRole.IMAGE_VISION_ANALYSIS,
                selectionMode = RoleSelectionMode.CHEAPEST_FIRST,
                selectedModelConfigIdsJson = json.encodeToString(listOfNotNull(cheapestVision?.id)),
                fallbackPolicy = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
                updatedAt = now,
            ),
            ModelRoleAssignmentEntity(
                role = ModelRole.ALGORITHM_SELF_IMPROVEMENT,
                selectionMode = RoleSelectionMode.SINGLE,
                selectedModelConfigIdsJson = json.encodeToString(listOfNotNull(strongestText?.id)),
                fallbackPolicy = RoleFallbackPolicy.FALLBACK_ANY_ACTIVE,
                updatedAt = now,
            ),
            ModelRoleAssignmentEntity(
                role = ModelRole.IMAGE_GENERATION,
                selectionMode = if (imageGenModels.isEmpty()) RoleSelectionMode.DISABLED else RoleSelectionMode.RANDOM_POOL,
                selectedModelConfigIdsJson = json.encodeToString(imageGenModels.map { it.id }),
                fallbackPolicy = RoleFallbackPolicy.PAUSE_ROLE,
                updatedAt = now,
            ),
            ModelRoleAssignmentEntity(
                role = ModelRole.SAFETY_MODERATION,
                selectionMode = if (moderationModels.isNotEmpty()) RoleSelectionMode.CHEAPEST_FIRST else RoleSelectionMode.DISABLED,
                selectedModelConfigIdsJson = json.encodeToString(moderationModels.map { it.id }),
                fallbackPolicy = RoleFallbackPolicy.PAUSE_ROLE,
                updatedAt = now,
            ),
        )

        for (def in defaults) {
            val existing = llmConfigDao.getRoleAssignment(def.role)
            if (forceOverwrite || existing == null) {
                llmConfigDao.upsertRoleAssignment(def)
            } else {
                // Auto-enable safety moderation if user later adds OpenAI/OpenRouter and role was empty
                val existingIds = parseModelIds(existing.selectedModelConfigIdsJson)
                if (existingIds.isEmpty() && parseModelIds(def.selectedModelConfigIdsJson).isNotEmpty()) {
                    llmConfigDao.upsertRoleAssignment(def)
                }
            }
        }
    }

    suspend fun saveRoleAssignment(
        role: String,
        selectionMode: String,
        selectedModelConfigIds: List<String>,
        fallbackPolicy: String,
    ) {
        llmConfigDao.upsertRoleAssignment(
            ModelRoleAssignmentEntity(
                role = role,
                selectionMode = selectionMode,
                selectedModelConfigIdsJson = json.encodeToString(selectedModelConfigIds.distinct()),
                fallbackPolicy = fallbackPolicy,
                updatedAt = clock.nowMs(),
            ),
        )
    }

    /**
     * Resolves an active, policy-compliant `(provider, model)` for the requested role.
     * Respects provider pause/cooldown, model pause, capability requirements, spice ToS rules,
     * assigned account model (if requested), and per-role fallback policy.
     */
    suspend fun resolveForRole(
        role: String,
        preferredModelConfigId: String? = null,
        requiredArchetype: String = ProviderSafetyPolicy.ARCHETYPE_GENERAL,
        requireVision: Boolean = false,
        excludeRouteBlockedFamilies: Boolean = false,
        excludeProviderIds: Set<String> = emptySet(),
    ): ResolvedModelTarget? {
        val now = clock.nowMs()
        var allProviders = llmConfigDao.getAllProviders()
        val hasBudgetPauseToCheck = allProviders.any { p ->
            p.isEnabled && p.budgetPausedUntilEpochMs != null
        }
        val healHook = onStaleBudgetPauseCheck
        if (hasBudgetPauseToCheck && healHook != null) {
            val healed = runCatching { healHook() }.getOrDefault(0)
            if (healed > 0) {
                allProviders = llmConfigDao.getAllProviders()
            }
        }
        val activeProviders = allProviders
            .filter { p ->
                // The OpenAI Moderation API is free, so a budget pause earned
                // by paid OpenAI models must not block safety moderation.
                // Capability filtering below still limits this role to
                // moderation models, and the 401/403 protection stop
                // (circuitBrokenReason / isEnabled) still applies. Paid
                // moderation (e.g. OpenRouter guard models) keeps following
                // the budget pause.
                val budgetExempt = role == ModelRole.SAFETY_MODERATION &&
                    p.providerType == ProviderType.OPENAI
                p.isEnabled &&
                    p.circuitBrokenReason.isNullOrBlank() &&
                    p.id !in excludeProviderIds &&
                    (budgetExempt ||
                        p.budgetPausedUntilEpochMs == null ||
                        p.budgetPausedUntilEpochMs <= now)
            }
            .associateBy { it.id }

        if (activeProviders.isEmpty()) return null

        val requiredCapability = when (role) {
            ModelRole.IMAGE_GENERATION -> ModelCapability.IMAGE_GENERATION
            ModelRole.SAFETY_MODERATION -> ModelCapability.MODERATION
            else -> ModelCapability.TEXT_VISION
        }

        val allEligible = llmConfigDao.getAllModels()
            .filter { m ->
                val p = activeProviders[m.providerId] ?: return@filter false
                m.isEnabled &&
                    m.modelCapability == requiredCapability &&
                    (!requireVision || m.supportsVision) &&
                    (!excludeRouteBlockedFamilies ||
                        !ProviderSafetyPolicy.isRouteBlockedFamily(p.providerType, m.modelId)) &&
                    ProviderSafetyPolicy.isArchetypeAllowed(p, m, requiredArchetype)
            }
            .mapNotNull { m -> activeProviders[m.providerId]?.let { p -> ResolvedModelTarget(p, m) } }

        val assignment = llmConfigDao.getRoleAssignment(role)
        if (assignment?.selectionMode == RoleSelectionMode.DISABLED) {
            return null
        }

        // If caller specifically requests an account's assigned model (e.g. existing AI resident acting,
        // or PERSONA_GENERATION in ASSIGNED_ACCOUNT_MODEL mode)
        if (preferredModelConfigId != null &&
            (role == ModelRole.POST_GENERATION_GENERAL ||
                role == ModelRole.POST_GENERATION_SPICE ||
                assignment?.selectionMode == RoleSelectionMode.ASSIGNED_ACCOUNT_MODEL)
        ) {
            val exact = allEligible.firstOrNull { it.model.id == preferredModelConfigId }
            if (exact != null) return exact
            // If an existing AI resident's assigned model is manually paused or budget-paused,
            // pause that resident rather than silently switching its identity model.
            if (role == ModelRole.POST_GENERATION_GENERAL || role == ModelRole.POST_GENERATION_SPICE) {
                return null
            }
        }

        val selectedIds = assignment?.let { parseModelIds(it.selectedModelConfigIdsJson) }.orEmpty().toSet()
        val pool = if (selectedIds.isNotEmpty()) {
            allEligible.filter { it.model.id in selectedIds }
        } else {
            emptyList()
        }

        val effectiveCandidates = when {
            pool.isNotEmpty() -> pool
            assignment == null || assignment.fallbackPolicy == RoleFallbackPolicy.FALLBACK_ANY_ACTIVE -> allEligible
            else -> emptyList() // PAUSE_ROLE: strictly respect user's decision not to switch models
        }

        if (effectiveCandidates.isEmpty()) return null

        return when (assignment?.selectionMode ?: RoleSelectionMode.RANDOM_POOL) {
            RoleSelectionMode.SINGLE -> effectiveCandidates.first()
            RoleSelectionMode.CHEAPEST_FIRST -> effectiveCandidates.minByOrNull {
                if (requiredCapability == ModelCapability.IMAGE_GENERATION) {
                    it.model.pricePerImageUsd
                } else {
                    it.model.inputPricePerMillionUsd + it.model.outputPricePerMillionUsd
                }
            }
            RoleSelectionMode.ROUND_ROBIN_POOL -> {
                val sorted = effectiveCandidates.sortedBy { it.model.id }
                val counter = roundRobinCounters.computeIfAbsent(role) { AtomicInteger(0) }
                val idx = (counter.getAndIncrement() and Int.MAX_VALUE) % sorted.size
                sorted[idx]
            }
            else -> effectiveCandidates[random.nextInt(effectiveCandidates.size)]
        }
    }

    fun parseModelIds(jsonString: String): List<String> =
        runCatching { json.decodeFromString<List<String>>(jsonString) }.getOrDefault(emptyList())
}
