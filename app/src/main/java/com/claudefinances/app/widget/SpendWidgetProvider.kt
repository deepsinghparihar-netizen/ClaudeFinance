package com.claudefinances.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.claudefinances.app.MainActivity
import com.claudefinances.app.R
import com.claudefinances.app.data.SpendSummary

/** Home-screen widget showing today's and this month's spending. Tap to open the app. */
class SpendWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context, manager, appWidgetIds)
    }

    companion object {
        /** Redraws every placed widget; safe to call when none are placed. */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, SpendWidgetProvider::class.java))
            if (ids.isNotEmpty()) update(context, manager, ids)
        }

        private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val totals = SpendSummary.load(context)
            val openApp = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            for (id in ids) {
                val views = RemoteViews(context.packageName, R.layout.widget_spend).apply {
                    setTextViewText(R.id.widgetToday, SpendSummary.format(totals.today))
                    setTextViewText(R.id.widgetMonth, "This month: ${SpendSummary.format(totals.month)}")
                    setOnClickPendingIntent(R.id.widgetRoot, openApp)
                }
                manager.updateAppWidget(id, views)
            }
        }
    }
}
