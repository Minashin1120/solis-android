package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.LlmCallException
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
        val validation = ProviderSafetyPolicy.validateEndpointUrl(provider.providerType, provider.baseUrl)
        if (!validation.isValid) {
            throw LlmCallException.ProviderError(validation.errorMessage ?: "不正なエンドポイントURL")
        }

        val maxAttempts = if (provider.providerType == ProviderType.DEEPSEEK && request.expectJson) 2 else 1
        var lastResponse: LlmResponse? = null
        for (attempt in 1..maxAttempts) {
            val response = executeOnce(provider, apiKey, model, request)
            // DeepSeek JSON mode can occasionally return blank U+0020 whitespace; retry once cleanly
            if (response.text.isNotBlank() || attempt == maxAttempts) {
                return@withContext response
            }
            lastResponse = response
        }
        lastResponse ?: throw LlmCallException.ProviderError("空のレスポンスが返却されました")
    }

    private fun executeOnce(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
    ): LlmResponse {
        val base = provider.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

        val bodyJson = buildJsonObject {
            put("model", model.modelId)
            put("max_tokens", request.maxTokens)
            put("temperature", request.temperature)
            if (request.expectJson) {
                put("response_format", buildJsonObject { put("type", "json_object") })
            }
            // DeepSeek & Z.AI GLM support `thinking: { "type": "disabled" }` for fast short-form/JSON tasks
            if (request.fastTask && model.disableThinkingForFastTasks &&
                (provider.providerType == ProviderType.DEEPSEEK || provider.providerType == ProviderType.ZAI_GLM)
            ) {
                put("thinking", buildJsonObject { put("type", "disabled") })
            }
            put(
                "messages",
                buildJsonArray {
                    request.messages.forEach { msg ->
                        add(
                            buildJsonObject {
                                put("role", msg.role)
                                if (msg.images.isEmpty()) {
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

            return LlmResponse(
                text = content,
                modelId = root["model"]?.jsonPrimitive?.contentOrNull ?: model.modelId,
                usage = LlmUsage(promptTokens = promptTokens, completionTokens = completionTokens),
                finishReason = finishReason,
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
