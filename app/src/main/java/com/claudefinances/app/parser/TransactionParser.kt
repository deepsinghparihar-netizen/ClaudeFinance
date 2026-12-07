package com.claudefinances.app.parser

import com.claudefinances.app.model.Transaction
import java.security.MessageDigest
import java.util.Locale

object TransactionParser {

    val ALL_CATEGORIES = listOf(
        "Food & Dining",
        "Groceries",
        "Transport & Fuel",
        "Shopping",
        "Bills & Utilities",
        "Entertainment",
        "Health & Medical",
        "Transfers & UPI",
        "Income & Refunds",
        "Other"
    )

    private val amountRegex = Regex(
        "(?i)(?:₹|rs\\.?|inr)\\s*([0-9]{1,3}(?:,[0-9]{2,3})*(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?)"
    )

    private val debitKeywords = listOf(
        "debited", "spent", "paid", "sent", "withdrawn", "purchase",
        "txn of", "transaction of", "charged", "deducted", "dr.", "payment of",
        "autopay", "upi/dr", "debit"
    )

    private val creditKeywords = listOf(
        "credited", "received", "refund", "cashback", "deposited", "cr.", "upi/cr", "salary"
    )

    private val ignoreKeywords = listOf(
        "otp", "one time password", "verification code", "is your code",
        "login code", "pre-approved", "loan offer", "win up to", "apply now",
        "due date reminder", "minimum due", "statement generated"
    )

    private val merchantPatterns = listOf(
        Regex("(?i)(?:at|to|towards|for|on|via)\\s+([A-Za-z0-9&._\\-\\s]{2,35}?)(?:\\s+(?:on|using|via|ref|upi|from|avl|bal|not|call|if|info)|\\s*[\\.,;\\n]|$)"),
        Regex("(?i)vpa\\s+([a-zA-Z0-9.\\-_]+@[a-zA-Z0-9]+)"),
        Regex("(?i)info[:\\s]+(?:upi/)?([A-Za-z0-9&._\\-\\s]{2,30})")
    )

    fun parse(
        body: String,
        sender: String,
        timestamp: Long,
        source: String
    ): Transaction? {
        val cleaned = body.replace("\n", " ").replace(Regex("\\s+"), " ").trim()
        val lower = cleaned.lowercase(Locale.getDefault())

        if (ignoreKeywords.any { lower.contains(it) }) {
            return null
        }

        val amountMatch = amountRegex.find(cleaned) ?: return null
        val rawNum = amountMatch.groupValues[1].replace(",", "")
        val amount = rawNum.toDoubleOrNull() ?: return null
        if (amount <= 0.0 || amount > 10_000_000.0) return null

        val isDebit = debitKeywords.any { lower.contains(it) }
        val isCredit = creditKeywords.any { lower.contains(it) }

        if (!isDebit && !isCredit) return null

        val type = if (isDebit) "DEBIT" else "CREDIT"
        val merchant = extractMerchant(cleaned, sender)
        val category = if (type == "CREDIT") {
            "Income & Refunds"
        } else {
            categorize("$merchant $cleaned")
        }

        val uniqueHash = buildHash(timestamp, amount, type, cleaned)

        return Transaction(
            amount = amount,
            type = type,
            merchant = merchant,
            category = category,
            source = source,
            sender = sender,
            timestamp = timestamp,
            rawBody = cleaned,
            uniqueHash = uniqueHash
        )
    }

    private fun extractMerchant(text: String, sender: String): String {
        for (pattern in merchantPatterns) {
            val match = pattern.find(text)
            if (match != null) {
                val candidate = match.groupValues[1]
                    .trim()
                    .trimEnd('.', ',', '-', ':')
                if (candidate.length >= 2 && !candidate.lowercase(Locale.getDefault()).startsWith("a/c")) {
                    return candidate.take(36)
                }
            }
        }
        return sender.ifBlank { "Bank / UPI Transaction" }.take(36)
    }

    fun categorize(text: String): String {
        val lower = text.lowercase(Locale.getDefault())
        return when {
            listOf("swiggy", "zomato", "dominos", "kfc", "mcdonald", "starbucks", "cafe", "restaurant", "bakery", "dining", "hotel", "pizza", "burger", "chai").any { lower.contains(it) } ->
                "Food & Dining"
            listOf("blinkit", "zepto", "instamart", "bigbasket", "dmart", "reliance fresh", "supermarket", "grocery", "kirana", "lulu", "margin free", "more retail", "milma").any { lower.contains(it) } ->
                "Groceries"
            listOf("uber", "ola", "rapido", "metro", "irctc", "petrol", "diesel", "hpcl", "bpcl", "iocl", "indian oil", "fuel", "fastag", "toll", "ksrtc", "redbus", "indigo", "air india").any { lower.contains(it) } ->
                "Transport & Fuel"
            listOf("amazon", "flipkart", "myntra", "ajio", "nykaa", "meesho", "decathlon", "croma", "zudio", "westside", "shopping", "mall", "store").any { lower.contains(it) } ->
                "Shopping"
            listOf("kseb", "electricity", "water", "gas", "jio", "airtel", "vi ", "bsnl", "broadband", "recharge", "dth", "billdesk", "bbps", "rent", "insurance", "emi", "credit card bill").any { lower.contains(it) } ->
                "Bills & Utilities"
            listOf("netflix", "spotify", "prime", "hotstar", "youtube", "bookmyshow", "pvr", "inox", "cinema", "movie", "steam", "playstation").any { lower.contains(it) } ->
                "Entertainment"
            listOf("pharmacy", "medical", "hospital", "clinic", "apollo", "medplus", "1mg", "pharmeasy", "doctor", "lab", "diagnostic").any { lower.contains(it) } ->
                "Health & Medical"
            listOf("upi", "imps", "neft", "rtgs", "gpay", "phonepe", "paytm", "@ok", "@ybl", "@ibl", "@axl").any { lower.contains(it) } ->
                "Transfers & UPI"
            else -> "Other"
        }
    }

    fun buildHash(timestamp: Long, amount: Double, type: String, body: String): String {
        val bucket = timestamp / 120_000L
        val raw = "$bucket|${String.format(Locale.US, "%.2f", amount)}|$type|${body.take(40)}"
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
    }
}
