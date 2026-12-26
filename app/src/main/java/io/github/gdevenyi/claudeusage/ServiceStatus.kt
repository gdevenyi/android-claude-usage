package io.github.gdevenyi.claudeusage

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches and parses https://status.claude.com/api/v2/summary.json for the
 * components Claude subscription users rely on (Claude Code and Claude API).
 * Operational and scheduled maintenance states are ignored.
 */
object ServiceStatus {
    const val PAGE_URL = "https://status.claude.com"
    private const val SUMMARY_URL = "https://status.claude.com/api/v2/summary.json"
    private val WATCHED_COMPONENTS = setOf(
        "Claude Code",
        "Claude API (api.anthropic.com)",
    )

    data class Issue(val name: String, val status: String)

    data class Status(
        val issues: List<Issue>,
        val incident: String,
        val checkedAt: Long,
    ) {
        val hasProblem: Boolean get() = issues.isNotEmpty()
        val isOutage: Boolean
            get() = issues.any { it.status == "partial_outage" || it.status == "major_outage" }

        fun isFresh(nowMs: Long, intervalMin: Int): Boolean {
            if (checkedAt <= 0L) return false
            val maxAge = maxOf(30 * 60_000L, intervalMin.coerceAtLeast(1) * 3L * 60_000L)
            return nowMs - checkedAt <= maxAge
        }

        fun summaryLines(): List<String> =
            issues.map { "${it.name}: ${statusText(it.status)}" }

        fun compactLine(): String = summaryLines().joinToString(" · ")
    }

    fun statusText(status: String): String = when (status) {
        "degraded_performance" -> "Degraded performance"
        "partial_outage" -> "Partial outage"
        "major_outage" -> "Major outage"
        else -> "Service disruption"
    }

    fun colorRes(s: Status): Int = when {
        s.isOutage -> R.color.usage_crit
        s.hasProblem -> R.color.usage_warn
        else -> R.color.usage_ok
    }

    fun fetchAndCache(ctx: Context) {
        val conn = URL(SUMMARY_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 10_000
        val body = try {
            if (conn.responseCode !in 200..299) throw RuntimeException("$SUMMARY_URL -> ${conn.responseCode}")
            conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
        // Validate before caching.
        parse(body, System.currentTimeMillis()) ?: throw RuntimeException("invalid status summary")
        val s = Store(ctx)
        s.cachedServiceStatus = body
        s.cachedServiceAt = System.currentTimeMillis()
    }

    fun cached(ctx: Context, nowMs: Long = System.currentTimeMillis()): Status? {
        val s = Store(ctx)
        if (!s.statusCheckEnabled) return null
        val raw = s.cachedServiceStatus ?: return null
        val status = parse(raw, s.cachedServiceAt) ?: return null
        return status.takeIf { it.isFresh(nowMs, s.intervalMin) }
    }

    /** Pure parser, runnable in JVM unit tests. */
    fun parse(raw: String, checkedAt: Long): Status? {
        val root = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return null
        }
        val components = root.optJSONArray("components") ?: return null
        val grouped = mutableListOf<Issue>()
        val affected = mutableSetOf<String>()

        for (i in 0 until components.length()) {
            val c = components.optJSONObject(i) ?: continue
            val rawName = c.optString("name").takeUnless { it == "null" }.orEmpty()
            val status = c.optString("status").takeUnless { it == "null" }.orEmpty()
            if (rawName in WATCHED_COMPONENTS &&
                status.isNotEmpty() &&
                status != "operational" &&
                status != "under_maintenance"
            ) {
                affected += rawName
                // "Claude API (api.anthropic.com)" -> "Claude API"
                val shortName = rawName.replace(Regex("""\s*\(.*\)$"""), "")
                val existingIdx = grouped.indexOfFirst { it.status == status }
                if (existingIdx >= 0) {
                    val prev = grouped[existingIdx]
                    grouped[existingIdx] = prev.copy(name = "${prev.name}, $shortName")
                } else {
                    grouped += Issue(shortName, status)
                }
            }
        }

        var incident = ""
        val incidents = root.optJSONArray("incidents")
        if (incidents != null && affected.isNotEmpty()) {
            outer@ for (j in 0 until incidents.length()) {
                val inc = incidents.optJSONObject(j) ?: continue
                val parts = inc.optJSONArray("components") ?: continue
                for (k in 0 until parts.length()) {
                    val pName = parts.optJSONObject(k)?.optString("name").orEmpty()
                    if (pName in affected) {
                        incident = inc.optString("name").takeUnless { it == "null" }.orEmpty()
                        break@outer
                    }
                }
            }
        }
        return Status(grouped, incident, checkedAt)
    }
}
