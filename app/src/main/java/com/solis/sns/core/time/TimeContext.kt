package com.solis.sns.core.time

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Wall-clock context handed to LLM prompts. Without it a resident model
 * cannot tell night from morning or a fresh post from a day-old one, so
 * generation prompts carry the current date/time (device timezone), the
 * resident's fixed active hours and whether now is inside them, and a
 * relative age label on every post line.
 */
object TimeContext {

    private const val WEEKDAYS_JA = "月火水木金土日"

    /** e.g. "現在時刻: 2027年1月1日（金）02:29（Asia/Tokyo）" */
    fun currentLine(nowMs: Long, zoneId: ZoneId): String {
        val dt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val weekday = WEEKDAYS_JA[dt.dayOfWeek.value - 1]
        return "現在時刻: ${dt.year}年${dt.monthValue}月${dt.dayOfMonth}日（$weekday）" +
            "%02d:%02d".format(dt.hour, dt.minute) + "（${zoneId.id}）"
    }

    /**
     * Current time plus where it falls relative to the resident's fixed
     * active hours, so greetings and topics can match the time of day.
     */
    fun residentTimeLine(nowMs: Long, zoneId: ZoneId, activeHours: List<Int>): String {
        val hours = activeHours.filter { it in 0..23 }.distinct().sorted()
        if (hours.isEmpty()) {
            return currentLine(nowMs, zoneId) + "。あなたの活動時間帯は特に設定されていません。"
        }
        val currentHour = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId).hour
        val inside = currentHour in hours
        return currentLine(nowMs, zoneId) +
            "。あなたの活動時間帯は ${activeHoursLabel(hours)} で、今は活動時間帯の" +
            (if (inside) "中" else "外") +
            "です。時間帯に合わない挨拶や話題（深夜に「おはよう」など）は避けてください。"
    }

    /** Compresses hour lists into ranges, e.g. [8,9,10,18,19] -> "8時〜10時、18時〜19時". */
    fun activeHoursLabel(activeHours: List<Int>): String {
        val hours = activeHours.filter { it in 0..23 }.distinct().sorted()
        if (hours.isEmpty()) return "設定なし"
        val ranges = mutableListOf<IntRange>()
        var start = hours.first()
        var prev = hours.first()
        for (hour in hours.drop(1)) {
            if (hour == prev + 1) {
                prev = hour
            } else {
                ranges += start..prev
                start = hour
                prev = hour
            }
        }
        ranges += start..prev
        return ranges.joinToString("、") { range ->
            if (range.first == range.last) "${range.first}時" else "${range.first}時〜${range.last}時"
        }
    }

    /** Relative age of a post, e.g. "たった今" / "30分前" / "3時間前" / "2日前". */
    fun relativeAgeLabel(createdAtMs: Long, nowMs: Long): String {
        val diffMs = (nowMs - createdAtMs).coerceAtLeast(0L)
        val minutes = diffMs / 60_000L
        if (minutes < 1L) return "たった今"
        if (minutes < 60L) return "${minutes}分前"
        val hours = minutes / 60L
        if (hours < 24L) return "${hours}時間前"
        val days = hours / 24L
        if (days < 7L) return "${days}日前"
        if (days < 30L) return "${days / 7L}週間前"
        val months = days / 30L
        return if (months >= 12L) "1年以上前" else "${months}か月前"
    }
}
