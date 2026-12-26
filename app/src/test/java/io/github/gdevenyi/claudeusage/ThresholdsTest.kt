package io.github.gdevenyi.claudeusage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ThresholdsTest {
    private val now = 1_700_000_000_000L

    private fun data(
        sessionPct: Double? = null,
        sessionReset: Instant? = Instant.ofEpochMilli(now + History.SESSION_MS / 2),
        weeklyPct: Double? = null,
        weeklyReset: Instant? = Instant.ofEpochMilli(now + History.WEEKLY_MS / 2),
        extra: Usage.Extra? = null,
    ) = Usage.Data(
        session = sessionPct?.let { Usage.Window(it, sessionReset, group = "session") },
        weekly = weeklyPct?.let { Usage.Window(it, weeklyReset, group = "weekly") },
        scoped = emptyList(),
        fetchedAt = now,
        extra = extra,
    )

    @Test
    fun firesOncePerThresholdAndSuppressesOnPaceBelow90() {
        // 50% of session elapsed: 50% usage is on pace, so timeAware suppresses it.
        val e1 = Thresholds.evaluate(data(sessionPct = 50.0), emptyMap(), timeAware = true, nowMs = now)
        assertTrue(e1.alerts.isEmpty())
        assertEquals(50, e1.nextState["session"])

        // 82% usage is well ahead of 50% elapsed -> alerts.
        val e2 = Thresholds.evaluate(data(sessionPct = 82.0), e1.nextState, timeAware = true, nowMs = now)
        assertEquals(1, e2.alerts.size)
        val a2 = e2.alerts.single() as Thresholds.Alert.Crossed
        assertEquals("session", a2.field)
        assertEquals(82, a2.pct)

        // Same threshold again -> silent.
        val e3 = Thresholds.evaluate(data(sessionPct = 85.0), e2.nextState, timeAware = true, nowMs = now)
        assertTrue(e3.alerts.isEmpty())

        // 96% always alerts even if 98% of window elapsed.
        val almostDone = Instant.ofEpochMilli(now + History.SESSION_MS / 50)
        val e4 = Thresholds.evaluate(
            data(sessionPct = 96.0, sessionReset = almostDone),
            e3.nextState,
            timeAware = true,
            nowMs = now,
        )
        assertEquals(1, e4.alerts.size)
        assertEquals(96, (e4.alerts.single() as Thresholds.Alert.Crossed).pct)
    }

    @Test
    fun fixedModeAlertsAt50AndSkipsIdleSession() {
        val e1 = Thresholds.evaluate(data(sessionPct = 50.0), emptyMap(), timeAware = false, nowMs = now)
        assertEquals(1, e1.alerts.size)

        // Idle session (no resets_at) never alerts.
        val idle = Thresholds.evaluate(
            data(sessionPct = 95.0, sessionReset = null),
            emptyMap(),
            timeAware = false,
            nowMs = now,
        )
        assertTrue(idle.alerts.isEmpty())
    }

    @Test
    fun resetNoticeFiresAfterHighUsageDropsBelow20() {
        val prev = mapOf("session" to 95, "weekly" to 95)
        val e1 = Thresholds.evaluate(
            data(sessionPct = 5.0, weeklyPct = 10.0),
            prev,
            timeAware = true,
            includeSessionReset = false,
            nowMs = now,
        )
        assertEquals(listOf("weekly"), e1.alerts.filterIsInstance<Thresholds.Alert.Reset>().map { it.field })
        assertEquals(0, e1.nextState["session"])
        assertEquals(0, e1.nextState["weekly"])

        // When ongoing notification is off, session reset alert is included too.
        val e2 = Thresholds.evaluate(
            data(sessionPct = 5.0),
            mapOf("session" to 95),
            timeAware = true,
            includeSessionReset = true,
            nowMs = now,
        )
        assertEquals(listOf("session"), e2.alerts.filterIsInstance<Thresholds.Alert.Reset>().map { it.field })
    }

    @Test
    fun extraUsageAlertsOnlyWhenCappedAndEnabled() {
        val capped = Usage.Extra(used = 4200.0, limit = 5000.0, currency = "USD", decimals = 2, enabled = true, disabledReason = "")
        val unlimited = Usage.Extra(used = 4200.0, limit = 0.0, currency = "USD", decimals = 2, enabled = true, disabledReason = "", unlimited = true)

        val e1 = Thresholds.evaluate(data(extra = capped), emptyMap(), timeAware = true, nowMs = now)
        assertEquals(1, e1.alerts.size)
        assertEquals("extra", e1.alerts.single().field)

        val e2 = Thresholds.evaluate(data(extra = unlimited), emptyMap(), timeAware = true, nowMs = now)
        assertTrue(e2.alerts.isEmpty())
    }

    @Test
    fun stateRoundTripsThroughJson() {
        val state = mapOf("session" to 80, "weekly" to 95, "extra" to 50)
        assertEquals(state, Thresholds.parseState(Thresholds.serializeState(state)))
    }
}
