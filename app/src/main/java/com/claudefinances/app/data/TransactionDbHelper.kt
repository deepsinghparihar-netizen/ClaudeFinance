package com.claudefinances.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.claudefinances.app.model.Transaction
import com.claudefinances.app.model.TxKind
import com.claudefinances.app.parser.TransactionParser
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
                5 -> migrateToV5(db)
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
     * Version 5: what each payment means for spending ([TxKind]) and the account or
     * card it used. Every saved alert is read again with the new rules, so balances,
     * OTPs, failed payments, offers and card purchases already stored stop counting
     * as spending. Nothing is deleted: entries that are not payments are hidden.
     * A category you picked by hand stays, unless the entry is no longer spending.
     */
    private fun migrateToV5(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE $TABLE_TRANSACTIONS ADD COLUMN kind TEXT NOT NULL DEFAULT '${TxKind.SPEND}'")
        db.execSQL("ALTER TABLE $TABLE_TRANSACTIONS ADD COLUMN account TEXT")
        db.execSQL("UPDATE $TABLE_TRANSACTIONS SET kind = '${TxKind.INCOME}' WHERE type = 'CREDIT'")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_kind ON $TABLE_TRANSACTIONS(kind)")

        val cursor = db.rawQuery(
            "SELECT id, raw_body, sender, source, timestamp, category, merchant FROM $TABLE_TRANSACTIONS WHERE source != 'MANUAL'",
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                val id = it.getLong(0)
                val parsed = TransactionParser.parse(it.getString(1), it.getString(2), it.getLong(4), it.getString(3))
                val values = ContentValues()
                if (parsed == null) {
                    values.put("kind", TxKind.IGNORED)
                } else {
                    values.put("amount", parsed.amount)
                    values.put("type", parsed.type)
                    values.put("kind", parsed.kind)
                    values.put("account", parsed.account)
                    val oldCategory = it.getString(5)
                    val keepsOld = (parsed.kind == TxKind.SPEND || parsed.kind == TxKind.CARD_SPEND) &&
                        oldCategory != TransactionParser.INCOME_CATEGORY
                    if (!keepsOld) values.put("category", parsed.category)
                }
                db.update(TABLE_TRANSACTIONS, values, "id = ?", arrayOf(id.toString()))
            }
        }
        pairOwnTransfers(db, null)
    }

    /**
     * Money moved between your own accounts shows up as a debit from one account and a
     * credit of the same amount to another within [OWN_TRANSFER_WINDOW_MS]. Both halves
     * are marked as own transfers, so neither counts as spending or income.
     * With [onlyId], only pairs that include that entry are checked.
     */
    private fun pairOwnTransfers(db: SQLiteDatabase, onlyId: Long?) {
        val where = "kind IN ('${TxKind.SPEND}', '${TxKind.INCOME}') AND account IS NOT NULL AND source = 'SMS'"
        val rows = mutableListOf<LongArray>()   // id, timestamp, isDebit
        val amounts = mutableListOf<Double>()
        val accounts = mutableListOf<String>()
        db.rawQuery("SELECT id, timestamp, type, amount, account FROM $TABLE_TRANSACTIONS WHERE $where ORDER BY timestamp", null).use {
            while (it.moveToNext()) {
                rows.add(longArrayOf(it.getLong(0), it.getLong(1), if (it.getString(2) == "DEBIT") 1L else 0L))
                amounts.add(it.getDouble(3))
                accounts.add(it.getString(4))
            }
        }
        val used = HashSet<Long>()
        fun matches(d: Int, c: Int): Boolean =
            rows[d][2] == 1L && rows[c][2] == 0L &&
                Math.abs(amounts[d] - amounts[c]) < 0.005 &&
                Math.abs(rows[d][1] - rows[c][1]) <= OWN_TRANSFER_WINDOW_MS &&
                accounts[d] != accounts[c]
        fun mark(d: Int, c: Int) {
            val values = ContentValues().apply {
                put("kind", TxKind.SELF_TRANSFER)
                put("category", TransactionParser.OWN_TRANSFER_CATEGORY)
            }
            db.update(TABLE_TRANSACTIONS, values, "id IN (?, ?)", arrayOf(rows[d][0].toString(), rows[c][0].toString()))
            used.add(rows[d][0])
            used.add(rows[c][0])
        }
        if (onlyId != null) {
            val k = rows.indexOfFirst { it[0] == onlyId }
            if (k < 0) return
            for (o in rows.indices) {
                if (o == k) continue
                val pair = if (rows[k][2] == 1L) matches(k, o) else matches(o, k)
                if (pair) {
                    if (rows[k][2] == 1L) mark(k, o) else mark(o, k)
                    return
                }
            }
            return
        }
        for (i in rows.indices) {
            if (rows[i][2] != 1L || rows[i][0] in used) continue
            for (j in rows.indices) {
                if (rows[j][0] in used || !matches(i, j)) continue
                mark(i, j)
                break
            }
        }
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
        val category = if (tx.kind == TxKind.SPEND || tx.kind == TxKind.CARD_SPEND) {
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
            put("kind", tx.kind)
            put("account", tx.account)
        }
        val rowId = db.insertWithOnConflict(
            TABLE_TRANSACTIONS,
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        if (rowId != -1L && tx.account != null && tx.source == "SMS") pairOwnTransfers(db, rowId)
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

    /** You decide what an entry is; the category follows when the kind has its own. */
    fun updateKind(tx: Transaction, kind: String) {
        val values = ContentValues().apply {
            put("kind", kind)
            put("type", if (kind in CREDIT_KINDS) "CREDIT" else "DEBIT")
            val category = when (kind) {
                TxKind.SPEND, TxKind.CARD_SPEND ->
                    if (tx.category in SPECIAL_CATEGORIES) TransactionParser.categorize("${tx.merchant} ${tx.rawBody}") else null
                TxKind.IGNORED -> null
                else -> TransactionParser.categoryFor(kind, tx.rawBody)
            }
            if (category != null) put("category", category)
        }
        writableDatabase.update(TABLE_TRANSACTIONS, values, "id = ?", arrayOf(tx.id.toString()))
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

    /** Spending per category since [startMillis], as [Ledger] counts it. */
    fun getSpendingByCategorySince(startMillis: Long): Map<String, Double> =
        Ledger.spendingByCategory(getTransactionsBetween(startMillis - Ledger.BILL_MATCH_WINDOW_MS, Long.MAX_VALUE), startMillis)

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
            put("kind", tx.kind)
            put("account", tx.account)
        }
        writableDatabase.insertWithOnConflict(
            TABLE_TRANSACTIONS, null, values, SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    fun deleteById(id: Long) {
        val db = writableDatabase
        db.delete(TABLE_TRANSACTIONS, "id = ?", arrayOf(id.toString()))
    }

    fun getTransactionsSince(startMillis: Long): List<Transaction> =
        getTransactionsBetween(startMillis, Long.MAX_VALUE)

    /** Every entry with a timestamp in [startMillis, endMillis), newest first. */
    fun getTransactionsBetween(startMillis: Long, endMillis: Long): List<Transaction> {
        val db = readableDatabase
        val list = mutableListOf<Transaction>()
        val cursor = db.query(
            TABLE_TRANSACTIONS,
            null,
            "timestamp >= ? AND timestamp < ?",
            arrayOf(startMillis.toString(), endMillis.toString()),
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
        val kindIdx = c.getColumnIndex("kind")
        val accountIdx = c.getColumnIndex("account")
        val type = c.getString(c.getColumnIndexOrThrow("type"))
        return Transaction(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            amount = c.getDouble(c.getColumnIndexOrThrow("amount")),
            type = type,
            merchant = c.getString(c.getColumnIndexOrThrow("merchant")),
            category = c.getString(c.getColumnIndexOrThrow("category")),
            source = c.getString(c.getColumnIndexOrThrow("source")),
            sender = c.getString(c.getColumnIndexOrThrow("sender")),
            timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
            rawBody = c.getString(c.getColumnIndexOrThrow("raw_body")),
            uniqueHash = c.getString(c.getColumnIndexOrThrow("unique_hash")),
            refNo = if (refIdx >= 0 && !c.isNull(refIdx)) c.getString(refIdx) else null,
            kind = if (kindIdx >= 0 && !c.isNull(kindIdx)) c.getString(kindIdx)
            else if (type == "CREDIT") TxKind.INCOME else TxKind.SPEND,
            account = if (accountIdx >= 0 && !c.isNull(accountIdx)) c.getString(accountIdx) else null
        )
    }

    /** Money spent in [startMillis, endMillis), as [Ledger] counts it. */
    fun getTotalsBetween(startMillis: Long, endMillis: Long = Long.MAX_VALUE): Ledger.Totals {
        val window = Ledger.BILL_MATCH_WINDOW_MS
        val end = if (endMillis == Long.MAX_VALUE) endMillis else endMillis + window
        return Ledger.totals(getTransactionsBetween(startMillis - window, end), startMillis, endMillis)
    }

    companion object {
        private const val DATABASE_NAME = "claude_finances.db"
        private const val DATABASE_VERSION = 5
        private const val TABLE_TRANSACTIONS = "transactions"
        private const val TABLE_MERCHANT_RULES = "merchant_rules"
        private const val TABLE_BUDGETS = "budgets"

        /** SMS and email alerts for one payment can arrive hours apart. */
        private const val CROSS_SOURCE_WINDOW_MS = 3L * 60L * 60L * 1000L

        /** A debit and a credit between your own accounts usually land within minutes. */
        private const val OWN_TRANSFER_WINDOW_MS = 30L * 60L * 1000L

        private val CREDIT_KINDS = setOf(TxKind.INCOME, TxKind.REFUND, TxKind.CARD_REFUND, TxKind.CARD_PAYMENT)
        private val SPECIAL_CATEGORIES = setOf(
            TransactionParser.CARD_BILL_CATEGORY, TransactionParser.INVESTMENT_CATEGORY,
            TransactionParser.OWN_TRANSFER_CATEGORY, TransactionParser.INCOME_CATEGORY
        )

        /** Lower-case, single-spaced merchant name with stray punctuation trimmed. */
        fun merchantKey(merchant: String): String =
            merchant.lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")
                .trim()
                .trim('.', ',', '-', ':', ';')
                .trim()
    }
}
