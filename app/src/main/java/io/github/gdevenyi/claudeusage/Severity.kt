package io.github.gdevenyi.claudeusage

import java.time.Instant

/**
 * Traffic-light level of a window: 0 = ok, 1 = warn, 2 = crit.
 * Supports fixed thresholds (<50 / <80 / >=80) and time-proportional
 * thresholds against elapsed window time. The server's own `severity`
 * can only raise the level, never lower it.
 * Kept free of Android types so a JVM test can run it.
 */
object Severity {
    /**
     * Elapsed fraction (0..100) of a quota window ending at [resetsAt],
     * or -1.0 when unknown, already elapsed, or outside [periodMs].
     */
    fun elapsedPct(
        resetsAt: Instant?,
        periodMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Double {
        resetsAt ?: return -1.0
        if (periodMs <= 0L) return -1.0
        val remaining = resetsAt.toEpochMilli() - nowMs
        if (remaining <= 0L || remaining > periodMs) return -1.0
        return ((periodMs - remaining).toDouble() / periodMs * 100.0).coerceIn(0.0, 100.0)
    }

    /**
     * Elapsed-time percentage for [w], using its own reset time and window
     * length (`5h` for `group == "session"`, `7d` otherwise) when present,
     * falling back to [fallbackResetsAt] / [fallbackPeriodMs].
     */
    fun windowTimePct(
        w: Usage.Window?,
        fallbackResetsAt: Instant? = null,
        fallbackPeriodMs: Long = History.WEEKLY_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): Double {
        if (w?.resetsAt != null) {
            val period = if (w.group.isNotEmpty()) w.periodMs else fallbackPeriodMs
            return elapsedPct(w.resetsAt, period, nowMs)
        }
        return elapsedPct(fallbackResetsAt, fallbackPeriodMs, nowMs)
    }

    fun level(pct: Int, severity: String): Int = level(pct.toDouble(), severity, -1.0)

    fun level(pct: Double, severity: String = "", timePct: Double = -1.0): Int {
        val byPct = if (timePct < 0.0) {
            when {
                pct < 50.0 -> 0
                pct < 80.0 -> 1
                else -> 2
            }
        } else {
            when {
                pct >= 100.0 || pct > timePct -> 2
                pct > timePct * 0.75 -> 1
                else -> 0
            }
        }
        return maxOf(byPct, serverLevel(severity))
    }

    // Whitelist known elevated server severities case-insensitively so future
    // benign values (e.g. "info", "ok") cannot turn meters red.
    internal fun serverLevel(severity: String): Int = when (severity.lowercase()) {
        "warning" -> 1
        "critical", "exceeded" -> 2
        else -> 0
    }

    /** The colour resource for a window, per theme via values-night. */
    fun colorRes(
        w: Usage.Window?,
        timeAware: Boolean = false,
        fallbackPeriodMs: Long = History.WEEKLY_MS,
        fallbackResetsAt: Instant? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        val pct = w?.pct ?: 0.0
        val timePct = if (timeAware) {
            windowTimePct(w, fallbackResetsAt, fallbackPeriodMs, nowMs)
        } else {
            -1.0
        }
        return colorForLevel(level(pct, w?.severity.orEmpty(), timePct))
    }

    fun colorForLevel(level: Int): Int = when (level) {
        0 -> R.color.usage_ok
        1 -> R.color.usage_warn
        else -> R.color.usage_crit
    }
}
