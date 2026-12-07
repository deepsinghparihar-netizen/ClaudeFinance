package com.claudefinances.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Category share as a donut, with a legend underneath. Drawn by hand on a Canvas,
 * so it needs no chart library.
 */
class DonutChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Slice(val label: String, val value: Double, val colour: Int)

    private var slices: List<Slice> = emptyList()
    private var total = 0.0

    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity
    private val ringWidth = 14f * density
    private val donutSize = 168f * density
    private val legendRowHeight = 28f * density
    private val legendTop = 20f * density

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ringWidth
        strokeCap = Paint.Cap.BUTT
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val totalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ChartPalette.TEXT_PRIMARY
        textSize = 24f * scaled
        textAlign = Paint.Align.CENTER
        typeface = Type.serif(24f, 380)
        fontFeatureSettings = "lnum, tnum"
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ChartPalette.TEXT_SECONDARY
        textSize = 12f * scaled
        textAlign = Paint.Align.CENTER
        typeface = Type.sans(380)
    }
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ChartPalette.TEXT_PRIMARY
        textSize = 14f * scaled
        typeface = Type.sans(380)
    }
    private val legendValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ChartPalette.TEXT_SECONDARY
        textSize = 13f * scaled
        textAlign = Paint.Align.RIGHT
        typeface = Type.sans(380)
        fontFeatureSettings = "tnum"
    }
    private val arcRect = RectF()

    /** [data] is category to amount; the five largest get their own slice. */
    fun setData(data: List<Pair<String, Double>>) {
        val sorted = data.filter { it.second > 0.0 }.sortedByDescending { it.second }
        val top = sorted.take(5)
        val rest = sorted.drop(5).sumOf { it.second }
        val withRest = if (rest > 0.0) top + ("Everything else" to rest) else top
        slices = withRest.mapIndexed { i, (label, value) ->
            Slice(label, value, ChartPalette.SHADES[i % ChartPalette.SHADES.size])
        }
        total = slices.sumOf { it.value }
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val rows = slices.size.coerceAtLeast(1)
        val height = donutSize + legendTop + rows * legendRowHeight + paddingTop + paddingBottom
        setMeasuredDimension(width, height.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val size = min(donutSize, width.toFloat() - paddingLeft - paddingRight)
        val radius = (size - ringWidth) / 2f
        val cy = paddingTop + size / 2f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        if (total <= 0.0) {
            ringPaint.color = ChartPalette.TRACK
            canvas.drawArc(arcRect, 0f, 360f, false, ringPaint)
            canvas.drawText("Nothing spent yet", cx, cy + captionPaint.textSize / 3f, captionPaint)
            return
        }

        val gap = if (slices.size > 1) 2f else 0f
        var start = -90f
        for (slice in slices) {
            val sweep = (slice.value / total * 360.0).toFloat()
            ringPaint.color = slice.colour
            canvas.drawArc(arcRect, start + gap / 2f, (sweep - gap).coerceAtLeast(0.5f), false, ringPaint)
            start += sweep
        }

        canvas.drawText(ChartPalette.compactRupees(total), cx, cy + totalPaint.textSize / 3f, totalPaint)
        canvas.drawText("spent", cx, cy + totalPaint.textSize / 3f + captionPaint.textSize * 1.4f, captionPaint)

        var y = paddingTop + size + legendTop
        val left = paddingLeft.toFloat()
        val right = width - paddingRight.toFloat()
        val dotRadius = 4f * density
        for (slice in slices) {
            val baseline = y + legendRowHeight / 2f + legendPaint.textSize / 3f
            dotPaint.color = slice.colour
            canvas.drawCircle(left + dotRadius, y + legendRowHeight / 2f, dotRadius, dotPaint)
            canvas.drawText(slice.label, left + dotRadius * 3f, baseline, legendPaint)
            val percent = Math.round(slice.value / total * 100.0)
            canvas.drawText(
                "${ChartPalette.compactRupees(slice.value)}  ·  $percent%",
                right, baseline, legendValuePaint
            )
            y += legendRowHeight
        }
    }
}
