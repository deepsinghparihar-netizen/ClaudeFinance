package com.claudefinances.app.data

import com.claudefinances.app.model.Transaction
import com.claudefinances.app.model.TxKind
import com.claudefinances.app.parser.TransactionParser
import kotlin.math.abs

/**
 * The one place that decides what counts as money spent, so the dashboard, budgets,
 * charts, widget and daily alert always agree.
 *
 * Spent = payments from your bank accounts, UPI, debit cards and cash, plus credit card
 * bills paid. Credit card purchases are totalled on their own and are not added again.
 * Not counted: money between your own accounts, savings and investments, refunds,
 * income, and anything marked as not a payment.
 */
object Ledger {

    /** How far apart the bank's "paid to card" and the card's "payment received" can be. */
    const val BILL_MATCH_WINDOW_MS = 5L * 24L * 60L * 60L * 1000L

    data class Totals(
        val spent: Double,
        val cardSpent: Double,
        val moneyIn: Double,
        val invested: Double
    )

    /**
     * The amount [tx] adds to spending. [neighbours] should hold the payments around it
     * (a few days either side), so a card issuer's "payment received" is only counted
     * when the bank's own debit for that bill is missing.
     */
    fun spentBy(tx: Transaction, neighbours: List<Transaction>): Double = when (tx.kind) {
        TxKind.SPEND, TxKind.CARD_BILL -> tx.amount
        TxKind.CARD_PAYMENT -> if (hasMatchingBill(tx, neighbours)) 0.0 else tx.amount
        else -> 0.0
    }

    private fun hasMatchingBill(payment: Transaction, neighbours: List<Transaction>): Boolean =
        neighbours.any {
            it.kind == TxKind.CARD_BILL &&
                abs(it.amount - payment.amount) < 0.005 &&
                abs(it.timestamp - payment.timestamp) <= BILL_MATCH_WINDOW_MS
        }

    /** Totals for the payments in [from, to). [neighbours] must cover the same range. */
    fun totals(neighbours: List<Transaction>, from: Long, to: Long = Long.MAX_VALUE): Totals {
        var spent = 0.0
        var card = 0.0
        var moneyIn = 0.0
        var invested = 0.0
        for (tx in neighbours) {
            if (tx.timestamp < from || tx.timestamp >= to) continue
            spent += spentBy(tx, neighbours)
            when (tx.kind) {
                TxKind.CARD_SPEND -> card += tx.amount
                TxKind.CARD_REFUND -> card -= tx.amount
                TxKind.INCOME, TxKind.REFUND -> moneyIn += tx.amount
                TxKind.INVESTMENT -> invested += tx.amount
            }
        }
        return Totals(spent, card.coerceAtLeast(0.0), moneyIn, invested)
    }

    /** Spending per category for the payments in [from, to). */
    fun spendingByCategory(neighbours: List<Transaction>, from: Long, to: Long = Long.MAX_VALUE): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        for (tx in neighbours) {
            if (tx.timestamp < from || tx.timestamp >= to) continue
            val amount = spentBy(tx, neighbours)
            if (amount <= 0.0) continue
            val category = if (tx.kind == TxKind.SPEND) tx.category else TransactionParser.CARD_BILL_CATEGORY
            result[category] = (result[category] ?: 0.0) + amount
        }
        return result
    }

    /** Credit card purchases per category for the payments in [from, to), refunds taken off. */
    fun cardByCategory(neighbours: List<Transaction>, from: Long, to: Long = Long.MAX_VALUE): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        for (tx in neighbours) {
            if (tx.timestamp < from || tx.timestamp >= to || tx.kind != TxKind.CARD_SPEND) continue
            result[tx.category] = (result[tx.category] ?: 0.0) + tx.amount
        }
        return result
    }
}
