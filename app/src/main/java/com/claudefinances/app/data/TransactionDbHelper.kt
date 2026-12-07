package com.claudefinances.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.claudefinances.app.model.Transaction
import java.util.Locale

class TransactionDbHelper(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    /**
     * A fresh install builds the version 1 table, then runs every migration in
     * order, so new and upgraded installs always end up with the same schema.
     */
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
        migrate(db, 1, DATABASE_VERSION)
    }

    /**
     * Upgrades step by step and never drops the transactions table, so saved
     * history survives every app update. SQLiteOpenHelper already wraps this call
     * in a transaction, so a failed step rolls back and leaves the old data intact.
     */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        migrate(db, oldVersion, newVersion)
    }

    private fun migrate(db: SQLiteDatabase, fromVersion: Int, toVersion: Int) {
        for (version in (fromVersion + 1)..toVersion) {
            when (version) {
                2 -> migrateToV2(db)
                3 -> migrateToV3(db)
                else -> throw IllegalStateException("No migration to database version $version")
            }
        }
    }

    /** Version 2: merchant-to-category rules learnt from your manual changes. */
    private fun migrateToV2(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_MERCHANT_RULES (" +
                "merchant_key TEXT PRIMARY KEY, " +
                "category TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL)"
        )
    }

    /** Version 3: a monthly spending limit per category. */
    private fun migrateToV3(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE_BUDGETS (" +
                "category TEXT PRIMARY KEY, " +
                "monthly_limit REAL NOT NULL)"
        )
    }

    fun insertIfNotExists(tx: Transaction): Boolean {
        val db = writableDatabase
        val category = if (tx.type == "DEBIT") {
            getRuleCategory(tx.merchant) ?: tx.category
        } else {
            tx.category
        }
        val values = ContentValues().apply {
            put("amount", tx.amount)
            put("type", tx.type)
            put("merchant", tx.merchant)
            put("category", category)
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

    /** Remembers that [merchant] belongs in [category] for every later transaction. */
    fun saveMerchantRule(merchant: String, category: String) {
        val key = merchantKey(merchant)
        if (key.isEmpty()) return
        val values = ContentValues().apply {
            put("merchant_key", key)
            put("category", category)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(
            TABLE_MERCHANT_RULES, null, values, SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    fun getRuleCategory(merchant: String): String? {
        val key = merchantKey(merchant)
        if (key.isEmpty()) return null
        val cursor = readableDatabase.query(
            TABLE_MERCHANT_RULES,
            arrayOf("category"),
            "merchant_key = ?",
            arrayOf(key),
            null, null, null
        )
        return cursor.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    /** Sets the monthly limit for [category]; zero or less removes the budget. */
    fun setBudget(category: String, monthlyLimit: Double) {
        val db = writableDatabase
        if (monthlyLimit <= 0.0) {
            db.delete(TABLE_BUDGETS, "category = ?", arrayOf(category))
            return
        }
        val values = ContentValues().apply {
            put("category", category)
            put("monthly_limit", monthlyLimit)
        }
        db.insertWithOnConflict(TABLE_BUDGETS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getBudgets(): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        val cursor = readableDatabase.query(
            TABLE_BUDGETS, arrayOf("category", "monthly_limit"),
            null, null, null, null, "category ASC"
        )
        cursor.use {
            while (it.moveToNext()) result[it.getString(0)] = it.getDouble(1)
        }
        return result
    }

    fun getDebitByCategorySince(startMillis: Long): Map<String, Double> {
        val result = mutableMapOf<String, Double>()
        val cursor = readableDatabase.rawQuery(
            "SELECT category, SUM(amount) FROM $TABLE_TRANSACTIONS " +
                "WHERE type = 'DEBIT' AND timestamp >= ? GROUP BY category",
            arrayOf(startMillis.toString())
        )
        cursor.use {
            while (it.moveToNext()) result[it.getString(0)] = it.getDouble(1)
        }
        return result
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
        private const val DATABASE_VERSION = 3
        private const val TABLE_TRANSACTIONS = "transactions"
        private const val TABLE_MERCHANT_RULES = "merchant_rules"
        private const val TABLE_BUDGETS = "budgets"

        /** Lower-case, single-spaced merchant name with stray punctuation trimmed. */
        fun merchantKey(merchant: String): String =
            merchant.lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")
                .trim()
                .trim('.', ',', '-', ':', ';')
                .trim()
    }
}
