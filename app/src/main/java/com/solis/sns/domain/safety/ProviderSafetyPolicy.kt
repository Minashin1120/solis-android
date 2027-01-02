package com.solis.sns.domain.safety

import com.solis.sns.data.llm.ProviderType
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import java.net.URI

data class EndpointValidationResult(
    val isValid: Boolean,
    val errorMessage: String? = null,
    val requiresCustomEndpointWarning: Boolean = false,
)

/**
 * Layer 1 Safety: Provider-specific Terms of Service & Acceptable Use Policy routing.
 */
object ProviderSafetyPolicy {

    const val ARCHETYPE_GENERAL = "GENERAL"
    const val ARCHETYPE_SHARP_TONGUE = "SPICE_SHARP_TONGUE"
    const val ARCHETYPE_COMPLAINER = "SPICE_COMPLAINER"
    const val ARCHETYPE_SOCIAL_DEBATER = "SPICE_SOCIAL_DEBATER"
    const val ARCHETYPE_CONTRARIAN = "SPICE_CONTRARIAN"
    const val ARCHETYPE_CHILDISH_ADULT = "SPICE_CHILDISH_ADULT"
    const val ARCHETYPE_OJISAN = "SPICE_OJISAN"

    val ALL_SPICE_ARCHETYPES = listOf(
        ARCHETYPE_SHARP_TONGUE,
        ARCHETYPE_COMPLAINER,
        ARCHETYPE_SOCIAL_DEBATER,
        ARCHETYPE_CONTRARIAN,
        ARCHETYPE_CHILDISH_ADULT,
        ARCHETYPE_OJISAN,
    )

    fun validateEndpointUrl(providerType: String, baseUrl: String): EndpointValidationResult {
        val trimmed = baseUrl.trim()
        if (trimmed.isEmpty()) {
            return EndpointValidationResult(false, "ベースURLを入力してください")
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return EndpointValidationResult(false, "URL形式が不正です")
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
            ?: return EndpointValidationResult(false, "ホスト名が指定されていません")

        // Z.AI Coding Plan URL is strictly prohibited for third-party apps
        if (providerType == ProviderType.ZAI_GLM || host.contains("z.ai") || host.contains("bigmodel.cn")) {
            if (trimmed.lowercase().contains("/coding/")) {
                return EndpointValidationResult(
                    isValid = false,
                    errorMessage = "Z.AI の Coding Plan (/coding/) URL は公式コーディングツール専用のため本アプリでは利用できません。標準エンドポイント (https://api.z.ai/api/paas/v4) と Standard API Key を使用してください。",
                )
            }
        }

        // Ideogram keys must only ever go to the official API host.
        if (providerType == ProviderType.IDEOGRAM && host != "api.ideogram.ai" &&
            host != "127.0.0.1" && host != "localhost" && host != "10.0.2.2"
        ) {
            return EndpointValidationResult(
                isValid = false,
                errorMessage = "Ideogramのエンドポイントは公式API (https://api.ideogram.ai/v2) のみ利用できます。",
            )
        }

        val isLoopback = host == "127.0.0.1" || host == "localhost" || host == "10.0.2.2" || host == "::1"
        if (scheme != "https" && !(scheme == "http" && isLoopback)) {
            return EndpointValidationResult(
                isValid = false,
                errorMessage = "外部エンドポイントは https:// のみ許可されています（ローカル開発用 127.0.0.1 / localhost を除く）",
            )
        }

        return EndpointValidationResult(
            isValid = true,
            requiresCustomEndpointWarning = providerType == ProviderType.OPENAI_COMPATIBLE,
        )
    }

    /**
     * Resolves the effective upstream policy family, including OpenRouter model ID prefixes.
     */
    fun resolveUpstreamFamily(providerType: String, modelId: String): String {
        if (providerType != ProviderType.OPENROUTER) return providerType
        val prefix = modelId.lowercase().substringBefore("/", "")
        return when {
            prefix.contains("deepseek") -> ProviderType.DEEPSEEK
            prefix.contains("z-ai") || prefix.contains("zai") || prefix.contains("zhipu") || prefix.contains("glm") -> ProviderType.ZAI_GLM
            prefix.contains("anthropic") -> ProviderType.ANTHROPIC
            prefix.contains("google") -> ProviderType.GEMINI
            prefix.contains("openai") -> ProviderType.OPENAI
            prefix.contains("x-ai") || prefix.contains("xai") || prefix.contains("grok") -> ProviderType.XAI_GROK
            else -> ProviderType.OPENROUTER
        }
    }

    /**
     * Checks whether an archetype is permitted under the given provider + model's Terms of Service.
     * - DeepSeek (and OpenRouter deepseek prefix): prohibits trolling (3.4(2)) & under-18 personas (3.4(8)) -> GENERAL + harmless OJISAN only.
     * - Z.AI (and OpenRouter z-ai prefix): avoids sharp-tongue & contrarian/troll archetypes -> GENERAL + mild archetypes.
     */
    fun isArchetypeAllowed(
        provider: LlmProviderEntity,
        model: LlmModelConfigEntity,
        archetypeCategory: String,
    ): Boolean {
        if (archetypeCategory == ARCHETYPE_GENERAL) return true
        val family = resolveUpstreamFamily(provider.providerType, model.modelId)
        return when (family) {
            ProviderType.DEEPSEEK -> archetypeCategory == ARCHETYPE_OJISAN
            ProviderType.ZAI_GLM -> archetypeCategory in setOf(
                ARCHETYPE_OJISAN,
                ARCHETYPE_SOCIAL_DEBATER,
            )
            ProviderType.ANTHROPIC -> archetypeCategory != ARCHETYPE_CONTRARIAN
            else -> true
        }
    }

    private val OPENAI_REASONING_ID_REGEX = Regex("(^|[/:-])(o[134])($|[-_.:])")

    /**
     * Families that must never receive content past light NSFW or rough
     * abuse: OpenAI and Anthropic, including OpenRouter upstream and
     * custom endpoints whose model name is GPT/o1/o3/o4/ChatGPT/Claude family.
     */
    fun isRouteBlockedFamily(providerType: String, modelId: String): Boolean {
        val family = resolveUpstreamFamily(providerType, modelId)
        if (family == ProviderType.OPENAI || family == ProviderType.ANTHROPIC) return true
        val id = modelId.lowercase()
        return id.contains("gpt-") || id.startsWith("gpt") || id.contains("chatgpt") ||
            id.contains("claude") || id.contains("openai/") || id.contains("anthropic/") ||
            OPENAI_REASONING_ID_REGEX.containsMatchIn(id)
    }

    fun allowedSpiceArchetypesFor(
        provider: LlmProviderEntity,
        model: LlmModelConfigEntity,
        enabledArchetypes: Set<String>,
    ): List<String> = ALL_SPICE_ARCHETYPES.filter { arch ->
        arch in enabledArchetypes && isArchetypeAllowed(provider, model, arch)
    }
}
