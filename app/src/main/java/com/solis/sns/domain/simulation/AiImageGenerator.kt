package com.solis.sns.domain.simulation

import com.solis.sns.core.media.MediaStorage
import com.solis.sns.data.llm.ImageGenRequest
import com.solis.sns.data.llm.LlmRouter
import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.domain.safety.OutputSafetyFilter
import java.io.File

data class GeneratedAiImageResult(
    val file: File,
    val modelLabel: String,
)

/**
 * Generates images for AI posts (e.g., via SpaceXSI Grok Imagine) using a strict safety & budget pipeline:
 * 1) Local `OutputSafetyFilter.inspectImagePrompt` (blocks real likeness, NSFW, minors, violence)
 * 2) Optional Stage 2 `ModerationService` on prompt text
 * 3) Atomic budget reservation + `XaiGrokProvider.generateImage`
 * 4) Optional Stage 2 `ModerationService` on generated image bytes
 * 5) Save verbatim via `MediaStorage.saveAiGeneratedImagePreservingProvenance` (NEVER strip watermarks/provenance)
 */
class AiImageGenerator(
    private val router: LlmRouter,
    private val mediaStorage: MediaStorage,
) {
    suspend fun generateSafePostImage(
        imagePrompt: String,
        settings: SolisSettings,
        aspectRatio: String = "1:1",
        adultTopic: Boolean = false,
    ): GeneratedAiImageResult? {
        if (!settings.aiImagePostEnabled) return null

        // 1) Local pre-flight prompt inspection
        val localPromptCheck = OutputSafetyFilter.inspectImagePrompt(imagePrompt, adultTopic = adultTopic)
        if (!localPromptCheck.allowed) return null

        // 2) Stage 2 moderation on prompt text (if configured)
        val promptMod = router.moderateIfConfigured(imagePrompt)
        if (!promptMod.allowed) return null

        // 3) Budget-reserved API call
        val routed = runCatching {
            router.generateImageForRole(
                request = ImageGenRequest(
                    prompt = imagePrompt,
                    aspectRatio = aspectRatio,
                    resolution = "1k",
                    quality = "low",
                    adultTopic = adultTopic,
                ),
                settings = settings,
            )
        }.getOrNull() ?: return null

        // 4) Optional post-generation image moderation
        val b64 = java.util.Base64.getEncoder().encodeToString(routed.response.imageBytes)
        val imgMod = router.moderateIfConfigured(
            text = "",
            images = listOf(com.solis.sns.data.llm.LlmImageInput(routed.response.mimeType, b64)),
        )
        if (!imgMod.allowed) return null

        // 5) Preserve raw bytes verbatim so SpaceXSI embedded provenance/watermark remains intact
        val saved = mediaStorage.saveAiGeneratedImagePreservingProvenance(
            rawBytes = routed.response.imageBytes,
            mimeType = routed.response.mimeType,
        )
        return GeneratedAiImageResult(file = saved, modelLabel = routed.label)
    }
}
