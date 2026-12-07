package com.claudefinances.app.sms

import android.content.Context
import android.net.Uri
import com.claudefinances.app.data.TransactionDbHelper
import com.claudefinances.app.parser.TransactionParser

object SmsTransactionReader {

    fun scanInbox(context: Context, db: TransactionDbHelper, daysBack: Int = 90): Int {
        val cutoffMillis = System.currentTimeMillis() - (daysBack.toLong() * 24L * 60L * 60L * 1000L)
        val uri = Uri.parse("content://sms/inbox")
        val projection = arrayOf("address", "body", "date")
        val selection = "date >= ?"
        val selectionArgs = arrayOf(cutoffMillis.toString())

        var addedCount = 0
        val cursor = context.contentResolver.query(
            uri,
            projection,
            selection,
            selectionArgs,
            "date DESC"
        )

        cursor?.use {
            val addrIdx = it.getColumnIndex("address")
            val bodyIdx = it.getColumnIndex("body")
            val dateIdx = it.getColumnIndex("date")

            while (it.moveToNext()) {
                val sender = if (addrIdx >= 0) it.getString(addrIdx) ?: "" else ""
                val body = if (bodyIdx >= 0) it.getString(bodyIdx) ?: "" else ""
                val timestamp = if (dateIdx >= 0) it.getLong(dateIdx) else System.currentTimeMillis()

                val parsed = TransactionParser.parse(
                    body = body,
                    sender = sender,
                    timestamp = timestamp,
                    source = "SMS"
                )
                if (parsed != null && db.insertIfNotExists(parsed)) {
                    addedCount++
                }
            }
        }
        return addedCount
    }
}
