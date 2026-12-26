package io.github.gdevenyi.claudeusage

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.ColorUtils

/**
 * Percent-over-time line chart: history as solid polylines (split at window
 * resets, so saw-teeth show as separate segments), an optional dashed
 * even-pace reference line from 0% to 100% per cycle, plus each confident
 * trend as a dashed extension to its reset, with the 100% crossing marked
 * when it lands before the reset. Dumb by design — callers hand it prepared
 * series.
 */
class HistoryChartView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    class Series(
        val points: List<History.Point>,
        val pred: History.Prediction?,
        val color: Int,
    )

    private var series: List<Series> = emptyList()
    private var resetMarks: List<Long> = emptyList()
    private var xMin = 0L
    private var xMax = 0L
    private var now = 0L
    private var startLabel = ""
    private var endLabel = ""
    private var paceResetMs: Long? = null
    private var pacePeriodMs = 0L

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dash = Paint(line).apply {
        strokeWidth = 1.5f * resources.displayMetrics.density
        pathEffect = DashPathEffect(
            floatArrayOf(4f * resources.displayMetrics.density, 4f * resources.displayMetrics.density), 0f
        )
    }
    private val pace = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * resources.displayMetrics.density
        pathEffect = DashPathEffect(
            floatArrayOf(3f * resources.displayMetrics.density, 3f * resources.displayMetrics.density), 0f
        )
    }
    private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * resources.displayMetrics.density
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics
        )
    }

    private var gridColor = 0
    private var labelColor = 0
    private var critColor = 0

    /** The x-axis is an explicit range — a quota window or a trailing span. */
    fun show(
        series: List<Series>,
        xMin: Long,
        xMax: Long,
        now: Long,
        startLabel: String,
        endLabel: String,
        resetMarks: List<Long>,
        gridColor: Int,
        labelColor: Int,
        paceResetMs: Long? = null,
        pacePeriodMs: Long = 0L,
    ) {
        this.series = series
        this.now = now
        this.xMin = xMin
        this.xMax = xMax
        this.startLabel = startLabel
        this.endLabel = endLabel
        this.resetMarks = resetMarks
        this.gridColor = gridColor
        this.labelColor = labelColor
        this.paceResetMs = paceResetMs
        this.pacePeriodMs = pacePeriodMs
        this.critColor = context.getColor(R.color.usage_crit)
        invalidate()
    }

    private fun x(t: Long, w: Float) = (t - xMin).toFloat() / (xMax - xMin).toFloat() * w
    private fun y(p: Double, h: Float) = h - (p.coerceIn(0.0, 100.0) / 100.0).toFloat() * h

    override fun onDraw(canvas: Canvas) {
        val labelBand = text.textSize * 1.6f
        val w = width.toFloat()
        val h = height.toFloat() - labelBand
        if (w <= 0 || h <= 0 || xMax <= xMin) return

        text.color = labelColor
        if (series.all { it.points.none { p -> p.t in xMin..xMax } }) {
            canvas.drawText("No data yet", (w - text.measureText("No data yet")) / 2, h / 2, text)
            return
        }

        // Grid: 0 / 50 / 100%, plus reset marks and a hairline at "now".
        thin.color = gridColor
        for (pct in intArrayOf(0, 50, 100)) {
            val gy = y(pct.toDouble(), h)
            canvas.drawLine(0f, gy, w, gy, thin)
        }
        for (m in resetMarks) if (m in xMin..xMax) {
            canvas.drawLine(x(m, w), 0f, x(m, w), h, thin)
        }
        if (now in xMin..xMax) canvas.drawLine(x(now, w), 0f, x(now, w), h, thin)

        // Even-pace reference: sawtooth restarting at each cycle boundary,
        // 0% at window start to 100% at reset.
        val pReset = paceResetMs
        val pPeriod = pacePeriodMs
        if (pReset != null && pPeriod > 0L) {
            pace.color = ColorUtils.setAlphaComponent(labelColor, 120)
            var t = xMin
            while (t < xMax) {
                val elapsed = ((t - pReset) % pPeriod + pPeriod) % pPeriod
                val boundary = t + (pPeriod - elapsed)
                val segEnd = minOf(boundary, xMax)
                canvas.drawLine(
                    x(t, w), y(elapsed.toDouble() / pPeriod * 100.0, h),
                    x(segEnd, w), y((elapsed + segEnd - t).toDouble() / pPeriod * 100.0, h),
                    pace,
                )
                t = boundary
            }
        }

        for (s in series) {
            // History: one path per cycle, so resets break the line. Each
            // sample also gets a dot — a one-sample cycle has no line at all.
            line.color = s.color
            fill.color = s.color
            val dot = line.strokeWidth * 0.8f
            var path: Path? = null
            var prevR = 0L
            for (p in s.points) {
                if (p.t < xMin || p.t > xMax) continue
                if (path == null || p.r != prevR) {
                    path?.let { canvas.drawPath(it, line) }
                    path = Path().apply { moveTo(x(p.t, w), y(p.p, h)) }
                } else {
                    path.lineTo(x(p.t, w), y(p.p, h))
                }
                canvas.drawCircle(x(p.t, w), y(p.p, h), dot, fill)
                prevR = p.r
            }
            path?.let { canvas.drawPath(it, line) }

            // Confident trend: dashed from the fit's endpoint to the reset —
            // or to the 100% crossing, marked, when it lands before the reset.
            val pred = s.pred ?: continue
            val endT = if (pred.atRisk) pred.runOutAt!! else pred.resetsAt
            val endP = pred.lastFitP + pred.slopePerMs * (endT - pred.lastT)
            dash.color = s.color
            canvas.drawLine(
                x(pred.lastT, w), y(pred.lastFitP, h),
                x(endT, w), y(endP, h), dash,
            )
            if (pred.atRisk) {
                fill.color = critColor
                canvas.drawCircle(x(endT, w), y(100.0, h), 4f * resources.displayMetrics.density, fill)
            }
        }

        // Y labels ride the top gridline; x labels sit in the bottom band.
        canvas.drawText("100%", 2f, y(100.0, h) + text.textSize, text)
        canvas.drawText(startLabel, 0f, height.toFloat() - text.textSize * 0.3f, text)
        canvas.drawText(
            endLabel,
            w - text.measureText(endLabel),
            height.toFloat() - text.textSize * 0.3f, text,
        )
    }
}
