package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.LlmCallException
import com.solis.sns.data.llm.LlmEffort
import com.solis.sns.data.llm.ReasoningEffortMapper
import com.solis.sns.data.llm.LlmProviderClient
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmResponse
import com.solis.sns.data.llm.LlmUsage
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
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
 * Anthropic Claude Messages API provider (`POST {baseUrl}/messages`).
 * Uses `anthropic-version: 2026-10-21` and extracts only `type == "text"` blocks
 * (filtering out adaptive `thinking` blocks).
 */
class AnthropicProvider(
    private val httpClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : LlmProviderClient {

    override suspend fun complete(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
    ): LlmResponse = withContext(Dispatchers.IO) {
        try {
            executeOnce(provider, apiKey, model, request, includeEffort = true)
        } catch (e: EffortRejectedException) {
            // A model that rejects output_config.effort (unknown/newer model
            // shape) is retried once without it; a rejected request
            // generates nothing, so the retry is the first billable attempt.
            executeOnce(provider, apiKey, model, request, includeEffort = false)
        }
    }

    private class EffortRejectedException : Exception()

    private fun executeOnce(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
        includeEffort: Boolean,
    ): LlmResponse {
        val base = provider.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/messages")) base else "$base/messages"

        val systemText = request.messages.filter { it.role == "system" }.joinToString("\n\n") { it.text }
        val convo = request.messages.filter { it.role != "system" }

        val bodyJson = buildJsonObject {
            put("model", model.modelId)
            put("max_tokens", request.maxTokens)
            put("temperature", request.temperature.coerceIn(0.0, 1.0))
            if (includeEffort) {
                ReasoningEffortMapper.anthropicEffort(
                    request.effort ?: LlmEffort.DEFAULT,
                    model.modelId,
                )?.let { effort ->
                    put("output_config", buildJsonObject { put("effort", effort) })
                }
            }
            if (systemText.isNotBlank()) {
                if (request.cacheStablePrefix) {
                    // Anthropic caching is opt-in via cache_control. Only the
                    // stable system prefix is marked (5-minute ephemeral TTL):
                    // the write premium (1.25x) is repaid by 0.1x reads when
                    // the conversation continues within the TTL, while dynamic
                    // history/values after it are never cache-written.
                    put(
                        "system",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("type", "text")
                                    put("text", systemText)
                                    put(
                                        "cache_control",
                                        buildJsonObject { put("type", "ephemeral") },
                                    )
                                },
                            )
                        },
                    )
                } else {
                    put("system", systemText)
                }
            }
            put(
                "messages",
                buildJsonArray {
                    convo.forEach { msg ->
                        add(
                            buildJsonObject {
                                put("role", if (msg.role == "assistant") "assistant" else "user")
                                if (msg.images.isEmpty()) {
                                    put("content", msg.text)
                                } else {
                                    put(
                                        "content",
                                        buildJsonArray {
                                            msg.images.forEach { img ->
                                                add(
                                                    buildJsonObject {
                                                        put("type", "image")
                                                        put(
                                                            "source",
                                                            buildJsonObject {
                                                                put("type", "base64")
                                                                put("media_type", img.mimeType)
                                                                put("data", img.base64Data)
                                                            },
                                                        )
                                                    },
                                                )
                                            }
                                            if (msg.text.isNotEmpty()) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "text")
                                                        put("text", msg.text)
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

        val httpReq = Request.Builder()
            .url(url)
            .header("x-api-key", apiKey)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw LlmCallException.AuthOrForbidden("Anthropic 認証エラー (${resp.code}): $raw", resp.code)
            }
            if (!resp.isSuccessful) {
                if (resp.code == 400 && includeEffort &&
                    (raw.contains("output_config") || raw.contains("effort"))
                ) {
                    throw EffortRejectedException()
                }
                if (raw.contains("policy", ignoreCase = true) || raw.contains("safety", ignoreCase = true) || raw.contains("refus", ignoreCase = true)) {
                    throw LlmCallException.SafetyRefusal("Anthropic ポリシー拒否 (${resp.code}): $raw", resp.code)
                }
                throw LlmCallException.ProviderError("Anthropic HTTP ${resp.code}: $raw", resp.code)
            }

            val root = json.parseToJsonElement(raw).jsonObject
            val stopReason = root["stop_reason"]?.jsonPrimitive?.contentOrNull
            if (stopReason == "refusal") {
                throw LlmCallException.SafetyRefusal("Anthropic stop_reason=refusal", resp.code)
            }

            val contentArr = root["content"]?.jsonArray
                ?: throw LlmCallException.ProviderError("Anthropic レスポンスに content がありません")

            // Strictly filter type == "text" so adaptive thinking blocks never leak into posts or JSON
            val text = contentArr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                if (obj["type"]?.jsonPrimitive?.contentOrNull == "text") {
                    obj["text"]?.jsonPrimitive?.contentOrNull
                } else {
                    null
                }
            }.joinToString("").trim()

            val usageObj = root["usage"]?.jsonObject
            val inputTokens = usageObj?.get("input_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val outputTokens = usageObj?.get("output_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val cachedTokens = usageObj?.get("cache_read_input_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val cacheWriteTokens = usageObj?.get("cache_creation_input_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            val reasoningTokens = (usageObj?.get("output_tokens_details") as? JsonObject)
                ?.get("thinking_tokens")?.jsonPrimitive?.longOrNull ?: 0L

            return LlmResponse(
                text = text,
                modelId = root["model"]?.jsonPrimitive?.contentOrNull ?: model.modelId,
                usage = LlmUsage(
                    promptTokens = inputTokens,
                    completionTokens = outputTokens,
                    cachedPromptTokens = cachedTokens,
                    cacheWritePromptTokens = cacheWriteTokens,
                    reasoningTokens = reasoningTokens,
                ),
                finishReason = stopReason,
            )
        }
    }

    companion object {
        const val ANTHROPIC_VERSION = "2026-10-21"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
