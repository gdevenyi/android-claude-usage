package io.github.gdevenyi.claudeusage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceStatusTest {
    @Test
    fun operationalAndMaintenanceAreNotProblems() {
        val raw = """
            {
              "components": [
                {"name": "Claude Code", "status": "operational"},
                {"name": "Claude API (api.anthropic.com)", "status": "under_maintenance"},
                {"name": "claude.ai", "status": "major_outage"}
              ],
              "incidents": [
                {"name": "Web outage", "components": [{"name": "claude.ai"}]}
              ]
            }
        """.trimIndent()
        val s = ServiceStatus.parse(raw, 1000L)!!
        assertFalse(s.hasProblem)
        assertFalse(s.isOutage)
        assertEquals("", s.incident)
    }

    @Test
    fun groupsSameStatusComponentsAndFindsMatchingIncident() {
        val raw = """
            {
              "components": [
                {"name": "Claude API (api.anthropic.com)", "status": "major_outage"},
                {"name": "Claude Code", "status": "major_outage"}
              ],
              "incidents": [
                {"name": "Unrelated incident", "components": [{"name": "Console"}]},
                {"name": "Elevated API errors", "components": [{"name": "Claude Code"}]}
              ]
            }
        """.trimIndent()
        val s = ServiceStatus.parse(raw, 1000L)!!
        assertTrue(s.hasProblem)
        assertTrue(s.isOutage)
        assertEquals(1, s.issues.size)
        assertEquals("Claude API, Claude Code", s.issues.single().name)
        assertEquals(listOf("Claude API, Claude Code: Major outage"), s.summaryLines())
        assertEquals("Elevated API errors", s.incident)
    }

    @Test
    fun degradedIsProblemButNotOutageAndFreshnessExpires() {
        val raw = """
            {
              "components": [
                {"name": "Claude Code", "status": "degraded_performance"}
              ],
              "incidents": []
            }
        """.trimIndent()
        val checkedAt = 10_000_000L
        val s = ServiceStatus.parse(raw, checkedAt)!!
        assertTrue(s.hasProblem)
        assertFalse(s.isOutage)
        assertEquals("Claude Code: Degraded performance", s.compactLine())
        // At 15 min interval, max age is 45 min.
        assertTrue(s.isFresh(checkedAt + 44 * 60_000L, intervalMin = 15))
        assertFalse(s.isFresh(checkedAt + 46 * 60_000L, intervalMin = 15))
    }
}
