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
        "txn of", "transaction of", "charged", "deducted", "payment of",
        "autopay", "upi/dr", "debit"
    )

    private val creditKeywords = listOf(
        "credited", "received", "refund", "refunded", "cashback", "deposited", "upi/cr", "salary"
    )

    /**
     * Bank shorthand "Dr" or "Cr" only counts when it sits right next to an amount,
     * such as "Dr Rs 500", "Rs 500.00 Dr" or "INR 500 CR". A name such as
     * "Dr. Sharma" no longer counts as a debit.
     */
    private val shorthandBefore = Regex("(?i)(?<![a-z0-9])(dr|cr)\\.?\\s*(?=(?:₹|rs\\.?|inr)\\s*[0-9])")
    private val shorthandAfter = Regex("(?i)(?<=[0-9])\\s*(dr|cr)\\.?(?![a-z0-9])")

    private val debitRegexes = debitKeywords.map { wordRegex(it) }
    private val creditRegexes = creditKeywords.map { wordRegex(it) }

    /** Reference numbers such as "UPI Ref No 412345678901", "UTR: N1234..." or "RRN 4123...". */
    private val refPatterns = listOf(
        Regex("(?i)(?<![a-z])(?:upi\\s*)?(?:ref(?:erence)?|utr|rrn|txn\\s*id|transaction\\s*id)(?:\\s*(?:no|number|num|id))?\\.?\\s*[:#.\\-]?\\s*([a-z0-9]{6,24})"),
        Regex("(?i)upi[/:\\s]+(?:dr/|cr/)?([0-9]{10,16})")
    )

    private val ignoreKeywords = listOf(
        "otp", "one time password", "verification code", "is your code",
        "login code", "pre-approved", "loan offer", "win up to", "apply now",
        "due date reminder", "minimum due", "statement generated"
    )
    private val ignoreRegexes = ignoreKeywords.map { wordRegex(it) }

    private val merchantPatterns = listOf(
        Regex("(?i)(?:at|to|towards|for|on|via)\\s+([A-Za-z0-9&._\\-\\s]{2,35}?)(?:\\s+(?:on|using|via|ref|upi|from|avl|bal|not|call|if|info)|\\s*[\\.,;\\n]|$)"),
        Regex("(?i)vpa\\s+([a-zA-Z0-9.\\-_]+@[a-zA-Z0-9]+)"),
        Regex("(?i)info[:\\s]+(?:upi/)?([A-Za-z0-9&._\\-\\s]{2,30})")
    )

    private val categoryKeywords: List<Pair<String, List<String>>> = listOf(
        "Food & Dining" to listOf("swiggy", "zomato", "dominos", "domino's", "kfc", "mcdonald", "mcdonalds", "mcdonald's", "starbucks", "cafe", "restaurant", "bakery", "dining", "hotel", "pizza", "burger", "chai"),
        "Groceries" to listOf("blinkit", "zepto", "instamart", "bigbasket", "dmart", "reliance fresh", "supermarket", "grocery", "groceries", "kirana", "lulu", "margin free", "more retail", "milma"),
        "Transport & Fuel" to listOf("uber", "ola", "rapido", "metro", "irctc", "petrol", "diesel", "hpcl", "bpcl", "iocl", "indian oil", "fuel", "fastag", "toll", "ksrtc", "redbus", "indigo", "air india"),
        "Shopping" to listOf("amazon", "flipkart", "myntra", "ajio", "nykaa", "meesho", "decathlon", "croma", "zudio", "westside", "shopping", "mall", "store"),
        "Bills & Utilities" to listOf("kseb", "electricity", "water", "gas", "jio", "airtel", "vi", "bsnl", "broadband", "recharge", "dth", "billdesk", "bbps", "rent", "insurance", "emi", "credit card bill"),
        "Entertainment" to listOf("netflix", "spotify", "prime", "hotstar", "youtube", "bookmyshow", "pvr", "inox", "cinema", "movie", "steam", "playstation"),
        "Health & Medical" to listOf("pharmacy", "medical", "hospital", "clinic", "apollo", "medplus", "1mg", "pharmeasy", "doctor", "lab", "labs", "diagnostic", "diagnostics"),
        "Transfers & UPI" to listOf("upi", "imps", "neft", "rtgs", "gpay", "phonepe", "paytm", "@ok", "@ybl", "@ibl", "@axl")
    )

    private val categoryRegexes: List<Pair<String, List<Regex>>> =
        categoryKeywords.map { (cat, words) -> cat to words.map { wordRegex(it) } }

    /**
     * Matches [keyword] as a whole word: the characters either side must not be
     * letters or digits. Unlike \b, this also works for keywords that start with "@".
     * Text is lower-cased before matching.
     */
    private fun wordRegex(keyword: String): Regex =
        Regex("(?<![a-z0-9])" + Regex.escape(keyword) + "(?![a-z0-9])")

    fun parse(
        body: String,
        sender: String,
        timestamp: Long,
        source: String
    ): Transaction? {
        val cleaned = body.replace("\n", " ").replace(Regex("\\s+"), " ").trim()
        val lower = cleaned.lowercase(Locale.ROOT)

        if (ignoreRegexes.any { it.containsMatchIn(lower) }) {
            return null
        }

        val amountMatch = amountRegex.find(cleaned) ?: return null
        val rawNum = amountMatch.groupValues[1].replace(",", "")
        val amount = rawNum.toDoubleOrNull() ?: return null
        if (amount <= 0.0 || amount > 10_000_000.0) return null

        val type = detectType(cleaned, lower, amountMatch.range) ?: return null
        val merchant = extractMerchant(cleaned, sender)
        val category = if (type == "CREDIT") {
            "Income & Refunds"
        } else {
            categorize("$merchant $cleaned")
        }

        val uniqueHash = buildHash(timestamp, amount, type, cleaned)

        return Transaction(
            refNo = extractReference(cleaned),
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

    /**
     * Decides debit or credit by whichever keyword sits closest to the amount.
     * "Rs 500 credited to your a/c linked to debit card 1234" is a credit, because
     * "credited" is nearer the amount than "debit". On an exact tie, debit wins.
     * Returns null when the message has no debit or credit keyword at all.
     */
    fun detectType(cleaned: String, lower: String, amountRange: IntRange): String? {
        var bestType: String? = null
        var bestDistance = Int.MAX_VALUE

        fun consider(type: String, range: IntRange) {
            val distance = gap(range, amountRange)
            if (distance < bestDistance || (distance == bestDistance && type == "DEBIT")) {
                bestDistance = distance
                bestType = type
            }
        }

        for (regex in debitRegexes) {
            regex.findAll(lower).forEach { consider("DEBIT", it.range) }
        }
        for (regex in creditRegexes) {
            regex.findAll(lower).forEach { consider("CREDIT", it.range) }
        }
        for (regex in listOf(shorthandBefore, shorthandAfter)) {
            regex.findAll(cleaned).forEach { match ->
                val group = match.groups[1]
                if (group != null) {
                    val type = if (group.value.equals("dr", ignoreCase = true)) "DEBIT" else "CREDIT"
                    consider(type, group.range)
                }
            }
        }
        return bestType
    }

    /** Characters between two ranges; 0 when they touch or overlap. */
    private fun gap(a: IntRange, b: IntRange): Int = when {
        a.last < b.first -> b.first - a.last - 1
        b.last < a.first -> a.first - b.last - 1
        else -> 0
    }

    /** The first reference-like token that contains at least one digit. */
    fun extractReference(text: String): String? {
        for (pattern in refPatterns) {
            for (match in pattern.findAll(text)) {
                val candidate = match.groupValues[1]
                if (candidate.any { it.isDigit() }) return candidate.uppercase(Locale.ROOT)
            }
        }
        return null
    }

    private fun extractMerchant(text: String, sender: String): String {
        for (pattern in merchantPatterns) {
            val match = pattern.find(text)
            if (match != null) {
                val candidate = match.groupValues[1]
                    .trim()
                    .trimEnd('.', ',', '-', ':')
                if (candidate.length >= 2 && !candidate.lowercase(Locale.ROOT).startsWith("a/c")) {
                    return candidate.take(36)
                }
            }
        }
        return sender.ifBlank { "Bank / UPI Transaction" }.take(36)
    }

    fun categorize(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        for ((category, regexes) in categoryRegexes) {
            if (regexes.any { it.containsMatchIn(lower) }) return category
        }
        return "Other"
    }

    fun buildHash(timestamp: Long, amount: Double, type: String, body: String): String {
        val bucket = timestamp / 120_000L
        val raw = "$bucket|${String.format(Locale.US, "%.2f", amount)}|$type|${body.take(40)}"
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
    }
}
