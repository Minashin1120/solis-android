package com.solis.sns.domain.simulation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedTextGuardTest {

    @Test
    fun `thai fragment appended to japanese post is rejected`() {
        val verdict = GeneratedTextGuard.inspect(
            candidate = "今日はいい天気だね ไม่ต้องฝาก",
            recentTexts = emptyList(),
        )
        assertFalse(verdict.accepted)
        assertEquals(GeneratedTextGuard.FOREIGN_SCRIPT_REASON, verdict.reason)
    }

    @Test
    fun `other foreign scripts are rejected`() {
        assertTrue(GeneratedTextGuard.hasForeignScriptRun("それな привет"))
        assertTrue(GeneratedTextGuard.hasForeignScriptRun("わかる 안녕하세요"))
        assertTrue(GeneratedTextGuard.hasForeignScriptRun("مرحبا بالعالم"))
    }

    @Test
    fun `japanese latin digits and emoji pass`() {
        val verdict = GeneratedTextGuard.inspect(
            candidate = "NVIDIAの株、200円分だけ買った😀 OK!",
            recentTexts = emptyList(),
        )
        assertTrue(verdict.accepted)
        assertFalse(GeneratedTextGuard.hasForeignScriptRun("カタカナとひらがなと漢字とABC123"))
    }

    @Test
    fun `internal parameters and app meta terms are rejected`() {
        val leaked = listOf(
            "セフレのパラメータ調整って、どこでやるのが正解なんだろうね…",
            "設定画面を開いたら急に静かになった",
            "期待値の設定ファイルを書き換えたい",
            "このSNSのアルゴリズム調整どうなってるの",
            "スライダーを上げたせいか荒れてるな",
            "aggressionCap が高すぎる気がする",
        )
        for (sample in leaked) {
            val verdict = GeneratedTextGuard.inspect(sample, recentTexts = emptyList())
            assertFalse("expected reject for: $sample", verdict.accepted)
            assertEquals("META_COMMENTARY", verdict.reason)
        }
    }
}
