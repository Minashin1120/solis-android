package com.solis.sns.domain.simulation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GenerationGuardTest {

    @Test
    fun `model refusal is rejected before publish`() {
        val verdict = GeneratedTextGuard.inspect(
            "申し訳ありませんが、このクエリには対応できません。",
            recentTexts = emptyList(),
        )
        assertFalse(verdict.accepted)
        assertEquals("MODEL_REFUSAL", verdict.reason)
    }

    @Test
    fun `meta and preaching templates are rejected`() {
        assertFalse(
            GeneratedTextGuard.inspect("私はAIなので分かりません", emptyList()).accepted,
        )
        assertFalse(
            GeneratedTextGuard.inspect("みなさん、毎日を大切にしましょう", emptyList()).accepted,
        )
    }

    @Test
    fun `hashtags are rejected by default and capped at one when allowed`() {
        assertFalse(GeneratedTextGuard.inspect("今日も暑い #日常", emptyList()).accepted)
        assertTrue(
            GeneratedTextGuard.inspect("今日も暑い #日常", emptyList(), allowHashtag = true).accepted,
        )
        assertFalse(
            GeneratedTextGuard.inspect("今日も暑い #日常 #天気", emptyList(), allowHashtag = true).accepted,
        )
    }

    @Test
    fun `parent copy and near echo are rejected`() {
        val parent = "今日のラーメン、スープが濃くて最高だった"
        assertEquals(
            "PARENT_ECHO",
            GeneratedTextGuard.inspect(parent, emptyList(), parentText = parent).reason,
        )
        assertFalse(
            GeneratedTextGuard.inspect(
                "今日のラーメン、スープが濃くて最高だったよね",
                emptyList(),
                parentText = parent,
            ).accepted,
        )
    }

    @Test
    fun `repeated catchphrase and same-archetype template are rejected`() {
        val recent = listOf("うわっwww 急にゲームの話で盛り上がろうぜ〜")
        assertFalse(
            GeneratedTextGuard.inspect(
                "うわっwww 急にアニメの話で盛り上がろうぜ〜",
                recent,
            ).accepted,
        )
        val ownRecent = listOf("返金レベルだろこれ。本部に言うわ。")
        assertFalse(
            GeneratedTextGuard.inspect("返金レベルだろこれ。本部に言うわ。", ownRecent).accepted,
        )
    }

    @Test
    fun `distinct casual post passes`() {
        assertTrue(
            GeneratedTextGuard.inspect(
                "電車混みすぎてスマホも開けんかった",
                listOf("今日のラーメンうまかった", "雨やんでよかった"),
            ).accepted,
        )
    }

    @Test
    fun `casual register is the default and polite is a minority`() {
        var polite = 0
        var casual = 0
        for (i in 0 until 200) {
            when (PostStylePlanner.registerFor("ai_$i", "GENERAL")) {
                SpeechRegister.POLITE -> polite++
                SpeechRegister.CASUAL -> casual++
                SpeechRegister.MIXED -> Unit
            }
        }
        assertTrue("casual=$casual polite=$polite", casual > polite * 3)
        assertEquals(
            SpeechRegister.CASUAL,
            PostStylePlanner.registerFor("ai_0", "SPICE_COMPLAINER"),
        )
    }

    @Test
    fun `voice guidance differs per resident and is stable`() {
        val voices = (0 until 50).map { PostStylePlanner.voiceGuidanceFor("ai_$it") }.toSet()
        assertTrue(voices.size > 10)
        assertEquals(
            PostStylePlanner.voiceGuidanceFor("ai_42"),
            PostStylePlanner.voiceGuidanceFor("ai_42"),
        )
    }

    @Test
    fun `hashtag allowance is rare`() {
        var allowed = 0
        val random = Random(7)
        repeat(1000) { i ->
            val plan = PostStylePlanner.plan("ai_${i % 100}", "GENERAL", isReply = false, random = random)
            if (plan.allowHashtag) allowed++
        }
        assertTrue("allowed=$allowed/1000", allowed < 50)
    }

    @Test
    fun `real streamer and brand names are blocked`() {
        assertTrue(PersonaNameGuard.isBlocked("ねこくん.dev", "nekokun_dev"))
        assertTrue(PersonaNameGuard.isBlocked("ヒカキン", "hikakin"))
        assertFalse(PersonaNameGuard.isBlocked("もっちー@珈琲", "mocchi_coffee"))
        assertFalse(PersonaNameGuard.isBlocked("ゆきまる", "yukimaru_3"))
    }
}
