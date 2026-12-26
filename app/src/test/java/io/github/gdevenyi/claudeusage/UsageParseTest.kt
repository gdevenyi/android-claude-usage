package io.github.gdevenyi.claudeusage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Response bodies in the shape the live endpoint returns. */
class UsageParseTest {
    private val body = """
        {
          "limits": [
            {"kind": "session", "group": "session", "percent": 12.5, "resets_at": "2026-10-07T17:00:00+00:00",
             "severity": "normal", "is_active": true},
            {"kind": "weekly_all", "group": "weekly", "percent": 40, "resets_at": "2026-10-12T09:00:00+00:00",
             "severity": "warning", "is_active": false},
            {"kind": "weekly_scoped", "group": "weekly", "percent": 70, "resets_at": "2026-10-10T09:00:00+00:00",
             "scope": {"model": {"display_name": "Opus"}}}
          ],
          "seven_day_breakdown": {"rows": [
            {"key": "claude_code", "display_name": "Claude Code", "percent": 62},
            {"key": "chats", "percent": 38},
            {"key": "idle", "display_name": "Idle", "percent": 0}
          ]}
        }
    """.trimIndent()

    @Test
    fun limitsCarrySeverityActiveAndGroup() {
        val d = Usage.parse(body, 0)!!
        assertEquals(12.5, d.session!!.pct, 0.0)
        assertTrue(d.session!!.active)
        assertEquals("session", d.session!!.group)
        assertEquals("warning", d.weekly!!.severity)
        assertEquals("Opus", d.scoped.single().name)
        assertEquals("model", d.scoped.single().scope)
        assertEquals("weekly", d.scoped.single().window.group)
    }

    @Test
    fun nonModelScopesAndKindsAreParsed() {
        val raw = """
            {
              "limits": [
                {"kind": "weekly_all", "percent": 50, "resets_at": "2026-12-15T16:00:00Z"},
                {"kind": "weekly_scoped", "group": "session", "percent": 10, "resets_at": "2026-12-15T18:00:00Z",
                 "scope": {"model": null, "surface": {"display_name": "Cowork"}}},
                {"kind": "weekly_scoped", "percent": 4, "resets_at": null,
                 "scope": {"surface": "Claude Code"}},
                {"kind": "team_weekly", "percent": 15, "resets_at": null, "scope": null}
              ]
            }
        """.trimIndent()
        val d = Usage.parse(raw, 0)!!
        assertNull(d.session)
        assertEquals(listOf("Cowork", "Claude Code", "Team weekly"), d.scoped.map { it.name })
        assertEquals(listOf("surface", "surface", ""), d.scoped.map { it.scope })
        assertEquals(History.SESSION_MS, d.scoped[0].window.periodMs)
        assertEquals(History.WEEKLY_MS, d.scoped[1].window.periodMs)
    }

    @Test
    fun breakdownKeepsNonZeroRowsAndFallsBackToTheKey() {
        val d = Usage.parse(body, 0)!!
        assertEquals(listOf("Claude Code", "chats"), d.breakdown.map { it.name })
        assertEquals(62.0, d.breakdown.first().pct, 0.0)
    }

    @Test
    fun noBreakdownIsEmpty() {
        assertTrue(Usage.parse("{}", 0)!!.breakdown.isEmpty())
    }

    private fun extra(json: String) = Usage.parse("""{"extra_usage": $json}""", 0)!!.extra

    @Test
    fun extraUsageInTheAccountCurrency() {
        val e = extra(
            """{"is_enabled": true, "monthly_limit": 5000, "used_credits": 1240,
               "currency": "eur", "decimal_places": 2}"""
        )!!
        assertEquals("EUR", e.currency)
        assertEquals("12.40 EUR / 50.00 EUR", "${e.money(e.used)} / ${e.limitText()}")
        assertEquals(25, e.pct)
        assertFalse(e.unlimited)
        assertEquals("$3", Usage.Extra(3.0, 10.0, "USD", 0, true, "").money(3.0))
    }

    @Test
    fun extraUsageSupportsZeroDecimalCurrenciesAndUnlimited() {
        val jpy = extra("""{"is_enabled": true, "monthly_limit": 10000, "used_credits": 2500, "currency": "jpy"}""")!!
        assertEquals("JPY", jpy.currency)
        assertEquals(0, jpy.decimals)
        assertEquals("2500 JPY / 10000 JPY", "${jpy.money(jpy.used)} / ${jpy.limitText()}")

        val unlimited = extra("""{"is_enabled": true, "monthly_limit": null, "used_credits": 320, "currency": "EUR"}""")!!
        assertTrue(unlimited.enabled)
        assertTrue(unlimited.unlimited)
        assertEquals("3.20 EUR / Unlimited", "${unlimited.money(unlimited.used)} / ${unlimited.limitText()}")
    }

    @Test
    fun extraUsageShowsTheServerReasonButNotAUserChoice() {
        val disabled = extra("""{"is_enabled": false, "monthly_limit": 5000, "disabled_reason": "out_of_credits"}""")!!
        assertEquals("out_of_credits", disabled.disabledReason)
        assertEquals("Out of credits", disabled.formattedDisabledReason())
        assertEquals("Spend limit reached", Usage.formatDisabledReason("spend_limit_reached"))
        assertEquals("Billing disabled", Usage.formatDisabledReason("billing_disabled"))
        assertEquals("Custom reason", Usage.formatDisabledReason("custom_reason"))

        assertNull(extra("""{"is_enabled": false, "user_disabled": true, "monthly_limit": 5000,
                             "disabled_reason": "user"}"""))
        assertNull(extra("""{"is_enabled": true, "monthly_limit": 0}"""))
    }

    @Test
    fun rateLimitBackoffHonoursRetryAfterAndEscalates() {
        assertEquals(130_000L, Usage.rateLimitBackoffMs(1, retryAfterSec = 120))
        assertEquals(15 * 60_000L, Usage.rateLimitBackoffMs(1))
        assertEquals(30 * 60_000L, Usage.rateLimitBackoffMs(2))
        assertEquals(60 * 60_000L, Usage.rateLimitBackoffMs(3))
        assertEquals(60 * 60_000L, Usage.rateLimitBackoffMs(5))
    }
}
