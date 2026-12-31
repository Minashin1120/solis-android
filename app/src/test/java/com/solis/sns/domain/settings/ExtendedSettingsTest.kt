package com.solis.sns.domain.settings

import com.solis.sns.data.local.entity.AlgorithmWeightVersionEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.prefs.SolisSettings
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtendedSettingsTest {

    private fun provider(
        id: String,
        type: String = "OPENAI",
        enabled: Boolean = true,
        key: String = "encrypted-secret-value",
    ) = LlmProviderEntity(
        id = id,
        providerType = type,
        displayName = "Provider $id",
        baseUrl = "https://example.invalid/v1",
        encryptedApiKey = key,
        isEnabled = enabled,
        createdAt = 1L,
    )

    private fun model(
        id: String,
        providerId: String,
        capability: String = ModelCapability.TEXT_VISION,
        modelId: String = id,
        enabled: Boolean = true,
        supportsVision: Boolean = true,
    ) = LlmModelConfigEntity(
        id = id,
        providerId = providerId,
        modelId = modelId,
        displayName = "Model $id",
        modelCapability = capability,
        supportsVision = supportsVision,
        isEnabled = enabled,
    )

    private fun snapshot(): SettingsSnapshot = SettingsSnapshot(
        providers = listOf(
            provider("openai"),
            provider("deepseek", type = "DEEPSEEK"),
            provider("disabled", enabled = false),
        ),
        models = listOf(
            model("gpt", "openai"),
            model("img", "openai", capability = ModelCapability.IMAGE_GENERATION),
            model("mod", "openai", capability = ModelCapability.MODERATION),
            model("novision", "openai", supportsVision = false),
            model("ds", "deepseek", modelId = "deepseek-chat"),
            model("off", "openai", enabled = false),
            model("disabledprov", "disabled"),
        ),
        assignments = listOf(
            ModelRoleAssignmentEntity(
                role = ModelRole.IMAGE_GENERATION,
                selectedModelConfigIdsJson = "[\"img\"]",
                updatedAt = 1L,
            ),
        ),
        weightVersions = listOf(
            AlgorithmWeightVersionEntity(
                version = 3,
                weightsJson = "{}",
                rationale = "test rationale",
                isActive = true,
                createdAt = 1L,
            ),
        ),
        mcpTokens = listOf(
            McpAgentTokenEntity(
                id = "tok1",
                agentName = "Agent One",
                boundAccountId = "acct1",
                tokenHashSha256 = "SECRET_HASH_VALUE",
                tokenPrefix = "SECRET_PREFIX",
                createdAt = 1L,
            ),
        ),
        mcpKeys = listOf(
            McpAgentKeyEntity(
                id = "key1",
                agentName = "Key One",
                boundAccountId = "acct1",
                publicKeyEd25519 = "SECRET_PUBLIC_KEY_VALUE",
                fingerprintSha256 = "SECRET_FINGERPRINT",
                createdAt = 1L,
            ),
        ),
        accountHandles = mapOf("acct1" to "agent_one"),
    )

    @Test
    fun `role model options only include eligible models for the role`() {
        val snap = snapshot()
        val image = ExtendedSettings.eligibleModels(
            ModelRole.IMAGE_GENERATION, snap.providers, snap.models,
        ).map { it.id }
        assertEquals(listOf("img"), image)

        val moderation = ExtendedSettings.eligibleModels(
            ModelRole.SAFETY_MODERATION, snap.providers, snap.models,
        ).map { it.id }
        assertEquals(listOf("mod"), moderation)

        val vision = ExtendedSettings.eligibleModels(
            ModelRole.IMAGE_VISION_ANALYSIS, snap.providers, snap.models,
        ).map { it.id }
        assertTrue("gpt" in vision)
        assertFalse("novision" in vision)
        assertFalse("img" in vision)

        val spice = ExtendedSettings.eligibleModels(
            ModelRole.POST_GENERATION_SPICE, snap.providers, snap.models,
        ).map { it.id }
        assertFalse("ds" in spice)
        assertFalse("off" in spice)
        assertFalse("disabledprov" in spice)
    }

    @Test
    fun `validator rejects a text model for image generation and accepts an image model`() {
        val snap = snapshot()
        val extended = ExtendedSettings.descriptors(snap, SolisSettings())
        val rejected = SettingsChangeValidator.validateAll(
            proposals = listOf(
                SettingsChangeProposal(
                    "roleModels.${ModelRole.IMAGE_GENERATION}",
                    SettingsChatProtocol.decodeValue("[\"gpt\"]"),
                ),
            ),
            descriptors = SettingsRegistry.descriptors,
            current = SolisSettings(),
            extended = extended,
        ).single()
        assertTrue(rejected is ValidatedChange.Rejected)

        val accepted = SettingsChangeValidator.validateAll(
            proposals = listOf(
                SettingsChangeProposal(
                    "roleModels.${ModelRole.IMAGE_GENERATION}",
                    SettingsChatProtocol.decodeValue("[\"img\"]"),
                ),
            ),
            descriptors = SettingsRegistry.descriptors,
            current = SolisSettings(),
            extended = extended,
        ).single() as ValidatedChange.Proposed
        assertEquals(SettingDanger.CONFIRM, accepted.danger)
        assertTrue(accepted.extendedApply is ExtendedApply.RoleModels)
        assertEquals(
            listOf("img"),
            (accepted.newValue as SettingValue.StringListVal).values,
        )
        // Current value is visible for the diff card.
        assertEquals(
            listOf("img"),
            (accepted.currentValue as SettingValue.StringListVal).values,
        )
    }

    @Test
    fun `provider budget and algorithm weight changes validate with confirmation`() {
        val extended = ExtendedSettings.descriptors(snapshot(), SolisSettings())
        val result = SettingsChangeValidator.validateAll(
            proposals = listOf(
                SettingsChangeProposal(
                    "providerCostLimitUsd.openai",
                    SettingsChatProtocol.decodeValue("12.5"),
                ),
                SettingsChangeProposal(
                    "algorithmWeight.controversy",
                    SettingsChatProtocol.decodeValue("0.5"),
                ),
                SettingsChangeProposal(
                    "algorithmWeight.controversy",
                    SettingsChatProtocol.decodeValue("0.99"),
                ),
                SettingsChangeProposal(
                    "mcpTokenRevoke.tok1",
                    SettingsChatProtocol.decodeValue("false"),
                ),
            ),
            descriptors = SettingsRegistry.descriptors,
            current = SolisSettings(),
            extended = extended,
        )
        assertTrue(result[0] is ValidatedChange.Proposed)
        assertTrue((result[0] as ValidatedChange.Proposed).requiresExplicitConfirmation)
        assertTrue(result[1] is ValidatedChange.Proposed)
        assertTrue(result[2] is ValidatedChange.Rejected)
        assertTrue(result[3] is ValidatedChange.Rejected)
    }

    @Test
    fun `reference text shows settings screens but never secrets`() {
        val snap = snapshot()
        val settings = SolisSettings()
        val extended = ExtendedSettings.descriptors(snap, settings)
        val text = ExtendedSettings.buildReferenceText(snap, settings, extended)
        // Visible settings/detail information is present.
        assertTrue(text.contains("Provider openai"))
        assertTrue(text.contains("roleModels.${ModelRole.IMAGE_GENERATION}"))
        assertTrue(text.contains("Agent One"))
        assertTrue(text.contains("test rationale"))
        // Blacklisted secrets never appear.
        assertFalse(text.contains("encrypted-secret-value"))
        assertFalse(text.contains("SECRET_HASH_VALUE"))
        assertFalse(text.contains("SECRET_PREFIX"))
        assertFalse(text.contains("SECRET_PUBLIC_KEY_VALUE"))
        assertFalse(text.contains("SECRET_FINGERPRINT"))
    }

    @Test
    fun `every SolisSettings field is covered or blacklisted`() {
        val covered = SettingsRegistry.descriptors.map { it.fieldName }.toSet() +
            // Covered by the extended settings-chat model descriptor.
            setOf("settingsChatModelConfigId", "feedPromptModelConfigId")
        val fields = SolisSettings::class.java.declaredFields
            .filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
            .map { it.name }
        val uncovered = fields.filter {
            it !in covered && it !in SettingsBlacklist.solisSettingsFields
        }
        assertEquals(
            "New SolisSettings fields must get a descriptor or a blacklist entry: $uncovered",
            emptyList<String>(),
            uncovered,
        )
    }

    @Test
    fun `every entity field is covered or blacklisted`() {
        fun fieldsOf(clazz: Class<*>): List<String> = clazz.declaredFields
            .filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
            .map { it.name }

        fun assertCovered(
            clazz: Class<*>,
            covered: Set<String>,
            blacklist: Map<String, String>,
        ) {
            val uncovered = fieldsOf(clazz).filter { it !in covered && it !in blacklist }
            assertEquals(
                "${clazz.simpleName} fields must be covered or blacklisted: $uncovered",
                emptyList<String>(),
                uncovered,
            )
        }

        assertCovered(
            LlmProviderEntity::class.java,
            setOf(
                "id", "providerType", "displayName", "baseUrl", "isEnabled",
                "tokenLimit", "costLimitUsd", "budgetPauseDurationMinutes",
            ),
            SettingsBlacklist.providerFields,
        )
        assertCovered(
            LlmModelConfigEntity::class.java,
            setOf(
                "id", "providerId", "modelId", "displayName", "modelCapability",
                "supportsVision", "disableThinkingForFastTasks",
                "inputPricePerMillionUsd", "outputPricePerMillionUsd",
                "pricePerImageUsd", "isEnabled",
            ),
            SettingsBlacklist.modelFields,
        )
        assertCovered(
            ModelRoleAssignmentEntity::class.java,
            setOf("role", "selectionMode", "selectedModelConfigIdsJson", "fallbackPolicy"),
            SettingsBlacklist.roleAssignmentFields,
        )
        assertCovered(
            McpAgentTokenEntity::class.java,
            setOf(
                "id", "agentName", "scopesJson", "rateLimitPerMin",
                "writeRateLimitPerMin", "dailyPostLimit", "isRevoked",
                "expiresAtEpochMs",
            ),
            SettingsBlacklist.mcpTokenFields,
        )
        assertCovered(
            McpAgentKeyEntity::class.java,
            setOf(
                "id", "agentName", "scopesJson", "rateLimitPerMin",
                "writeRateLimitPerMin", "dailyPostLimit", "isRevoked",
                "expiresAtEpochMs",
            ),
            SettingsBlacklist.mcpAgentKeyFields,
        )
        assertCovered(
            AlgorithmWeightVersionEntity::class.java,
            setOf("version", "weightsJson", "rationale", "isActive"),
            SettingsBlacklist.weightVersionFields,
        )
    }
}
