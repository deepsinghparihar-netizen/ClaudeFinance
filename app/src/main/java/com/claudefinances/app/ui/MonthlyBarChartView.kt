package com.claudefinances.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Spending per month as vertical bars. The latest month is full terracotta and
 * earlier months are dimmed. Drawn by hand on a Canvas, with no chart library.
 */
class MonthlyBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var labels: List<String> = emptyList()
    private var values: List<Double> = emptyList()

    private val density = resources.displayMetrics.density
    private val scaled = resources.displayMetrics.scaledDensity
    private val chartHeight = 150f * density
    private val labelSpace = 22f * density
    private val valueSpace = 18f * density
    private val corner = 6f * density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ChartPalette.TRACK }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ChartPalette.TEXT_SECONDARY
        textSize = 12f * scaled
        textAlign = Paint.Align.CENTER
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ChartPalette.TEXT_PRIMARY
        textSize = 11f * scaled
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    /** Oldest month first; each pair is a short month label and the amount spent. */
    fun setData(data: List<Pair<String, Double>>) {
        labels = data.map { it.first }
        values = data.map { it.second }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = valueSpace + chartHeight + labelSpace + paddingTop + paddingBottom
        setMeasuredDimension(width, height.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (values.isEmpty()) return

        val max = values.maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
        val left = paddingLeft.toFloat()
        val usable = width - paddingLeft - paddingRight
        val slot = usable / values.size.toFloat()
        val barWidth = slot * 0.5f
        val top = paddingTop + valueSpace
        val bottom = top + chartHeight
        val last = values.size - 1

        for (i in values.indices) {
            val centre = left + slot * i + slot / 2f
            rect.set(centre - barWidth / 2f, top, centre + barWidth / 2f, bottom)
            canvas.drawRoundRect(rect, corner, corner, trackPaint)

            val value = values[i]
            if (value > 0.0) {
                val barTop = bottom - (value / max * chartHeight).toFloat().coerceAtLeast(corner * 2f)
                rect.set(centre - barWidth / 2f, barTop, centre + barWidth / 2f, bottom)
                barPaint.color = if (i == last) {
                    ChartPalette.TERRACOTTA
                } else {
                    ChartPalette.withAlpha(ChartPalette.TERRACOTTA, 0.45f)
                }
                canvas.drawRoundRect(rect, corner, corner, barPaint)
                canvas.drawText(ChartPalette.compactRupees(value), centre, barTop - 5f * density, valuePaint)
            }

            labelPaint.color = if (i == last) ChartPalette.TEXT_PRIMARY else ChartPalette.TEXT_SECONDARY
            canvas.drawText(labels.getOrElse(i) { "" }, centre, bottom + labelSpace - 6f * density, labelPaint)
        }
    }
}
