package com.solis.sns.domain.settings

import com.solis.sns.data.local.entity.AlgorithmWeightVersionEntity
import com.solis.sns.data.local.entity.LlmModelConfigEntity
import com.solis.sns.data.local.entity.LlmProviderEntity
import com.solis.sns.data.local.entity.McpAgentKeyEntity
import com.solis.sns.data.local.entity.McpAgentTokenEntity
import com.solis.sns.data.local.entity.McpAuditLogEntity
import com.solis.sns.data.local.entity.UserTopicAffinityEntity
import com.solis.sns.data.local.entity.ModelCapability
import com.solis.sns.data.local.entity.ModelRole
import com.solis.sns.data.local.entity.ApiUsageLogEntity
import com.solis.sns.data.local.entity.ModelRoleAssignmentEntity
import com.solis.sns.data.local.entity.PostReportEntity
import com.solis.sns.data.local.entity.RouteBlockHistoryEntity
import com.solis.sns.data.local.entity.SafetyFlagEntity
import com.solis.sns.domain.algorithm.FeedPromptTuning
import com.solis.sns.domain.safety.SafetyBlockHistory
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
        ownerSeenPostCount = 7,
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
        // Algorithm insight counts (owner For You seen records) are referenceable.
        assertTrue(text.contains("おすすめ既読記録: 7件"))
        // Registerable presets are listed with their registration status so
        // the assistant can tell "not registered yet" (e.g. Ideogram) apart
        // from "does not exist".
        assertTrue(text.contains("登録可能なプロバイダープリセット"))
        assertTrue(text.contains("- OpenAI (OPENAI) 状態=登録済み"))
        assertTrue(text.contains("- Ideogram (IDEOGRAM) 状態=未登録（登録可能）"))
        assertTrue(text.contains("ideogram-4-6"))
        assertTrue(text.contains("存在しないと答えず"))
        // Unselected model purposes are enumerated up front, including the
        // report-review model (unset here) even though it falls back to the
        // post-text-analysis model; fallback does not count as set.
        assertTrue(text.contains("## 未設定・未選択のモデル用途"))
        assertTrue(
            text.contains(
                "- 通報審査で使うモデル (reportReviewModelConfigId): 未選択（未設定。" +
                    "未選択時は投稿テキスト分析の役割モデルへフォールバック）",
            ),
        )
        assertTrue(text.contains("- 設定アシスタントで使うモデル (settingsChatModelConfigId): 未選択（未設定）"))
        assertTrue(text.contains("- プロンプト調整で使うモデル (feedPromptModelConfigId): 未選択（未設定）"))
        assertTrue(
            text.contains(
                "- 用途別モデル割り当て「投稿テキスト分析」" +
                    "(roleModels.${ModelRole.POST_TEXT_ANALYSIS}): 未選択（未設定。",
            ),
        )
        // The one assigned role is not listed as unset.
        assertFalse(
            text.contains(
                "- 用途別モデル割り当て「AI画像生成」" +
                    "(roleModels.${ModelRole.IMAGE_GENERATION}): 未選択",
            ),
        )
        assertFalse(text.contains("- なし（全用途に有効なモデルが選択されています）"))
        // The system prompt routes unset questions to that list.
        assertTrue(SettingsDocument.buildSystemPrompt().contains("未設定・未選択のモデル用途"))
        // Blacklisted secrets never appear.
        assertFalse(text.contains("encrypted-secret-value"))
        assertFalse(text.contains("SECRET_HASH_VALUE"))
        assertFalse(text.contains("SECRET_PREFIX"))
        assertFalse(text.contains("SECRET_PUBLIC_KEY_VALUE"))
        assertFalse(text.contains("SECRET_FINGERPRINT"))
    }

    @Test
    fun `unset model list says none only when every purpose is selected`() {
        val snap = snapshot().copy(
            assignments = ModelRole.ALL.map { role ->
                val id = when (role) {
                    ModelRole.IMAGE_GENERATION -> "img"
                    ModelRole.SAFETY_MODERATION -> "mod"
                    else -> "gpt"
                }
                ModelRoleAssignmentEntity(
                    role = role,
                    selectedModelConfigIdsJson = "[\"$id\"]",
                    updatedAt = 1L,
                )
            },
        )
        val settings = SolisSettings(
            settingsChatModelConfigId = "gpt",
            feedPromptModelConfigId = "gpt",
            reportReviewModelConfigId = "gpt",
            moderationFallbackModelConfigId = "mod",
        )
        val text = ExtendedSettings.buildReferenceText(
            snap, settings, ExtendedSettings.descriptors(snap, settings),
        )
        assertTrue(text.contains("- なし（全用途に有効なモデルが選択されています）"))
        assertFalse(text.contains("通報審査で使うモデル (reportReviewModelConfigId): 未選択"))
        assertFalse(text.contains("モデレーションのフォールバックモデル (moderationFallbackModelConfigId): 未選択"))
    }

    @Test
    fun `every SolisSettings field is covered or blacklisted`() {
        val covered = SettingsRegistry.descriptors.map { it.fieldName }.toSet() +
            // Covered by extended model descriptors.
            setOf(
                "settingsChatModelConfigId",
                "feedPromptModelConfigId",
                "reportReviewModelConfigId",
                "moderationFallbackModelConfigId",
            )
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
        // Moderation detail is fully blacklisted: no field is covered, so
        // any new detail field fails here until it is blacklisted too.
        assertCovered(
            SafetyFlagEntity::class.java,
            emptySet(),
            SettingsBlacklist.safetyFlagFields,
        )
        assertCovered(
            PostReportEntity::class.java,
            emptySet(),
            SettingsBlacklist.postReportFields,
        )
        assertCovered(
            RouteBlockHistoryEntity::class.java,
            emptySet(),
            SettingsBlacklist.routeBlockHistoryFields,
        )
        assertCovered(
            ApiUsageLogEntity::class.java,
            emptySet(),
            SettingsBlacklist.apiUsageLogFields,
        )
        assertCovered(
            AlgorithmWeightVersionEntity::class.java,
            setOf("version", "weightsJson", "rationale", "isActive"),
            SettingsBlacklist.weightVersionFields,
        )
    }

    @Test
    fun `moderation detail never reaches settings chat reference or summary`() {
        val flag = SafetyFlagEntity(
            id = "flag_secret_id",
            postId = "post_secret_id",
            authorAccountId = "author_secret_id",
            category = "MODERATION",
            reason = "SECRET_FLAG_REASON",
            source = "MODERATION",
            createdAt = 1_000L,
            updatedAt = 1_000L,
            authorDisplayNameSnapshot = "SECRET_AUTHOR_NAME",
            postContentSnapshot = "SECRET_FLAG_BODY",
            checkedContentSnapshot = "SECRET_CHECKED_TEXT",
            sexualScore = 0.9876,
            categoryScoresJson = "{\"sexual\":0.9876}",
            lastAppealDetail = "SECRET_APPEAL_DETAIL",
            reactionPostContentSnapshot = "SECRET_REACTION_BODY",
        )
        val routeBlock = RouteBlockHistoryEntity(
            id = "route_secret_id",
            route = "POST_TEXT_ANALYSIS",
            targetLabel = "SECRET_TARGET_LABEL",
            category = "sexual",
            score = 0.8765,
            outcome = "REROUTED",
            createdAt = 2_000L,
            alternativeLabel = "SECRET_ALTERNATIVE_LABEL",
            reason = "SECRET_ROUTE_REASON",
            contentSnapshot = "SECRET_BLOCKED_CONTENT",
        )
        val refusal = ApiUsageLogEntity(
            id = "log_secret_id",
            dateKey = "2027-01-01",
            providerId = "provider_secret_id",
            modelId = "model_secret_id",
            purpose = "POST_GENERATION_GENERAL",
            success = false,
            safetyBlocked = true,
            createdAt = 3_000L,
            httpStatus = 403,
            failureKind = "SAFETY_OR_POLICY_REFUSAL",
            refusalReason = "SECRET_REFUSAL_REASON",
            circuitBreakerReason = "SECRET_CIRCUIT_REASON",
            contentSnapshot = "SECRET_SENT_CONTENT",
        )
        val summary = SafetyBlockHistory.assistantSummary(
            flags = listOf(flag),
            usageLogs = listOf(refusal),
            routeBlocks = listOf(routeBlock),
        )
        val snap = snapshot()
        val settings = SolisSettings()
        val reference = ExtendedSettings.buildReferenceText(
            snap, settings, ExtendedSettings.descriptors(snap, settings),
        )
        val secrets = listOf(
            "flag_secret_id", "post_secret_id", "author_secret_id",
            "SECRET_FLAG_REASON", "SECRET_AUTHOR_NAME", "SECRET_FLAG_BODY",
            "SECRET_CHECKED_TEXT", "0.9876", "SECRET_APPEAL_DETAIL",
            "SECRET_REACTION_BODY", "route_secret_id", "SECRET_TARGET_LABEL",
            "SECRET_ALTERNATIVE_LABEL", "SECRET_ROUTE_REASON",
            "SECRET_BLOCKED_CONTENT", "log_secret_id", "provider_secret_id",
            "model_secret_id", "SECRET_REFUSAL_REASON", "SECRET_CIRCUIT_REASON",
            "SECRET_SENT_CONTENT",
        )
        secrets.forEach { secret ->
            assertFalse("summary leaked $secret", summary.contains(secret))
            assertFalse("reference leaked $secret", reference.contains(secret))
        }
        // Aggregates and the blacklist notice are present instead.
        assertTrue(summary.contains("ブラックリスト"))
        assertTrue(summary.contains("フラグ記録"))
        assertTrue(summary.contains("遮断履歴: 1件"))
        assertTrue(reference.contains("ブラックリスト"))
    }
    @Test
    fun `stale disabled and ineligible selections are listed as unset`() {
        val snap = snapshot().copy(
            providers = snapshot().providers + provider("nokey", key = ""),
            models = snapshot().models + model("nokeymodel", "nokey"),
            assignments = listOf(
                ModelRoleAssignmentEntity(
                    role = ModelRole.POST_GENERATION_SPICE,
                    selectionMode = "DISABLED",
                    selectedModelConfigIdsJson = "[\"ds\",\"gone\"]",
                    fallbackPolicy = "BOGUS",
                    updatedAt = 1L,
                ),
                ModelRoleAssignmentEntity(
                    role = ModelRole.IMAGE_VISION_ANALYSIS,
                    selectedModelConfigIdsJson = "[\"novision\",\"gpt\"]",
                    updatedAt = 1L,
                ),
            ),
        )
        val settings = SolisSettings(
            settingsChatModelConfigId = "deleted-model",
            feedPromptModelConfigId = "off",
            reportReviewModelConfigId = "nokeymodel",
            enabledSpiceArchetypes = setOf("SPICE_UNKNOWN_X"),
        )
        val text = ExtendedSettings.buildReferenceText(
            snap, settings, ExtendedSettings.descriptors(snap, settings),
        )
        assertTrue(text.contains("settingsChatModelConfigId): 選択ID=deleted-model は失効"))
        assertTrue(text.contains("feedPromptModelConfigId): 選択ID=off は無効"))
        assertTrue(text.contains("reportReviewModelConfigId): 選択ID=nokeymodel は不適格（APIキー未設定）"))
        assertTrue(text.contains("選択ID=ds は不適格（DeepSeek系はスパイス役割から除外）"))
        assertTrue(text.contains("選択ID=gone は失効"))
        assertTrue(text.contains("有効な選択がなく実質未選択"))
        assertTrue(text.contains("選択ID=novision は不適格（Vision非対応）"))
        assertTrue(text.contains("選択方式=DISABLED はこの役割では使えない値"))
        assertTrue(text.contains("フォールバック=BOGUS は不明な値"))
        assertTrue(text.contains("spiceArchetype.SPICE_UNKNOWN_X): 不明なID"))
        assertTrue(text.contains("スパイス属性: 有効な属性がなく実質すべて無効"))
        assertFalse(text.contains("- なし（全用途に有効なモデルが選択されています）"))
    }

    @Test
    fun `reference shows key presence presets roles relay audit and ui only ops`() {
        val snap = snapshot().copy(
            providers = snapshot().providers + provider("nokey", key = ""),
            mcpRelayStatus = "CONNECTED: リレー接続中",
            mcpRelaySecretConfigured = true,
            mcpAudits = listOf(
                McpAuditLogEntity(
                    id = "a1", agentTokenId = "tok1", method = "tools/call",
                    toolName = "solis_get_timeline", status = "OK",
                    clientIp = "SECRET_IP", idempotencyKey = "SECRET_IDEM",
                    latencyMs = 12L, createdAt = 1L,
                ),
            ),
            mcpAuditTotalCount = 42,
            mcpAuditStatusCounts = mapOf("OK" to 40, "RATE_LIMITED" to 2),
            topicAffinities = listOf(
                UserTopicAffinityEntity(
                    topic = FeedPromptTuning.EXPLICIT_PROFILE_KEY,
                    interactionCount = 3, updatedAt = 1L,
                    positiveScore = 99.0,
                ),
                UserTopicAffinityEntity(
                    topic = "猫", interactionCount = 2, updatedAt = 1L,
                    positiveScore = 1.5,
                ),
            ),
        )
        val settings = SolisSettings()
        val text = ExtendedSettings.buildReferenceText(
            snap, settings, ExtendedSettings.descriptors(snap, settings),
        )
        // API-key presence is a boolean only, never the key itself.
        assertTrue(text.contains("APIキー設定済み=true"))
        assertTrue(text.contains("APIキー設定済み=false"))
        assertFalse(text.contains("encrypted-secret-value"))
        // Preset policy notice, Vision and prices.
        assertTrue(text.contains("ポリシー注意:"))
        assertTrue(text.contains("Vision=true"))
        assertTrue(text.contains("入力単価="))
        assertTrue(text.contains("画像単価="))
        // Role descriptions mirror the routing screen.
        assertTrue(text.contains("日常・テック・創作などの一般住人の投稿生成"))
        assertTrue(text.contains("OpenAI無料Moderation / Guardモデルによる公開前検査"))
        // Relay state + secret presence (boolean only).
        assertTrue(text.contains("リレー接続状態: CONNECTED"))
        assertTrue(text.contains("スマホ用リレーシークレット保存済み: true"))
        // MCP audit aggregates with truncation note; IP/idempotency excluded.
        assertTrue(text.contains("監査ログ集計: 全42件 / 状態別: OK 40件、RATE_LIMITED 2件"))
        assertTrue(text.contains("ほか41件は省略（集計は全件）"))
        assertFalse(text.contains("SECRET_IP"))
        assertFalse(text.contains("SECRET_IDEM"))
        // Explicit-tuning row never appears as an interest.
        assertFalse(text.contains(FeedPromptTuning.EXPLICIT_PROFILE_KEY))
        assertTrue(text.contains("猫"))
        // UI-only operations are guidance, not executable actions.
        assertTrue(text.contains("このチャットから実行できないUI操作"))
        assertTrue(text.contains("今すぐAIサイクル実行（手動サイクル）"))
        assertTrue(text.contains("プロバイダーの接続テスト"))
        assertTrue(text.contains("APIキーの登録・更新"))
    }

    @Test
    fun `static catalogs and descriptor wording match the screens`() {
        val reference = SettingsDocument.buildReference()
        // Data categories (13), terms body, report categories, MCP tools,
        // persona catalog with provider restrictions.
        assertTrue(reference.contains("データ管理カテゴリ（全13種）"))
        assertTrue(reference.contains("SECRETS「秘密情報」"))
        assertTrue(reference.contains("Solis 利用規約（要点）"))
        assertTrue(reference.contains("AI_BOT「AI報告（ボットっぽい）」"))
        assertTrue(reference.contains("HARASSMENT「嫌がらせ・誹謗中傷」"))
        assertTrue(reference.contains("`solis_get_timeline`"))
        assertTrue(reference.contains("`solis_appeal_safety_flag`"))
        assertTrue(reference.contains("SPICE_SHARP_TONGUE「毒舌・口が悪い系」"))
        assertTrue(reference.contains("DeepSeek系（OpenRouterのdeepseek/含む）"))
        // Descriptor wording no longer contradicts behaviour.
        val depth = SettingsRegistry.byKey("maxThreadDepth")!!
        assertTrue(depth.nameJa.contains("減衰"))
        assertTrue(depth.descriptionJa.contains("硬い深さ上限はない"))
        val relayUrl = SettingsRegistry.byKey("mcpRelayUrl")!!
        assertTrue(relayUrl.descriptionJa.contains("暗号化バックアップにのみ含まれます"))
        assertFalse(relayUrl.descriptionJa.contains("エクスポートにも含めません"))
    }

    @Test
    fun `moderation summary tallies verdict route failure kind and appeals`() {
        val flag = SafetyFlagEntity(
            id = "f1", postId = "p1", authorAccountId = "a1",
            category = "HARASSMENT", reason = "SECRET_REASON",
            source = "REPORT", appealCount = 2,
            lastAppealOutcome = "UPHELD",
            lastAppealDetail = "SECRET_APPEAL_DETAIL",
            createdAt = 1L, updatedAt = 1L,
        )
        val routeBlock = RouteBlockHistoryEntity(
            id = "r1", route = "POST_TEXT_ANALYSIS",
            targetLabel = "SECRET_TARGET", category = "sexual",
            outcome = "REROUTED", createdAt = 2L,
            reason = "SECRET_ROUTE_REASON",
        )
        val refusal = ApiUsageLogEntity(
            id = "l1", dateKey = "2027-01-01", providerId = "p",
            modelId = "m", purpose = "POST_GENERATION_GENERAL",
            success = false, safetyBlocked = true, createdAt = 3L,
            failureKind = "SAFETY_OR_POLICY_REFUSAL",
            refusalReason = "SECRET_REFUSAL",
        )
        val report = PostReportEntity(
            id = "rep1", postId = "p1", reporterAccountId = "a2",
            authorAccountId = "a1", category = "SPAM",
            status = "VIOLATION", verdictCategory = "HARASSMENT",
            reviewReason = "SECRET_REVIEW_REASON",
            createdAt = 4L, updatedAt = 4L,
        )
        val summary = SafetyBlockHistory.assistantSummary(
            flags = listOf(flag), usageLogs = listOf(refusal),
            routeBlocks = listOf(routeBlock), reports = listOf(report),
        )
        assertTrue(summary.contains("通報判定カテゴリ別: HARASSMENT 1件"))
        assertTrue(summary.contains("遮断経路別: POST_TEXT_ANALYSIS 1件"))
        assertTrue(summary.contains("API拒否/ブロック種別別: SAFETY_OR_POLICY_REFUSAL 1件"))
        assertTrue(summary.contains("異議申し立て合計: 2回"))
        assertTrue(summary.contains("最終結果別: UPHELD 1件"))
        listOf(
            "SECRET_REASON", "SECRET_APPEAL_DETAIL", "SECRET_TARGET",
            "SECRET_ROUTE_REASON", "SECRET_REFUSAL", "SECRET_REVIEW_REASON",
        ).forEach { assertFalse(summary.contains(it)) }
    }
}
