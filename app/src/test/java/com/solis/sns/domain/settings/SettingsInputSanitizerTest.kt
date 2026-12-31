package com.solis.sns.domain.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsInputSanitizerTest {

    @Test
    fun `detects common api key and token shapes`() {
        assertTrue(SettingsInputSanitizer.containsLikelySecret("sk-proj-1234567890abcdefghijklmnop"))
        assertTrue(SettingsInputSanitizer.containsLikelySecret("sk-ant-api03-1234567890abcdef"))
        assertTrue(SettingsInputSanitizer.containsLikelySecret("AIzaSyA1234567890abcdefghijklmnopqr"))
        assertTrue(SettingsInputSanitizer.containsLikelySecret("xai-1234567890abcdefghijklmnop"))
        assertTrue(SettingsInputSanitizer.containsLikelySecret("Authorization: Bearer abcdef1234567890ABCDEF"))
        assertTrue(SettingsInputSanitizer.containsLikelySecret("api_key=abcdefghijklmnop1234567890"))
        assertTrue(SettingsInputSanitizer.containsLikelySecret("a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6q7r8s9"))
    }

    @Test
    fun `does not flag ordinary settings questions`() {
        assertFalse(SettingsInputSanitizer.containsLikelySecret("もっと荒れたTLにしたい"))
        assertFalse(SettingsInputSanitizer.containsLikelySecret("APIキーを変更したいですか？"))
        assertFalse(SettingsInputSanitizer.containsLikelySecret("予算を1日50回にして安く済ませたい"))
        assertFalse(
            SettingsInputSanitizer.containsLikelySecret(
                "参考: https://github.com/example/repo/commit/1234567890abcdef1234567890abcdef12345678",
            ),
        )
        assertFalse(
            SettingsInputSanitizer.containsLikelySecret(
                "Please explain the settings page and how the daily budget reservation works.",
            ),
        )
    }

    @Test
    fun `redacts secret-looking strings before storage or send`() {
        val redacted = SettingsInputSanitizer.redact("キーは sk-proj-1234567890abcdefghijklmnop です")
        assertFalse(redacted.contains("sk-proj-1234567890abcdefghijklmnop"))
        assertTrue(redacted.contains("[REDACTED]"))
        assertEquals("設定の説明", SettingsInputSanitizer.redact("設定の説明"))
    }
}
