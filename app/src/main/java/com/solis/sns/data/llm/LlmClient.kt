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
)

data class LlmUsage(
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val exactCostUsd: Double? = null,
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

    class BudgetExceeded(message: String) :
        LlmCallException(message)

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
