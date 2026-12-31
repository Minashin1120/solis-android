package com.solis.sns.domain.simulation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicDiversityTest {

    private val now = 100L * 86_400_000L
    private val hourMs = 3_600_000L

    private fun sample(topic: String, ageHours: Long = 0L) =
        TopicDiversity.TopicSample(listOf(topic, "cat:食事"), now - ageHours * hourMs)

    @Test
    fun `saturated topic is excluded from trends`() {
        // One topic dominates 8 of 12 recent posts: it is saturation, and
        // feeding it back as a trend would keep it alive forever.
        val samples = List(8) { sample("プリン") } +
            List(3) { sample("ラーメン") } +
            listOf(sample("散歩"))
        val trends = TopicDiversity.topTrends(samples, now)
        assertTrue("プリン" !in trends)
        assertTrue("ラーメン" in trends)
    }

    @Test
    fun `category tags never trend and rare topics do not either`() {
        val samples = List(3) { sample("ラーメン") } + List(2) { sample("散歩") } +
            List(4) { sample("話題$it") }
        val trends = TopicDiversity.topTrends(samples, now)
        assertEquals(listOf("ラーメン"), trends)
    }

    @Test
    fun `old topics decay out of trends`() {
        val samples = List(3) { sample("昔の話題", ageHours = 72) } +
            List(3) { sample("新しい話題", ageHours = 0) } +
            List(6) { sample("その他$it", ageHours = 1) }
        val trends = TopicDiversity.topTrends(samples, now)
        assertEquals("新しい話題", trends.first())
    }

    @Test
    fun `saturated topics in immediate context are avoided`() {
        val samples = List(5) { sample("プリン") } +
            listOf(sample("ラーメン"), sample("散歩"), sample("仕事"), sample("天気"), sample("音楽"))
        assertEquals(listOf("プリン"), TopicDiversity.saturatedTopics(samples))
    }

    @Test
    fun `generic category words are never avoided`() {
        val samples = List(6) {
            TopicDiversity.TopicSample(listOf("日常", "cat:日常"), now)
        } + List(4) { sample("話題$it") }
        assertTrue(TopicDiversity.saturatedTopics(samples).isEmpty())
    }

    @Test
    fun `empty context yields no trends or avoid topics`() {
        assertTrue(TopicDiversity.topTrends(emptyList(), now).isEmpty())
        assertTrue(TopicDiversity.saturatedTopics(emptyList()).isEmpty())
    }
}
