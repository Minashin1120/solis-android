package com.solis.sns.core.time

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

interface Clock {
    fun nowMs(): Long
    fun currentHourOfDay(): Int
    fun todayDateKey(): String

    /** Device timezone used to render wall-clock time for prompts. */
    fun zoneId(): ZoneId = ZoneId.systemDefault()
}

class SystemClock(
    private val zone: ZoneId = ZoneId.systemDefault(),
) : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()

    override fun zoneId(): ZoneId = zone

    override fun currentHourOfDay(): Int =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs()), zone).hour

    override fun todayDateKey(): String =
        Instant.ofEpochMilli(nowMs()).atZone(zone).toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)
}

class FakeClock(
    private var currentMs: Long,
    private val zone: ZoneId = ZoneId.of("Asia/Tokyo"),
) : Clock {
    override fun nowMs(): Long = currentMs

    override fun zoneId(): ZoneId = zone

    override fun currentHourOfDay(): Int =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(currentMs), zone).hour

    override fun todayDateKey(): String =
        Instant.ofEpochMilli(currentMs).atZone(zone).toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)

    fun advanceMs(deltaMs: Long) {
        currentMs += deltaMs
    }

    fun setMs(epochMs: Long) {
        currentMs = epochMs
    }
}
