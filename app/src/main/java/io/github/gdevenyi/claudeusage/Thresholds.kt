package io.github.gdevenyi.claudeusage

import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Threshold crossing alerts (session 50/80/95%, weekly 95%, extra 50/80/95%)
 * and quota-reset notices when usage drops from >=95% back below 20%.
 * When time-proportional mode is active, alerts below 90% are suppressed while
 * usage stays on or below elapsed window time.
 *
 * Kept free of Android types so a JVM test can run it.
 */
object Thresholds {
    sealed class Alert(val field: String, val label: String) {
        class Crossed(field: String, label: String, val pct: Int) : Alert(field, label)
        class Reset(field: String, label: String) : Alert(field, label)
    }

    data class Evaluation(
        val alerts: List<Alert>,
        val nextState: Map<String, Int>,
    )

    private val SESSION_THRESHOLDS = intArrayOf(50, 80, 95)
    private val WEEKLY_THRESHOLDS = intArrayOf(95)
    private val EXTRA_THRESHOLDS = intArrayOf(50, 80, 95)

    fun evaluate(
        d: Usage.Data,
        prevState: Map<String, Int>,
        timeAware: Boolean,
        includeSessionReset: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Evaluation {
        val state = prevState.toMutableMap()
        val alerts = mutableListOf<Alert>()

        fun check(
            field: String,
            label: String,
            pct: Double,
            timePct: Double,
            thresholds: IntArray,
            emitReset: Boolean,
        ) {
            val last = state[field] ?: 0
            if (pct < thresholds.first()) {
                if (last != 0) {
                    state[field] = 0
                    if (emitReset && last >= 95 && pct < 20.0) {
                        alerts += Alert.Reset(field, label)
                    }
                }
                return
            }
            var crossed = 0
            for (t in thresholds) {
                if (pct >= t) crossed = t
            }
            if (crossed <= last) return
            state[field] = crossed
            if (timeAware && crossed < 90 && timePct >= 0.0 && pct <= timePct) return
            alerts += Alert.Crossed(field, label, pct.roundToInt())
        }

        // Skip idle/unstarted session windows (no resets_at).
        val session = d.session
        if (session?.resetsAt != null) {
            val sTime = Severity.elapsedPct(session.resetsAt, History.SESSION_MS, nowMs)
            check("session", "Session (5h)", session.pct, sTime, SESSION_THRESHOLDS, includeSessionReset)
        }

        val weekly = d.weekly
        if (weekly != null) {
            val wTime = Severity.elapsedPct(weekly.resetsAt, History.WEEKLY_MS, nowMs)
            check("weekly", "Weekly (7d)", weekly.pct, wTime, WEEKLY_THRESHOLDS, emitReset = true)
        }

        val extra = d.extra
        if (extra != null && extra.enabled && !extra.unlimited && extra.limit > 0.0) {
            check("extra", "Extra usage", extra.used * 100.0 / extra.limit, -1.0, EXTRA_THRESHOLDS, emitReset = true)
        }

        return Evaluation(alerts, state)
    }

    fun parseState(raw: String): Map<String, Int> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val j = JSONObject(raw)
            val map = mutableMapOf<String, Int>()
            for (k in j.keys()) map[k] = j.optInt(k, 0)
            map
        }.getOrDefault(emptyMap())
    }

    fun serializeState(state: Map<String, Int>): String {
        val j = JSONObject()
        state.forEach { (k, v) -> j.put(k, v) }
        return j.toString()
    }
}
