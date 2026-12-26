package io.github.gdevenyi.claudeusage

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.CompoundButton
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private val intervals = listOf(15, 30, 60)
    private val dailyDaysValues = listOf(
        DailyTarget.DAYS_MON_FRI,
        DailyTarget.DAYS_SUN_THU,
        DailyTarget.DAYS_ALL,
    )
    private val dailyDaysLabels = listOf("Mon–Fri", "Sun–Thu", "Every day")

    // State changes from off-screen writers (the refresh worker, a code
    // exchange finishing after a rotation destroyed its activity) repaint
    // whichever instance is currently visible. Field: prefs hold listeners
    // weakly, so an inline lambda would be collected.
    private val onPrefChange =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> updateUi() }

    // Fields, not inline: updateUi() detaches them while it syncs the
    // switches, so only a real user toggle — never a programmatic
    // setChecked — triggers side effects or permission asks.
    private val onNotifToggle = CompoundButton.OnCheckedChangeListener { _, checked ->
        Store(this).notifEnabled = checked
        if (checked) askNotifPermission()
        Notif.update(this)
    }

    private val onAlertToggle = CompoundButton.OnCheckedChangeListener { _, checked ->
        Store(this).alertsEnabled = checked
        if (checked) askNotifPermission()
    }

    private val onThresholdToggle = CompoundButton.OnCheckedChangeListener { _, checked ->
        Store(this).thresholdAlertsEnabled = checked
        if (checked) askNotifPermission()
    }

    private val onTimeAwareToggle = CompoundButton.OnCheckedChangeListener { _, checked ->
        Store(this).timeAwareColors = checked
        RefreshWorker.repaint(this)
    }

    private val onRemainingToggle = CompoundButton.OnCheckedChangeListener { _, checked ->
        Store(this).showRemaining = checked
        RefreshWorker.repaint(this)
    }

    private val onDailyTargetToggle = CompoundButton.OnCheckedChangeListener { _, checked ->
        Store(this).dailyTargetEnabled = checked
        RefreshWorker.repaint(this)
    }

    private val onStatusCheckToggle = CompoundButton.OnCheckedChangeListener { _, checked ->
        Store(this).statusCheckEnabled = checked
        if (checked) RefreshWorker.refreshNow(this) else RefreshWorker.repaint(this)
    }

    private fun askNotifPermission() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun openStatusPage() {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ServiceStatus.PAGE_URL)))
    }

    override fun onStart() {
        super.onStart()
        Store(this).prefs.registerOnSharedPreferenceChangeListener(onPrefChange)
        updateUi()
    }

    override fun onStop() {
        super.onStop()
        Store(this).prefs.unregisterOnSharedPreferenceChangeListener(onPrefChange)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Edge-to-edge is mandatory since Android 15: inset the content ourselves.
        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            // ime() too, or the keyboard covers the code field with no way
            // to scroll to it (edge-to-edge stops the system resizing us).
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val store = Store(this)

        findViewById<ImageView>(R.id.serviceDot).setOnClickListener { openStatusPage() }
        findViewById<MaterialCardView>(R.id.serviceCard).setOnClickListener { openStatusPage() }
        findViewById<ImageButton>(R.id.refreshBtn).setOnClickListener {
            RefreshWorker.refreshNow(this, force = true)
            Toast.makeText(this, "Refreshing…", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.loginBtn).setOnClickListener {
            val verifier = Auth.newVerifier()
            store.pendingVerifier = verifier
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Auth.authorizeUrl(verifier))))
            updateUi()
        }

        findViewById<MaterialButton>(R.id.submitBtn).setOnClickListener {
            val input = findViewById<TextView>(R.id.codeInput)
            val code = input.text.toString()
            val verifier = store.pendingVerifier
            if (code.isBlank() || verifier == null) {
                Toast.makeText(this, "Start login first, then paste the code", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            it.isEnabled = false
            Thread {
                val err = try {
                    Auth.exchangeCode(this, code, verifier)
                    store.pendingVerifier = null
                    null
                } catch (e: Exception) {
                    e.message
                }
                runOnUiThread {
                    it.isEnabled = true
                    if (err == null) {
                        Toast.makeText(this, "Logged in", Toast.LENGTH_SHORT).show()
                        input.text = ""
                        getSystemService(InputMethodManager::class.java)
                            .hideSoftInputFromWindow(input.windowToken, 0)
                        RefreshWorker.schedule(this)
                        RefreshWorker.refreshNow(this, force = true)
                    } else {
                        Toast.makeText(this, "Login failed: $err", Toast.LENGTH_LONG).show()
                    }
                    updateUi()
                }
            }.start()
        }

        findViewById<MaterialButton>(R.id.logoutBtn).setOnClickListener {
            store.clearTokens()
            store.clearAccountState()
            History.clear(this)
            Notif.update(this)
            RefreshWorker.repaint(this)
            updateUi()
        }

        findViewById<MaterialButton>(R.id.releasesBtn).setOnClickListener {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/gdevenyi/android-claude-usage/releases"),
                )
            )
        }

        findViewById<MaterialSwitch>(R.id.notifSwitch).setOnCheckedChangeListener(onNotifToggle)
        findViewById<MaterialSwitch>(R.id.alertSwitch).setOnCheckedChangeListener(onAlertToggle)
        findViewById<MaterialSwitch>(R.id.thresholdSwitch).setOnCheckedChangeListener(onThresholdToggle)
        findViewById<MaterialSwitch>(R.id.timeAwareSwitch).setOnCheckedChangeListener(onTimeAwareToggle)
        findViewById<MaterialSwitch>(R.id.remainingSwitch).setOnCheckedChangeListener(onRemainingToggle)
        findViewById<MaterialSwitch>(R.id.dailyTargetSwitch).setOnCheckedChangeListener(onDailyTargetToggle)
        findViewById<MaterialSwitch>(R.id.statusCheckSwitch).setOnCheckedChangeListener(onStatusCheckToggle)

        // One automatic ask, on first launch only. Android 13 stops showing
        // the dialog after two denials, so repeated surprise prompts on every
        // start would burn that quota with the switch still reading "on".
        if ((store.notifEnabled || store.alertsEnabled || store.thresholdAlertsEnabled) &&
            !store.notifAsked &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            store.notifAsked = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val dailyDays = findViewById<MaterialAutoCompleteTextView>(R.id.dailyDaysInput)
        val dayIdx = dailyDaysValues.indexOf(store.dailyTargetDays).coerceAtLeast(0)
        dailyDays.setText(dailyDaysLabels[dayIdx], false)
        dailyDays.setOnItemClickListener { _, _, pos, _ ->
            val value = dailyDaysValues.getOrElse(pos) { DailyTarget.DAYS_MON_FRI }
            if (store.dailyTargetDays != value) {
                store.dailyTargetDays = value
                RefreshWorker.repaint(this)
            }
        }

        val interval = findViewById<MaterialAutoCompleteTextView>(R.id.intervalInput)
        interval.setText("${store.intervalMin} min", false)
        interval.setOnItemClickListener { _, _, pos, _ ->
            if (store.intervalMin != intervals[pos]) {
                store.intervalMin = intervals[pos]
                RefreshWorker.schedule(this)
            }
        }

        RefreshWorker.schedule(this)
        // An app upgrade kills the Glance session and leaves the widget stuck
        // on its loading view; this repaints it. Sideloading makes that common.
        RefreshWorker.refreshNow(this)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (results.firstOrNull() != PackageManager.PERMISSION_GRANTED &&
            !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            // Quota exhausted: the dialog will never show again on its own.
            Toast.makeText(
                this, "Notifications are blocked — allow them in system settings",
                Toast.LENGTH_LONG,
            ).show()
        }
        Notif.update(this)
    }

    private fun syncSwitch(id: Int, checked: Boolean, listener: CompoundButton.OnCheckedChangeListener) {
        val sw = findViewById<MaterialSwitch>(id)
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = checked
        sw.setOnCheckedChangeListener(listener)
    }

    private fun updateUi() {
        val store = Store(this)
        val now = System.currentTimeMillis()
        val cached = Usage.cached(this)
        val showRemaining = store.showRemaining
        val suffix = if (showRemaining) " left" else ""

        findViewById<TextView>(R.id.status).text = when {
            store.authBroken -> "Session expired — log in again"
            store.loggedIn -> listOfNotNull(
                "Logged in",
                store.plan.ifEmpty { null },
                cached?.let {
                    val sPct = Fmt.shownPct(it.session?.pct ?: 0.0, showRemaining)
                    val wPct = Fmt.shownPct(it.weekly?.pct ?: 0.0, showRemaining)
                    "session $sPct%$suffix, weekly $wPct%$suffix"
                },
            ).joinToString(" · ")
            else -> "Not logged in"
        }

        updateServiceStatus(now)
        updateErrorBanner(store, now)

        val needsLogin = !store.loggedIn || store.authBroken
        val pasteVis = if (needsLogin && store.pendingVerifier != null) View.VISIBLE else View.GONE
        findViewById<MaterialButton>(R.id.loginBtn).visibility =
            if (needsLogin) View.VISIBLE else View.GONE
        findViewById<MaterialButton>(R.id.logoutBtn).visibility =
            if (store.loggedIn) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.codeHint).visibility = pasteVis
        findViewById<TextInputLayout>(R.id.codeField).visibility = pasteVis
        findViewById<MaterialButton>(R.id.submitBtn).visibility = pasteVis

        syncSwitch(R.id.notifSwitch, store.notifEnabled, onNotifToggle)
        syncSwitch(R.id.alertSwitch, store.alertsEnabled, onAlertToggle)
        syncSwitch(R.id.thresholdSwitch, store.thresholdAlertsEnabled, onThresholdToggle)
        syncSwitch(R.id.timeAwareSwitch, store.timeAwareColors, onTimeAwareToggle)
        syncSwitch(R.id.remainingSwitch, store.showRemaining, onRemainingToggle)
        syncSwitch(R.id.dailyTargetSwitch, store.dailyTargetEnabled, onDailyTargetToggle)
        syncSwitch(R.id.statusCheckSwitch, store.statusCheckEnabled, onStatusCheckToggle)

        findViewById<TextInputLayout>(R.id.dailyDaysField).visibility =
            if (store.dailyTargetEnabled) View.VISIBLE else View.GONE
        val dayIdx = dailyDaysValues.indexOf(store.dailyTargetDays).coerceAtLeast(0)
        findViewById<MaterialAutoCompleteTextView>(R.id.dailyDaysInput)
            .setText(dailyDaysLabels[dayIdx], false)

        updateDetails(store, cached, now)
        updateCharts(store, cached, now)
    }

    private fun updateServiceStatus(nowMs: Long) {
        val service = ServiceStatus.cached(this, nowMs)
        val dot = findViewById<ImageView>(R.id.serviceDot)
        val card = findViewById<MaterialCardView>(R.id.serviceCard)
        if (service == null) {
            dot.visibility = View.GONE
            card.visibility = View.GONE
            return
        }
        val tone = getColor(ServiceStatus.colorRes(service))
        dot.visibility = View.VISIBLE
        dot.imageTintList = ColorStateList.valueOf(tone)
        dot.contentDescription = if (service.hasProblem) {
            service.summaryLines().joinToString("\n")
        } else {
            "Claude services operational"
        }

        if (!service.hasProblem) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        card.setCardBackgroundColor(ColorUtils.setAlphaComponent(tone, 32))
        findViewById<TextView>(R.id.serviceCardIssues).apply {
            text = service.summaryLines().joinToString("\n") { "⚠ $it" }
            setTextColor(tone)
        }
        findViewById<TextView>(R.id.serviceCardArrow).setTextColor(tone)
        val inc = findViewById<TextView>(R.id.serviceCardIncident)
        if (service.incident.isNotEmpty()) {
            inc.visibility = View.VISIBLE
            inc.text = service.incident
            inc.setTextColor(tone)
        } else {
            inc.visibility = View.GONE
        }
    }

    private fun updateErrorBanner(store: Store, nowMs: Long) {
        val banner = findViewById<MaterialCardView>(R.id.errorBanner)
        val label = findViewById<TextView>(R.id.errorBannerText)
        if (!store.loggedIn || store.authBroken) {
            banner.visibility = View.GONE
            return
        }
        val (msg, tone) = when {
            store.lastError == "rate_limited" && store.rateLimitUntil > nowMs ->
                "⚠ ${Fmt.rateLimitText(store.rateLimitUntil, nowMs)} — showing cached data" to
                    getColor(R.color.usage_crit)
            store.lastError == "network" ->
                "⚠ Network error — showing cached data" to getColor(R.color.usage_warn)
            else -> {
                banner.visibility = View.GONE
                return
            }
        }
        banner.visibility = View.VISIBLE
        banner.setCardBackgroundColor(ColorUtils.setAlphaComponent(tone, 32))
        label.text = msg
        label.setTextColor(tone)
    }

    /** What the widget has no room for. The section hides while empty. */
    private fun updateDetails(store: Store, d: Usage.Data?, nowMs: Long) {
        val activeData = if (store.loggedIn) d else null
        val timeAware = store.timeAwareColors
        val showRemaining = store.showRemaining

        // Today (daily target)
        val today = if (activeData != null) DailyTarget.forCurrent(this, activeData, nowMs) else null
        val todaySection = findViewById<View>(R.id.todaySection)
        if (today == null) {
            todaySection.visibility = View.GONE
        } else {
            todaySection.visibility = View.VISIBLE
            val onSurfaceVariant = MaterialColors.getColor(
                findViewById(R.id.root),
                com.google.android.material.R.attr.colorOnSurfaceVariant,
            )
            val color = if (today.idle) onSurfaceVariant else getColor(DailyTarget.colorRes(today))
            findViewById<TextView>(R.id.todaySummary).text =
                "Left today (weekly limit): ${today.leftToday.roundToInt()}%"
            findViewById<TextView>(R.id.todayPct).apply {
                text = Fmt.todayText(today, showRemaining)
                setTextColor(color)
            }
            findViewById<LinearProgressIndicator>(R.id.todayBar).apply {
                progress = Fmt.todayProgress(today, showRemaining)
                setIndicatorColor(color)
            }
            val usedOrLeft = if (showRemaining) "left" else "used"
            val weeklyShown = Fmt.shownPct(today.weeklyUsed, showRemaining)
            val parts = mutableListOf(
                "Target by end of today: ${today.target.roundToInt()}% ($usedOrLeft $weeklyShown%)",
                "Workdays left: ${today.workdaysLeft}",
            )
            today.since?.let { parts += "Counted from ${Fmt.clock(it, false)}" }
            findViewById<TextView>(R.id.todayMeta).text = parts.joinToString(" · ")
        }

        // Scoped limits (models, surfaces, other kinds)
        val scoped = activeData?.scoped.orEmpty()
        findViewById<TextView>(R.id.scopedTitle).visibility =
            if (scoped.isEmpty()) View.GONE else View.VISIBLE
        val scopedRows = findViewById<LinearLayout>(R.id.scopedRows)
        scopedRows.removeAllViews()
        scoped.forEach { s ->
            val row = layoutInflater.inflate(R.layout.limit_row, scopedRows, false)
            val pct = Fmt.shownPct(s.window.pct, showRemaining)
            val progress = Fmt.shownProgress(s.window.pct, showRemaining)
            val color = getColor(
                Severity.colorRes(s.window, timeAware, s.window.periodMs, activeData?.weekly?.resetsAt, nowMs)
            )
            row.findViewById<TextView>(R.id.limitName).apply {
                text = s.name
                setCompoundDrawablesRelativeWithIntrinsicBounds(
                    0, 0, if (s.window.active) R.drawable.ic_dot else 0, 0,
                )
            }
            row.findViewById<LinearProgressIndicator>(R.id.limitBar).apply {
                this.progress = progress
                setIndicatorColor(color)
            }
            row.findViewById<TextView>(R.id.limitPct).apply {
                text = "$pct%"
                setTextColor(color)
            }
            val note = Fmt.ownResetNote(s.window.resetsAt, activeData?.weekly?.resetsAt, withClock = true)
            row.findViewById<TextView>(R.id.limitNote).apply {
                if (note != null) {
                    visibility = View.VISIBLE
                    text = note
                } else {
                    visibility = View.GONE
                }
            }
            scopedRows.addView(row)
        }

        // Weekly by product
        val shares = activeData?.breakdown.orEmpty()
        findViewById<TextView>(R.id.productTitle).visibility =
            if (shares.isEmpty()) View.GONE else View.VISIBLE
        val rows = findViewById<LinearLayout>(R.id.productRows)
        rows.removeAllViews()
        shares.forEach { sh ->
            // A share is not a risk: the bar keeps the default primary
            // colour, not the traffic lights.
            val row = layoutInflater.inflate(R.layout.share_row, rows, false)
            row.findViewById<TextView>(R.id.shareName).text = sh.name
            row.findViewById<LinearProgressIndicator>(R.id.shareBar).progress = sh.pct.roundToInt()
            row.findViewById<TextView>(R.id.sharePct).text = "${sh.pct.roundToInt()}%"
            rows.addView(row)
        }

        // Extra usage (monthly) — spend limit, never flipped by showRemaining.
        val extra = activeData?.extra
        findViewById<View>(R.id.extraTitle).visibility = if (extra == null) View.GONE else View.VISIBLE
        findViewById<View>(R.id.extraRow).visibility = if (extra == null) View.GONE else View.VISIBLE
        findViewById<View>(R.id.extraBar).visibility =
            if (extra == null || extra.unlimited) View.GONE else View.VISIBLE
        findViewById<View>(R.id.extraPct).visibility =
            if (extra == null || extra.unlimited) View.GONE else View.VISIBLE
        val reason = findViewById<TextView>(R.id.extraReason)
        reason.visibility = if (extra?.disabledReason.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (extra != null) {
            findViewById<TextView>(R.id.extraSpent).text =
                "${extra.money(extra.used)} / ${extra.limitText()} spent"
            if (!extra.unlimited) {
                // Money spent is a risk, so this one does take the traffic lights.
                val color = getColor(Severity.colorForLevel(Severity.level(extra.pct, "")))
                findViewById<TextView>(R.id.extraPct).apply {
                    text = "${extra.pct}%"
                    setTextColor(color)
                }
                findViewById<LinearProgressIndicator>(R.id.extraBar).apply {
                    progress = extra.pct.coerceAtMost(100)
                    setIndicatorColor(color)
                }
            }
            if (extra.disabledReason.isNotEmpty()) {
                reason.text = "Disabled: ${extra.formattedDisabledReason()}"
            }
        }

        findViewById<View>(R.id.details).visibility =
            if (today == null && scoped.isEmpty() && shares.isEmpty() && extra == null) View.GONE
            else View.VISIBLE
    }

    private fun styledActiveLabel(
        name: String,
        active: Boolean,
        accentColor: Int,
    ): CharSequence {
        if (!active) return name
        return SpannableStringBuilder(name).apply {
            val start = length
            append(" •")
            setSpan(ForegroundColorSpan(accentColor), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun updateCharts(store: Store, d: Usage.Data?, now: Long) {
        val hist = History.readAll(this)
        val preds = History.predictions(this, now)
        val root = findViewById<View>(R.id.root)
        val primary = MaterialColors.getColor(root, com.google.android.material.R.attr.colorPrimary)
        val tertiary = MaterialColors.getColor(root, com.google.android.material.R.attr.colorTertiary)
        val grid = ColorUtils.setAlphaComponent(
            MaterialColors.getColor(root, com.google.android.material.R.attr.colorOutline), 70
        )
        val label = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val showPace = store.timeAwareColors

        val weeklyMarks = hist["weekly"].orEmpty().map { it.r }.distinct()
        val modelKey = hist.keys.firstOrNull { it.contains("fable", ignoreCase = true) }
            ?: (hist.keys - setOf("session", "weekly")).firstOrNull()
        val modelActive = modelKey != null &&
            d?.scoped?.firstOrNull { it.name == modelKey }?.window?.active == true

        // The window figures span the full current quota window (start to
        // reset), so the dashed trend visibly races the right edge. Between
        // sessions the newest cycle's window is shown as-is.
        fun window(key: String, ms: Long, withDay: Boolean): Triple<Long, Long, String> {
            val r = hist[key]?.lastOrNull()?.r
            return if (r != null) Triple(r - ms, r, "resets ${Fmt.clock(r, withDay)}")
            else Triple(now - ms, now, "now")
        }

        findViewById<TextView>(R.id.sessionTitle).text = SpannableStringBuilder()
            .append(styledActiveLabel("Session", d?.session?.active == true, primary))
            .append(" — current 5 h window")
        val (sMin, sMax, sEnd) = window("session", History.SESSION_MS, false)
        val sPaceReset = hist["session"]?.lastOrNull()?.r ?: d?.session?.resetsAt?.toEpochMilli()
        findViewById<HistoryChartView>(R.id.sessionChart).show(
            series = listOf(HistoryChartView.Series(hist["session"].orEmpty(), preds["session"], primary)),
            xMin = sMin,
            xMax = sMax,
            now = now,
            startLabel = Fmt.clock(sMin, false),
            endLabel = sEnd,
            resetMarks = emptyList(),
            gridColor = grid,
            labelColor = label,
            paceResetMs = if (showPace) sPaceReset else null,
            pacePeriodMs = History.SESSION_MS,
        )

        // The model rides the weekly figure too: it has a weekly limit of
        // its own, and either can be the one that runs out first.
        val weeklySeries = mutableListOf(
            HistoryChartView.Series(hist["weekly"].orEmpty(), preds["weekly"], primary)
        )
        modelKey?.let { weeklySeries += HistoryChartView.Series(hist[it].orEmpty(), preds[it], tertiary) }
        val weeklyTitleBuilder = SpannableStringBuilder()
            .append(styledActiveLabel("Weekly", d?.weekly?.active == true, primary))
        if (modelKey != null) {
            weeklyTitleBuilder.append(" & ")
                .append(styledActiveLabel(modelKey, modelActive, primary))
        }
        weeklyTitleBuilder.append(" — current 7 d window")
        findViewById<TextView>(R.id.weeklyTitle).text = weeklyTitleBuilder

        val (wMin, wMax, wEnd) = window("weekly", History.WEEKLY_MS, true)
        val wPaceReset = hist["weekly"]?.lastOrNull()?.r ?: d?.weekly?.resetsAt?.toEpochMilli()
        findViewById<HistoryChartView>(R.id.weeklyChart).show(
            series = weeklySeries,
            xMin = wMin,
            xMax = wMax,
            now = now,
            startLabel = Fmt.clock(wMin, true),
            endLabel = wEnd,
            resetMarks = weeklyMarks,
            gridColor = grid,
            labelColor = label,
            paceResetMs = if (showPace) wPaceReset else null,
            pacePeriodMs = History.WEEKLY_MS,
        )

        // The 3-week figure is history only: total plus per-model, no trend.
        val historySeries = mutableListOf(
            HistoryChartView.Series(hist["weekly"].orEmpty(), null, primary)
        )
        modelKey?.let { historySeries += HistoryChartView.Series(hist[it].orEmpty(), null, tertiary) }
        findViewById<TextView>(R.id.historyTitle).text =
            if (modelKey != null) "History, weekly & $modelKey — last 3 weeks"
            else "History, weekly — last 3 weeks"
        findViewById<HistoryChartView>(R.id.historyChart).show(
            series = historySeries,
            xMin = now - History.KEEP_MS,
            xMax = now,
            now = now,
            startLabel = "21 d ago",
            endLabel = "now",
            resetMarks = weeklyMarks,
            gridColor = grid,
            labelColor = label,
            paceResetMs = if (showPace) wPaceReset else null,
            pacePeriodMs = History.WEEKLY_MS,
        )
    }
}
