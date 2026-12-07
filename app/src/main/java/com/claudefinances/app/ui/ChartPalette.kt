package com.claudefinances.app.ui

import android.graphics.Color

/** Chart colours from Claude's palette: clay once, then warm neutrals. */
object ChartPalette {
    const val CLAY = 0xFFD97757.toInt()
    const val TRACK = 0xFF262624.toInt()
    const val TEXT_PRIMARY = 0xFFF4F3EE.toInt()
    const val TEXT_SECONDARY = 0xFFA5A49A.toInt()
    const val TEXT_MUTED = 0xFF7D7B74.toInt()
    const val QUIET_BAR = 0xFF3A3936.toInt()

    /** The largest share is clay; the rest step down through ivory greys and kraft. */
    val SHADES = intArrayOf(
        CLAY,
        0xFFC3C2B7.toInt(),
        0xFFD4A27F.toInt(),
        0xFF8F8D86.toInt(),
        0xFF5E5D59.toInt(),
        0xFF3A3936.toInt()
    )

    fun withAlpha(colour: Int, alpha: Float): Int =
        Color.argb((alpha * 255).toInt().coerceIn(0, 255), Color.red(colour), Color.green(colour), Color.blue(colour))

    /** ₹950, ₹12.4k, ₹1.2L: short labels for chart text. */
    fun compactRupees(value: Double): String = when {
        value >= 100_000 -> "₹" + trim(value / 100_000) + "L"
        value >= 1_000 -> "₹" + trim(value / 1_000) + "k"
        else -> "₹" + value.toLong()
    }

    private fun trim(v: Double): String {
        val s = String.format(java.util.Locale.US, "%.1f", v)
        return if (s.endsWith(".0")) s.dropLast(2) else s
    }
}
