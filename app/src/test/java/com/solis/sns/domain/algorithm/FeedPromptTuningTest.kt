package com.solis.sns.domain.algorithm

import com.solis.sns.data.local.entity.AccountEntity
import com.solis.sns.data.local.entity.PostEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedPromptTuningTest {

    private val now = 10_000_000_000L

    private fun account(id: String) = AccountEntity(
        id = id,
        handle = id,
        displayName = id,
        bio = "",
        isHumanOwner = false,
        archetypeCategory = "GENERAL",
        createdAt = 1_000L,
    )

    private fun scored(id: String, content: String, score: Double, authorId: String = "a1") =
        ScoredPost(
            post = PostEntity(
                id = id,
                authorId = authorId,
                content = content,
                createdAt = now - 3_600_000L,
            ),
            analysis = null,
            author = account(authorId),
            score = score,
        )

    @Test
    fun `parseReply clamps values and drops invalid categories`() {
        val state = FeedPromptTuning.parseReply(
            text = """前置き {"summaryJa":"コーヒーをたまに","durationHours":99999,
                "rules":[{"keywords":["コーヒー","カフェ"],"categories":["食事","存在しない"],
                "mode":"BOOST","strength":5.0,"targetSharePercent":500}]} 後置き""",
            sourcePrompt = "コーヒーの投稿をたまーに見せて",
            nowMs = now,
        )
        assertNotNull(state)
        val rule = state!!.rules.single()
        assertEquals(listOf("食事"), rule.categories)
        assertEquals(1.0, rule.strength, 0.0)
        assertEquals(100, rule.targetSharePercent)
        assertEquals(now + 720 * 3_600_000L, state.expiresAtMs)
    }

    @Test
    fun `parseReply clearAll and garbage`() {
        val cleared = FeedPromptTuning.parseReply(
            """{"clearAll":true,"rules":[]}""", "元に戻して", now,
        )
        assertNotNull(cleared)
        assertTrue(cleared!!.rules.isEmpty())
        assertNull(FeedPromptTuning.parseReply("JSONではない", "x", now))
        assertNull(
            FeedPromptTuning.parseReply(
                """{"rules":[{"keywords":[],"mode":"BOOST"}]}""", "x", now,
            ),
        )
    }

    @Test
    fun `no duration means permanent and prompt duration is honoured`() {
        val permanent = FeedPromptTuning.parseReply(
            """{"summaryJa":"猫多め","durationHours":null,
                "rules":[{"keywords":["猫"],"mode":"BOOST"}]}""",
            "猫を多めに",
            now,
        )
        assertNotNull(permanent)
        assertEquals(0L, permanent!!.expiresAtMs)
        assertTrue(permanent.isActive(now + 10L * 365 * 24 * 3_600_000L))
        assertEquals(listOf("猫多め"), permanent.describeJa(now))

        val week = FeedPromptTuning.parseReply(
            """{"summaryJa":"猫多め","durationHours":168,
                "rules":[{"keywords":["猫"],"mode":"BOOST"}]}""",
            "猫を多めに。1週間だけ",
            now,
        )
        assertEquals(now + 168 * 3_600_000L, week!!.expiresAtMs)
        assertTrue(FeedPromptTuning.systemPrompt().contains("1週間"))
        // Tuning accumulates: existing rules are fed back numbered so
        // the model can add, replace, or remove individual rules.
        val prompt = FeedPromptTuning.userPrompt("犬を多めに", week, now)
        assertTrue(prompt.contains("既存ルール:"))
        assertTrue(prompt.contains("0:"))
        assertTrue(prompt.contains("指示・質問: 犬を多めに"))
        // Expiry must be visible to the model so questions about
        // time-limited rules can be answered from the prompt.
        assertTrue(prompt.contains("期限付き: あと約7日"))
        assertTrue(FeedPromptTuning.systemPrompt().contains("疑問形"))
        assertTrue(FeedPromptTuning.systemPrompt().contains("「1時間だけ」=1"))
    }

    @Test
    fun `only mode keeps matching posts only`() {
        val ranked = listOf(
            scored("1", "猫がかわいい", 3.0),
            scored("2", "コーヒーうまい", 2.0),
            scored("3", "うちの猫", 1.0),
        )
        val state = FeedTuningState(
            rules = listOf(
                FeedTuningRule(keywords = listOf("猫"), mode = FeedTuningMode.ONLY),
            ),
            updatedAtMs = now,
        )
        val result = FeedPromptTuning.apply(ranked, state, now)
        assertEquals(listOf("1", "3"), result.map { it.post.id })
    }

    @Test
    fun `parseAnswer returns null when removeRuleIndexes is non-empty even with answerJa`() {
        val replyJson = """{"summaryJa":"ルールを削除","answerJa":"0番のルールを外します","removeRuleIndexes":[0],"rules":[]}"""
        assertNull(FeedPromptTuning.parseAnswer(replyJson))
        val existing = FeedTuningState(
            rules = listOf(FeedTuningRule(keywords = listOf("猫"), mode = FeedTuningMode.BOOST)),
            updatedAtMs = now,
        )
        val parsed = FeedPromptTuning.parseReply(replyJson, "猫のルールを消して", now, existing)
        assertNotNull(parsed)
        assertTrue(parsed!!.rules.isEmpty())
    }

    @Test
    fun `exclude and suppress bend ranking`() {
        val ranked = listOf(
            scored("1", "愚痴ばかり", 3.0),
            scored("2", "今日はいい天気", 2.0),
        )
        val exclude = FeedTuningState(
            rules = listOf(
                FeedTuningRule(keywords = listOf("愚痴"), mode = FeedTuningMode.EXCLUDE),
            ),
            updatedAtMs = now,
        )
        assertEquals(
            listOf("2"),
            FeedPromptTuning.apply(ranked, exclude, now).map { it.post.id },
        )
        val suppress = FeedTuningState(
            rules = listOf(
                FeedTuningRule(
                    keywords = listOf("愚痴"),
                    mode = FeedTuningMode.SUPPRESS,
                    strength = 1.0,
                ),
            ),
            updatedAtMs = now,
        )
        assertEquals(
            "2",
            FeedPromptTuning.apply(ranked, suppress, now).first().post.id,
        )
    }

    @Test
    fun `target share interleaves matching posts at roughly the requested frequency`() {
        val ranked = (1..200).map { i ->
            if (i % 2 == 0) {
                scored("c$i", "コーヒー $i", 100.0 - i)
            } else {
                scored("o$i", "日常 $i", 100.0 - i)
            }
        }
        val state = FeedTuningState(
            rules = listOf(
                FeedTuningRule(
                    keywords = listOf("コーヒー"),
                    mode = FeedTuningMode.BOOST,
                    targetSharePercent = 10,
                ),
            ),
            updatedAtMs = now,
        )
        val result = FeedPromptTuning.apply(ranked, state, now)
        val head = result.take(50)
        val coffeeInHead = head.count { it.post.content.contains("コーヒー") }
        assertEquals(5, coffeeInHead)
        // Evenly spaced, not clustered at the top.
        val positions = head.mapIndexedNotNull { index, scored ->
            index.takeIf { scored.post.content.contains("コーヒー") }
        }
        assertTrue(positions.first() >= 5)
    }

    @Test
    fun `expired tuning does not apply`() {
        val ranked = listOf(scored("1", "猫", 1.0), scored("2", "犬", 0.5))
        val state = FeedTuningState(
            rules = listOf(
                FeedTuningRule(
                    keywords = listOf("猫"),
                    mode = FeedTuningMode.ONLY,
                    expiresAtMs = now - 1L,
                ),
            ),
            updatedAtMs = now - 10_000L,
        )
        assertEquals(2, FeedPromptTuning.apply(ranked, state, now).size)
    }

    @Test
    fun `shortage detects only-rule with too few matches`() {
        val posts = listOf(
            PostEntity(id = "1", authorId = "a1", content = "コーヒー", createdAt = now),
            PostEntity(id = "2", authorId = "a1", content = "日常", createdAt = now),
        )
        val state = FeedTuningState(
            rules = listOf(
                FeedTuningRule(keywords = listOf("コーヒー"), mode = FeedTuningMode.ONLY),
            ),
            updatedAtMs = now,
        )
        val missing = FeedPromptTuning.shortage(
            posts = posts,
            analysesByPostId = emptyMap(),
            accountsById = mapOf("a1" to account("a1")),
            topicsOf = { emptyList() },
            state = state,
            nowMs = now,
        )
        assertEquals(1, missing.size)
        assertEquals("コーヒー", FeedPromptTuning.backfillTopicHint(missing.single()))
    }

    @Test
    fun `state encode decode round trip`() {
        val state = FeedTuningState(
            summaryJa = "猫だけ",
            sourcePrompt = "猫だけ見せて",
            rules = listOf(
                FeedTuningRule(keywords = listOf("猫"), mode = FeedTuningMode.ONLY),
            ),
            updatedAtMs = now,
        )
        assertEquals(state, FeedPromptTuning.decode(FeedPromptTuning.encode(state)))
        assertNull(FeedPromptTuning.decode(""))
        assertNull(FeedPromptTuning.decode("壊れたJSON"))
    }
}
