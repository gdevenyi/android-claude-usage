package io.github.gdevenyi.claudeusage

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.pow
import kotlin.math.roundToInt

/** Fetches and caches https://api.anthropic.com/api/oauth/usage. */
object Usage {
    // Required: without a claude-code User-Agent the endpoint 429s aggressively.
    private const val USER_AGENT = "claude-code/1.0.83"
    private const val USAGE_URL = "https://api.anthropic.com/api/oauth/usage"
    private const val PROFILE_URL = "https://api.anthropic.com/api/oauth/profile"

    // ISO 4217 currencies without minor units.
    private val ZERO_DECIMAL_CURRENCIES = setOf(
        "BIF", "CLP", "DJF", "GNF", "ISK", "JPY", "KMF", "KRW",
        "PYG", "RWF", "UGX", "UYI", "VND", "VUV", "XAF", "XOF", "XPF",
    )

    private class Unauthorized : Exception()
    class RateLimited(val retryAfterSec: Long) : Exception("rate limited (retry-after=$retryAfterSec)")

    // Fractional percent straight from the API: displays round, but the
    // trend fit needs the resolution (integer steps quantize early slopes).
    // severity is the server's own level for the window ("normal", ...),
    // active marks the limit that binds right now, and group ("session" or
    // "weekly") identifies its window length.
    data class Window(
        val pct: Double,
        val resetsAt: Instant?,
        val severity: String = "",
        val active: Boolean = false,
        val group: String = "",
    ) {
        val pctInt: Int get() = pct.roundToInt()
        val periodMs: Long get() = if (group == "session") History.SESSION_MS else History.WEEKLY_MS
    }

    data class Scoped(
        val name: String,
        val window: Window,
        val scope: String = "model",
    )

    /** One product's share of the weekly usage, e.g. "Claude Code" 62%. */
    data class Share(val name: String, val pct: Double)

    /**
     * The paid overage budget. Amounts are in minor units of the account's
     * own currency. unlimited is true when extra usage is on with no monthly
     * cap. disabledReason is set when the server turned it off (e.g.
     * "out_of_credits"), not when the user did.
     */
    data class Extra(
        val used: Double,
        val limit: Double,
        val currency: String,
        val decimals: Int,
        val enabled: Boolean,
        val disabledReason: String,
        val unlimited: Boolean = false,
    ) {
        val pct: Int get() = if (!unlimited && limit > 0) (used * 100 / limit).roundToInt() else 0

        fun money(minor: Double): String {
            val v = String.format(java.util.Locale.ROOT, "%.${decimals}f", minor / 10.0.pow(decimals))
            return if (currency == "USD") "$$v" else "$v $currency"
        }

        fun limitText(): String = if (unlimited) "Unlimited" else money(limit)

        fun formattedDisabledReason(): String = formatDisabledReason(disabledReason)
    }

    data class Data(
        val session: Window?,
        val weekly: Window?,
        val scoped: List<Scoped>,
        val fetchedAt: Long,
        val breakdown: List<Share> = emptyList(),
        val extra: Extra? = null,
    )

    fun currencyDecimals(code: String?): Int =
        if (code?.uppercase() in ZERO_DECIMAL_CURRENCIES) 0 else 2

    fun formatDisabledReason(reason: String): String = when (reason.lowercase()) {
        "" -> ""
        "out_of_credits" -> "Out of credits"
        "spend_limit_reached" -> "Spend limit reached"
        "billing_disabled" -> "Billing disabled"
        else -> reason.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /**
     * Backoff duration after a 429 response: honours Retry-After (plus 10 s
     * buffer) when supplied, else escalates 15 / 30 / 60 min across retries.
     */
    fun rateLimitBackoffMs(retryCount: Int, retryAfterSec: Long = 0L): Long {
        if (retryAfterSec > 0L) return retryAfterSec * 1000L + 10_000L
        val mins = when {
            retryCount <= 1 -> 15L
            retryCount == 2 -> 30L
            else -> 60L
        }
        return mins * 60_000L
    }

    fun fetchAndCache(ctx: Context) {
        val body = try {
            get(USAGE_URL, Auth.freshAccessToken(ctx))
        } catch (_: Unauthorized) {
            // token rejected despite the freshness check: one refresh retry
            Auth.refresh(ctx)
            get(USAGE_URL, Store(ctx).accessToken.orEmpty())
        }
        store(ctx, body)
        // Cosmetic, and one extra call: never let it fail the refresh.
        runCatching { fetchPlanIfMissing(ctx) }
    }

    private fun get(url: String, token: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Authorization", "Bearer $token")
        conn.setRequestProperty("anthropic-beta", "oauth-2025-04-20")
        conn.setRequestProperty("User-Agent", USER_AGENT)
        try {
            val code = conn.responseCode
            if (code == 401 || code == 403) throw Unauthorized()
            if (code == 429) {
                val retryAfter = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull() ?: 0L
                throw RateLimited(retryAfter)
            }
            if (code !in 200..299) throw RuntimeException("$url -> $code")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    /**
     * The plan badge ("Max 5x") comes from the profile endpoint, not the usage
     * one. It only changes when the subscription does, so fetch it once.
     */
    private fun fetchPlanIfMissing(ctx: Context) {
        val s = Store(ctx)
        if (s.plan.isNotEmpty()) return
        val org = JSONObject(get(PROFILE_URL, Auth.freshAccessToken(ctx)))
            .optJSONObject("organization") ?: return
        val tier = org.optString("rate_limit_tier").ifEmpty { return }
        s.plan = tier.removePrefix("default_claude_").replace('_', ' ').trim()
            .split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    private fun store(ctx: Context, json: String) {
        JSONObject(json) // validate before caching
        val s = Store(ctx)
        s.cachedUsage = json
        s.cachedAt = System.currentTimeMillis()
    }

    fun cached(ctx: Context): Data? {
        val s = Store(ctx)
        return parse(s.cachedUsage ?: return null, s.cachedAt)
    }

    private fun scopeName(v: Any?): String = when (v) {
        is String -> v.trim()
        is JSONObject -> v.optString("display_name").takeUnless { it == "null" }?.trim().orEmpty()
        else -> ""
    }

    private fun kindLabel(kind: String): String {
        val s = kind.replace('_', ' ').trim()
        return if (s.isEmpty()) "" else s.replaceFirstChar { it.uppercase() }
    }

    /** Pure, so a JVM test can feed it a response body. */
    fun parse(raw: String, fetchedAt: Long): Data? {
        val j = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return null
        }
        fun window(o: JSONObject?, pctKey: String, defaultGroup: String = ""): Window? {
            o ?: return null
            // The API sends "+00:00" offsets, which Instant.parse only accepts
            // on newer runtimes — fall back to an offset-tolerant parse.
            val resets = o.optString("resets_at")
                .takeIf { it.isNotEmpty() && it != "null" }
                ?.let {
                    runCatching { Instant.parse(it) }.getOrNull()
                        ?: runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
                }
            val severity = o.optString("severity").takeUnless { it == "null" }.orEmpty()
            val group = o.optString("group").takeUnless { it == "null" || it.isEmpty() } ?: defaultGroup
            return Window(
                pct = o.optDouble(pctKey, 0.0),
                resetsAt = resets,
                severity = severity,
                active = o.optBoolean("is_active"),
                group = group,
            )
        }

        var session = window(j.optJSONObject("five_hour"), "utilization", "session")
        var weekly = window(j.optJSONObject("seven_day"), "utilization", "weekly")
        val scoped = mutableListOf<Scoped>()

        // Current shape: a `limits` array carrying session, weekly, and
        // scoped (model, surface, or kind-only) entries. The legacy
        // seven_day_sonnet / seven_day_opus fields come back null on
        // present-day accounts.
        val limits = j.optJSONArray("limits")
        if (limits != null) {
            for (i in 0 until limits.length()) {
                val e = limits.optJSONObject(i) ?: continue
                val kind = e.optString("kind").takeUnless { it == "null" }.orEmpty()
                val defaultGroup = when {
                    kind == "session" || kind.contains("session") -> "session"
                    else -> "weekly"
                }
                val w = window(e, "percent", defaultGroup) ?: continue
                when (kind) {
                    "session" -> session = w
                    "weekly_all" -> weekly = w
                    else -> {
                        val scopeObj = e.optJSONObject("scope")
                        val modelName = scopeName(scopeObj?.opt("model"))
                        val surfaceName = scopeName(scopeObj?.opt("surface"))
                        val (name, scopeType) = when {
                            modelName.isNotEmpty() -> modelName to "model"
                            surfaceName.isNotEmpty() -> surfaceName to "surface"
                            else -> kindLabel(kind) to ""
                        }
                        if (name.isNotEmpty()) scoped += Scoped(name, w, scopeType)
                    }
                }
            }
        }
        if (scoped.isEmpty()) {
            window(j.optJSONObject("seven_day_sonnet"), "utilization", "weekly")
                ?.let { scoped += Scoped("Sonnet", it, "model") }
            window(j.optJSONObject("seven_day_opus"), "utilization", "weekly")
                ?.let { scoped += Scoped("Opus", it, "model") }
        }
        // Server-side, so it counts the web and desktop apps too.
        val breakdown = mutableListOf<Share>()
        j.optJSONObject("seven_day_breakdown")?.optJSONArray("rows")?.let { rows ->
            for (i in 0 until rows.length()) {
                val r = rows.optJSONObject(i) ?: continue
                val pct = r.optDouble("percent", 0.0)
                val name = r.optString("display_name").ifEmpty { r.optString("key") }
                if (pct > 0 && name.isNotEmpty()) breakdown += Share(name, pct)
            }
        }
        // Shown while it is on (capped or unlimited), or while the server
        // holds it off (say, out of credits); a budget the user turned off
        // themselves stays hidden.
        val extra = j.optJSONObject("extra_usage")?.let { e ->
            val enabledRaw = e.optBoolean("is_enabled")
            val hasNullLimit = !e.has("monthly_limit") || e.isNull("monthly_limit")
            val limit = if (hasNullLimit) 0.0 else e.optDouble("monthly_limit", 0.0)
            val hasLimit = !hasNullLimit && !limit.isNaN() && limit > 0.0
            val unlimited = enabledRaw && hasNullLimit
            val enabled = enabledRaw && (hasLimit || unlimited)
            val currency = e.optString("currency")
                .takeUnless { it == "null" || it.isEmpty() }
                ?.uppercase()
                ?: "USD"
            val decimals = if (e.has("decimal_places") && !e.isNull("decimal_places")) {
                e.optInt("decimal_places", currencyDecimals(currency))
            } else {
                currencyDecimals(currency)
            }
            val reason = if (!enabledRaw && !e.optBoolean("user_disabled")) {
                e.optString("disabled_reason").takeUnless { it == "null" }.orEmpty()
            } else ""
            val usedRaw = e.optDouble("used_credits", 0.0)
            Extra(
                used = if (usedRaw.isNaN()) 0.0 else usedRaw,
                limit = if (hasLimit) limit else 0.0,
                currency = currency,
                decimals = decimals,
                enabled = enabled,
                disabledReason = reason,
                unlimited = unlimited,
            ).takeIf { enabled || (hasLimit && reason.isNotEmpty()) }
        }
        return Data(session, weekly, scoped, fetchedAt, breakdown, extra)
    }
}
