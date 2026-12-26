package io.github.gdevenyi.claudeusage

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

object Fmt {
    private val time = DateTimeFormatter.ofPattern("HH:mm")
    private val dayTime = DateTimeFormatter.ofPattern("EEE HH:mm")

    fun reset(at: Instant?, withDay: Boolean): String {
        at ?: return "—"
        val local = at.atZone(ZoneId.systemDefault())
        return local.format(if (withDay) dayTime else time)
    }

    fun clock(ms: Long, withDay: Boolean): String = reset(Instant.ofEpochMilli(ms), withDay)

    /** Flips a percentage to remaining when [showRemaining] is enabled. */
    fun shownPct(usedPct: Double, showRemaining: Boolean): Int =
        (if (showRemaining) (100.0 - usedPct).coerceAtLeast(0.0) else usedPct).roundToInt()

    fun shownProgress(usedPct: Double, showRemaining: Boolean): Int =
        shownPct(usedPct, showRemaining).coerceIn(0, 100)

    fun todayText(r: DailyTarget.Result, showRemaining: Boolean): String =
        if (r.idle) "—" else "${shownPct(r.pct, showRemaining)}%"

    fun todayProgress(r: DailyTarget.Result, showRemaining: Boolean): Int =
        if (r.idle) 0 else shownProgress(r.pct, showRemaining)

    /**
     * The reset caption under a bar. An idle session (no resets_at) shows
     * [idleText] ("Not started" for session, "—" elsewhere).
     */
    fun resetLine(
        at: Instant?,
        withDay: Boolean,
        detailed: Boolean,
        out: String = "",
        idleText: String = "—",
    ): String = when {
        at == null -> idleText
        detailed -> "resets ${reset(at, withDay)} · in ${until(at)}$out"
        else -> "resets in ${until(at)}$out"
    }

    /** A window label, with " •" when it is the limit that binds right now. */
    fun label(text: String, w: Usage.Window?): String = if (w?.active == true) "$text •" else text

    /**
     * A model limit's own reset, or null when it matches the weekly one.
     * resets_at jitters per request, so "matches" means within a minute.
     */
    fun ownReset(model: Instant?, weekly: Instant?): Instant? = model?.takeIf {
        weekly == null || kotlin.math.abs(it.toEpochMilli() - weekly.toEpochMilli()) > 60_000
    }

    /** Subline text for a scoped limit whose reset differs from the weekly one. */
    fun ownResetNote(model: Instant?, weekly: Instant?, withClock: Boolean = false): String? {
        val at = ownReset(model, weekly) ?: return null
        return if (withClock) "resets ${reset(at, true)} · in ${until(at)}"
        else "resets in ${until(at)}"
    }

    /** A history/prediction key as prose: "session", "weekly", "Opus (7d)". */
    fun windowName(key: String) = if (key == "session" || key == "weekly") key else "$key (7d)"

    /** The " · out ~14:20" tail: the fit's 100% crossing, when it beats the reset. */
    fun outMark(p: History.Prediction?, withDay: Boolean): String =
        p?.takeIf { it.atRisk }?.let { " · out ~${clock(it.runOutAt!!, withDay)}" } ?: ""

    /** Time left until a window resets, e.g. "3h 43m" or "6d 15h". */
    fun until(at: Instant?): String {
        at ?: return ""
        var s = at.epochSecond - System.currentTimeMillis() / 1000
        if (s <= 0) return "now"
        val d = s / 86400; s %= 86400
        val h = s / 3600; s %= 3600
        val m = s / 60
        return when {
            d > 0 -> "${d}d ${h}h"
            h > 0 -> "${h}h ${m}m"
            else -> "${m}m"
        }
    }

    fun age(fetchedAt: Long): String {
        val min = (System.currentTimeMillis() - fetchedAt) / 60_000
        return when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            else -> "${min / 60} h ago"
        }
    }

    fun stale(fetchedAt: Long) = System.currentTimeMillis() - fetchedAt > 60 * 60_000

    fun rateLimitText(untilMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        val min = ((untilMs - nowMs + 59_999L) / 60_000L).coerceAtLeast(1L)
        return "Rate limited · retry in ${min}m"
    }

    fun statusFooter(
        d: Usage.Data,
        lastError: String,
        rateLimitUntil: Long,
        nowMs: Long = System.currentTimeMillis(),
        tapHint: Boolean = false,
    ): String {
        val base = when {
            lastError == "rate_limited" && rateLimitUntil > nowMs ->
                "${rateLimitText(rateLimitUntil, nowMs)} · updated ${age(d.fetchedAt)}"
            lastError == "network" ->
                "Offline · updated ${age(d.fetchedAt)}"
            stale(d.fetchedAt) ->
                "Stale — updated ${age(d.fetchedAt)}"
            else ->
                "Updated ${age(d.fetchedAt)}"
        }
        return if (tapHint) "$base · tap to open" else base
    }
}

object Notif {
    private const val CHANNEL = "usage"
    private const val ID = 1
    private const val RESET_CHANNEL = "reset"
    private const val RESET_ID = 2
    private const val RUNOUT_CHANNEL = "runout"
    private const val RUNOUT_ID = 3
    private const val THRESHOLD_CHANNEL = "thresholds"
    private const val THRESHOLD_ID = 4

    fun update(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val store = Store(ctx)
        if (!store.notifEnabled || !store.loggedIn) {
            nm.cancel(ID)
            nm.cancel(RESET_ID)
            return
        }
        if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return

        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Usage", NotificationManager.IMPORTANCE_LOW)
        )

        // Tapping opens the app (where the charts live); the action button
        // below keeps an in-place refresh available.
        val open = openIntent(ctx)
        val refresh = PendingIntent.getBroadcast(
            ctx, 0, Intent(ctx, RefreshReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val now = System.currentTimeMillis()
        val d = Usage.cached(ctx)
        val preds = if (d != null && !store.authBroken) History.predictions(ctx, now) else emptyMap()
        val today = if (d != null && !store.authBroken) DailyTarget.forCurrent(ctx, d, now) else null
        val service = ServiceStatus.cached(ctx, now)
        val timeAware = store.timeAwareColors
        val showRemaining = store.showRemaining
        val suffix = if (showRemaining) " left" else ""

        val title: String
        val text: String
        if (store.authBroken) {
            title = "Claude: log in again"
            text = "Open the app to re-authenticate"
        } else if (d == null) {
            title = "Claude usage"
            text = when {
                store.lastError == "rate_limited" && store.rateLimitUntil > now ->
                    Fmt.rateLimitText(store.rateLimitUntil, now)
                store.lastError == "network" -> "Network error — retrying later"
                else -> "Waiting for first refresh…"
            }
        } else {
            val sPct = Fmt.shownPct(d.session?.pct ?: 0.0, showRemaining)
            val wPct = Fmt.shownPct(d.weekly?.pct ?: 0.0, showRemaining)
            title = "Session $sPct%$suffix  ·  Weekly $wPct%$suffix" +
                store.plan.let { if (it.isEmpty()) "" else "  ·  $it" }
            // The soonest at-risk window leads; otherwise surface a service
            // problem, then rate-limit, then session reset countdown.
            val risk = preds.filterValues { it.atRisk }.minByOrNull { it.value.runOutAt!! }
            text = when {
                risk != null -> {
                    val (name, p) = risk
                    val label = Fmt.windowName(name)
                    val withDay = p.runOutAt!! - now > 24 * 3600_000
                    "At this pace, $label runs out ~${Fmt.clock(p.runOutAt, withDay)} " +
                        "(resets ${Fmt.clock(p.resetsAt, withDay)})"
                }
                service?.hasProblem == true ->
                    "⚠ ${service.compactLine()}"
                store.lastError == "rate_limited" && store.rateLimitUntil > now ->
                    Fmt.rateLimitText(store.rateLimitUntil, now)
                else -> {
                    (d.session?.resetsAt?.let { "Session resets in ${Fmt.until(it)}" }
                        ?: "Session not started") +
                        (if (Fmt.stale(d.fetchedAt)) "  (updated ${Fmt.age(d.fetchedAt)})" else "")
                }
            }
        }

        val builder = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_refresh), "Refresh", refresh,
                ).build()
            )

        if (d != null && !store.authBroken) {
            // Real progress bars need custom views; the decorated style keeps
            // the system's own icon/name/time header around them.
            builder.setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomContentView(collapsedView(ctx, d, title, text, timeAware, showRemaining, now))
                .setCustomBigContentView(
                    expandedView(ctx, d, preds, today, service, store, timeAware, showRemaining, now)
                )
        }
        nm.notify(ID, builder.build())
    }

    private fun openIntent(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * Ping when the 5 h window rolls over. An inexact wake-up alarm: it needs
     * no permission and still fires in Doze, which a WorkManager delay would
     * not — the phone sits idle on the desk exactly when this matters. Re-armed
     * from every refresh, so the newest resets_at wins, a reboot recovers with
     * the next poll, and a stale (already past) reset cancels instead of firing.
     */
    fun armReset(ctx: Context, at: Instant?) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, ResetReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val store = Store(ctx)
        val ms = at?.toEpochMilli() ?: 0
        if (ms <= System.currentTimeMillis() || !store.notifEnabled || !store.loggedIn) {
            am.cancel(pi)
            return
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi)
    }

    /** The alarm fired: the 5 h quota is fresh again. */
    fun resetAlert(ctx: Context) {
        val store = Store(ctx)
        if (!store.notifEnabled || !store.loggedIn) return
        if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        // Its own channel: this one is meant to alert, unlike the silent
        // ongoing one, so it is also the switch for muting just this.
        nm.createNotificationChannel(
            NotificationChannel(RESET_CHANNEL, "Quota reset", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.notify(
            RESET_ID,
            Notification.Builder(ctx, RESET_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Session quota reset")
                .setContentText("The 5 h window is fresh again")
                .setContentIntent(openIntent(ctx))
                .setAutoCancel(true)
                .build(),
        )
    }

    /**
     * Audible warning, once per window cycle, when the forecast runs a window
     * out well before its reset. Independent of the ongoing notification:
     * some want the warning without the permanent entry.
     */
    fun runOutAlerts(ctx: Context) {
        val store = Store(ctx)
        val now = System.currentTimeMillis()
        val alerted = RunOut.prune(store.alerted, now)
        if (!store.alertsEnabled || !store.loggedIn || store.authBroken) {
            store.alerted = alerted
            return
        }
        if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val due = RunOut.due(History.predictions(ctx, now), alerted, now)
        if (due.isEmpty()) {
            store.alerted = alerted
            return
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(RUNOUT_CHANNEL, "Run-out alerts", NotificationManager.IMPORTANCE_DEFAULT)
        )
        due.forEach { (name, p) ->
            val withDay = p.resetsAt - now > 24 * 3600_000
            // Tagged per window, so two windows at risk don't replace each other.
            nm.notify(
                name, RUNOUT_ID,
                Notification.Builder(ctx, RUNOUT_CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(
                        "${Fmt.windowName(name).replaceFirstChar { it.uppercase() }} " +
                            "runs out ~${Fmt.clock(p.runOutAt!!, withDay)}"
                    )
                    .setContentText("At this pace — it resets ${Fmt.clock(p.resetsAt, withDay)}")
                    .setContentIntent(openIntent(ctx))
                    .setAutoCancel(true)
                    .build(),
            )
        }
        store.alerted = alerted + due.map { (name, p) -> RunOut.key(name, p) }
    }

    /**
     * Audible notice when usage crosses configured thresholds (50/80/95%
     * session, 95% weekly, 50/80/95% extra usage) or resets after >=95%.
     */
    fun thresholdAlerts(ctx: Context) {
        val store = Store(ctx)
        if (!store.loggedIn || store.authBroken) return
        val d = Usage.cached(ctx) ?: return
        val now = System.currentTimeMillis()
        val prev = Thresholds.parseState(store.thresholdState)
        val eval = Thresholds.evaluate(
            d = d,
            prevState = prev,
            timeAware = store.timeAwareColors,
            includeSessionReset = !store.notifEnabled,
            nowMs = now,
        )
        store.thresholdState = Thresholds.serializeState(eval.nextState)
        if (!store.thresholdAlertsEnabled || eval.alerts.isEmpty()) return
        if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return

        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                THRESHOLD_CHANNEL,
                "Usage thresholds",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
        eval.alerts.forEach { alert ->
            val (alertTitle, alertBody) = when (alert) {
                is Thresholds.Alert.Crossed ->
                    "Usage notice" to "${alert.label} usage has reached ${alert.pct}%"
                is Thresholds.Alert.Reset ->
                    "Quota reset" to "${alert.label} quota has reset"
            }
            nm.notify(
                alert.field, THRESHOLD_ID,
                Notification.Builder(ctx, THRESHOLD_CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(alertTitle)
                    .setContentText(alertBody)
                    .setContentIntent(openIntent(ctx))
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }

    private fun collapsedView(
        ctx: Context,
        d: Usage.Data,
        title: String,
        text: String,
        timeAware: Boolean,
        showRemaining: Boolean,
        nowMs: Long,
    ): RemoteViews {
        val progress = Fmt.shownProgress(d.session?.pct ?: 0.0, showRemaining)
        val colorRes = Severity.colorRes(d.session, timeAware, History.SESSION_MS, nowMs = nowMs)
        return RemoteViews(ctx.packageName, R.layout.notif_collapsed).apply {
            setTextViewText(R.id.headline, title)
            setTextViewText(R.id.subline, text)
            setProgressBar(R.id.collapsedBar, 100, progress, false)
            setColorStateList(R.id.collapsedBar, "setProgressTintList", colorRes)
        }
    }

    private fun expandedView(
        ctx: Context,
        d: Usage.Data,
        preds: Map<String, History.Prediction>,
        today: DailyTarget.Result?,
        service: ServiceStatus.Status?,
        store: Store,
        timeAware: Boolean,
        showRemaining: Boolean,
        nowMs: Long,
    ): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.notif_expanded)
        val labelSuffix = if (showRemaining) " left" else ""

        fun block(
            labelId: Int,
            dotId: Int,
            label: String,
            pctId: Int,
            barId: Int,
            resetId: Int,
            w: Usage.Window?,
            withDay: Boolean,
            periodMs: Long,
            idleText: String,
            pred: History.Prediction?,
        ) {
            val pct = Fmt.shownPct(w?.pct ?: 0.0, showRemaining)
            val progress = Fmt.shownProgress(w?.pct ?: 0.0, showRemaining)
            val colorRes = Severity.colorRes(w, timeAware, periodMs, nowMs = nowMs)
            v.setTextViewText(labelId, "$label$labelSuffix")
            v.setViewVisibility(dotId, if (w?.active == true) View.VISIBLE else View.GONE)
            v.setTextViewText(pctId, "$pct%")
            // Resolve at apply time (like the bar tints) so a light/dark
            // switch re-inflates with the right palette, not a baked-in one.
            v.setColor(pctId, "setTextColor", colorRes)
            v.setProgressBar(barId, 100, progress, false)
            v.setColorStateList(barId, "setProgressTintList", colorRes)
            v.setTextViewText(
                resetId,
                Fmt.resetLine(w?.resetsAt, withDay, detailed = true, Fmt.outMark(pred, withDay), idleText),
            )
        }

        block(
            R.id.sessionLabel, R.id.sessionActiveDot, "Session (5h)",
            R.id.sessionPct, R.id.sessionBar, R.id.sessionReset,
            d.session, false, History.SESSION_MS, "Not started", preds["session"],
        )
        block(
            R.id.weeklyLabel, R.id.weeklyActiveDot, "Weekly (7d)",
            R.id.weeklyPct, R.id.weeklyBar, R.id.weeklyReset,
            d.weekly, true, History.WEEKLY_MS, "—", preds["weekly"],
        )

        if (today == null) {
            v.setViewVisibility(R.id.todayRow, View.GONE)
        } else {
            v.setViewVisibility(R.id.todayRow, View.VISIBLE)
            v.setTextViewText(R.id.todayName, "Today (target ${today.target.roundToInt()}%)")
            v.setTextViewText(R.id.todayPct, Fmt.todayText(today, showRemaining))
            v.setProgressBar(R.id.todayBar, 100, Fmt.todayProgress(today, showRemaining), false)
            if (!today.idle) {
                val c = DailyTarget.colorRes(today)
                v.setColor(R.id.todayPct, "setTextColor", c)
                v.setColorStateList(R.id.todayBar, "setProgressTintList", c)
            }
        }

        // One model row, so an at-risk model outranks the API's ordering: the
        // one about to run out is the one worth the space.
        val model = d.scoped.firstOrNull { preds[it.name]?.atRisk == true } ?: d.scoped.firstOrNull()
        if (model == null) {
            v.setViewVisibility(R.id.modelRow, View.GONE)
        } else {
            v.setViewVisibility(R.id.modelRow, View.VISIBLE)
            val mPct = Fmt.shownPct(model.window.pct, showRemaining)
            val mProgress = Fmt.shownProgress(model.window.pct, showRemaining)
            val mColor = Severity.colorRes(
                model.window, timeAware, model.window.periodMs, d.weekly?.resetsAt, nowMs,
            )
            // No room for a reset line here — the forecast rides the name;
            // the active dot sits outside the eliding TextView.
            val periodTag = if (model.window.group == "session") "5h" else "7d"
            v.setTextViewText(R.id.modelName, "${model.name} ($periodTag)" + Fmt.outMark(preds[model.name], true))
            v.setViewVisibility(R.id.modelActiveDot, if (model.window.active) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.modelPct, "$mPct%")
            v.setColor(R.id.modelPct, "setTextColor", mColor)
            v.setProgressBar(R.id.modelBar, 100, mProgress, false)
            v.setColorStateList(R.id.modelBar, "setProgressTintList", mColor)
        }

        if (service?.hasProblem == true) {
            v.setViewVisibility(R.id.serviceWarn, View.VISIBLE)
            v.setTextViewText(R.id.serviceWarn, "⚠ ${service.compactLine()}")
            v.setColor(R.id.serviceWarn, "setTextColor", ServiceStatus.colorRes(service))
        } else {
            v.setViewVisibility(R.id.serviceWarn, View.GONE)
        }

        v.setTextViewText(
            R.id.updated,
            Fmt.statusFooter(d, store.lastError, store.rateLimitUntil, nowMs, tapHint = true),
        )
        return v
    }
}

/** The 5 h window just rolled over: alert, then pull the fresh numbers. */
class ResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Notif.resetAlert(context)
        RefreshWorker.refreshNow(context)
    }
}
