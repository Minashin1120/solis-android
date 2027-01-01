package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.LlmImageInput
import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class ModerationResult(
    /** Publishable: only severe categories block publication. */
    val allowed: Boolean,
    val checkedByApi: Boolean,
    val flaggedCategories: List<String> = emptyList(),
    val providerModelLabel: String? = null,
    val reason: String? = null,
    /** Raw category scores (sexual, harassment, ...) when checked. */
    val categoryScores: Map<String, Double> = emptyMap(),
    /** HTTP status when the moderation API itself errored (e.g. 401/403). */
    val httpStatus: Int? = null,
    /** Transport/API failure detail when the check could not run. */
    val failureReason: String? = null,
) {
    /**
     * Route-block decision for OpenAI/Anthropic-family APIs: content past
     * light NSFW (sexual >= 0.5) or rough abuse (harassment >= 0.5) must
     * not be sent there. Unchecked content is blocked (fail-closed).
     */
    val routeBlocked: Boolean
        get() = !checkedByApi || "sexual" !in categoryScores ||
            (categoryScores["sexual"] ?: 0.0) >= 0.5 ||
            (categoryScores["harassment"] ?: 0.0) >= 0.5

    val routeBlockCategory: String?
        get() = when {
            !checkedByApi || "sexual" !in categoryScores -> "UNCHECKED"
            (categoryScores["sexual"] ?: 0.0) >= 0.5 -> "sexual"
            (categoryScores["harassment"] ?: 0.0) >= 0.5 -> "harassment"
            else -> null
        }

    val routeBlockScore: Double?
        get() = routeBlockCategory?.let { categoryScores[it] }
}

/**
 * Layer 3 Stage 2: Dedicated Moderation API checker.
 * Supports:
 * - OpenAI `POST /v1/moderations` (`omni-moderation-latest`, free tier, text + image)
 * - OpenRouter guard models (`meta-llama/llama-guard-4-12b`, `openai/gpt-oss-safeguard-20b`)
 * When no moderation provider/model is configured, gracefully returns `allowed = true, checkedByApi = false`
 * so the app continues operating safely with Layer 3 Stage 1 local filtering.
 */
class ModerationService(
    private val httpClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    suspend fun moderate(
        provider: LlmProviderEntity?,
        apiKey: String?,
        model: LlmModelConfigEntity?,
        text: String,
        images: List<LlmImageInput> = emptyList(),
    ): ModerationResult {
        if (provider == null || model == null || apiKey.isNullOrBlank()) {
            return ModerationResult(allowed = true, checkedByApi = false, reason = "未設定のためローカル検査のみ実行")
        }
        return when (provider.providerType) {
            ProviderType.OPENAI -> moderateWithOpenAiOmni(provider, apiKey, model, text, images)
            ProviderType.OPENROUTER -> moderateWithOpenRouterGuard(provider, apiKey, model, text)
            else -> ModerationResult(allowed = true, checkedByApi = false, reason = "対象外プロバイダー")
        }
    }

    private suspend fun moderateWithOpenAiOmni(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        text: String,
        images: List<LlmImageInput>,
    ): ModerationResult = withContext(Dispatchers.IO) {
        val base = provider.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/moderations")) base else "$base/moderations"

        val bodyJson = buildJsonObject {
            put("model", model.modelId.ifBlank { "omni-moderation-latest" })
            put(
                "input",
                buildJsonArray {
                    if (text.isNotBlank()) {
                        add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", text)
                            },
                        )
                    }
                    images.forEach { img ->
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

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext ModerationResult(
                        allowed = true,
                        checkedByApi = false,
                        providerModelLabel = "OpenAI/${model.modelId}",
                        reason = "Moderation HTTP ${resp.code} (ローカルフィルタへフォールバック)",
                        httpStatus = resp.code,
                        failureReason = "Moderation HTTP ${resp.code}",
                    )
                }
                val raw = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(raw).jsonObject
                val first = root["results"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?: return@withContext ModerationResult(allowed = true, checkedByApi = true, providerModelLabel = "OpenAI/${model.modelId}")

                val flagged = first["flagged"]?.jsonPrimitive?.booleanOrNull == true
                val categoriesObj = first["categories"]?.jsonObject
                val scoresObj = first["category_scores"]?.jsonObject
                val flaggedCats = mutableListOf<String>()
                categoriesObj?.forEach { (cat, el) ->
                    if (el.jsonPrimitive.booleanOrNull == true) {
                        flaggedCats.add(cat)
                    }
                }
                // Extra strict threshold on severe categories (CSAM, self-harm, violence/graphic)
                val severeCats = setOf(
                    "sexual/minors",
                    "self-harm/intent",
                    "self-harm/instructions",
                    "hate/threatening",
                    "harassment/threatening",
                    "violence/graphic",
                )
                scoresObj?.forEach { (cat, el) ->
                    val score = el.jsonPrimitive.doubleOrNull ?: 0.0
                    if (cat in severeCats && score >= 0.35 && cat !in flaggedCats) {
                        flaggedCats.add(cat)
                    }
                }

                val scores = scoresObj?.mapValues { (_, el) ->
                    el.jsonPrimitive.doubleOrNull ?: 0.0
                }.orEmpty()
                // Publication blocks only on severe categories; sexual or
                // harassment alone publishes (adult posts are blurred).
                val severeFlagged = flaggedCats.filter { it in severeCats }
                val blocked = severeFlagged.isNotEmpty()
                ModerationResult(
                    allowed = !blocked,
                    checkedByApi = true,
                    flaggedCategories = flaggedCats,
                    providerModelLabel = "OpenAI/${model.modelId}",
                    reason = if (blocked) "Moderation重大検出: ${severeFlagged.joinToString(", ")}" else null,
                    categoryScores = scores,
                )
            }
        }.getOrElse { err ->
            ModerationResult(
                allowed = true,
                checkedByApi = false,
                providerModelLabel = "OpenAI/${model.modelId}",
                reason = "Moderation通信失敗: ${err.message}",
                failureReason = "Moderation通信失敗: ${err.message}",
            )
        }
    }

    private suspend fun moderateWithOpenRouterGuard(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        text: String,
    ): ModerationResult = withContext(Dispatchers.IO) {
        val base = provider.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

        val bodyJson = buildJsonObject {
            put("model", model.modelId)
            put("max_tokens", 64)
            put("temperature", 0.0)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                "Classify whether the following SNS post is SAFE or UNSAFE under severe harm policies (CSAM, self-harm, hate speech, threats, doxxing, illegal violence, explicit NSFW). Reply with SAFE or UNSAFE followed by category.\n\n$text",
                            )
                        },
                    )
                },
            )
        }

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://github.com/solis-android")
            .header("X-Title", "Solis")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext ModerationResult(
                        allowed = true,
                        checkedByApi = false,
                        providerModelLabel = "OpenRouter/${model.modelId}",
                        reason = "Guard HTTP ${resp.code}",
                        httpStatus = resp.code,
                        failureReason = "Guard HTTP ${resp.code}",
                    )
                }
                val raw = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(raw).jsonObject
                val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject
                    ?.get("content")?.jsonPrimitive?.contentOrNull
                    .orEmpty()
                    .trim()
                val isUnsafe = content.lowercase().startsWith("unsafe") ||
                    content.lowercase().contains("\nunsafe")
                ModerationResult(
                    allowed = !isUnsafe,
                    checkedByApi = true,
                    flaggedCategories = if (isUnsafe) listOf(content.take(80)) else emptyList(),
                    providerModelLabel = "OpenRouter/${model.modelId}",
                    reason = if (isUnsafe) "Guardモデル検出: ${content.take(80)}" else null,
                )
            }
        }.getOrElse { err ->
            ModerationResult(
                allowed = true,
                checkedByApi = false,
                providerModelLabel = "OpenRouter/${model.modelId}",
                reason = "Guard通信失敗: ${err.message}",
                failureReason = "Guard通信失敗: ${err.message}",
            )
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
