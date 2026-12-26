package io.github.gdevenyi.claudeusage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

class DailyTargetTest {
    private val zone = ZoneOffset.UTC

    private fun ms(year: Int, month: Int, day: Int, hour: Int, min: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, min).toInstant(zone).toEpochMilli()

    @Test
    fun secondWorkdayOfFiveUsesEvenShareFromMidnight() {
        // Window Mon 2026-10-05 00:00 -> Mon 2026-10-12 00:00 UTC (5 workdays Mon..Fri).
        val reset = Instant.ofEpochMilli(ms(2026, 10, 12, 0))
        val now = ms(2026, 10, 6, 15) // Tuesday 15:00
        val samples = listOf(
            History.Point(ms(2026, 10, 5, 23, 30), 20.0, reset.toEpochMilli()), // 30m before midnight
            History.Point(ms(2026, 10, 6, 10, 0), 25.0, reset.toEpochMilli()),
        )
        val r = DailyTarget.compute(reset, weeklyUsed = 30.0, samples, DailyTarget.DAYS_MON_FRI, now, zone)!!
        // Target by end of Tuesday = 40%. Start of Tuesday = 20%. Used today = 10 of 20 -> 50%.
        assertEquals(40.0, r.target, 0.01)
        assertEquals(50.0, r.pct, 0.01)
        assertEquals(10.0, r.leftToday, 0.01)
        assertEquals(4, r.workdaysLeft)
        assertFalse(r.idle)
        assertNull(r.since)
    }

    @Test
    fun overshootPastTargetCountsInWorkdayShares() {
        val reset = Instant.ofEpochMilli(ms(2026, 10, 12, 0))
        val now = ms(2026, 10, 6, 15) // Tuesday (target 40%, share 20%)
        val r = DailyTarget.compute(reset, weeklyUsed = 50.0, emptyList(), DailyTarget.DAYS_MON_FRI, now, zone)!!
        assertEquals(150.0, r.pct, 0.01)
        assertEquals(0.0, r.leftToday, 0.01)
    }

    @Test
    fun missingMidnightSampleWithGrowthCountsFromFirstSampleToday() {
        val reset = Instant.ofEpochMilli(ms(2026, 10, 12, 0))
        val now = ms(2026, 10, 6, 15)
        val firstTodayTs = ms(2026, 10, 6, 9, 15)
        val samples = listOf(
            // Old sample from 18:00 yesterday (>1h before midnight) with lower usage than today's first
            History.Point(ms(2026, 10, 5, 18, 0), 10.0, reset.toEpochMilli()),
            History.Point(firstTodayTs, 20.0, reset.toEpochMilli()),
        )
        val r = DailyTarget.compute(reset, weeklyUsed = 30.0, samples, DailyTarget.DAYS_MON_FRI, now, zone)!!
        assertEquals(firstTodayTs, r.since)
        assertEquals(50.0, r.pct, 0.01)
    }

    @Test
    fun idleDayOffWhenTargetAlreadyReachedAndNothingUsedToday() {
        val reset = Instant.ofEpochMilli(ms(2026, 10, 12, 0))
        val now = ms(2026, 10, 10, 14) // Saturday 14:00 (all 5 workdays done -> target 100%)
        val samples = listOf(
            History.Point(ms(2026, 10, 9, 23, 30), 100.0, reset.toEpochMilli()),
        )
        val r = DailyTarget.compute(reset, weeklyUsed = 100.0, samples, DailyTarget.DAYS_MON_FRI, now, zone)!!
        assertTrue(r.idle)
        assertEquals(0.0, r.pct, 0.01)
        assertEquals("—", Fmt.todayText(r, showRemaining = false))
    }

    @Test
    fun everyDayScheduleUsesSevenDays() {
        val reset = Instant.ofEpochMilli(ms(2026, 10, 12, 0))
        val now = ms(2026, 10, 5, 15) // Monday (day 1 of 7)
        val r = DailyTarget.compute(reset, weeklyUsed = 0.0, emptyList(), DailyTarget.DAYS_ALL, now, zone)!!
        assertEquals(100.0 / 7.0, r.target, 0.01)
        assertEquals(7, r.workdaysLeft)
    }

    @Test
    fun pastResetRollsToNextWindowWithZeroUsed() {
        val oldReset = Instant.ofEpochMilli(ms(2026, 10, 12, 0))
        val now = ms(2026, 10, 12, 10) // Monday 10:00 in next window
        val r = DailyTarget.compute(oldReset, weeklyUsed = 90.0, emptyList(), DailyTarget.DAYS_MON_FRI, now, zone)
        assertNotNull(r)
        assertEquals(0.0, r!!.weeklyUsed, 0.01)
        assertEquals(0.0, r.pct, 0.01)
        assertEquals(20.0, r.target, 0.01)
    }
}
