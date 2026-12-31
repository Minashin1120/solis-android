package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.LlmCallException
import com.solis.sns.data.llm.LlmEffort
import com.solis.sns.data.llm.ReasoningEffortMapper
import com.solis.sns.data.llm.LlmProviderClient
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmResponse
import com.solis.sns.data.llm.LlmUsage
import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Shared OpenAI-compatible Chat Completions provider covering:
 * - OpenAI (`https://api.openai.com/v1/chat/completions`)
 * - DeepSeek (`https://api.deepseek.com/chat/completions`) with thinking disable + blank JSON retry
 * - Z.AI GLM (`https://api.z.ai/api/paas/v4/chat/completions`) with `/coding/` URL block + thinking disable
 * - OpenRouter (`https://openrouter.ai/api/v1/chat/completions`) with HTTP-Referer / X-Title headers
 * - Custom OpenAI-compatible endpoints (HTTPS enforced except loopback)
 */
class OpenAiCompatibleProvider(
    private val httpClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : LlmProviderClient {

    override suspend fun complete(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
    ): LlmResponse = withContext(Dispatchers.IO) {
        var result: LlmResponse? = null
        val validation = ProviderSafetyPolicy.validateEndpointUrl(provider.providerType, provider.baseUrl)
        if (!validation.isValid) {
            throw LlmCallException.ProviderError(validation.errorMessage ?: "不正なエンドポイントURL")
        }

        var variant = OpenAiRequestCompat.initialVariant(
            providerType = provider.providerType,
            modelId = model.modelId,
            expectJson = request.expectJson,
            cacheStablePrefix = request.cacheStablePrefix,
        )
        val maxBlankRetries = if (provider.providerType == ProviderType.DEEPSEEK && request.expectJson) 1 else 0
        var blankRetries = 0
        var compatRetries = 0
        while (true) {
            try {
                val response = executeOnce(provider, apiKey, model, request, variant)
                // DeepSeek JSON mode can occasionally return blank U+0020 whitespace; retry once cleanly
                if (response.text.isBlank() && blankRetries < maxBlankRetries) {
                    blankRetries++
                    continue
                }
                result = response
                break
            } catch (e: UnsupportedParameterException) {
                // HTTP 400 naming an unsupported parameter: adjust the request
                // shape (token parameter, temperature, ...) and retry instead
                // of failing. A rejected request generates nothing, so the
                // retry is the first billable attempt.
                val adjusted = OpenAiRequestCompat.adjustmentForError(e.errorBody, variant)
                if (adjusted == null || compatRetries >= MAX_COMPAT_RETRIES) {
                    throw LlmCallException.ProviderError(
                        "${provider.displayName} HTTP 400: ${e.errorBody}",
                        400,
                    )
                }
                variant = adjusted
                compatRetries++
            }
        }
        result ?: throw LlmCallException.ProviderError("応答を取得できませんでした")
    }

    private class UnsupportedParameterException(val errorBody: String) : Exception()

    private fun executeOnce(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
        variant: OpenAiRequestCompat.Variant,
    ): LlmResponse {
        val base = provider.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

        val bodyJson = buildJsonObject {
            put("model", model.modelId)
            // OpenAI reasoning models reject max_tokens; see OpenAiRequestCompat.
            put(variant.tokenParam, request.maxTokens)
            if (variant.includeTemperature) {
                put("temperature", request.temperature)
            }
            if (variant.includeResponseFormat) {
                put("response_format", buildJsonObject { put("type", "json_object") })
            }
            // Reasoning effort: an explicit user level (global / per-purpose
            // setting, resolved by the router) is translated per provider by
            // ReasoningEffortMapper and omitted/clamped on unsupported models.
            // DEFAULT keeps the previous fast-task behaviour (low effort or
            // thinking disabled for short SNS tasks).
            val effort = request.effort ?: LlmEffort.DEFAULT
            val explicitEffort = effort != LlmEffort.DEFAULT
            val fastDisableThinking = request.fastTask && model.disableThinkingForFastTasks
            if (variant.includeReasoningEffort) {
                when (provider.providerType) {
                    ProviderType.DEEPSEEK -> {
                        if (explicitEffort) {
                            put("thinking", buildJsonObject { put("type", "enabled") })
                            ReasoningEffortMapper.deepSeekEffort(effort)?.let {
                                put("reasoning_effort", it)
                            }
                        } else if (fastDisableThinking) {
                            put("thinking", buildJsonObject { put("type", "disabled") })
                        }
                    }
                    ProviderType.ZAI_GLM -> {
                        if (explicitEffort) {
                            put("thinking", buildJsonObject { put("type", "enabled") })
                            ReasoningEffortMapper.zaiEffort(effort, model.modelId)?.let {
                                put("reasoning_effort", it)
                            }
                        } else if (fastDisableThinking &&
                            !ReasoningEffortMapper.zaiForcedThinking(model.modelId)
                        ) {
                            // GLM-5.3+ forced thinking rejects type=disabled.
                            put("thinking", buildJsonObject { put("type", "disabled") })
                        }
                    }
                    ProviderType.OPENROUTER -> {
                        // Unified reasoning object; dynamic router models
                        // (openrouter/auto, openrouter/free) omit it upstream.
                        if (explicitEffort && !model.modelId.lowercase().startsWith("openrouter/")) {
                            ReasoningEffortMapper.openRouterEffort(effort)?.let {
                                put("reasoning", buildJsonObject { put("effort", it) })
                            }
                        }
                    }
                    else -> {
                        // OpenAI and custom compatible endpoints.
                        if (OpenAiRequestCompat.isReasoningModel(model.modelId)) {
                            val value = if (explicitEffort) {
                                ReasoningEffortMapper.openAiChatEffort(effort)
                            } else if (fastDisableThinking) {
                                "low"
                            } else {
                                null
                            }
                            value?.let { put("reasoning_effort", it) }
                        }
                    }
                }
            }
            if (variant.includePromptCacheBreakpoint) {
                put(
                    "prompt_cache_options",
                    buildJsonObject { put("mode", "explicit") },
                )
            }
            put(
                "messages",
                buildJsonArray {
                    request.messages.forEachIndexed { index, msg ->
                        add(
                            buildJsonObject {
                                put("role", msg.role)
                                val isStableSystemPrefix = index == 0 && msg.role == "system" &&
                                    request.cacheStablePrefix && msg.images.isEmpty()
                                if (isStableSystemPrefix && variant.includePromptCacheBreakpoint) {
                                    // OpenAI GPT-5.6+: explicit breakpoint at the
                                    // end of the stable prefix.
                                    put(
                                        "content",
                                        buildJsonArray {
                                            add(
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", msg.text)
                                                    put(
                                                        "prompt_cache_breakpoint",
                                                        buildJsonObject { put("mode", "explicit") },
                                                    )
                                                },
                                            )
                                        },
                                    )
                                } else if (isStableSystemPrefix &&
                                    provider.providerType == ProviderType.OPENROUTER &&
                                    OpenAiRequestCompat.isClaudeModel(model.modelId)
                                ) {
                                    // Claude via OpenRouter caches only with
                                    // explicit cache_control breakpoints.
                                    put(
                                        "content",
                                        buildJsonArray {
                                            add(
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", msg.text)
                                                    put(
                                                        "cache_control",
                                                        buildJsonObject { put("type", "ephemeral") },
                                                    )
                                                },
                                            )
                                        },
                                    )
                                } else if (msg.images.isEmpty()) {
                                    put("content", msg.text)
                                } else {
                                    put(
                                        "content",
                                        buildJsonArray {
                                            if (msg.text.isNotEmpty()) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "text")
                                                        put("text", msg.text)
                                                    },
                                                )
                                            }
                                            msg.images.forEach { img ->
                                                add(
                                                    buildJsonObject {
                                                        put("type", "image_url")
                                                        put(
                                                            "image_url",
                                                            buildJsonObject {
                                                                put("url", "data:${img.mimeType};base64,${img.base64Data}")
                                                            },
                                                        )
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            },
                        )
                    }
                },
            )
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")

        if (provider.providerType == ProviderType.OPENROUTER) {
            reqBuilder.header("HTTP-Referer", "https://github.com/solis-android")
            reqBuilder.header("X-Title", "Solis")
        }

        val httpReq = reqBuilder.post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE)).build()

        httpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw LlmCallException.AuthOrForbidden("${provider.displayName} 認証エラー (${resp.code}): $raw", resp.code)
            }
            if (!resp.isSuccessful) {
                val lower = raw.lowercase()
                if (lower.contains("content_policy") || lower.contains("safety") || lower.contains("moderation") || lower.contains("inappropriate")) {
                    throw LlmCallException.SafetyRefusal("${provider.displayName} 安全/ポリシー拒否 (${resp.code}): $raw", resp.code)
                }
                if (resp.code == 400 &&
                    OpenAiRequestCompat.adjustmentForError(raw, variant) != null
                ) {
                    throw UnsupportedParameterException(raw)
                }
                throw LlmCallException.ProviderError("${provider.displayName} HTTP ${resp.code}: $raw", resp.code)
            }

            val root = json.parseToJsonElement(raw).jsonObject
            val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw LlmCallException.ProviderError("${provider.displayName} レスポンスに choices がありません")
            val finishReason = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
            val message = choice["message"]?.jsonObject
            val refusal = message?.get("refusal")?.jsonPrimitive?.contentOrNull

            if (finishReason == "content_filter" || !refusal.isNullOrBlank()) {
                throw LlmCallException.SafetyRefusal(
                    "${provider.displayName} content_filter/refusal: ${refusal ?: finishReason}",
                    resp.code,
                )
            }

            val content = message?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val usageObj = root["usage"] as? JsonObject
            val promptTokens = usageObj?.get("prompt_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val completionTokens = usageObj?.get("completion_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            // OpenAI/OpenRouter report cache reads under prompt_tokens_details;
            // DeepSeek reports prompt_cache_hit_tokens.
            val cachedTokens = (usageObj?.get("prompt_tokens_details") as? JsonObject)
                ?.get("cached_tokens")?.jsonPrimitive?.longOrNull
                ?: usageObj?.get("prompt_cache_hit_tokens")?.jsonPrimitive?.longOrNull
                ?: 0L

            val reasoningTokens = (usageObj?.get("completion_tokens_details") as? JsonObject)
                ?.get("reasoning_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            // OpenRouter reports the exact charged cost in usage.cost (USD).
            val exactCostUsd = usageObj?.get("cost")?.jsonPrimitive
                ?.let { runCatching { it.contentOrNull?.toDouble() }.getOrNull() }

            return LlmResponse(
                text = content,
                modelId = root["model"]?.jsonPrimitive?.contentOrNull ?: model.modelId,
                usage = LlmUsage(
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    exactCostUsd = exactCostUsd,
                    cachedPromptTokens = cachedTokens,
                    reasoningTokens = reasoningTokens,
                ),
                finishReason = finishReason,
            )
        }
    }

    companion object {
        private const val MAX_COMPAT_RETRIES = 3
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
