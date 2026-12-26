package io.github.gdevenyi.claudeusage

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class SeverityTest {
    @Test
    fun percentSetsTheLevel() {
        assertEquals(0, Severity.level(49, ""))
        assertEquals(1, Severity.level(50, "normal"))
        assertEquals(2, Severity.level(80, "normal"))
    }

    @Test
    fun serverSeverityWhitelistOnlyRaisesKnownValues() {
        assertEquals(1, Severity.level(10, "warning"))
        assertEquals(1, Severity.level(10, "WARNING"))
        assertEquals(2, Severity.level(10, "critical"))
        assertEquals(2, Severity.level(10, "exceeded"))
        assertEquals(2, Severity.level(10, "Exceeded"))
        assertEquals(2, Severity.level(90, "warning"))
        // Unknown future benign values stay at 0 so local thresholds apply.
        assertEquals(0, Severity.level(10, "info"))
        assertEquals(0, Severity.level(10, "ok"))
        assertEquals(0, Severity.level(10, "low"))
        assertEquals(1, Severity.level(55, "info"))
    }

    @Test
    fun timeProportionalThresholdsCompareAgainstElapsedTime() {
        // 50% of window elapsed: <=37.5% ok, >37.5%..50% warn, >50% crit.
        assertEquals(0, Severity.level(37.5, "", 50.0))
        assertEquals(1, Severity.level(38.0, "", 50.0))
        assertEquals(1, Severity.level(50.0, "", 50.0))
        assertEquals(2, Severity.level(50.5, "", 50.0))
        assertEquals(2, Severity.level(100.0, "", 100.0))
        // Server severity still raises time-proportional level.
        assertEquals(1, Severity.level(10.0, "warning", 80.0))
        assertEquals(2, Severity.level(10.0, "critical", 80.0))
    }

    @Test
    fun elapsedPctAndModelOwnWindow() {
        val now = 1_700_000_000_000L
        val sessionReset = Instant.ofEpochMilli(now + History.SESSION_MS / 2)
        val weeklyReset = Instant.ofEpochMilli(now + History.WEEKLY_MS * 3 / 4)

        assertEquals(50.0, Severity.elapsedPct(sessionReset, History.SESSION_MS, now), 0.01)
        assertEquals(25.0, Severity.elapsedPct(weeklyReset, History.WEEKLY_MS, now), 0.01)
        assertEquals(-1.0, Severity.elapsedPct(null, History.SESSION_MS, now), 0.0)
        assertEquals(-1.0, Severity.elapsedPct(Instant.ofEpochMilli(now - 1000), History.SESSION_MS, now), 0.0)

        // Model with group == "session" uses the 5h period; weekly falls back when resetsAt is null.
        val sessionScoped = Usage.Window(30.0, sessionReset, group = "session")
        val noResetScoped = Usage.Window(30.0, null, group = "weekly")
        assertEquals(50.0, Severity.windowTimePct(sessionScoped, weeklyReset, History.WEEKLY_MS, now), 0.01)
        assertEquals(25.0, Severity.windowTimePct(noResetScoped, weeklyReset, History.WEEKLY_MS, now), 0.01)
    }
}
