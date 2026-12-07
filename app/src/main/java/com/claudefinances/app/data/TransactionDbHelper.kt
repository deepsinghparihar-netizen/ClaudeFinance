package com.claudefinances.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.claudefinances.app.model.Transaction

class TransactionDbHelper(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE " + TABLE_TRANSACTIONS + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "amount REAL NOT NULL, " +
                "type TEXT NOT NULL, " +
                "merchant TEXT NOT NULL, " +
                "category TEXT NOT NULL, " +
                "source TEXT NOT NULL, " +
                "sender TEXT NOT NULL, " +
                "timestamp INTEGER NOT NULL, " +
                "raw_body TEXT NOT NULL, " +
                "unique_hash TEXT UNIQUE NOT NULL)"
        )
        db.execSQL("CREATE INDEX idx_timestamp ON $TABLE_TRANSACTIONS(timestamp DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_TRANSACTIONS")
        onCreate(db)
    }

    fun insertIfNotExists(tx: Transaction): Boolean {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("amount", tx.amount)
            put("type", tx.type)
            put("merchant", tx.merchant)
            put("category", tx.category)
            put("source", tx.source)
            put("sender", tx.sender)
            put("timestamp", tx.timestamp)
            put("raw_body", tx.rawBody)
            put("unique_hash", tx.uniqueHash)
        }
        val rowId = db.insertWithOnConflict(
            TABLE_TRANSACTIONS,
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        return rowId != -1L
    }

    fun updateCategory(id: Long, newCategory: String) {
        val db = writableDatabase
        val values = ContentValues().apply { put("category", newCategory) }
        db.update(TABLE_TRANSACTIONS, values, "id = ?", arrayOf(id.toString()))
    }

    fun deleteById(id: Long) {
        val db = writableDatabase
        db.delete(TABLE_TRANSACTIONS, "id = ?", arrayOf(id.toString()))
    }

    fun getTransactionsSince(startMillis: Long): List<Transaction> {
        val db = readableDatabase
        val list = mutableListOf<Transaction>()
        val cursor = db.query(
            TABLE_TRANSACTIONS,
            null,
            "timestamp >= ?",
            arrayOf(startMillis.toString()),
            null,
            null,
            "timestamp DESC"
        )
        cursor.use {
            while (it.moveToNext()) {
                list.add(
                    Transaction(
                        id = it.getLong(it.getColumnIndexOrThrow("id")),
                        amount = it.getDouble(it.getColumnIndexOrThrow("amount")),
                        type = it.getString(it.getColumnIndexOrThrow("type")),
                        merchant = it.getString(it.getColumnIndexOrThrow("merchant")),
                        category = it.getString(it.getColumnIndexOrThrow("category")),
                        source = it.getString(it.getColumnIndexOrThrow("source")),
                        sender = it.getString(it.getColumnIndexOrThrow("sender")),
                        timestamp = it.getLong(it.getColumnIndexOrThrow("timestamp")),
                        rawBody = it.getString(it.getColumnIndexOrThrow("raw_body")),
                        uniqueHash = it.getString(it.getColumnIndexOrThrow("unique_hash"))
                    )
                )
            }
        }
        return list
    }

    fun getTotalDebitSince(startMillis: Long): Double {
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT COALESCE(SUM(amount), 0) FROM $TABLE_TRANSACTIONS WHERE type = 'DEBIT' AND timestamp >= ?",
            arrayOf(startMillis.toString())
        )
        return cursor.use { if (it.moveToFirst()) it.getDouble(0) else 0.0 }
    }

    companion object {
        private const val DATABASE_NAME = "claude_finances.db"
        private const val DATABASE_VERSION = 1
        private const val TABLE_TRANSACTIONS = "transactions"
    }
}
