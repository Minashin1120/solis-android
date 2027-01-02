package com.solis.sns.data.llm

import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.prefs.SolisSettings

/**
 * Unified reasoning-effort level chosen by the user (globally or per purpose).
 *
 * [DEFAULT] means "send no effort parameter" so the provider/model default
 * applies and the pre-existing fast-task behaviour (thinking disabled or low
 * effort for short SNS tasks) is preserved. Every other level is translated
 * per provider by [ReasoningEffortMapper]; levels a provider or model does
 * not support are clamped to the closest supported level or omitted entirely
 * instead of being sent verbatim and failing with HTTP 400.
 *
 * There is intentionally no "none"/"minimal" level: several current models
 * reject them (OpenAI GPT-6 family, xAI grok-4.5+, Z.AI GLM-5.3+ forced
 * thinking, OpenRouter mandatory-reasoning models), so [LOW] is the floor.
 */
enum class LlmEffort {
    DEFAULT,
    LOW,
    MEDIUM,
    HIGH,
    XHIGH,
    MAX,
}

/** Purpose buckets that can override the global effort. */
enum class LlmEffortPurpose {
    GENERATION,
    ANALYSIS,
    SELF_IMPROVEMENT,
    SETTINGS_CHAT,
    OTHER,
}

object LlmEffortResolver {
    fun purposeForRole(role: String): LlmEffortPurpose = when (role) {
        ModelRole.POST_GENERATION_GENERAL,
        ModelRole.POST_GENERATION_SPICE,
        ModelRole.PERSONA_GENERATION,
        -> LlmEffortPurpose.GENERATION
        ModelRole.POST_TEXT_ANALYSIS,
        ModelRole.IMAGE_VISION_ANALYSIS,
        ApiPurpose.REPORT_REVIEW,
        -> LlmEffortPurpose.ANALYSIS
        ModelRole.ALGORITHM_SELF_IMPROVEMENT -> LlmEffortPurpose.SELF_IMPROVEMENT
        else -> LlmEffortPurpose.OTHER
    }

    /** Per-purpose override wins; [LlmEffort.DEFAULT] there inherits the global level. */
    fun resolve(settings: SolisSettings, purpose: LlmEffortPurpose): LlmEffort {
        val override = when (purpose) {
            LlmEffortPurpose.GENERATION -> settings.llmEffortGeneration
            LlmEffortPurpose.ANALYSIS -> settings.llmEffortAnalysis
            LlmEffortPurpose.SELF_IMPROVEMENT -> settings.llmEffortSelfImprovement
            LlmEffortPurpose.SETTINGS_CHAT -> settings.llmEffortSettingsChat
            LlmEffortPurpose.OTHER -> LlmEffort.DEFAULT
        }
        return if (override != LlmEffort.DEFAULT) override else settings.llmEffortGlobal
    }
}

/**
 * Translates [LlmEffort] into each provider's documented parameter shape.
 * Verified against the official provider documentation (curl, 2027-01-01):
 *
 * - OpenAI Chat Completions: `reasoning_effort` = low/medium/high/xhigh
 *   (max is Responses-API only on current models and can 400 in Chat
 *   Completions, so MAX clamps to xhigh). Only reasoning models accept it.
 * - DeepSeek: `reasoning_effort` = low/high/max plus
 *   `thinking: {type: enabled}`; medium/xhigh map to high upstream.
 * - Z.AI GLM: `reasoning_effort` = low/high/max (GLM-5.2 and above only,
 *   effective only with `thinking.type=enabled`). Older GLM has no effort
 *   gradation, so the parameter is omitted. GLM-5.3+ cannot disable thinking.
 * - OpenRouter: unified `reasoning: {effort: low/medium/high/xhigh/max}`;
 *   non-reasoning models omit the `reasoning` field upstream.
 * - Anthropic Messages: `output_config: {effort: low/medium/high/xhigh/max}`
 *   on effort-capable models (Opus 4.5+, Sonnet 4.6+, Haiku 5.5, Fable/Mythos,
 *   Opus/Sonnet 5+); omitted on older models.
 * - Google Gemini: `generationConfig.thinkingConfig.thinkingLevel` =
 *   LOW/MEDIUM/HIGH/XHIGH (Gemini 3+; earlier models error). XHIGH exists
 *   only on Gemini 4-class models, so it clamps to HIGH on Gemini 3.
 * - xAI Grok Responses: `reasoning: {effort: low/medium/high/xhigh}`;
 *   high needs grok-4.5+, xhigh grok-4.6+ (treated as high on 4.5), and
 *   only grok-4.3 accepts none (never sent here).
 * - Custom OpenAI-compatible: `reasoning_effort` only for model ids that
 *   look like reasoning models, with the HTTP 400 drop-and-retry fallback.
 */
object ReasoningEffortMapper {

    /** OpenAI / custom Chat Completions `reasoning_effort` value, or null to omit. */
    fun openAiChatEffort(effort: LlmEffort): String? = when (effort) {
        LlmEffort.DEFAULT -> null
        LlmEffort.LOW -> "low"
        LlmEffort.MEDIUM -> "medium"
        LlmEffort.HIGH -> "high"
        LlmEffort.XHIGH, LlmEffort.MAX -> "xhigh"
    }

    /** DeepSeek `reasoning_effort` value (low/high/max), or null to omit. */
    fun deepSeekEffort(effort: LlmEffort): String? = when (effort) {
        LlmEffort.DEFAULT -> null
        LlmEffort.LOW -> "low"
        LlmEffort.MEDIUM, LlmEffort.HIGH, LlmEffort.XHIGH -> "high"
        LlmEffort.MAX -> "max"
    }

    /** Z.AI `reasoning_effort` value (low/high/max, GLM-5.2+), or null to omit. */
    fun zaiEffort(effort: LlmEffort, modelId: String): String? {
        if (effort == LlmEffort.DEFAULT) return null
        if (!zaiSupportsReasoningEffort(modelId)) return null
        return when (effort) {
            LlmEffort.DEFAULT -> null
            LlmEffort.LOW -> "low"
            LlmEffort.MEDIUM, LlmEffort.HIGH -> "high"
            LlmEffort.XHIGH, LlmEffort.MAX -> "max"
        }
    }

    fun zaiSupportsReasoningEffort(modelId: String): Boolean {
        val version = glmVersion(modelId) ?: return false
        return version.first > 5 || (version.first == 5 && version.second >= 2)
    }

    /** GLM-5.3 / 5.3-Flash / 5.4 use forced thinking; `thinking.type=disabled` fails. */
    fun zaiForcedThinking(modelId: String): Boolean {
        val version = glmVersion(modelId) ?: return false
        return version.first > 5 || (version.first == 5 && version.second >= 3)
    }

    private fun glmVersion(modelId: String): Pair<Int, Int>? {
        val match = Regex("""glm-(\d+)(?:\.(\d+))?""").find(modelId.lowercase()) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        return major to minor
    }

    /** OpenRouter unified `reasoning.effort` value, or null to omit the field. */
    fun openRouterEffort(effort: LlmEffort): String? = when (effort) {
        LlmEffort.DEFAULT -> null
        LlmEffort.LOW -> "low"
        LlmEffort.MEDIUM -> "medium"
        LlmEffort.HIGH -> "high"
        LlmEffort.XHIGH -> "xhigh"
        LlmEffort.MAX -> "max"
    }

    /** Anthropic `output_config.effort` value, or null to omit on unsupported models. */
    fun anthropicEffort(effort: LlmEffort, modelId: String): String? {
        if (effort == LlmEffort.DEFAULT) return null
        if (!anthropicSupportsEffort(modelId)) return null
        return when (effort) {
            LlmEffort.DEFAULT -> null
            LlmEffort.LOW -> "low"
            LlmEffort.MEDIUM -> "medium"
            LlmEffort.HIGH -> "high"
            LlmEffort.XHIGH -> "xhigh"
            LlmEffort.MAX -> "max"
        }
    }

    /**
     * Effort-capable Claude models per the official effort documentation:
     * Fable/Mythos, Opus 4.5+, Sonnet 4.6+, Haiku 5.5+, and the 5-series.
     * Older models (Sonnet 4.5, Haiku 4.5, Opus 4.1, Claude 3.x) reject
     * `output_config.effort`, so it is omitted for them.
     */
    fun anthropicSupportsEffort(modelId: String): Boolean {
        val id = modelId.lowercase()
        if (!id.contains("claude")) return false
        if (id.contains("fable") || id.contains("mythos")) return true
        val match = Regex("""claude-(opus|sonnet|haiku)-(\d+)(?:[-.](\d+))?""").find(id)
            ?: return false
        val family = match.groupValues[1]
        val major = match.groupValues[2].toIntOrNull() ?: return false
        val minor = match.groupValues[3].toIntOrNull() ?: 0
        return when {
            major >= 5 -> true
            major < 4 -> false
            family == "opus" -> minor >= 5
            family == "sonnet" -> minor >= 6
            else -> false // haiku 4.x has no effort parameter
        }
    }

    /** Gemini `thinkingConfig.thinkingLevel` value, or null to omit. */
    fun geminiThinkingLevel(effort: LlmEffort, modelId: String): String? {
        if (effort == LlmEffort.DEFAULT) return null
        if (!geminiSupportsThinkingLevel(modelId)) return null
        return when (effort) {
            LlmEffort.DEFAULT -> null
            LlmEffort.LOW -> "LOW"
            LlmEffort.MEDIUM -> "MEDIUM"
            LlmEffort.HIGH -> "HIGH"
            LlmEffort.XHIGH, LlmEffort.MAX ->
                if (geminiSupportsXhigh(modelId)) "XHIGH" else "HIGH"
        }
    }

    /**
     * `thinkingLevel` is recommended for Gemini 3 or later; earlier models
     * return an error when it is set. Named Gemini 4-class models (Helium /
     * Neon / Hydrogen / Carbon) support it as well.
     */
    fun geminiSupportsThinkingLevel(modelId: String): Boolean {
        val id = modelId.lowercase()
        if (!id.contains("gemini")) return false
        if (listOf("helium", "neon", "hydrogen", "carbon").any { id.contains(it) }) return true
        val major = Regex("""gemini-(\d+)""").find(id)?.groupValues?.get(1)?.toIntOrNull()
            ?: return false
        return major >= 3
    }

    fun geminiSupportsXhigh(modelId: String): Boolean {
        val id = modelId.lowercase()
        if (listOf("helium", "neon", "hydrogen").any { id.contains(it) }) return true
        val major = Regex("""gemini-(\d+)""").find(id)?.groupValues?.get(1)?.toIntOrNull()
            ?: return false
        return major >= 4 && !id.contains("carbon")
    }

    /**
     * xAI Responses `reasoning.effort` value clamped to the model, or null
     * when the model is not a known reasoning model. [fastTaskDisable] keeps
     * the previous behaviour for the DEFAULT level (grok-4.3 none / others
     * low for fast tasks); an explicit user level always wins over it.
     */
    fun xaiEffort(
        effort: LlmEffort,
        modelId: String,
        fastTaskDisable: Boolean,
    ): String? {
        val id = modelId.lowercase()
        if (id.contains("non-reasoning")) return null
        val minor = Regex("""grok-4\.(\d+)""").find(id)?.groupValues?.get(1)?.toIntOrNull()
            ?: return null
        if (effort == LlmEffort.DEFAULT) {
            return when {
                minor == 3 -> if (fastTaskDisable) "none" else "low"
                minor >= 5 -> "low"
                else -> null
            }
        }
        val requested = when (effort) {
            LlmEffort.DEFAULT -> return null
            LlmEffort.LOW -> "low"
            LlmEffort.MEDIUM -> "medium"
            LlmEffort.HIGH -> "high"
            LlmEffort.XHIGH, LlmEffort.MAX -> "xhigh"
        }
        return when {
            minor == 3 -> if (requested == "high" || requested == "xhigh") "medium" else requested
            minor == 5 -> if (requested == "xhigh") "high" else requested
            minor >= 6 -> requested
            else -> null
        }
    }
}
