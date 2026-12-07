package com.claudefinances.app.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.claudefinances.app.data.TransactionDbHelper
import com.claudefinances.app.parser.TransactionParser
import com.claudefinances.app.widget.SpendWidgetProvider

class SmsBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val grouped = messages.groupBy { it.originatingAddress ?: "Bank" }
        val db = TransactionDbHelper(context.applicationContext)

        var added = false
        for ((sender, parts) in grouped) {
            val fullBody = parts.joinToString("") { it.messageBody ?: "" }
            val timestamp = parts.first().timestampMillis
            val parsed = TransactionParser.parse(
                body = fullBody,
                sender = sender,
                timestamp = timestamp,
                source = "SMS"
            )
            if (parsed != null && db.insertIfNotExists(parsed)) {
                added = true
            }
        }
        if (added) SpendWidgetProvider.refreshAll(context.applicationContext)
    }
}
