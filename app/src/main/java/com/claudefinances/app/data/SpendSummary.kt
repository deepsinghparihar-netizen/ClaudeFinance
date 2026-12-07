package com.claudefinances.app.data

import android.content.Context
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale

/** Today's and this month's spending, shared by the widget and the daily alert. */
object SpendSummary {

    data class Totals(val today: Double, val month: Double)

    fun load(context: Context): Totals {
        val db = TransactionDbHelper(context.applicationContext)
        return try {
            Totals(
                today = db.getTotalsBetween(startOfToday()).spent,
                month = db.getTotalsBetween(startOfMonth()).spent
            )
        } finally {
            db.close()
        }
    }

    fun format(amount: Double): String =
        NumberFormat.getCurrencyInstance(Locale("en", "IN")).format(amount)

    fun startOfToday(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun startOfMonth(): Long = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
