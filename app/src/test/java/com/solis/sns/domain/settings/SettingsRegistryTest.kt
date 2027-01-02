package com.solis.sns.domain.settings

import com.solis.sns.data.local.prefs.SolisSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRegistryTest {

    @Test
    fun `registry has no duplicate keys and required metadata`() {
        assertEquals(emptyList<String>(), SettingsRegistry.validateIntegrity())

        val allKeys = SettingsRegistry.descriptors.map { it.key } + SettingsRegistry.navItems.map { it.key }
        assertEquals(allKeys.size, allKeys.toSet().size)
        assertTrue(SettingsRegistry.descriptors.isNotEmpty())
        SettingsRegistry.descriptors.forEach { d ->
            assertTrue("name blank: ${d.key}", d.nameJa.isNotBlank())
            assertTrue("description blank: ${d.key}", d.descriptionJa.isNotBlank())
        }
        SettingsRegistry.navItems.forEach { n ->
            assertTrue(n.nameJa.isNotBlank())
            assertTrue(n.descriptionJa.isNotBlank())
        }
    }

    @Test
    fun `each descriptor reads and applies its own current value without drifting`() {
        val defaults = SolisSettings()
        SettingsRegistry.descriptors.forEach { descriptor ->
            val value = descriptor.read(defaults)
            val updated = descriptor.apply(defaults, value)
            assertEquals(
                "round-trip mismatch for ${descriptor.key}",
                value,
                descriptor.read(updated),
            )
            assertTrue(descriptor.formatValue(value).isNotBlank())
        }
    }

    @Test
    fun `adult image blur toggle defaults on and is chat-changeable`() {
        val descriptor = SettingsRegistry.byKey("adultImageBlurEnabled")
        assertNotNull(descriptor)
        assertEquals(SettingDanger.NORMAL, descriptor?.danger)
        val defaults = SolisSettings()
        assertTrue(defaults.adultImageBlurEnabled)
        val off = descriptor!!.apply(defaults, SettingValue.Bool(false))
        assertFalse(off.adultImageBlurEnabled)
        assertEquals(SettingValue.Bool(false), descriptor.read(off))
    }

    @Test
    fun `danger levels mark budget increases and mcp activation as non-normal`() {
        assertEquals(SettingDanger.CONFIRM, SettingsRegistry.byKey("dailyApiCallLimit")?.danger)
        assertEquals(SettingDanger.CONFIRM, SettingsRegistry.byKey("settingsChatDailyCallLimit")?.danger)
        assertEquals(SettingDanger.CONFIRM, SettingsRegistry.byKey("settingsChatBudgetSeparated")?.danger)
        assertEquals(SettingDanger.DANGEROUS, SettingsRegistry.byKey("mcpServerEnabled")?.danger)
        assertEquals(SettingDanger.CONFIRM, SettingsRegistry.byKey("mcpBindMode")?.danger)
        assertEquals(SettingDanger.NORMAL, SettingsRegistry.byKey("themeMode")?.danger)
        assertEquals(null, SettingsRegistry.byKey("mcpLanAllowPlaintextHttp"))
    }

    @Test
    fun `confirmation helper detects danger changes across a batch`() {
        val current = SolisSettings()
        val normal = SettingsChangeValidator.validateAll(
            proposals = listOf(SettingsChangeProposal("themeMode", SettingsChatProtocol.decodeValue("\"LIGHT\""))),
            descriptors = SettingsRegistry.descriptors,
            current = current,
        ).filterIsInstance<ValidatedChange.Proposed>()
        assertFalse(SettingsChangeValidator.requiresConfirmation(normal))

        val dangerous = SettingsChangeValidator.validateAll(
            proposals = listOf(
                SettingsChangeProposal("themeMode", SettingsChatProtocol.decodeValue("\"LIGHT\"")),
                SettingsChangeProposal("mcpServerEnabled", SettingsChatProtocol.decodeValue("true")),
            ),
            descriptors = SettingsRegistry.descriptors,
            current = current,
        ).filterIsInstance<ValidatedChange.Proposed>()
        assertTrue(SettingsChangeValidator.requiresConfirmation(dangerous))
    }

    @Test
    fun `filter searches names descriptions keys and categories`() {
        assertTrue(SettingsRegistry.filterSettings("スパイス").any { it.key == "spiceMode" })
        assertTrue(SettingsRegistry.filterSettings("MCP").any { it.key == "mcpPort" })
        assertTrue(SettingsRegistry.filterSettings("dailyapicalllimit").any { it.key == "dailyApiCallLimit" })
        assertTrue(SettingsRegistry.filterSettings("予算").any { it.category == SettingCategory.BUDGET })
        assertTrue(SettingsRegistry.filterSettings("存在しないキーワードXYZ").isEmpty())
        assertTrue(SettingsRegistry.filterSettings(" ").size == SettingsRegistry.descriptors.size)

        assertTrue(SettingsRegistry.filterNavItems("アルゴリズム").any { it.key == "algorithm" })
        assertTrue(SettingsRegistry.filterNavItems("モデレーション").any { it.key == "moderation" })
        assertTrue(SettingsRegistry.filterNavItems("安全フラグ").any { it.key == "moderation" })
        assertTrue(SettingsRegistry.filterNavItems("XYZ").isEmpty())
        // Registerable provider presets hit even before registration.
        assertTrue(SettingsRegistry.filterNavItems("ideogram").any { it.key == "providers" })
        assertTrue(SettingsRegistry.filterNavItems("Ideogram 4.6").any { it.key == "providers" })
    }

    @Test
    fun `model-facing document is generated from the registry with current values`() {
        val settings = SolisSettings(maxAiResidents = 77, dailyApiCallLimit = 321, themeMode = com.solis.sns.data.local.prefs.ThemeMode.DARK)
        val doc = SettingsDocument.build(settings)
        SettingsRegistry.descriptors.forEach { d ->
            assertTrue("doc missing name ${d.key}", doc.contains(d.nameJa))
            assertTrue("doc missing description ${d.key}", doc.contains(d.descriptionJa))
        }
        SettingsRegistry.navItems.forEach { n ->
            assertTrue("doc missing nav ${n.key}", doc.contains(n.nameJa))
        }
        assertTrue(doc.contains("77人"))
        assertTrue(doc.contains("321回"))
        assertTrue(doc.contains("ダーク"))
        val prompt = SettingsDocument.buildSystemPrompt()
        assertTrue(prompt.contains("APIキー"))
        assertTrue(prompt.contains("\"changes\""))
        // Cache-shaped split: the fixed system prompt must not embed current
        // values (a single changed setting would invalidate the prefix
        // cache); values travel in their own later message.
        assertTrue(!prompt.contains("77人"))
        assertTrue(!prompt.contains("321回"))
        val values = SettingsDocument.buildCurrentValues(settings)
        assertTrue(values.contains("77人"))
        assertTrue(values.contains("321回"))
        assertEquals(prompt, SettingsDocument.buildSystemPrompt())
    }

    @Test
    fun `validator rejects unknown keys wrong types out of range and invalid options`() {
        val current = SolisSettings()
        val result = SettingsChangeValidator.validateAll(
            proposals = listOf(
                SettingsChangeProposal("noSuchKey", SettingsChatProtocol.decodeValue("true")),
                SettingsChangeProposal("maxAiResidents", SettingsChatProtocol.decodeValue("\"fifty\"")),
                SettingsChangeProposal("maxAiResidents", SettingsChatProtocol.decodeValue("9999")),
                SettingsChangeProposal("themeMode", SettingsChatProtocol.decodeValue("\"NEON\"")),
                SettingsChangeProposal("dailyApiCallLimit", SettingsChatProtocol.decodeValue("200")),
                SettingsChangeProposal("maxAiResidents", SettingsChatProtocol.decodeValue("80")),
            ),
            descriptors = SettingsRegistry.descriptors,
            current = current,
        )
        assertTrue(result[0] is ValidatedChange.Rejected)
        assertTrue(result[1] is ValidatedChange.Rejected)
        assertTrue(result[2] is ValidatedChange.Rejected)
        assertTrue(result[3] is ValidatedChange.Rejected)
        val budget = result[4] as ValidatedChange.Proposed
        assertTrue(budget.requiresExplicitConfirmation)
        assertEquals(200, (budget.newValue as SettingValue.IntVal).value)
        val maxResidents = result[5] as ValidatedChange.Proposed
        assertFalse(maxResidents.requiresExplicitConfirmation)
        assertEquals(80, (maxResidents.newValue as SettingValue.IntVal).value)
    }

    @Test
    fun `dedicated assistant limit is finite and zero is rejected`() {
        val settings = SolisSettings()
        assertEquals(30, settings.settingsChatDailyCallLimit)
        val descriptor = SettingsRegistry.byKey("settingsChatDailyCallLimit")!!
        assertEquals(1..1000, descriptor.intRange)
        val rejected = SettingsChangeValidator.validateAll(
            proposals = listOf(SettingsChangeProposal("settingsChatDailyCallLimit", SettingsChatProtocol.decodeValue("0"))),
            descriptors = SettingsRegistry.descriptors,
            current = settings,
        ).single()
        assertTrue(rejected is ValidatedChange.Rejected)
        val accepted = SettingsChangeValidator.validateAll(
            proposals = listOf(SettingsChangeProposal("settingsChatDailyCallLimit", SettingsChatProtocol.decodeValue("1"))),
            descriptors = SettingsRegistry.descriptors,
            current = settings,
        ).single()
        assertTrue(accepted is ValidatedChange.Proposed)

        val separated = SettingsRegistry.byKey("settingsChatBudgetSeparated")!!
        val enabledFromZero = separated.apply(
            SolisSettings(settingsChatDailyCallLimit = 0),
            SettingValue.Bool(true),
        )
        assertTrue(enabledFromZero.settingsChatBudgetSeparated)
        assertEquals(30, enabledFromZero.settingsChatDailyCallLimit)
    }

    @Test
    fun `validator accepts boolean aliases and applies validated changes sequentially`() {
        val current = SolisSettings()
        val validated = SettingsChangeValidator.validateAll(
            proposals = listOf(
                SettingsChangeProposal("debugMode", SettingsChatProtocol.decodeValue("\"true\"")),
                SettingsChangeProposal("aiBrowseForYouPercent", SettingsChatProtocol.decodeValue("60")),
                SettingsChangeProposal("themeMode", SettingsChatProtocol.decodeValue("\"LIGHT\"")),
            ),
            descriptors = SettingsRegistry.descriptors,
            current = current,
        ).filterIsInstance<ValidatedChange.Proposed>()
        assertEquals(3, validated.size)
        val next = SettingsChangeValidator.applyAll(current, validated)
        assertTrue(next.debugMode)
        assertEquals(60, next.aiBrowseForYouPercent)
        assertEquals(24, next.aiBrowseFollowingPercent)
        assertEquals(16, next.aiBrowseSearchPercent)
        assertEquals(com.solis.sns.data.local.prefs.ThemeMode.LIGHT, next.themeMode)
    }

    @Test
    fun `chat protocol parses structured replies and degrades gracefully to plain text`() {
        val structured = SettingsChatProtocol.parseReply(
            """```json
            {"message":"ペースを上げます","changes":[{"key":"activityPace","value":"LIVELY"}]}
            ```""",
        )
        assertEquals("ペースを上げます", structured.message)
        assertEquals(1, structured.changes.size)
        assertEquals("activityPace", structured.changes[0].key)

        val plain = SettingsChatProtocol.parseReply("これは普通の文章です")
        assertEquals("これは普通の文章です", plain.message)
        assertTrue(plain.changes.isEmpty())

        val encoded = SettingsChatProtocol.encodeProposals(structured.changes)
        val decoded = SettingsChatProtocol.decodeProposals(encoded)
        assertEquals(structured.changes, decoded)
        assertTrue(SettingsChatProtocol.decodeProposals(null).isEmpty())
    }

    @Test
    fun `registry lookup returns null for unknown key`() {
        assertNotNull(SettingsRegistry.byKey("activityPace"))
        assertEquals(null, SettingsRegistry.byKey("missing"))
    }
}
