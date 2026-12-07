package com.claudefinances.app.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.claudefinances.app.model.Transaction
import com.claudefinances.app.model.TxKind
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes every transaction to a CSV file in the app's private cache and hands it
 * to the Android share sheet. Nothing is uploaded unless you pick an app to share to.
 */
object CsvExporter {

    private const val HEADER = "Date,Time,Type,Kind,Amount,Merchant,Category,Source,Reference"

    fun buildShareIntent(context: Context, transactions: List<Transaction>): Intent {
        val dir = File(context.cacheDir, "exports")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }

        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.UK).format(Date())
        val file = File(dir, "claude-finances-$stamp.csv")
        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.UK)
        val timeFormat = SimpleDateFormat("HH:mm", Locale.UK)

        file.bufferedWriter().use { out ->
            out.write(HEADER)
            out.newLine()
            for (tx in transactions.sortedBy { it.timestamp }) {
                val date = Date(tx.timestamp)
                val row = listOf(
                    dateFormat.format(date),
                    timeFormat.format(date),
                    if (tx.type == "DEBIT") "Debit" else "Credit",
                    TxKind.label(tx.kind),
                    String.format(Locale.US, "%.2f", tx.amount),
                    tx.merchant,
                    tx.category,
                    tx.source,
                    tx.refNo ?: ""
                ).joinToString(",") { escape(it) }
                out.write(row)
                out.newLine()
            }
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Claude Finances export $stamp")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "Export transactions")
    }

    /** Quotes a field when it holds a comma, quote or line break; a leading = + - @ is neutralised for spreadsheets. */
    private fun escape(value: String): String {
        var v = value
        if (v.isNotEmpty() && v[0] in "=+-@") v = "'$v"
        return if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + v.replace("\"", "\"\"") + "\""
        } else {
            v
        }
    }
}
