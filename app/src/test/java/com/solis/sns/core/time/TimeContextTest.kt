package com.solis.sns.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TimeContextTest {

    private val tokyo: ZoneId = ZoneId.of("Asia/Tokyo")

    private fun ms(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, tokyo).toInstant().toEpochMilli()

    @Test
    fun `current line carries date weekday time and zone`() {
        // 2027-01-01 is a Friday.
        val line = TimeContext.currentLine(ms(2027, 1, 1, 2, 29), tokyo)
        assertEquals("現在時刻: 2027年1月1日（金）02:29（Asia/Tokyo）", line)
    }

    @Test
    fun `resident line says whether now is inside active hours`() {
        val night = TimeContext.residentTimeLine(
            ms(2027, 1, 1, 2, 29), tokyo, listOf(8, 9, 10, 18, 19, 20),
        )
        assertTrue(night.contains("活動時間帯は 8時〜10時、18時〜20時"))
        assertTrue(night.contains("活動時間帯の外"))
        val morning = TimeContext.residentTimeLine(
            ms(2027, 1, 1, 9, 0), tokyo, listOf(8, 9, 10),
        )
        assertTrue(morning.contains("活動時間帯の中"))
    }

    @Test
    fun `relative age labels scale from minutes to months`() {
        val now = ms(2027, 1, 10, 12, 0)
        assertEquals("たった今", TimeContext.relativeAgeLabel(now - 30_000L, now))
        assertEquals("30分前", TimeContext.relativeAgeLabel(now - 30 * 60_000L, now))
        assertEquals("3時間前", TimeContext.relativeAgeLabel(now - 3 * 3_600_000L, now))
        assertEquals("2日前", TimeContext.relativeAgeLabel(now - 2 * 86_400_000L, now))
        assertEquals("2週間前", TimeContext.relativeAgeLabel(now - 14 * 86_400_000L, now))
        assertEquals("1年以上前", TimeContext.relativeAgeLabel(now - 400 * 86_400_000L, now))
        assertEquals("たった今", TimeContext.relativeAgeLabel(now + 60_000L, now))
    }
}
