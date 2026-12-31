package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.ImageGenProviderClient
import com.solis.sns.data.llm.ImageGenRequest
import com.solis.sns.data.llm.ImageGenResponse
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
import java.util.Base64

/**
 * SpaceX Super Intelligence (SpaceXSI / xAI / Grok) official API client:
 * - Text & Vision: `POST {baseUrl}/responses` (recommended over deprecated Chat Completions)
 *   with `store: false`, per-model `reasoning.effort` optimization, `text.format` for JSON,
 *   and exact `usage.cost_in_usd_ticks` (1 USD = 10,000,000,000 ticks) accounting.
 * - Image Generation (Grok Imagine): `POST {baseUrl}/images/generations` with `response_format: b64_json`.
 */
class XaiGrokProvider(
    private val httpClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : LlmProviderClient, ImageGenProviderClient {

    override suspend fun complete(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
    ): LlmResponse = withContext(Dispatchers.IO) {
        val base = provider.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/responses")) base else "$base/responses"

        val bodyJson = buildJsonObject {
            put("model", model.modelId)
            put("store", false) // Disable 30-day server-side response storage
            put("max_output_tokens", request.maxTokens)
            put("temperature", request.temperature.coerceIn(0.0, 1.0))

            // Reasoning effort per SpaceXSI official spec, clamped per model
            // by ReasoningEffortMapper (only grok-4.3 accepts "none"; high
            // needs grok-4.5+, xhigh grok-4.6+; non-reasoning models omit it).
            ReasoningEffortMapper.xaiEffort(
                effort = request.effort ?: LlmEffort.DEFAULT,
                modelId = model.modelId,
                fastTaskDisable = request.fastTask && model.disableThinkingForFastTasks,
            )?.let { effort ->
                put("reasoning", buildJsonObject { put("effort", effort) })
            }

            if (request.expectJson) {
                put(
                    "text",
                    buildJsonObject {
                        put("format", buildJsonObject { put("type", "json_object") })
                    },
                )
            }

            put(
                "input",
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
                                            msg.images.forEach { img ->
                                                add(
                                                    buildJsonObject {
                                                        put("type", "input_image")
                                                        put("image_url", "data:${img.mimeType};base64,${img.base64Data}")
                                                        put("detail", "auto")
                                                    },
                                                )
                                            }
                                            if (msg.text.isNotEmpty()) {
                                                add(
                                                    buildJsonObject {
                                                        put("type", "input_text")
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
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            handleCommonErrors(resp.code, raw)

            val root = json.parseToJsonElement(raw).jsonObject
            val errorObj = root["error"] as? JsonObject
            if (errorObj != null) {
                val errMsg = errorObj["message"]?.jsonPrimitive?.contentOrNull ?: raw
                if (isSafetyErrorText(errMsg)) {
                    throw LlmCallException.SafetyRefusal("SpaceXSI 安全拒否: $errMsg", resp.code)
                }
                throw LlmCallException.ProviderError("SpaceXSI エラー: $errMsg", resp.code)
            }

            // Extract output_text from output[] items of type "message"
            val outputArr = root["output"]?.jsonArray
            val extractedTexts = mutableListOf<String>()
            var sawRefusal = false
            outputArr?.forEach { itemEl ->
                val item = itemEl as? JsonObject ?: return@forEach
                if (item["type"]?.jsonPrimitive?.contentOrNull == "message") {
                    item["content"]?.jsonArray?.forEach { contentEl ->
                        val c = contentEl as? JsonObject ?: return@forEach
                        when (c["type"]?.jsonPrimitive?.contentOrNull) {
                            "output_text" -> c["text"]?.jsonPrimitive?.contentOrNull?.let(extractedTexts::add)
                            "refusal" -> sawRefusal = true
                        }
                    }
                }
            }
            if (sawRefusal) {
                throw LlmCallException.SafetyRefusal("SpaceXSI refusal block returned", resp.code)
            }

            val usage = parseGrokUsage(root["usage"] as? JsonObject)
            LlmResponse(
                text = extractedTexts.joinToString("").trim(),
                modelId = root["model"]?.jsonPrimitive?.contentOrNull ?: model.modelId,
                usage = usage,
                finishReason = root["status"]?.jsonPrimitive?.contentOrNull,
            )
        }
    }

    override suspend fun generateImage(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: ImageGenRequest,
    ): ImageGenResponse = withContext(Dispatchers.IO) {
        val base = provider.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/images/generations")) base else "$base/images/generations"

        val bodyJson = buildJsonObject {
            put("model", model.modelId)
            put("prompt", request.prompt)
            put("n", 1)
            put("aspect_ratio", request.aspectRatio)
            put("resolution", request.resolution)
            put("response_format", "b64_json")
            if (model.modelId.contains("2.0")) {
                put("quality", request.quality)
            }
        }

        val httpReq = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            handleCommonErrors(resp.code, raw)

            val root = json.parseToJsonElement(raw).jsonObject
            val first = root["data"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw LlmCallException.ProviderError("Grok Imagine レスポンスに data がありません")

            val b64 = first["b64_json"]?.jsonPrimitive?.contentOrNull
                ?: throw LlmCallException.ProviderError("Grok Imagine レスポンスに b64_json がありません")
            val mimeType = first["mime_type"]?.jsonPrimitive?.contentOrNull ?: "image/jpeg"
            val imageBytes = Base64.getDecoder().decode(b64)
            val usage = parseGrokUsage(root["usage"] as? JsonObject)

            ImageGenResponse(
                imageBytes = imageBytes,
                mimeType = mimeType,
                modelId = model.modelId,
                usage = usage,
            )
        }
    }

    private fun handleCommonErrors(code: Int, raw: String) {
        if (code == 401 || code == 403) {
            throw LlmCallException.AuthOrForbidden("SpaceXSI 認証エラー ($code): $raw", code)
        }
        if (code !in 200..299) {
            if (isSafetyErrorText(raw)) {
                throw LlmCallException.SafetyRefusal("SpaceXSI ガイドライン違反/安全拒否 ($code): $raw", code)
            }
            throw LlmCallException.ProviderError("SpaceXSI HTTP $code: $raw", code)
        }
    }

    private fun isSafetyErrorText(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("safety") ||
            lower.contains("moderation") ||
            lower.contains("usage guideline") ||
            lower.contains("content policy") ||
            lower.contains("violat")
    }

    private fun parseGrokUsage(usageObj: JsonObject?): LlmUsage {
        if (usageObj == null) return LlmUsage()
        val inputTokens = usageObj["input_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
        val outputTokens = usageObj["output_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
        val ticks = usageObj["cost_in_usd_ticks"]?.jsonPrimitive?.longOrNull
        val exactCostUsd = ticks?.let { it.toDouble() / TICKS_PER_USD }
        val cachedTokens = (usageObj["input_tokens_details"] as? JsonObject)
            ?.get("cached_tokens")?.jsonPrimitive?.longOrNull ?: 0L
        val reasoningTokens = (usageObj["output_tokens_details"] as? JsonObject)
            ?.get("reasoning_tokens")?.jsonPrimitive?.longOrNull ?: 0L
        return LlmUsage(
            promptTokens = inputTokens,
            completionTokens = outputTokens,
            exactCostUsd = exactCostUsd,
            cachedPromptTokens = cachedTokens,
            reasoningTokens = reasoningTokens,
        )
    }

    companion object {
        // SpaceXSI official spec: 1 USD cent = 100,000,000 ticks -> 1 USD = 10,000,000,000 ticks
        const val TICKS_PER_USD = 10_000_000_000.0
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
