package com.claudefinances.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Clawd, drawn on the same 24 by 16 grid as the Ink Launcher and Clawd Battery.
 * Blinks now and then; nothing else moves.
 */
class ClawdView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val body = Paint().apply { color = 0xFFD97757.toInt() }
    private val shade = Paint().apply { color = 0xFFBE684D.toInt() }
    private val ink = Paint().apply { color = 0xFF141413.toInt() }
    private var eyesOpen = 1f

    private val blink = object : Runnable {
        override fun run() {
            eyesOpen = 0.25f
            invalidate()
            postDelayed({ eyesOpen = 1f; invalidate() }, 140)
            postDelayed(this, 3800L + (Math.random() * 2400).toLong())
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(blink, 2600)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val cell = min(width / 24f, height / 16f)
        val ox = (width - cell * 24f) / 2f
        val oy = (height - cell * 16f) / 2f
        fun r(x: Float, y: Float, w: Float, h: Float, p: Paint) =
            canvas.drawRect(ox + x * cell, oy + y * cell, ox + (x + w) * cell, oy + (y + h) * cell, p)

        r(4f, 0f, 16f, 12f, body)
        r(0f, 4f, 4f, 4f, body)
        r(20f, 4f, 4f, 4f, body)
        r(0f, 7f, 1f, 1f, shade)
        r(23f, 7f, 1f, 1f, shade)
        for (x in floatArrayOf(4f, 8f, 14f, 18f)) r(x, 12f, 2f, 4f, body)
        val eh = 2f * eyesOpen
        val ey = 2f + (2f - eh) / 2f
        r(6f, ey, 2f, eh, ink)
        r(16f, ey, 2f, eh, ink)
    }
}
