package com.claudefinances.app.model

data class Transaction(
    val id: Long = 0L,
    val amount: Double,
    val type: String,          // "DEBIT" or "CREDIT"
    val merchant: String,
    val category: String,
    val source: String,        // "SMS", "EMAIL", or "MANUAL"
    val sender: String,
    val timestamp: Long,
    val rawBody: String,
    val uniqueHash: String,
    val refNo: String? = null, // bank reference (UPI ref, UTR, RRN) when the alert has one
    val kind: String = if (type == "CREDIT") TxKind.INCOME else TxKind.SPEND,
    val account: String? = null // last digits of the account or card the alert names
)

/**
 * What a payment means for your spending. Only [SPEND] and [CARD_BILL] count as
 * money spent. Purchases on a credit card are [CARD_SPEND]: they are shown in their
 * own section and become spending when you pay the card bill.
 */
object TxKind {
    const val SPEND = "SPEND"                  // paid from a bank account, debit card, UPI or cash
    const val CARD_SPEND = "CARD_SPEND"        // a purchase on a credit card
    const val CARD_REFUND = "CARD_REFUND"      // a refund or reversal back to a credit card
    const val CARD_BILL = "CARD_BILL"          // a credit card bill paid from a bank account
    const val CARD_PAYMENT = "CARD_PAYMENT"    // the card issuer's note that a bill payment arrived
    const val INCOME = "INCOME"                // salary or money received
    const val REFUND = "REFUND"                // a refund, reversal or cashback to a bank account
    const val SELF_TRANSFER = "SELF_TRANSFER"  // money moved between your own accounts
    const val INVESTMENT = "INVESTMENT"        // SIP, mutual fund, deposit: saved, not spent
    const val IGNORED = "IGNORED"              // not a real payment; hidden

    /** Choices offered when you correct an entry by hand. */
    val CHOICES = listOf(
        SPEND to "Spending",
        CARD_SPEND to "Credit card purchase",
        CARD_BILL to "Credit card bill",
        INCOME to "Money in",
        REFUND to "Refund",
        SELF_TRANSFER to "Between my own accounts",
        INVESTMENT to "Savings or investment",
        IGNORED to "Not a payment (hide it)"
    )

    fun label(kind: String): String = when (kind) {
        CARD_PAYMENT -> "Credit card bill paid"
        CARD_REFUND -> "Credit card refund"
        else -> CHOICES.firstOrNull { it.first == kind }?.second ?: "Spending"
    }
}

data class CategorySummary(
    val category: String,
    val totalAmount: Double,
    val percentage: Int
)

data class BudgetStatus(
    val category: String,
    val spent: Double,
    val limit: Double
) {
    val fraction: Double get() = if (limit > 0.0) spent / limit else 0.0
}
