package com.solis.sns.data.llm

import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity

data class LlmImageInput(
    val mimeType: String,
    val base64Data: String,
)

data class LlmMessage(
    val role: String, // system, user, assistant
    val text: String,
    val images: List<LlmImageInput> = emptyList(),
)

data class LlmRequest(
    val messages: List<LlmMessage>,
    val maxTokens: Int = 512,
    val temperature: Double = 0.7,
    val expectJson: Boolean = false,
    val fastTask: Boolean = false,
    /**
     * The leading system message is a large, stable prefix reused across
     * calls (settings assistant). Providers with explicit cache breakpoints
     * (OpenAI GPT-5.6+, Anthropic, Claude via OpenRouter) mark the end of
     * that prefix so only it is cache-written; implicit-cache providers
     * (DeepSeek, Gemini, most OpenRouter upstreams) need no marker and just
     * benefit from the stable-first message order. Never set this for
     * one-off or per-persona prompts: a cache write that is never read back
     * costs more than no cache.
     */
    val cacheStablePrefix: Boolean = false,
    /**
     * Explicit reasoning-effort override for this call. Null means the router
     * resolves the user's global / per-purpose effort setting; a resolved
     * [LlmEffort.DEFAULT] sends no effort parameter (provider default, with
     * the fast-task thinking reduction still applied). Providers translate
     * the level via [ReasoningEffortMapper] and omit it on models that do
     * not support it.
     */
    val effort: LlmEffort? = null,
    /** Adult-topic generation: never route to OpenAI/Anthropic families. */
    val excludeRouteBlockedFamilies: Boolean = false,
)

data class LlmUsage(
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val exactCostUsd: Double? = null,
    /** Prompt tokens served from the provider's prompt cache, when reported. */
    val cachedPromptTokens: Long = 0L,
    /** Prompt tokens written to the provider's prompt cache, when reported. */
    val cacheWritePromptTokens: Long = 0L,
    /** Reasoning/thinking tokens, when the provider reports them separately. */
    val reasoningTokens: Long = 0L,
) {
    val totalTokens: Long get() = promptTokens + completionTokens
}

data class LlmResponse(
    val text: String,
    val modelId: String,
    val usage: LlmUsage,
    val finishReason: String? = null,
)

data class ImageGenRequest(
    val prompt: String,
    val adultTopic: Boolean = false,
    val aspectRatio: String = "1:1",
    val resolution: String = "1k",
    val quality: String = "low",
)

data class ImageGenResponse(
    val imageBytes: ByteArray,
    val mimeType: String,
    val modelId: String,
    val usage: LlmUsage,
)

/**
 * Purpose tags recorded on [com.solis.sns.data.local.entity.ApiUsageLogEntity.purpose]
 * so usage can be attributed (SNS generation vs. settings assistant) and counted
 * independently when the settings assistant uses a dedicated budget.
 */
object ApiPurpose {
    const val SETTINGS_CHAT = "SETTINGS_CHAT"
    const val FEED_PROMPT_TUNING = "FEED_PROMPT_TUNING"
    const val REPORT_REVIEW = "REPORT_REVIEW"
}

sealed class LlmCallException(
    message: String,
    val httpStatus: Int? = null,
    val isAuthFailure: Boolean = false,
    val isSafetyOrPolicyRefusal: Boolean = false,
) : Exception(message) {
    class AuthOrForbidden(message: String, status: Int) :
        LlmCallException(message, httpStatus = status, isAuthFailure = true)

    class SafetyRefusal(message: String, status: Int? = null) :
        LlmCallException(message, httpStatus = status, isSafetyOrPolicyRefusal = true)

    class ProviderError(message: String, status: Int? = null) :
        LlmCallException(message, httpStatus = status)

    class BudgetExceeded(
        message: String,
        val isProviderScoped: Boolean = false,
    ) : LlmCallException(message)

    class NoAvailableModel(message: String) :
        LlmCallException(message)
}

interface LlmProviderClient {
    suspend fun complete(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
    ): LlmResponse
}

interface ImageGenProviderClient {
    suspend fun generateImage(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: ImageGenRequest,
    ): ImageGenResponse
}
