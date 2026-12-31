package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.ProviderType

/**
 * Request-shape compatibility for OpenAI-compatible Chat Completions endpoints,
 * based on each provider's official API documentation:
 *
 * - OpenAI: `max_tokens` is deprecated and o-series / reasoning models reject
 *   it with HTTP 400 ("Unsupported parameter: 'max_tokens' ... Use
 *   'max_completion_tokens' instead"); `max_completion_tokens` is the current
 *   parameter and its limit includes reasoning tokens. Sampling fields
 *   (`temperature`/`top_p`) can also be rejected by reasoning models, so they
 *   are omitted for those models instead of sending a value that 400s.
 *   `prompt_cache_options` + explicit `prompt_cache_breakpoint` content
 *   blocks are supported on GPT-5.6 and later.
 * - DeepSeek / Z.AI GLM: official parameter is `max_tokens`; `temperature`
 *   is accepted (DeepSeek: no effect in thinking mode). Z.AI
 *   `response_format` is only supported on GLM-5.3/5.4-series models.
 * - Reasoning effort parameters are provider-specific (see
 *   [com.solis.sns.data.llm.ReasoningEffortMapper]); a 400 naming
 *   `reasoning_effort` / `reasoning` / `thinking` drops all effort
 *   parameters and retries, so an unsupported model never hard-fails.
 * - OpenRouter: both `max_tokens` and `max_completion_tokens` are documented
 *   with the same semantics; parameters are forwarded to the upstream
 *   provider, so OpenAI reasoning models behind OpenRouter get the same
 *   temperature omission.
 * - Custom endpoints: unknown, so start with the widely supported
 *   `max_tokens` shape and rely on the HTTP 400 adjustment below.
 *
 * Any remaining mismatch (unknown model, upstream change) is handled by
 * [adjustmentForError]: a 400 naming an unsupported parameter is retried once
 * per adjustment with that parameter swapped/dropped, instead of failing the
 * call (and tripping the circuit breaker) outright.
 */
object OpenAiRequestCompat {

    /** Mutable request-shape variant threaded through 400-adjustment retries. */
    data class Variant(
        val tokenParam: String,
        val includeTemperature: Boolean,
        val includeResponseFormat: Boolean,
        val includeReasoningEffort: Boolean,
        val includePromptCacheBreakpoint: Boolean,
    )

    fun initialVariant(
        providerType: String,
        modelId: String,
        expectJson: Boolean,
        cacheStablePrefix: Boolean,
    ): Variant = Variant(
        tokenParam = if (providerType == ProviderType.OPENAI) {
            "max_completion_tokens"
        } else {
            "max_tokens"
        },
        includeTemperature = !isReasoningModel(modelId),
        includeResponseFormat = expectJson,
        includeReasoningEffort = true,
        includePromptCacheBreakpoint = cacheStablePrefix &&
            providerType == ProviderType.OPENAI &&
            supportsExplicitPromptCache(modelId),
    )

    /**
     * OpenAI reasoning models (o-series, GPT-5 and later) reject
     * `max_tokens` and can reject sampling parameters. Matches bare ids
     * (`gpt-6-luna`, `o3-mini`) and OpenRouter-style prefixed ids
     * (`openai/gpt-6-luna`).
     */
    fun isReasoningModel(modelId: String): Boolean {
        val id = modelId.lowercase().substringAfterLast('/')
        if (Regex("^o[134](-|$)").containsMatchIn(id)) return true
        val gptMajor = Regex("^gpt-(\\d+)").find(id)?.groupValues?.get(1)?.toIntOrNull()
        return gptMajor != null && gptMajor >= 5
    }

    /**
     * `prompt_cache_options` explicit breakpoints are documented for
     * GPT-5.6 and later. Earlier models only support implicit caching, and
     * sending the option to them risks a 400, so gate on the parsed version.
     */
    fun supportsExplicitPromptCache(modelId: String): Boolean {
        val id = modelId.lowercase().substringAfterLast('/')
        val match = Regex("^gpt-(\\d+)(?:\\.(\\d+))?").find(id) ?: return false
        val major = match.groupValues[1].toIntOrNull() ?: return false
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        return major > 5 || (major == 5 && minor >= 6)
    }

    /**
     * Anthropic models behind OpenRouter need explicit `cache_control`
     * breakpoints (most other OpenRouter providers cache implicitly).
     */
    fun isClaudeModel(modelId: String): Boolean =
        modelId.lowercase().contains("claude")

    /**
     * Next variant to retry with after an HTTP 400 body naming an unsupported
     * parameter, or null when no known adjustment applies.
     */
    fun adjustmentForError(errorBody: String, current: Variant): Variant? {
        val body = errorBody.lowercase()
        val unsupported = body.contains("unsupported") ||
            body.contains("not supported") ||
            body.contains("unknown parameter") ||
            body.contains("unrecognized")
        if (!unsupported) return null
        return when {
            body.contains("max_tokens") && current.tokenParam == "max_tokens" ->
                current.copy(tokenParam = "max_completion_tokens")
            body.contains("max_completion_tokens") &&
                current.tokenParam == "max_completion_tokens" ->
                current.copy(tokenParam = "max_tokens")
            body.contains("temperature") && current.includeTemperature ->
                current.copy(includeTemperature = false)
            body.contains("response_format") && current.includeResponseFormat ->
                current.copy(includeResponseFormat = false)
            (body.contains("reasoning_effort") || body.contains("\"reasoning\"") ||
                body.contains("reasoning.effort") || body.contains("thinking")) &&
                current.includeReasoningEffort ->
                current.copy(includeReasoningEffort = false)
            (body.contains("prompt_cache") || body.contains("cache_control")) &&
                current.includePromptCacheBreakpoint ->
                current.copy(includePromptCacheBreakpoint = false)
            else -> null
        }
    }
}
