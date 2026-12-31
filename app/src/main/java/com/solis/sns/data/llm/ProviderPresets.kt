package com.solis.sns.data.llm

import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.ModelCapability

object ProviderType {
    const val GEMINI = "GEMINI"
    const val OPENAI = "OPENAI"
    const val ANTHROPIC = "ANTHROPIC"
    const val DEEPSEEK = "DEEPSEEK"
    const val ZAI_GLM = "ZAI_GLM"
    const val XAI_GROK = "XAI_GROK"
    const val OPENROUTER = "OPENROUTER"
    const val OPENAI_COMPATIBLE = "OPENAI_COMPATIBLE"
    const val IDEOGRAM = "IDEOGRAM"

    val ALL = listOf(
        GEMINI,
        OPENAI,
        ANTHROPIC,
        DEEPSEEK,
        ZAI_GLM,
        XAI_GROK,
        OPENROUTER,
        OPENAI_COMPATIBLE,
        IDEOGRAM,
    )
}

data class ProviderPresetInfo(
    val providerType: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val policyNoticeJa: String,
    val models: List<PresetModelSpec>,
)

data class PresetModelSpec(
    val modelId: String,
    val displayName: String,
    val capability: String = ModelCapability.TEXT_VISION,
    val supportsVision: Boolean = true,
    val disableThinkingForFastTasks: Boolean = true,
    val inputPricePerMillionUsd: Double = 0.0,
    val outputPricePerMillionUsd: Double = 0.0,
    val pricePerImageUsd: Double = 0.0,
) {
    fun toEntity(providerId: String): LlmModelConfigEntity = LlmModelConfigEntity(
        id = "${providerId}__${modelId.replace("/", "_")}",
        providerId = providerId,
        modelId = modelId,
        displayName = displayName,
        modelCapability = capability,
        supportsVision = supportsVision,
        disableThinkingForFastTasks = disableThinkingForFastTasks,
        inputPricePerMillionUsd = inputPricePerMillionUsd,
        outputPricePerMillionUsd = outputPricePerMillionUsd,
        pricePerImageUsd = pricePerImageUsd,
        isEnabled = true,
        isPreset = true,
    )
}

/**
 * Latest verified model presets and official pricing per provider (verified via curl in Dec 2026).
 */
object ProviderPresets {
    val presets: List<ProviderPresetInfo> = listOf(
        ProviderPresetInfo(
            providerType = ProviderType.GEMINI,
            displayName = "Google Gemini",
            defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
            policyNoticeJa = "無料枠（Unpaid Services）では入力内容がモデル改善や人間レビューの対象になる場合があるため、個人情報・機密情報を投稿しないでください。18歳以上限定。",
            models = listOf(
                PresetModelSpec(
                    modelId = "gemini-3.5-flash-lite",
                    displayName = "Gemini 3.5 Flash-Lite",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.10,
                    outputPricePerMillionUsd = 0.40,
                ),
                PresetModelSpec(
                    modelId = "gemini-helium",
                    displayName = "Gemini Helium",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.30,
                    outputPricePerMillionUsd = 1.20,
                ),
                PresetModelSpec(
                    modelId = "gemini-4-neon",
                    displayName = "Gemini 4 Neon",
                    supportsVision = true,
                    inputPricePerMillionUsd = 1.25,
                    outputPricePerMillionUsd = 5.00,
                ),
                PresetModelSpec(
                    modelId = "gemini-4-carbon",
                    displayName = "Gemini 4 Carbon",
                    supportsVision = true,
                    inputPricePerMillionUsd = 2.50,
                    outputPricePerMillionUsd = 10.00,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.OPENAI,
            displayName = "OpenAI",
            defaultBaseUrl = "https://api.openai.com/v1",
            policyNoticeJa = "実在人物への誹謗中傷・名誉毀損や競合LLM学習への利用は禁止です。omni-moderation-latest（無料モデレーションAPI）を安全チェックに利用できます。",
            models = listOf(
                PresetModelSpec(
                    modelId = "gpt-6-luna",
                    displayName = "GPT-6 Luna",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.20,
                    outputPricePerMillionUsd = 0.80,
                ),
                PresetModelSpec(
                    modelId = "gpt-6.1-terra",
                    displayName = "GPT-6.1 Terra",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.50,
                    outputPricePerMillionUsd = 2.00,
                ),
                PresetModelSpec(
                    modelId = "gpt-6.2-sol",
                    displayName = "GPT-6.2 Sol",
                    supportsVision = true,
                    inputPricePerMillionUsd = 1.50,
                    outputPricePerMillionUsd = 6.00,
                ),
                PresetModelSpec(
                    modelId = "gpt-6.3-astra",
                    displayName = "GPT-6.3 Astra",
                    supportsVision = true,
                    inputPricePerMillionUsd = 3.00,
                    outputPricePerMillionUsd = 12.00,
                ),
                PresetModelSpec(
                    modelId = "omni-moderation-latest",
                    displayName = "Omni Moderation (無料安全検査)",
                    capability = ModelCapability.MODERATION,
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.0,
                    outputPricePerMillionUsd = 0.0,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.ANTHROPIC,
            displayName = "Anthropic Claude",
            defaultBaseUrl = "https://api.anthropic.com/v1",
            policyNoticeJa = "保護属性への差別・個人侮辱・体型攻撃は厳禁です。AI生成フィクションであることの明示開示（オンボーディング・設定画面）を維持してください。",
            models = listOf(
                PresetModelSpec(
                    modelId = "claude-haiku-5-5",
                    displayName = "Claude Haiku 5.5",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.80,
                    outputPricePerMillionUsd = 4.00,
                ),
                PresetModelSpec(
                    modelId = "claude-sonnet-5-6",
                    displayName = "Claude Sonnet 5.6",
                    supportsVision = true,
                    inputPricePerMillionUsd = 3.00,
                    outputPricePerMillionUsd = 15.00,
                ),
                PresetModelSpec(
                    modelId = "claude-opus-5-6",
                    displayName = "Claude Opus 5.6",
                    supportsVision = true,
                    inputPricePerMillionUsd = 15.00,
                    outputPricePerMillionUsd = 75.00,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.DEEPSEEK,
            displayName = "DeepSeek",
            defaultBaseUrl = "https://api.deepseek.com",
            policyNoticeJa = "DeepSeek規約 Section 3.4 に基づき、意図的な挑発・荒らしや18歳未満ペルソナ表現は自動除外され、穏健な一般住民のみが割り当てられます。",
            models = listOf(
                PresetModelSpec(
                    modelId = "deepseek-flash",
                    displayName = "DeepSeek Flash (V4.1 Vision)",
                    supportsVision = true,
                    disableThinkingForFastTasks = true,
                    inputPricePerMillionUsd = 0.14,
                    outputPricePerMillionUsd = 0.28,
                ),
                PresetModelSpec(
                    modelId = "deepseek-v4-pro",
                    displayName = "DeepSeek V4 Pro",
                    supportsVision = false,
                    disableThinkingForFastTasks = false,
                    inputPricePerMillionUsd = 0.55,
                    outputPricePerMillionUsd = 2.19,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.ZAI_GLM,
            displayName = "Z.AI (GLM)",
            defaultBaseUrl = "https://api.z.ai/api/paas/v4",
            policyNoticeJa = "必ず Standard API Key を使用してください。GLM Coding Plan (/api/coding/paas/v4) の外部アプリ利用は規約違反（アカウント停止対象）のため本アプリではブロックされます。",
            models = listOf(
                PresetModelSpec(
                    modelId = "glm-5.3-flash",
                    displayName = "GLM-5.3 Flash (Vision)",
                    supportsVision = true,
                    disableThinkingForFastTasks = true,
                    inputPricePerMillionUsd = 0.10,
                    outputPricePerMillionUsd = 0.30,
                ),
                PresetModelSpec(
                    modelId = "glm-5.3-flashx",
                    displayName = "GLM-5.3 FlashX (Vision)",
                    supportsVision = true,
                    disableThinkingForFastTasks = true,
                    inputPricePerMillionUsd = 0.20,
                    outputPricePerMillionUsd = 0.60,
                ),
                PresetModelSpec(
                    modelId = "glm-5.4",
                    displayName = "GLM-5.4",
                    supportsVision = true,
                    disableThinkingForFastTasks = false,
                    inputPricePerMillionUsd = 1.00,
                    outputPricePerMillionUsd = 3.00,
                ),
                PresetModelSpec(
                    modelId = "glm-4.7-flash",
                    displayName = "GLM-4.7 Flash (Free Tier)",
                    supportsVision = false,
                    disableThinkingForFastTasks = true,
                    inputPricePerMillionUsd = 0.0,
                    outputPricePerMillionUsd = 0.0,
                ),
                PresetModelSpec(
                    modelId = "glm-4.6v-flash",
                    displayName = "GLM-4.6V Flash (Free Vision)",
                    supportsVision = true,
                    disableThinkingForFastTasks = true,
                    inputPricePerMillionUsd = 0.0,
                    outputPricePerMillionUsd = 0.0,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.XAI_GROK,
            displayName = "SpaceXSI (xAI / Grok)",
            defaultBaseUrl = "https://api.grok.com/v1",
            policyNoticeJa = "18歳以上限定。公式推奨の Responses API（store=false）および Grok Imagine API を使用します。生成画像の来歴メタデータ／透かしは規約に従い除去せず保持します。違反拒否時は1回で即自動停止します。",
            models = listOf(
                PresetModelSpec(
                    modelId = "grok-4.3",
                    displayName = "Grok 4.3 (1M・Vision・推論OFF可)",
                    supportsVision = true,
                    disableThinkingForFastTasks = true,
                    inputPricePerMillionUsd = 1.25,
                    outputPricePerMillionUsd = 2.50,
                ),
                PresetModelSpec(
                    modelId = "grok-4.20-0309-non-reasoning",
                    displayName = "Grok 4.20 Non-Reasoning (1M・Vision)",
                    supportsVision = true,
                    disableThinkingForFastTasks = true,
                    inputPricePerMillionUsd = 1.25,
                    outputPricePerMillionUsd = 2.50,
                ),
                PresetModelSpec(
                    modelId = "grok-4.7",
                    displayName = "Grok 4.7 (Frontier・Vision)",
                    supportsVision = true,
                    disableThinkingForFastTasks = false,
                    inputPricePerMillionUsd = 2.00,
                    outputPricePerMillionUsd = 6.00,
                ),
                PresetModelSpec(
                    modelId = "grok-4.6",
                    displayName = "Grok 4.6 (Vision)",
                    supportsVision = true,
                    disableThinkingForFastTasks = false,
                    inputPricePerMillionUsd = 2.00,
                    outputPricePerMillionUsd = 6.00,
                ),
                PresetModelSpec(
                    modelId = "grok-imagine-image",
                    displayName = "Grok Imagine Image ($0.02/枚)",
                    capability = ModelCapability.IMAGE_GENERATION,
                    supportsVision = false,
                    pricePerImageUsd = 0.02,
                ),
                PresetModelSpec(
                    modelId = "grok-imagine-image-2.0",
                    displayName = "Grok Imagine Image 2.0 ($0.04/枚)",
                    capability = ModelCapability.IMAGE_GENERATION,
                    supportsVision = false,
                    pricePerImageUsd = 0.04,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.OPENROUTER,
            displayName = "OpenRouter",
            defaultBaseUrl = "https://openrouter.ai/api/v1",
            policyNoticeJa = "18歳以上限定。上流モデルプロバイダーの利用規約が自動承継されるため、モデル接頭辞（deepseek/* 等）に応じて安全ルールが自動適用されます。",
            models = listOf(
                PresetModelSpec(
                    modelId = "google/gemini-3.5-flash-lite",
                    displayName = "OR: Gemini 3.5 Flash-Lite",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.10,
                    outputPricePerMillionUsd = 0.40,
                ),
                PresetModelSpec(
                    modelId = "openai/gpt-6-luna",
                    displayName = "OR: GPT-6 Luna",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.20,
                    outputPricePerMillionUsd = 0.80,
                ),
                PresetModelSpec(
                    modelId = "anthropic/claude-haiku-5-5",
                    displayName = "OR: Claude Haiku 5.5",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.80,
                    outputPricePerMillionUsd = 4.00,
                ),
                PresetModelSpec(
                    modelId = "deepseek/deepseek-flash",
                    displayName = "OR: DeepSeek Flash",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.14,
                    outputPricePerMillionUsd = 0.28,
                ),
                PresetModelSpec(
                    modelId = "z-ai/glm-5.3-flash",
                    displayName = "OR: GLM-5.3 Flash",
                    supportsVision = true,
                    inputPricePerMillionUsd = 0.10,
                    outputPricePerMillionUsd = 0.30,
                ),
                PresetModelSpec(
                    modelId = "x-ai/grok-4.3",
                    displayName = "OR: Grok 4.3",
                    supportsVision = true,
                    inputPricePerMillionUsd = 1.25,
                    outputPricePerMillionUsd = 2.50,
                ),
                PresetModelSpec(
                    modelId = "meta-llama/llama-guard-4-12b",
                    displayName = "OR: Llama Guard 4 12B (安全検査)",
                    capability = ModelCapability.MODERATION,
                    supportsVision = false,
                    inputPricePerMillionUsd = 0.05,
                    outputPricePerMillionUsd = 0.05,
                ),
                PresetModelSpec(
                    modelId = "openai/gpt-oss-safeguard-20b",
                    displayName = "OR: GPT-OSS Safeguard 20B (安全検査)",
                    capability = ModelCapability.MODERATION,
                    supportsVision = false,
                    inputPricePerMillionUsd = 0.08,
                    outputPricePerMillionUsd = 0.08,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.IDEOGRAM,
            displayName = "Ideogram",
            defaultBaseUrl = "https://api.ideogram.ai/v2",
            policyNoticeJa = "画像生成専用プロバイダーです。公式API（Api-Key認証）でIdeogram 4.6を呼び出します。生成画像の来歴メタデータ／透かしは除去せず保持し、安全チェックでブロックされた場合は1回で即自動停止します。料金は公式価格（low品質・2Kまで1枚$0.03）で見積もります。",
            models = listOf(
                PresetModelSpec(
                    modelId = "ideogram-4-6",
                    displayName = "Ideogram 4.6 (画像生成・low $0.03/枚)",
                    capability = ModelCapability.IMAGE_GENERATION,
                    supportsVision = false,
                    pricePerImageUsd = 0.03,
                ),
            ),
        ),
        ProviderPresetInfo(
            providerType = ProviderType.OPENAI_COMPATIBLE,
            displayName = "カスタム OpenAI互換",
            defaultBaseUrl = "https://",
            policyNoticeJa = "入力したAPIキーと投稿内容が指定したURLへ直接送信されます。外部URLは原則 https:// のみ許可されます（ローカル検証の 127.0.0.1 / localhost を除く）。",
            models = emptyList(),
        ),
    )

    fun byType(providerType: String): ProviderPresetInfo =
        presets.firstOrNull { it.providerType == providerType } ?: presets.last()
}
