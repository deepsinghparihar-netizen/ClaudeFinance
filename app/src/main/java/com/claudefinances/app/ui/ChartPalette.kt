package com.claudefinances.app.ui

import android.graphics.Color

/** Terracotta (#D97757) shades on AMOLED black, shared by both charts. */
object ChartPalette {
    const val TERRACOTTA = 0xFFD97757.toInt()
    const val TRACK = 0xFF1B1917.toInt()
    const val TEXT_PRIMARY = 0xFFF5F2EB.toInt()
    const val TEXT_SECONDARY = 0xFF9B958B.toInt()
    const val TEXT_MUTED = 0xFF6E6961.toInt()

    /** Six steps of the same terracotta, from full strength down to deep and pale tints. */
    val SHADES = intArrayOf(
        TERRACOTTA,
        0xFFE9A58D.toInt(),
        0xFFB25A3D.toInt(),
        0xFFF3CBBB.toInt(),
        0xFF8A4127.toInt(),
        0xFF5E2D1C.toInt()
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
