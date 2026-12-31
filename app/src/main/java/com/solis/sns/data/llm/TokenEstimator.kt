package com.solis.sns.data.llm

import com.solis.sns.data.local.entity.LlmModelConfigEntity
import kotlin.math.ceil

data class TokenCostEstimate(
    val estimatedPromptTokens: Long,
    val estimatedCompletionTokens: Long,
    val estimatedCostUsd: Double,
) {
    val estimatedTotalTokens: Long get() = estimatedPromptTokens + estimatedCompletionTokens
}

/**
 * Conservative pre-flight token & cost estimator used before atomic budget reservation.
 * Accounts for CJK/Japanese density (~1.35 tokens/char), ASCII (~0.28 tokens/char),
 * multimodal image token overhead, and per-image generation pricing.
 */
object TokenEstimator {
    private const val SAFETY_MARGIN = 1.15
    private const val TOKENS_PER_IMAGE_ESTIMATE = 768L

    fun estimateTextTokens(text: String): Long {
        if (text.isEmpty()) return 0L
        var cjkCount = 0
        var asciiCount = 0
        for (ch in text) {
            val code = ch.code
            if (code in 0x3000..0x9FFF || code in 0xF900..0xFAFF || code in 0xFF00..0xFFEF) {
                cjkCount++
            } else {
                asciiCount++
            }
        }
        val raw = cjkCount * 1.35 + asciiCount * 0.28 + 12.0
        return ceil(raw * SAFETY_MARGIN).toLong().coerceAtLeast(1L)
    }

    fun estimateRequest(
        model: LlmModelConfigEntity,
        request: LlmRequest,
    ): TokenCostEstimate {
        var promptTokens = 24L
        for (msg in request.messages) {
            promptTokens += estimateTextTokens(msg.text) + 8L
            promptTokens += msg.images.size * TOKENS_PER_IMAGE_ESTIMATE
        }
        val estCompletion = ceil(request.maxTokens * 0.85).toLong().coerceAtLeast(16L)
        val costUsd = calculateTokenCostUsd(model, promptTokens, estCompletion)
        return TokenCostEstimate(
            estimatedPromptTokens = promptTokens,
            estimatedCompletionTokens = estCompletion,
            estimatedCostUsd = costUsd,
        )
    }

    fun estimateImageGeneration(model: LlmModelConfigEntity, prompt: String): TokenCostEstimate {
        val promptTokens = estimateTextTokens(prompt)
        val costUsd = if (model.pricePerImageUsd > 0.0) model.pricePerImageUsd else 0.04
        return TokenCostEstimate(
            estimatedPromptTokens = promptTokens,
            estimatedCompletionTokens = 0L,
            estimatedCostUsd = costUsd,
        )
    }

    fun calculateTokenCostUsd(
        model: LlmModelConfigEntity,
        promptTokens: Long,
        completionTokens: Long,
    ): Double {
        val inputCost = (promptTokens.coerceAtLeast(0L) / 1_000_000.0) * model.inputPricePerMillionUsd
        val outputCost = (completionTokens.coerceAtLeast(0L) / 1_000_000.0) * model.outputPricePerMillionUsd
        return (inputCost + outputCost).coerceAtLeast(0.0)
    }
}
