package io.github.gdevenyi.claudeusage

import android.content.Context
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Daily target ("Today" meter): spreads the 7-day weekly limit evenly over
 * the workdays of the weekly window (Mon–Fri, Sun–Thu, or every day).
 *
 * Today's allowance is the cumulative target by end of today minus the weekly
 * usage at the start of the day, so the meter starts at 0% each morning and
 * reaches 100% when weekly usage hits today's target.
 *
 * Kept free of Android types (except the [forCurrent] helper) so a JVM test
 * can verify every edge case deterministically.
 */
object DailyTarget {
    const val DAYS_MON_FRI = "mon-fri"
    const val DAYS_SUN_THU = "sun-thu"
    const val DAYS_ALL = "all"

    data class Result(
        val target: Double,
        val pct: Double,
        val idle: Boolean,
        val weeklyUsed: Double,
        val leftToday: Double,
        val since: Long?,
        val workdaysLeft: Int,
    )

    fun compute(
        weeklyResetsAt: Instant?,
        weeklyUsed: Double,
        weeklySamples: List<History.Point>,
        days: String = DAYS_MON_FRI,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Result? {
        weeklyResetsAt ?: return null
        val week = History.WEEKLY_MS
        var end = weeklyResetsAt.toEpochMilli()
        var used = weeklyUsed
        if (nowMs >= end) {
            end += ((nowMs - end) / week + 1L) * week
            used = 0.0
        }
        val start = end - week
        if (nowMs < start) return null

        fun counts(d: LocalDate): Boolean {
            val noon = d.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            val workday = when (days) {
                DAYS_ALL -> true
                DAYS_SUN_THU -> d.dayOfWeek != DayOfWeek.FRIDAY && d.dayOfWeek != DayOfWeek.SATURDAY
                else -> d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY
            }
            return workday && noon >= start && noon < end
        }

        val firstDate = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        val todayDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val todayMidnight = todayDate.atStartOfDay(zone).toInstant().toEpochMilli()

        var total = 0
        var done = 0
        for (i in -1..8) {
            val d = firstDate.plusDays(i.toLong())
            if (!counts(d)) continue
            total++
            if (!d.isAfter(todayDate)) done++
        }
        if (total == 0) return null

        val share = 100.0 / total
        val target = maxOf(done, 1) * share
        val dayStart = maxOf(todayMidnight, start)

        var startUsed = 0.0
        var since: Long? = null
        if (dayStart > start) {
            var beforeMidnight: History.Point? = null
            var firstToday: History.Point? = null
            for (j in weeklySamples.lastIndex downTo 0) {
                val sample = weeklySamples[j]
                if (sample.t < start || sample.t > nowMs) continue
                if (sample.t <= dayStart) {
                    beforeMidnight = sample
                    break
                }
                firstToday = sample
            }
            val firstUsed = firstToday?.p ?: used
            if (beforeMidnight != null &&
                (dayStart - beforeMidnight.t <= 3600_000L || beforeMidnight.p >= firstUsed)
            ) {
                startUsed = beforeMidnight.p
            } else {
                startUsed = firstUsed
                if (firstToday != null) since = firstToday.t
            }
        }
        startUsed = minOf(startUsed, used)

        val todayCounts = counts(todayDate)
        val idle = !todayCounts && startUsed >= target && used <= startUsed
        val pct = when {
            idle -> 0.0
            used >= target -> 100.0 + (used - target) / share * 100.0
            else -> (used - startUsed) / (target - startUsed) * 100.0
        }
        return Result(
            target = target,
            pct = pct,
            idle = idle,
            weeklyUsed = used,
            leftToday = maxOf(0.0, target - used),
            since = since,
            workdaysLeft = total - done + if (todayCounts) 1 else 0,
        )
    }

    /** Traffic-light colour for an active Today meter (green <=75%, amber <=100%, red >=100%). */
    fun colorRes(r: Result): Int = Severity.colorForLevel(Severity.level(r.pct, "", 100.0))

    fun forCurrent(
        ctx: Context,
        d: Usage.Data?,
        nowMs: Long = System.currentTimeMillis(),
    ): Result? {
        val store = Store(ctx)
        if (!store.dailyTargetEnabled) return null
        val weekly = d?.weekly ?: return null
        val samples = History.readAll(ctx)["weekly"].orEmpty()
        return compute(weekly.resetsAt, weekly.pct, samples, store.dailyTargetDays, nowMs)
    }
}
