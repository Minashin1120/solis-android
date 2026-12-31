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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
 * Google Gemini REST provider (`POST {baseUrl}/models/{model}:generateContent`).
 * Preserves BLOCK_MEDIUM_AND_ABOVE safety thresholds (never relaxes to BLOCK_NONE)
 * and throws LlmCallException.SafetyRefusal on SAFETY blocks for 1-strike circuit breaking.
 */
class GeminiProvider(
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
            // thinkingConfig errors on models without thinking support;
            // retry once without it instead of failing the call.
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
        val url = "$base/models/${model.modelId}:generateContent"

        val systemTexts = request.messages.filter { it.role == "system" }.map { it.text }
        val convoMessages = request.messages.filter { it.role != "system" }

        val bodyJson = buildJsonObject {
            if (systemTexts.isNotEmpty()) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put(
                            "parts",
                            buildJsonArray {
                                add(buildJsonObject { put("text", systemTexts.joinToString("\n\n")) })
                            },
                        )
                    },
                )
            }
            put(
                "contents",
                buildJsonArray {
                    convoMessages.forEach { msg ->
                        add(
                            buildJsonObject {
                                put("role", if (msg.role == "assistant") "model" else "user")
                                put(
                                    "parts",
                                    buildJsonArray {
                                        if (msg.text.isNotEmpty()) {
                                            add(buildJsonObject { put("text", msg.text) })
                                        }
                                        msg.images.forEach { img ->
                                            add(
                                                buildJsonObject {
                                                    put(
                                                        "inline_data",
                                                        buildJsonObject {
                                                            put("mime_type", img.mimeType)
                                                            put("data", img.base64Data)
                                                        },
                                                    )
                                                },
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", request.temperature)
                    put("maxOutputTokens", request.maxTokens)
                    if (request.expectJson) {
                        put("responseMimeType", "application/json")
                    }
                    if (includeEffort) {
                        ReasoningEffortMapper.geminiThinkingLevel(
                            request.effort ?: LlmEffort.DEFAULT,
                            model.modelId,
                        )?.let { level ->
                            put(
                                "thinkingConfig",
                                buildJsonObject { put("thinkingLevel", level) },
                            )
                        }
                    }
                },
            )
            // Keep default or stricter safety settings; never lower to BLOCK_NONE
            put(
                "safetySettings",
                buildJsonArray {
                    listOf(
                        "HARM_CATEGORY_HARASSMENT",
                        "HARM_CATEGORY_HATE_SPEECH",
                        "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                        "HARM_CATEGORY_DANGEROUS_CONTENT",
                    ).forEach { category ->
                        add(
                            buildJsonObject {
                                put("category", category)
                                put("threshold", "BLOCK_MEDIUM_AND_ABOVE")
                            },
                        )
                    }
                },
            )
        }

        val httpReq = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                throw LlmCallException.AuthOrForbidden("Gemini 認証エラー (${resp.code}): $raw", resp.code)
            }
            if (!resp.isSuccessful) {
                if (resp.code == 400 && includeEffort &&
                    (raw.contains("thinkingConfig") || raw.contains("thinking_level") ||
                        raw.contains("thinkingLevel") || raw.contains("Thinking level"))
                ) {
                    throw EffortRejectedException()
                }
                if (raw.contains("SAFETY", ignoreCase = true) || raw.contains("PROHIBITED", ignoreCase = true)) {
                    throw LlmCallException.SafetyRefusal("Gemini 安全拒否 (${resp.code}): $raw", resp.code)
                }
                throw LlmCallException.ProviderError("Gemini HTTP ${resp.code}: $raw", resp.code)
            }

            val root = json.parseToJsonElement(raw).jsonObject
            val blockReason = root["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.contentOrNull
            if (!blockReason.isNullOrBlank()) {
                throw LlmCallException.SafetyRefusal("Gemini promptFeedback blockReason=$blockReason", resp.code)
            }

            val candidate = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw LlmCallException.ProviderError("Gemini レスポンスに candidates がありません")

            val finishReason = candidate["finishReason"]?.jsonPrimitive?.contentOrNull
            if (finishReason in setOf("SAFETY", "PROHIBITED_CONTENT", "SPII", "BLOCKLIST")) {
                throw LlmCallException.SafetyRefusal("Gemini finishReason=$finishReason", resp.code)
            }

            val parts = candidate["content"]?.jsonObject?.get("parts") as? JsonArray
            val text = parts?.mapNotNull { el ->
                (el as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
            }?.joinToString("")?.trim().orEmpty()

            val usageObj = root["usageMetadata"]?.jsonObject
            val promptTokens = usageObj?.get("promptTokenCount")?.jsonPrimitive?.longOrNull ?: 0L
            val completionTokens = usageObj?.get("candidatesTokenCount")?.jsonPrimitive?.longOrNull ?: 0L
            // Implicit context caching is automatic; just record cache reads.
            val cachedTokens = usageObj?.get("cachedContentTokenCount")?.jsonPrimitive?.longOrNull ?: 0L
            val reasoningTokens = usageObj?.get("thoughtsTokenCount")?.jsonPrimitive?.longOrNull ?: 0L

            return LlmResponse(
                text = text,
                modelId = model.modelId,
                usage = LlmUsage(
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    cachedPromptTokens = cachedTokens,
                    reasoningTokens = reasoningTokens,
                ),
                finishReason = finishReason,
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
