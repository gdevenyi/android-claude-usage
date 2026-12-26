package io.github.gdevenyi.claudeusage

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import java.time.Instant
import kotlin.math.roundToInt

/**
 * Material 3 type scale, in sp at scale 1.0. M3 uses weight 400 for body and
 * 500 for title/label — there is no bold step, so hierarchy comes from size.
 */
private object Type {
    const val TITLE_LARGE = 19f
    const val TITLE_MEDIUM = 16f
    const val TITLE_SMALL = 13f
    const val BODY_MEDIUM = 13f
    const val BODY_SMALL = 11f
    const val LABEL_LARGE = 13f
    const val LABEL_MEDIUM = 11f
    const val LABEL_SMALL = 10f
}

/** M3 4dp spacing grid. */
private object Space {
    const val XS = 4f
    const val SM = 8f
    const val MD = 16f
}

class UsageWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = UsageWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        RefreshWorker.schedule(context)
        RefreshWorker.refreshNow(context)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        RefreshWorker.refreshNow(context, force = true)
    }
}

class UsageWidget : GlanceAppWidget() {

    // Exact sizing: the widget scales continuously instead of snapping to a
    // few layouts, so a tall placement doesn't render at 2x1 text sizes.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        // Read state inside the composition: provideGlance runs once per
        // session, so anything captured out here never changes on update.
        provideContent {
            val store = Store(context)
            val now = System.currentTimeMillis()
            val d = Usage.cached(context)
            GlanceTheme {
                Body(
                    needsLogin = !store.loggedIn || store.authBroken,
                    d = d,
                    plan = store.plan,
                    preds = History.predictions(context, now),
                    today = DailyTarget.forCurrent(context, d, now),
                    service = ServiceStatus.cached(context, now),
                    timeAware = store.timeAwareColors,
                    showRemaining = store.showRemaining,
                    lastError = store.lastError,
                    rateLimitUntil = store.rateLimitUntil,
                    nowMs = now,
                )
            }
        }
    }

    @Composable
    private fun Body(
        needsLogin: Boolean,
        d: Usage.Data?,
        plan: String,
        preds: Map<String, History.Prediction>,
        today: DailyTarget.Result?,
        service: ServiceStatus.Status?,
        timeAware: Boolean,
        showRemaining: Boolean,
        lastError: String,
        rateLimitUntil: Long,
        nowMs: Long,
    ) {
        val size = LocalSize.current
        // Scale from width only. Scaling with height too would grow the
        // content faster than the space it has to fit in, so a taller widget
        // would clip rather than show more.
        val scale = (size.width.value / 200f).coerceIn(1f, 1.5f)

        // Height available after padding, against what each tier needs at
        // scale 1 (measured on device): ~25dp compact, ~77 bars, ~112 with
        // resets, ~195 with header and footer. A block's height comes from the
        // large percentage, not the label, and nothing here shrinks to fit —
        // an over-generous threshold clips rather than degrades, so these are
        // deliberately conservative.
        val usable = size.height.value - Space.MD * 2
        val detailed = usable >= 215f * scale
        val showResets = usable >= 125f * scale
        val showTodayRow = today != null && usable >= (if ((d?.scoped?.size ?: 0) <= 1) 215f else 245f) * scale

        // The body always opens the app (that's where the charts are); the
        // header's refresh icon keeps an in-place refresh at the detailed
        // tier, and opening the app refreshes anyway.
        val root = GlanceModifier.fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(android.R.dimen.system_app_widget_background_radius)
            .padding(Space.MD.dp)
            .clickable(actionStartActivity<MainActivity>())

        Column(modifier = root, verticalAlignment = Alignment.CenterVertically) {
            when {
                needsLogin -> Hint("Tap to log in", scale)
                d == null -> Hint(
                    if (lastError == "rate_limited" && rateLimitUntil > nowMs) {
                        Fmt.rateLimitText(rateLimitUntil, nowMs)
                    } else {
                        "Tap to open"
                    },
                    scale,
                )
                usable < 80f * scale -> CompactRow(
                    d = d,
                    today = today,
                    service = service,
                    timeAware = timeAware,
                    showRemaining = showRemaining,
                    wide = size.width.value >= 210f,
                    scale = scale,
                    nowMs = nowMs,
                )
                else -> Full(
                    d = d,
                    plan = plan,
                    scale = scale,
                    detailed = detailed,
                    showResets = showResets,
                    showTodayRow = showTodayRow,
                    preds = preds,
                    today = today,
                    service = service,
                    timeAware = timeAware,
                    showRemaining = showRemaining,
                    lastError = lastError,
                    rateLimitUntil = rateLimitUntil,
                    nowMs = nowMs,
                )
            }
        }
    }

    // Glance containers hold at most 10 direct children and silently drop the
    // rest, so every section below emits one child of the root Column (7 max).
    @Composable
    private fun ColumnScope.Full(
        d: Usage.Data,
        plan: String,
        scale: Float,
        detailed: Boolean,
        showResets: Boolean,
        showTodayRow: Boolean,
        preds: Map<String, History.Prediction>,
        today: DailyTarget.Result?,
        service: ServiceStatus.Status?,
        timeAware: Boolean,
        showRemaining: Boolean,
        lastError: String,
        rateLimitUntil: Long,
        nowMs: Long,
    ) {
        if (detailed) {
            Header(plan, service, scale)
            Spacer(GlanceModifier.defaultWeight())
        }

        val suffix = if (showRemaining) " left" else ""
        BarBlock(
            label = "Session (5h)$suffix",
            w = d.session,
            withDay = false,
            periodMs = History.SESSION_MS,
            idleText = "Not started",
            scale = scale,
            detailed = detailed,
            showResets = showResets,
            pred = preds["session"],
            timeAware = timeAware,
            showRemaining = showRemaining,
            nowMs = nowMs,
        )
        if (detailed) Spacer(GlanceModifier.defaultWeight())
        else Spacer(GlanceModifier.height((Space.MD * scale).dp))
        BarBlock(
            label = "Weekly (7d)$suffix",
            w = d.weekly,
            withDay = true,
            periodMs = History.WEEKLY_MS,
            idleText = "—",
            scale = scale,
            detailed = detailed,
            showResets = showResets,
            pred = preds["weekly"],
            timeAware = timeAware,
            showRemaining = showRemaining,
            nowMs = nowMs,
        )

        if (detailed) {
            Spacer(GlanceModifier.defaultWeight())
            Footer(
                d = d,
                scale = scale,
                preds = preds,
                today = if (showTodayRow) today else null,
                service = service,
                timeAware = timeAware,
                showRemaining = showRemaining,
                lastError = lastError,
                rateLimitUntil = rateLimitUntil,
                nowMs = nowMs,
            )
        }
    }

    @Composable
    private fun Header(plan: String, service: ServiceStatus.Status?, scale: Float) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Logo(scale)
                Spacer(GlanceModifier.width((Space.SM * scale).dp))
                Text(
                    "Claude Usage",
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = (Type.TITLE_MEDIUM * scale).sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
                if (service != null) {
                    Spacer(GlanceModifier.width((Space.XS * scale).dp))
                    StatusDot(ServiceStatus.colorRes(service), scale)
                }
            }
            Spacer(GlanceModifier.defaultWeight())
            if (plan.isNotEmpty()) {
                // Keeps the chip off the title when the weighted gap collapses.
                Spacer(GlanceModifier.width((Space.SM * scale).dp))
                Chip(plan, scale)
            }
            Spacer(GlanceModifier.width((Space.SM * scale).dp))
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = "Refresh",
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                modifier = GlanceModifier
                    .size((Type.TITLE_MEDIUM * scale).dp)
                    .clickable(actionRunCallback<RefreshAction>()),
            )
        }
    }

    /** M3 assist chip: tonal container, pill shape, label type. */
    @Composable
    private fun Chip(text: String, scale: Float) {
        Text(
            text,
            modifier = GlanceModifier
                .background(GlanceTheme.colors.secondaryContainer)
                .cornerRadius((Space.MD * scale).dp)
                .padding(horizontal = (Space.SM * scale).dp, vertical = (Space.XS * scale).dp),
            style = TextStyle(
                color = GlanceTheme.colors.onSecondaryContainer,
                fontSize = (Type.LABEL_MEDIUM * scale).sp,
                fontWeight = FontWeight.Medium,
            ),
        )
    }

    /** Label + active dot + right-aligned percent, the bar, and the reset countdown. */
    @Composable
    private fun BarBlock(
        label: String,
        w: Usage.Window?,
        withDay: Boolean,
        periodMs: Long,
        idleText: String,
        scale: Float,
        detailed: Boolean,
        showResets: Boolean,
        pred: History.Prediction?,
        timeAware: Boolean,
        showRemaining: Boolean,
        nowMs: Long,
    ) {
        val pct = Fmt.shownPct(w?.pct ?: 0.0, showRemaining)
        val progress = Fmt.shownProgress(w?.pct ?: 0.0, showRemaining) / 100f
        val tone = severity(w, timeAware, periodMs, null, nowMs)
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        label,
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = (Type.TITLE_SMALL * scale).sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    if (w?.active == true) {
                        Spacer(GlanceModifier.width((Space.XS * scale).dp))
                        ActiveDot(scale)
                    }
                }
                Spacer(GlanceModifier.defaultWeight())
                Text(
                    "$pct%",
                    style = TextStyle(
                        color = tone,
                        fontSize = (Type.TITLE_LARGE * scale).sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }
            Spacer(GlanceModifier.height((Space.XS * scale).dp))
            LinearProgressIndicator(
                progress = progress,
                // M3 linear progress is a 4dp track.
                modifier = GlanceModifier.fillMaxWidth().height((Space.XS * scale).dp),
                color = tone,
                backgroundColor = GlanceTheme.colors.surfaceVariant,
            )
            if (showResets) {
                Spacer(GlanceModifier.height((Space.XS * scale).dp))
                Text(
                    Fmt.resetLine(w?.resetsAt, withDay, detailed, Fmt.outMark(pred, withDay), idleText),
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = (Type.BODY_SMALL * scale).sp,
                    ),
                )
            }
        }
    }

    @Composable
    private fun Footer(
        d: Usage.Data,
        scale: Float,
        preds: Map<String, History.Prediction>,
        today: DailyTarget.Result?,
        service: ServiceStatus.Status?,
        timeAware: Boolean,
        showRemaining: Boolean,
        lastError: String,
        rateLimitUntil: Long,
        nowMs: Long,
    ) {
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            if (service?.hasProblem == true) {
                Text(
                    "⚠ ${service.compactLine()}",
                    maxLines = 1,
                    style = TextStyle(
                        color = ColorProvider(ServiceStatus.colorRes(service)),
                        fontSize = (Type.BODY_SMALL * scale).sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
                Spacer(GlanceModifier.height((Space.XS * scale).dp))
            }

            if (today != null) {
                TodayRow(today, showRemaining, scale)
                Spacer(GlanceModifier.height((Space.SM * scale).dp))
            }

            if (d.scoped.isNotEmpty()) {
                ModelsBlock(d, scale, preds, timeAware, showRemaining, nowMs)
                Spacer(GlanceModifier.height((Space.SM * scale).dp))
            }

            Text(
                Fmt.statusFooter(d, lastError, rateLimitUntil, nowMs),
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = (Type.LABEL_SMALL * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }

    @Composable
    private fun TodayRow(today: DailyTarget.Result, showRemaining: Boolean, scale: Float) {
        val tone = if (today.idle) GlanceTheme.colors.onSurfaceVariant
        else ColorProvider(DailyTarget.colorRes(today))
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Today (${today.target.roundToInt()}%)",
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = (Type.BODY_MEDIUM * scale).sp,
                ),
            )
            Spacer(GlanceModifier.defaultWeight())
            LinearProgressIndicator(
                progress = Fmt.todayProgress(today, showRemaining) / 100f,
                modifier = GlanceModifier
                    .width((72f * scale).dp)
                    .height((Space.XS * scale).dp),
                color = tone,
                backgroundColor = GlanceTheme.colors.surfaceVariant,
            )
            Spacer(GlanceModifier.width((Space.SM * scale).dp))
            Text(
                Fmt.todayText(today, showRemaining),
                style = TextStyle(
                    color = tone,
                    fontSize = (Type.LABEL_LARGE * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }

    @Composable
    private fun ModelsBlock(
        d: Usage.Data,
        scale: Float,
        preds: Map<String, History.Prediction>,
        timeAware: Boolean,
        showRemaining: Boolean,
        nowMs: Long,
    ) {
        val heading = if (d.scoped.any { it.scope != "model" || it.window.group == "session" }) {
            "By model & scope"
        } else {
            "By model (7d)"
        }
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            Text(
                heading,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = (Type.TITLE_SMALL * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Spacer(GlanceModifier.height((Space.XS * scale).dp))
            d.scoped.take(2).forEach { s ->
                ModelRow(s, d.weekly?.resetsAt, scale, timeAware, showRemaining, nowMs)
            }
            val risk = d.scoped.firstOrNull { preds[it.name]?.atRisk == true }
            if (risk != null) {
                Text(
                    risk.name + Fmt.outMark(preds[risk.name], true),
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = (Type.BODY_SMALL * scale).sp,
                    ),
                )
            }
        }
    }

    @Composable
    private fun ModelRow(
        s: Usage.Scoped,
        weeklyResetsAt: Instant?,
        scale: Float,
        timeAware: Boolean,
        showRemaining: Boolean,
        nowMs: Long,
    ) {
        val pct = Fmt.shownPct(s.window.pct, showRemaining)
        val progress = Fmt.shownProgress(s.window.pct, showRemaining) / 100f
        val tone = severity(s.window, timeAware, s.window.periodMs, weeklyResetsAt, nowMs)
        val resetNote = Fmt.ownResetNote(s.window.resetsAt, weeklyResetsAt)
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        s.name,
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = (Type.BODY_MEDIUM * scale).sp,
                        ),
                    )
                    if (s.window.active) {
                        Spacer(GlanceModifier.width((Space.XS * scale).dp))
                        ActiveDot(scale)
                    }
                }
                Spacer(GlanceModifier.defaultWeight())
                LinearProgressIndicator(
                    progress = progress,
                    modifier = GlanceModifier
                        .width((72f * scale).dp)
                        .height((Space.XS * scale).dp),
                    color = tone,
                    backgroundColor = GlanceTheme.colors.surfaceVariant,
                )
                Spacer(GlanceModifier.width((Space.SM * scale).dp))
                Text(
                    "$pct%",
                    style = TextStyle(
                        color = tone,
                        fontSize = (Type.LABEL_LARGE * scale).sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }
            // Own reset note sits on a right-aligned subline so every model's
            // progress bar stays aligned.
            if (resetNote != null) {
                Text(
                    resetNote,
                    maxLines = 1,
                    modifier = GlanceModifier.fillMaxWidth(),
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurfaceVariant,
                        fontSize = (Type.LABEL_SMALL * scale).sp,
                        textAlign = TextAlign.End,
                    ),
                )
            }
        }
    }

    /** Shortest form: logo + the headline numbers (+ optional Today on wide placements). */
    @Composable
    private fun CompactRow(
        d: Usage.Data,
        today: DailyTarget.Result?,
        service: ServiceStatus.Status?,
        timeAware: Boolean,
        showRemaining: Boolean,
        wide: Boolean,
        scale: Float,
        nowMs: Long,
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Logo(scale)
            if (service?.hasProblem == true) {
                Spacer(GlanceModifier.width((Space.XS * scale).dp))
                StatusDot(ServiceStatus.colorRes(service), scale)
            }
            Spacer(GlanceModifier.width((Space.SM * scale).dp))
            Pct(
                label = "S",
                text = "${Fmt.shownPct(d.session?.pct ?: 0.0, showRemaining)}%",
                color = severity(d.session, timeAware, History.SESSION_MS, null, nowMs),
                scale = scale,
            )
            Spacer(GlanceModifier.width((Space.MD * scale).dp))
            Pct(
                label = "W",
                text = "${Fmt.shownPct(d.weekly?.pct ?: 0.0, showRemaining)}%",
                color = severity(d.weekly, timeAware, History.WEEKLY_MS, null, nowMs),
                scale = scale,
            )
            if (wide && today != null) {
                Spacer(GlanceModifier.width((Space.MD * scale).dp))
                Pct(
                    label = "1d",
                    text = Fmt.todayText(today, showRemaining),
                    color = if (today.idle) GlanceTheme.colors.onSurfaceVariant
                    else ColorProvider(DailyTarget.colorRes(today)),
                    scale = scale,
                )
            }
        }
    }

    @Composable
    private fun Pct(label: String, text: String, color: ColorProvider, scale: Float) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$label ",
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = (Type.LABEL_MEDIUM * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Text(
                text,
                style = TextStyle(
                    color = color,
                    fontSize = (Type.TITLE_LARGE * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }

    @Composable
    private fun Hint(text: String, scale: Float) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Logo(scale)
            Spacer(GlanceModifier.width((Space.SM * scale).dp))
            Text(
                text,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = (Type.TITLE_SMALL * scale).sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }

    @Composable
    private fun Logo(scale: Float) {
        Image(
            provider = ImageProvider(R.drawable.ic_stat),
            contentDescription = null,
            colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
            modifier = GlanceModifier.size((Type.TITLE_MEDIUM * scale).dp),
        )
    }

    /** Accent dot marking the limit that binds right now. */
    @Composable
    private fun ActiveDot(scale: Float) {
        Image(
            provider = ImageProvider(R.drawable.ic_dot),
            contentDescription = "Limit that applies now",
            colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
            modifier = GlanceModifier.size((6f * scale).dp),
        )
    }

    /** Service-status dot (green operational, amber degraded, red outage). */
    @Composable
    private fun StatusDot(colorRes: Int, scale: Float) {
        Image(
            provider = ImageProvider(R.drawable.ic_dot),
            contentDescription = "Claude service status",
            colorFilter = ColorFilter.tint(ColorProvider(colorRes)),
            modifier = GlanceModifier.size((7f * scale).dp),
        )
    }

    /**
     * Traffic lights: dynamic color can't express "healthy vs nearly spent",
     * and that reading is the point of the widget. Tones are picked per theme
     * so they stay legible on both a light and a dark widget background.
     */
    private fun severity(
        w: Usage.Window?,
        timeAware: Boolean,
        periodMs: Long,
        fallbackResetsAt: Instant?,
        nowMs: Long,
    ): ColorProvider = ColorProvider(
        Severity.colorRes(w, timeAware, periodMs, fallbackResetsAt, nowMs)
    )
}
