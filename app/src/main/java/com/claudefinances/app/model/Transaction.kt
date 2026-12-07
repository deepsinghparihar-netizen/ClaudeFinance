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
    val refNo: String? = null  // bank reference (UPI ref, UTR, RRN) when the alert has one
)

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
