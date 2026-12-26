package io.github.gdevenyi.claudeusage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FmtTest {
    private val weekly = Instant.parse("2026-10-12T09:00:00Z")

    @Test
    fun modelResetWithinAMinuteIsTheWeeklyOne() {
        assertNull(Fmt.ownReset(weekly.plusSeconds(40), weekly))
        assertNull(Fmt.ownReset(null, weekly))
        assertNull(Fmt.ownResetNote(weekly.plusSeconds(40), weekly))
    }

    @Test
    fun modelResetApartFromWeeklyIsShown() {
        val own = weekly.minusSeconds(3 * 86400)
        assertEquals(own, Fmt.ownReset(own, weekly))
        assertEquals(own, Fmt.ownReset(own, null))
        assertNotNull(Fmt.ownResetNote(own, weekly))
    }

    @Test
    fun showRemainingFlipsNumbersAndProgress() {
        assertEquals(47, Fmt.shownPct(53.0, showRemaining = true))
        assertEquals(53, Fmt.shownPct(53.0, showRemaining = false))
        assertEquals(0, Fmt.shownPct(125.0, showRemaining = true))
        assertEquals(100, Fmt.shownProgress(125.0, showRemaining = false))
        assertEquals(0, Fmt.shownProgress(125.0, showRemaining = true))
    }

    @Test
    fun resetLineUsesIdleTextWhenWindowHasNotStarted() {
        assertEquals("Not started", Fmt.resetLine(null, false, detailed = true, idleText = "Not started"))
        assertEquals("—", Fmt.resetLine(null, true, detailed = false))
    }

    @Test
    fun statusFooterReflectsRateLimitAndNetworkState() {
        val now = System.currentTimeMillis()
        val data = Usage.Data(null, null, emptyList(), fetchedAt = now - 60_000)
        val rl = Fmt.statusFooter(data, "rate_limited", now + 5 * 60_000, now)
        assertTrue(rl.startsWith("Rate limited · retry in 5m"))
        val net = Fmt.statusFooter(data, "network", 0L, now)
        assertTrue(net.startsWith("Offline · updated"))
        val ok = Fmt.statusFooter(data, "", 0L, now, tapHint = true)
        assertTrue(ok.startsWith("Updated ") && ok.endsWith(" · tap to open"))
    }
}
