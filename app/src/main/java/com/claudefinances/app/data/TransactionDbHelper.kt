package com.claudefinances.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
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
                4 -> migrateToV4(db)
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

    /**
     * Version 4: the bank's reference number (UPI ref, UTR, RRN) for duplicate
     * detection. Existing rows keep their data and simply have no reference.
     */
    private fun migrateToV4(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE $TABLE_TRANSACTIONS ADD COLUMN ref_no TEXT")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ref_no ON $TABLE_TRANSACTIONS(ref_no)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_amount_type ON $TABLE_TRANSACTIONS(amount, type)")
    }

    /**
     * Saves [tx] unless it is already stored. Besides the exact-message hash, a
     * payment counts as already stored when:
     * - another entry has the same reference number, amount and type, or
     * - an entry from a different source (SMS against email) has the same amount
     *   and type within [CROSS_SOURCE_WINDOW_MS], and the two reference numbers
     *   do not contradict each other.
     * Manual entries are only checked against the hash, so two identical cash
     * expenses still both count.
     */
    fun insertIfNotExists(tx: Transaction): Boolean {
        val db = writableDatabase
        if (tx.source != "MANUAL" && isDuplicate(tx)) return false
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
            put("ref_no", tx.refNo)
        }
        val rowId = db.insertWithOnConflict(
            TABLE_TRANSACTIONS,
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        return rowId != -1L
    }

    private fun isDuplicate(tx: Transaction): Boolean {
        val db = readableDatabase
        val ref = tx.refNo
        if (!ref.isNullOrBlank()) {
            val byRef = db.rawQuery(
                "SELECT 1 FROM $TABLE_TRANSACTIONS WHERE ref_no = ? AND type = ? " +
                    "AND ABS(amount - ?) < 0.005 LIMIT 1",
                arrayOf(ref, tx.type, tx.amount.toString())
            )
            if (byRef.use { it.moveToFirst() }) return true
        }

        val nearby = db.rawQuery(
            "SELECT ref_no FROM $TABLE_TRANSACTIONS WHERE type = ? AND ABS(amount - ?) < 0.005 " +
                "AND source != ? AND source != 'MANUAL' AND timestamp BETWEEN ? AND ?",
            arrayOf(
                tx.type,
                tx.amount.toString(),
                tx.source,
                (tx.timestamp - CROSS_SOURCE_WINDOW_MS).toString(),
                (tx.timestamp + CROSS_SOURCE_WINDOW_MS).toString()
            )
        )
        nearby.use {
            while (it.moveToNext()) {
                val otherRef = if (it.isNull(0)) null else it.getString(0)
                val contradicts = !ref.isNullOrBlank() && !otherRef.isNullOrBlank() && ref != otherRef
                if (!contradicts) return true
            }
        }
        return false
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

    /** Puts back a deleted transaction exactly as it was, same id included, for Undo. */
    fun restore(tx: Transaction) {
        val values = ContentValues().apply {
            put("id", tx.id)
            put("amount", tx.amount)
            put("type", tx.type)
            put("merchant", tx.merchant)
            put("category", tx.category)
            put("source", tx.source)
            put("sender", tx.sender)
            put("timestamp", tx.timestamp)
            put("raw_body", tx.rawBody)
            put("unique_hash", tx.uniqueHash)
            put("ref_no", tx.refNo)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_TRANSACTIONS, null, values, SQLiteDatabase.CONFLICT_IGNORE
        )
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
            while (it.moveToNext()) list.add(readTransaction(it))
        }
        return list
    }

    private fun readTransaction(c: Cursor): Transaction {
        val refIdx = c.getColumnIndex("ref_no")
        return Transaction(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            amount = c.getDouble(c.getColumnIndexOrThrow("amount")),
            type = c.getString(c.getColumnIndexOrThrow("type")),
            merchant = c.getString(c.getColumnIndexOrThrow("merchant")),
            category = c.getString(c.getColumnIndexOrThrow("category")),
            source = c.getString(c.getColumnIndexOrThrow("source")),
            sender = c.getString(c.getColumnIndexOrThrow("sender")),
            timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
            rawBody = c.getString(c.getColumnIndexOrThrow("raw_body")),
            uniqueHash = c.getString(c.getColumnIndexOrThrow("unique_hash")),
            refNo = if (refIdx >= 0 && !c.isNull(refIdx)) c.getString(refIdx) else null
        )
    }

    fun getTotalDebitSince(startMillis: Long): Double {
        val db = readableDatabase
        val cursor = db.rawQuery(
            "SELECT COALESCE(SUM(amount), 0) FROM $TABLE_TRANSACTIONS WHERE type = 'DEBIT' AND timestamp >= ?",
            arrayOf(startMillis.toString())
        )
        return cursor.use { if (it.moveToFirst()) it.getDouble(0) else 0.0 }
    }

    fun getTotalDebitBetween(startMillis: Long, endMillis: Long): Double {
        val cursor = readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(amount), 0) FROM $TABLE_TRANSACTIONS " +
                "WHERE type = 'DEBIT' AND timestamp >= ? AND timestamp < ?",
            arrayOf(startMillis.toString(), endMillis.toString())
        )
        return cursor.use { if (it.moveToFirst()) it.getDouble(0) else 0.0 }
    }

    companion object {
        private const val DATABASE_NAME = "claude_finances.db"
        private const val DATABASE_VERSION = 4
        private const val TABLE_TRANSACTIONS = "transactions"
        private const val TABLE_MERCHANT_RULES = "merchant_rules"
        private const val TABLE_BUDGETS = "budgets"

        /** SMS and email alerts for one payment can arrive hours apart. */
        private const val CROSS_SOURCE_WINDOW_MS = 3L * 60L * 60L * 1000L

        /** Lower-case, single-spaced merchant name with stray punctuation trimmed. */
        fun merchantKey(merchant: String): String =
            merchant.lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")
                .trim()
                .trim('.', ',', '-', ':', ';')
                .trim()
    }
}
