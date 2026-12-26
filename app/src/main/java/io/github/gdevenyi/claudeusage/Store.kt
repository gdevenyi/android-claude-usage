package io.github.gdevenyi.claudeusage

import android.content.Context
import android.content.SharedPreferences

/** All app state: tokens, cached usage, settings. Plain app-private prefs. */
class Store(ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("claude_usage", Context.MODE_PRIVATE)
    private val p get() = prefs

    var accessToken: String?
        get() = p.getString("accessToken", null)
        set(v) = p.edit().putString("accessToken", v).apply()
    var refreshToken: String?
        get() = p.getString("refreshToken", null)
        set(v) = p.edit().putString("refreshToken", v).apply()
    var expiresAt: Long
        get() = p.getLong("expiresAt", 0)
        set(v) = p.edit().putLong("expiresAt", v).apply()

    val loggedIn get() = refreshToken != null

    /** True after a refresh fails with an auth error; user must log in again. */
    var authBroken: Boolean
        get() = p.getBoolean("authBroken", false)
        set(v) = p.edit().putBoolean("authBroken", v).apply()

    /** Refresh tokens are single-use: persist rotation synchronously. */
    fun saveTokens(access: String, refresh: String, expiresAtMs: Long) {
        p.edit()
            .putString("accessToken", access)
            .putString("refreshToken", refresh)
            .putLong("expiresAt", expiresAtMs)
            .putBoolean("authBroken", false)
            .commit()
    }

    fun clearTokens() {
        p.edit()
            .remove("accessToken").remove("refreshToken").remove("expiresAt")
            .putBoolean("authBroken", false)
            .commit()
    }

    /** Clears all account-scoped cached data and alert/error state on logout. */
    fun clearAccountState() {
        p.edit()
            .remove("cachedUsage")
            .remove("cachedAt")
            .remove("plan")
            .remove("alerted")
            .remove("thresholdState")
            .remove("lastError")
            .remove("rateLimitUntil")
            .remove("rateLimitRetries")
            .apply()
    }

    /** PKCE verifier for the login round-trip currently in progress. */
    var pendingVerifier: String?
        get() = p.getString("pendingVerifier", null)
        set(v) = p.edit().putString("pendingVerifier", v).apply()

    var cachedUsage: String?
        get() = p.getString("cachedUsage", null)
        set(v) = p.edit().putString("cachedUsage", v).apply()
    var cachedAt: Long
        get() = p.getLong("cachedAt", 0)
        set(v) = p.edit().putLong("cachedAt", v).apply()

    /** e.g. "Max 5x". Empty when the token response carried no plan field. */
    var plan: String
        get() = p.getString("plan", "") ?: ""
        set(v) = p.edit().putString("plan", v).apply()

    /** Last non-auth fetch error: "", "rate_limited", or "network". */
    var lastError: String
        get() = p.getString("lastError", "") ?: ""
        set(v) = p.edit().putString("lastError", v).apply()
    var rateLimitUntil: Long
        get() = p.getLong("rateLimitUntil", 0L)
        set(v) = p.edit().putLong("rateLimitUntil", v).apply()
    var rateLimitRetries: Int
        get() = p.getInt("rateLimitRetries", 0)
        set(v) = p.edit().putInt("rateLimitRetries", v).apply()

    var notifEnabled: Boolean
        get() = p.getBoolean("notifEnabled", true)
        set(v) = p.edit().putBoolean("notifEnabled", v).apply()
    /** The one automatic POST_NOTIFICATIONS ask has been spent. */
    var notifAsked: Boolean
        get() = p.getBoolean("notifAsked", false)
        set(v) = p.edit().putBoolean("notifAsked", v).apply()
    /** Audible alert when the forecast runs a window out before its reset. */
    var alertsEnabled: Boolean
        get() = p.getBoolean("alertsEnabled", true)
        set(v) = p.edit().putBoolean("alertsEnabled", v).apply()
    /** Audible alert when usage crosses fixed/pace thresholds (50/80/95%). */
    var thresholdAlertsEnabled: Boolean
        get() = p.getBoolean("thresholdAlertsEnabled", true)
        set(v) = p.edit().putBoolean("thresholdAlertsEnabled", v).apply()
    /** RunOut keys ("name@reset") already alerted this cycle. */
    var alerted: Set<String>
        get() = p.getStringSet("alerted", null).orEmpty().toSet()
        set(v) = p.edit().putStringSet("alerted", v).apply()
    /** JSON object mapping field name -> last alerted threshold percent. */
    var thresholdState: String
        get() = p.getString("thresholdState", "") ?: ""
        set(v) = p.edit().putString("thresholdState", v).apply()

    /** Compare usage against elapsed window time instead of fixed 50/80%. */
    var timeAwareColors: Boolean
        get() = p.getBoolean("timeAwareColors", true)
        set(v) = p.edit().putBoolean("timeAwareColors", v).apply()
    /** Flip displayed usage meters and percentages to remaining (100 - used). */
    var showRemaining: Boolean
        get() = p.getBoolean("showRemaining", false)
        set(v) = p.edit().putBoolean("showRemaining", v).apply()

    /** Spread weekly quota over workdays as a "Today" progress meter. */
    var dailyTargetEnabled: Boolean
        get() = p.getBoolean("dailyTargetEnabled", false)
        set(v) = p.edit().putBoolean("dailyTargetEnabled", v).apply()
    /** Workdays for daily target: "mon-fri", "sun-thu", or "all". */
    var dailyTargetDays: String
        get() = p.getString("dailyTargetDays", "mon-fri") ?: "mon-fri"
        set(v) = p.edit().putString("dailyTargetDays", v).apply()

    /** Poll status.claude.com for Claude Code and Claude API issues. */
    var statusCheckEnabled: Boolean
        get() = p.getBoolean("statusCheckEnabled", true)
        set(v) = p.edit().putBoolean("statusCheckEnabled", v).apply()
    var cachedServiceStatus: String?
        get() = p.getString("cachedServiceStatus", null)
        set(v) = p.edit().putString("cachedServiceStatus", v).apply()
    var cachedServiceAt: Long
        get() = p.getLong("cachedServiceAt", 0L)
        set(v) = p.edit().putLong("cachedServiceAt", v).apply()

    var intervalMin: Int
        get() = p.getInt("intervalMin", 15)
        set(v) = p.edit().putInt("intervalMin", v).apply()
}
