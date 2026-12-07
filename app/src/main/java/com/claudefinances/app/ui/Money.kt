package com.claudefinances.app.ui

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** Indian grouping (₹1,72,000), with paise only when there are any. */
object Money {
    private val whole = NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply {
        maximumFractionDigits = 0
        minimumFractionDigits = 0
    }
    private val exact = NumberFormat.getCurrencyInstance(Locale("en", "IN")).apply {
        maximumFractionDigits = 2
        minimumFractionDigits = 2
    }

    fun format(v: Double): String =
        if (abs(v - v.roundToLong()) < 0.005) whole.format(v) else exact.format(v)

    fun rounded(v: Double): String = whole.format(v)
}
