package com.solis.sns.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsChatActionTest {

    @Test
    fun `parses run self improvement action with no setting changes`() {
        val reply = SettingsChatProtocol.parseReply(
            """{"message":"自己改善を実行します","changes":[],"actions":[{"type":"RUN_SELF_IMPROVEMENT"}]}""",
        )
        assertEquals(emptyList<SettingsChangeProposal>(), reply.changes)
        assertEquals(1, reply.actions.size)
        val (valid, rejected) = SettingsChatProtocol.validateActions(reply.actions)
        assertEquals(SettingsChatActionType.RUN_SELF_IMPROVEMENT, valid.single().type)
        assertTrue(rejected.isEmpty())
    }

    @Test
    fun `unknown actions are rejected and duplicates removed`() {
        val (valid, rejected) = SettingsChatProtocol.validateActions(
            listOf(
                SettingsChatActionProposal("RUN_SELF_IMPROVEMENT"),
                SettingsChatActionProposal("RUN_SELF_IMPROVEMENT"),
                SettingsChatActionProposal("DELETE_EVERYTHING"),
            ),
        )
        assertEquals(1, valid.size)
        assertEquals(listOf("DELETE_EVERYTHING"), rejected)
    }

    @Test
    fun `pending round trip keeps changes and actions`() {
        val pending = SettingsChatPending(
            changes = listOf(
                SettingsChatProtocol.proposalOf("themeMode", SettingValue.EnumVal("DARK")),
            ),
            actions = listOf(SettingsChatActionProposal("RUN_SELF_IMPROVEMENT")),
        )
        val decoded = SettingsChatProtocol.decodePending(SettingsChatProtocol.encodePending(pending))
        assertEquals(pending.changes, decoded.changes)
        assertEquals(pending.actions, decoded.actions)
    }

    @Test
    fun `legacy bare proposal array still decodes`() {
        val legacy = """[{"key":"themeMode","value":"DARK"}]"""
        val decoded = SettingsChatProtocol.decodePending(legacy)
        assertEquals(1, decoded.changes.size)
        assertEquals("themeMode", decoded.changes.single().key)
        assertTrue(decoded.actions.isEmpty())
        assertEquals(decoded.changes, SettingsChatProtocol.decodeProposals(legacy))
    }

    @Test
    fun `system prompt instructs action instead of setting change substitution`() {
        val prompt = SettingsDocument.buildSystemPrompt()
        assertTrue(prompt.contains("RUN_SELF_IMPROVEMENT"))
        assertTrue(prompt.contains("設定変更案で代用しない"))
        assertTrue(prompt.contains("API費用"))
    }
}
