package com.solis.sns.data.llm.provider

import com.solis.sns.data.llm.ImageGenProviderClient
import com.solis.sns.data.llm.ImageGenRequest
import com.solis.sns.data.llm.ImageGenResponse
import com.solis.sns.data.llm.LlmCallException
import com.solis.sns.data.llm.LlmProviderClient
import com.solis.sns.data.llm.LlmRequest
import com.solis.sns.data.llm.LlmResponse
import com.solis.sns.data.llm.LlmUsage
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.domain.safety.ProviderSafetyPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Ideogram API v2 image generation client (verified against the official
 * docs at developer.ideogram.ai, 2027-01-01):
 * - `POST {baseUrl}/image/generate/{modelId}` (e.g. `ideogram-4-6`) with
 *   `multipart/form-data` fields `prompt`, `quality`, `size`, `num_images`.
 * - Authentication is the `Api-Key` header (not Bearer).
 * - Synchronous response: `data[]` with `url`, `resolution`, `seed`, and
 *   `is_image_safe` (false means the image failed safety checks and `url`
 *   is empty). Prompt safety rejection is HTTP 422. Both are treated as
 *   safety refusals so the router's 1-strike circuit breaker applies, the
 *   same as other providers.
 * - Ideogram 4.6 pricing (official pricing page): $0.008 very_low /
 *   $0.03 low / $0.06 medium / $0.10 high per image up to 2K. Solis sends
 *   `quality=low` at 1K, matching the preset's per-image estimate used for
 *   budget reservation and usage logging.
 *
 * Ideogram is image-only here: text completion is refused instead of being
 * routed to an OpenAI-compatible shape it does not speak. Generated image
 * bytes are returned verbatim (provenance/watermarks preserved by the
 * caller's media storage, as with Grok Imagine).
 */
class IdeogramProvider(
    private val httpClient: OkHttpClient,
    private val json: Json = Json { ignoreUnknownKeys = true },
) : LlmProviderClient, ImageGenProviderClient {

    override suspend fun complete(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: LlmRequest,
    ): LlmResponse {
        throw LlmCallException.ProviderError(
            "Ideogramは画像生成専用プロバイダーのため、テキスト生成には使えません",
        )
    }

    override suspend fun generateImage(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
        request: ImageGenRequest,
    ): ImageGenResponse = withContext(Dispatchers.IO) {
        val validation = ProviderSafetyPolicy.validateEndpointUrl(provider.providerType, provider.baseUrl)
        if (!validation.isValid) {
            throw LlmCallException.ProviderError(validation.errorMessage ?: "不正なエンドポイントURL")
        }
        val base = provider.baseUrl.trimEnd('/')
        val url = "$base/image/generate/${model.modelId}"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("prompt", request.prompt)
            .addFormDataPart("quality", ideogramQuality(request.quality))
            .addFormDataPart("size", ideogramSize(request.aspectRatio, request.resolution))
            .addFormDataPart("num_images", "1")
            .addFormDataPart("enable_copyright_detection", "true")
            .build()
        val httpReq = Request.Builder()
            .url(url)
            .header("Api-Key", apiKey)
            .post(body)
            .build()

        val imageUrl = httpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            handleErrors(resp.code, raw)
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: throw LlmCallException.ProviderError("Ideogram レスポンスを解析できませんでした")
            val first = root["data"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw LlmCallException.ProviderError("Ideogram レスポンスに data がありません")
            val isSafe = first["is_image_safe"]?.jsonPrimitive?.booleanOrNull
            val resultUrl = first["url"]?.jsonPrimitive?.contentOrNull
            if (isSafe == false || resultUrl.isNullOrBlank()) {
                throw LlmCallException.SafetyRefusal(
                    "Ideogram 安全チェックで画像がブロックされました (is_image_safe=false)",
                    resp.code,
                )
            }
            resultUrl
        }

        // The result URL is a direct link; download the bytes verbatim.
        val downloadReq = Request.Builder().url(imageUrl).get().build()
        httpClient.newCall(downloadReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw LlmCallException.ProviderError(
                    "Ideogram 生成画像のダウンロードに失敗しました (HTTP ${resp.code})",
                    resp.code,
                )
            }
            val bytes = resp.body?.bytes()
                ?: throw LlmCallException.ProviderError("Ideogram 生成画像が空でした")
            val mimeType = resp.header("Content-Type")?.substringBefore(';')?.trim()
                ?.takeIf { it.startsWith("image/") }
                ?: mimeTypeFromUrl(imageUrl)
            ImageGenResponse(
                imageBytes = bytes,
                mimeType = mimeType,
                modelId = model.modelId,
                // No token usage; ApiQuotaManager settles the per-image price.
                usage = LlmUsage(),
            )
        }
    }

    /**
     * Connection test via `dry_run=true`: the request is validated and
     * priced but nothing is generated or billed (official price-quote
     * behaviour), so testing never spends credits.
     */
    suspend fun testConnection(
        provider: LlmProviderEntity,
        apiKey: String,
        model: LlmModelConfigEntity,
    ): String = withContext(Dispatchers.IO) {
        val validation = ProviderSafetyPolicy.validateEndpointUrl(provider.providerType, provider.baseUrl)
        require(validation.isValid) { validation.errorMessage ?: "不正なURLです" }
        val base = provider.baseUrl.trimEnd('/')
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("prompt", "connection test")
            .addFormDataPart("quality", "low")
            .addFormDataPart("size", "1024x1024")
            .addFormDataPart("num_images", "1")
            .build()
        val httpReq = Request.Builder()
            .url("$base/image/generate/${model.modelId}?dry_run=true")
            .header("Api-Key", apiKey)
            .post(body)
            .build()
        httpClient.newCall(httpReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            handleErrors(resp.code, raw)
            "接続成功 (Ideogram ${model.modelId}: dry_run価格確認OK・課金なし)"
        }
    }

    private fun handleErrors(code: Int, raw: String) {
        if (code in 200..299) return
        when {
            code == 401 || code == 403 ->
                throw LlmCallException.AuthOrForbidden("Ideogram 認証エラー ($code): $raw", code)
            code == 422 ->
                throw LlmCallException.SafetyRefusal("Ideogram 安全チェック拒否 ($code): $raw", code)
            else ->
                throw LlmCallException.ProviderError("Ideogram HTTP $code: $raw", code)
        }
    }

    companion object {
        /** Maps the shared quality hint to Ideogram's quality enum. */
        fun ideogramQuality(quality: String): String = when (quality.lowercase()) {
            "very_low", "turbo" -> "very_low"
            "low" -> "low"
            "high", "quality" -> "high"
            else -> "medium"
        }

        /**
         * Exact `WIDTHxHEIGHT` size for an aspect ratio ("1:1", "16:9", ...).
         * Both sides are multiples of 32 and at least 256px, per the API
         * constraints; the long side is 1024px (1k) or 2048px (2k).
         */
        fun ideogramSize(aspectRatio: String, resolution: String): String {
            val parts = aspectRatio.split(":").mapNotNull { it.trim().toDoubleOrNull() }
            val ratioW = parts.getOrNull(0)?.takeIf { it > 0 } ?: 1.0
            val ratioH = parts.getOrNull(1)?.takeIf { it > 0 } ?: 1.0
            val longSide = if (resolution.lowercase().contains("2k")) 2048 else 1024
            fun round32(value: Double): Int =
                ((value / 32.0).toInt().coerceAtLeast(8) * 32).coerceAtLeast(256)
            return if (ratioW >= ratioH) {
                "${longSide}x${round32(longSide * ratioH / ratioW)}"
            } else {
                "${round32(longSide * ratioW / ratioH)}x$longSide"
            }
        }

        fun mimeTypeFromUrl(url: String): String {
            val path = url.substringBefore('?').lowercase()
            return when {
                path.endsWith(".png") -> "image/png"
                path.endsWith(".webp") -> "image/webp"
                else -> "image/jpeg"
            }
        }
    }
}
