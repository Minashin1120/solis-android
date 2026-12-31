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
}

class SystemClock(
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()

    override fun currentHourOfDay(): Int =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs()), zoneId).hour

    override fun todayDateKey(): String =
        Instant.ofEpochMilli(nowMs()).atZone(zoneId).toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)
}

class FakeClock(
    private var currentMs: Long,
    private val zoneId: ZoneId = ZoneId.of("Asia/Tokyo"),
) : Clock {
    override fun nowMs(): Long = currentMs

    override fun currentHourOfDay(): Int =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(currentMs), zoneId).hour

    override fun todayDateKey(): String =
        Instant.ofEpochMilli(currentMs).atZone(zoneId).toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)

    fun advanceMs(deltaMs: Long) {
        currentMs += deltaMs
    }

    fun setMs(epochMs: Long) {
        currentMs = epochMs
    }
}
