package com.claudefinances.app.parser

import com.claudefinances.app.model.Transaction
import com.claudefinances.app.model.TxKind
import java.security.MessageDigest
import java.util.Locale

/**
 * Reads Indian bank, card and UPI alerts.
 *
 * The rules follow how these alerts are written:
 * - Only business senders count. Under TRAI's header rules, bank alerts come from a
 *   header such as "AX-HDFCBK-S" (-S service, -T transactional, -G government) and
 *   adverts from headers ending in "-P". A plain phone number is a person, not a bank.
 * - The amount is the one the debit or credit word refers to. Balances, card limits
 *   and amounts due are skipped, so "Avl Bal Rs 1,20,000" is never read as spending.
 * - Messages about money that has not moved are skipped: OTPs, failed or declined
 *   payments, payment requests, mandates being set up, bills and statements,
 *   reminders of what "will be debited", and offers.
 * - A credit card purchase is kept apart from spending. The bill payment is what
 *   counts, so the same money is never counted twice.
 */
object TransactionParser {

    const val CARD_BILL_CATEGORY = "Credit card bill"
    const val INVESTMENT_CATEGORY = "Savings & investments"
    const val OWN_TRANSFER_CATEGORY = "Own transfers"
    const val INCOME_CATEGORY = "Income & Refunds"

    val ALL_CATEGORIES = listOf(
        "Food & Dining",
        "Groceries",
        "Transport & Fuel",
        "Shopping",
        "Bills & Utilities",
        "Entertainment",
        "Health & Medical",
        "Cash",
        "Transfers & UPI",
        CARD_BILL_CATEGORY,
        INVESTMENT_CATEGORY,
        OWN_TRANSFER_CATEGORY,
        INCOME_CATEGORY,
        "Other"
    )

    private val amountRegex = Regex(
        "(?i)(?:₹|rs\\.?|inr)\\s*([0-9]{1,3}(?:,[0-9]{2,3})+(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?)"
    )

    /** An amount right after one of these words is a balance, a limit or a due figure. */
    private val notTheAmountBefore = Regex(
        "(?<![a-z])(?:bal|balance|avl|avail|available|limit|lmt|outstanding|o/s|due|dues|upto|up to|max|maximum|min|minimum)" +
            "[^0-9a-z]{0,6}(?:[a-z]{1,8}[^0-9a-z]{0,4}){0,2}$"
    )

    private val debitKeywords = listOf(
        "debited", "spent", "paid", "sent", "withdrawn", "withdrawal", "purchase", "purchased",
        "charged", "deducted", "used", "upi/dr", "dr/upi"
    )

    /**
     * Words that name a payment without saying which way it went. They only decide the
     * type when nothing clearer is near: in "Payment of Rs 5,000 received", "received" wins.
     */
    private val weakDebitKeywords = listOf("txn of", "transaction of", "payment of")
    private const val WEAK_PENALTY = 4

    private val creditKeywords = listOf(
        "credited", "received", "refund", "refunded", "cashback", "deposited", "upi/cr", "cr/upi",
        "salary", "reversed", "reversal"
    )

    /** "debit" counts, but "debit card" does not: that only names the card. */
    private val bareDebit = Regex("(?<![a-z0-9])debit(?![a-z0-9])(?!\\s*card)")

    /**
     * Bank shorthand "Dr" or "Cr" only counts when it sits right next to an amount,
     * such as "Dr Rs 500", "Rs 500.00 Dr" or "INR 500 CR". A name such as
     * "Dr. Sharma" does not count as a debit.
     */
    private val shorthandBefore = Regex("(?i)(?<![a-z0-9])(dr|cr)\\.?\\s*(?=(?:₹|rs\\.?|inr)\\s*[0-9])")
    private val shorthandAfter = Regex("(?i)(?<=[0-9])\\s*(dr|cr)\\.?(?![a-z0-9])")

    private val debitRegexes = debitKeywords.map { wordRegex(it) } + bareDebit
    private val weakDebitRegexes = weakDebitKeywords.map { wordRegex(it) }
    private val creditRegexes = creditKeywords.map { wordRegex(it) }

    /** Reference numbers such as "UPI Ref No 412345678901", "UTR: N1234..." or "RRN 4123...". */
    private val refPatterns = listOf(
        Regex("(?i)(?<![a-z])(?:upi\\s*)?(?:ref(?:erence)?|utr|rrn|txn\\s*id|transaction\\s*id)(?:\\s*(?:no|number|num|id))?\\.?\\s*[:#.\\-]?\\s*([a-z0-9]{6,24})"),
        Regex("(?i)upi[/:\\s]+(?:dr/|cr/)?([0-9]{10,16})")
    )

    /** A message that delivers a code. "Never share your OTP" in a real alert does not count. */
    private val codeMessage = Regex(
        "(?<![a-z0-9])(?:otp|one[- ]time password|verification code|security code|login code)\\s*(?:is|for|to|:|-)|" +
            "is (?:your|the) (?:otp|code|one[- ]time password)|(?<![0-9])[0-9]{4,8} is (?:your|the) "
    )

    /** Messages where no money has moved yet, whatever else they say. */
    private val alwaysIgnore = listOf(
        "will be debited", "will be deducted", "will be charged", "will be credited",
        "would be debited", "to be debited", "scheduled for", "is scheduled",
        "will be refunded", "will be reversed", "would be refunded", "would be reversed",
        "spent this month", "so far this month", "total spends", "your spends", "monthly summary",
        "spends summary", "spend summary",
        "has requested", "requested money", "requested rs", "requested inr", "collect request",
        "payment request", "request of",
        "mandate created", "mandate registered", "mandate has been", "mandate is set",
        "mandate request", "autopay set", "autopay is set", "autopay registered",
        "standing instruction registered", "si registered", "converted to emi",
        "pre-approved", "preapproved", "pre approved", "loan offer", "apply now",
        "limit enhanced", "limit increased", "limit enhancement", "click here"
    ).map { wordRegex(it) }

    /**
     * Bills, statements, reminders and offers. These are skipped unless the message
     * also says money has moved, so "Payment of Rs 5,000 received. Amount due Rs 0"
     * still counts.
     */
    private val ignoreUnlessMoved = listOf(
        "is due", "due on", "due by", "due date", "payment due", "amt due", "amount due",
        "minimum due", "min due", "statement generated", "statement is", "e-statement",
        "bill generated", "bill is generated", "reminder", "pay now", "blocked", "hotlisted",
        "offer", "offers", "win", "eligible", "voucher", "coupon", "flat rs", "get rs", "earn rs",
        "upgrade your"
    ).map { wordRegex(it) } + Regex("[0-9]\\s*% off")

    private val moneyMoved = Regex(
        "(?<![a-z0-9])(?:debited|credited|spent|received|paid|withdrawn|sent|deducted|charged|purchased|refunded)(?![a-z0-9])"
    )

    private val failedPatterns = listOf(
        "failed", "declined", "unsuccessful", "could not be", "not processed", "rejected",
        "insufficient", "not completed", "was not successful"
    ).map { wordRegex(it) }

    private val reversalPatterns = listOf(
        "reversed", "reversal", "refunded", "refund", "credited back", "returned", "cashback"
    ).map { wordRegex(it) }

    /** A credit card, as opposed to a debit card or a bank account. */
    private val creditCardSignal = Regex(
        "(?<![a-z0-9])(?:credit card|creditcard|cc no|cc xx|cc ending|credit a/c)(?![a-z0-9])|" +
            "(?<![a-z0-9])(?:avl|avail|available|total|credit)\\.?\\s*(?:credit\\s*)?(?:limit|lmt)(?![a-z0-9])"
    )

    /** A payment towards a credit card bill, from a bank account or a bill-pay app. */
    private val cardBillSignal = Regex(
        "(?<![a-z0-9])(?:credit card (?:bill|payment|dues)|card (?:bill|dues)|cc (?:bill|payment|pymt|pmt)|" +
            "towards (?:your |the )?(?:[a-z]+ )?(?:bank )?credit card|billpay|bill pay|cred|cred club)(?![a-z0-9])|@cred"
    )

    private val purchaseSignal = Regex("(?<![a-z0-9])(?:spent|purchase|purchased|used (?:at|for|on))(?![a-z0-9])")

    private val cardPaymentSignal = Regex("(?<![a-z0-9])(?:payment|paid|thank you|thanks)(?![a-z0-9])")

    private val selfTransferSignal = Regex(
        "(?<![a-z0-9])(?:to self|self transfer|self-transfer|own account|own a/c|to your own|between your accounts|sweep)(?![a-z0-9])"
    )

    private val investmentSignal = Regex(
        "(?<![a-z0-9])(?:sip|mutual fund|mutual funds|mf|zerodha|groww|kuvera|upstox|indmoney|smallcase|" +
            "nps|ppf|sukanya|fixed deposit|recurring deposit|fd booked|fd opened|rd installment|" +
            "rd instalment|demat)(?![a-z0-9])"
    )

    private val cashSignal = Regex("(?<![a-z0-9])(?:atm|cash withdrawal|cash wdl|withdrawn|withdrawal)(?![a-z0-9])")

    /** "a/c XX1234", "A/c no. XXXXXX1234", "card ending 1234", "Card XX1234", "acct *1234". */
    private val accountRegex = Regex(
        "(?i)(?<![a-z])(?:a/c|acct|account|card|ac)\\.?\\s*(?:no\\.?|number|ending(?:\\s*with)?|ending in)?\\s*[:\\-]?\\s*[x*•.]*\\s*([0-9]{3,6})(?![0-9])"
    )

    private val merchantPatterns = listOf(
        Regex("(?i)(?:at|to|towards|for|on|via)\\s+([A-Za-z0-9&._\\-\\s]{2,35}?)(?:\\s+(?:on|using|via|ref|upi|from|avl|bal|not|call|if|info)|\\s*[\\.,;\\n]|$)"),
        Regex("(?i)vpa\\s+([a-zA-Z0-9.\\-_]+@[a-zA-Z0-9]+)"),
        Regex("(?i)info[:\\s]+(?:upi/)?([A-Za-z0-9&._\\-\\s]{2,30})")
    )

    private val categoryKeywords: List<Pair<String, List<String>>> = listOf(
        "Food & Dining" to listOf("swiggy", "zomato", "dominos", "domino's", "kfc", "mcdonald", "mcdonalds", "mcdonald's", "starbucks", "cafe", "restaurant", "bakery", "dining", "hotel", "pizza", "burger", "chai", "eatsure"),
        "Groceries" to listOf("blinkit", "zepto", "instamart", "bigbasket", "dmart", "reliance fresh", "supermarket", "grocery", "groceries", "kirana", "lulu", "margin free", "more retail", "milma", "jiomart"),
        "Transport & Fuel" to listOf("uber", "ola", "rapido", "metro", "irctc", "petrol", "diesel", "hpcl", "bpcl", "iocl", "indian oil", "fuel", "fastag", "toll", "ksrtc", "redbus", "indigo", "air india", "akasa"),
        "Shopping" to listOf("amazon", "flipkart", "myntra", "ajio", "nykaa", "meesho", "decathlon", "croma", "zudio", "westside", "shopping", "mall", "store"),
        "Bills & Utilities" to listOf("kseb", "electricity", "water", "gas", "jio", "airtel", "vi", "bsnl", "broadband", "recharge", "dth", "billdesk", "bbps", "rent", "insurance", "emi", "lic"),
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

    /**
     * True for a business sender header ("AX-HDFCBK-S", "VM-ICICIT", "HDFCBK") and false
     * for a person's phone number or an advertising header ending in "-P".
     * A sender the phone does not report (blank) is let through.
     */
    fun isBusinessSender(sender: String): Boolean {
        val s = sender.trim()
        if (s.isEmpty()) return true
        val digits = s.count { it.isDigit() }
        if (digits >= 8 && s.all { it.isDigit() || it == '+' || it == ' ' || it == '-' }) return false
        if (s.uppercase(Locale.ROOT).endsWith("-P")) return false
        return true
    }

    fun parse(
        body: String,
        sender: String,
        timestamp: Long,
        source: String
    ): Transaction? {
        val cleaned = body.replace("\n", " ").replace(Regex("\\s+"), " ").trim()
        val lower = cleaned.lowercase(Locale.ROOT)

        if (source == "SMS" && !isBusinessSender(sender)) return null
        if (codeMessage.containsMatchIn(lower)) return null

        val isReversal = reversalPatterns.any { it.containsMatchIn(lower) }
        if (!isReversal && failedPatterns.any { it.containsMatchIn(lower) }) return null
        if (alwaysIgnore.any { it.containsMatchIn(lower) }) return null
        if (!moneyMoved.containsMatchIn(lower) && ignoreUnlessMoved.any { it.containsMatchIn(lower) }) return null

        val (amount, type) = pickAmount(cleaned, lower) ?: return null

        val kind = classify(lower, type)
        val merchant = extractMerchant(cleaned, sender)
        val category = categoryFor(kind, "$merchant $cleaned")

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
            uniqueHash = buildHash(timestamp, amount, type, cleaned),
            kind = kind,
            account = extractAccount(cleaned)
        )
    }

    /**
     * Every amount in the message is a candidate, except balances, limits and dues.
     * The one closest to a debit or credit word wins, and that word gives the type.
     */
    private fun pickAmount(cleaned: String, lower: String): Pair<Double, String>? {
        var bestValue = 0.0
        var bestType: String? = null
        var bestDistance = Int.MAX_VALUE
        for (match in amountRegex.findAll(cleaned)) {
            val before = lower.substring(maxOf(0, match.range.first - 30), match.range.first)
            if (notTheAmountBefore.containsMatchIn(before)) continue
            val value = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: continue
            if (value <= 0.0 || value > 10_000_000.0) continue
            val typed = nearestType(cleaned, lower, match.range) ?: continue
            if (typed.second < bestDistance) {
                bestValue = value
                bestType = typed.first
                bestDistance = typed.second
            }
        }
        val type = bestType ?: return null
        return bestValue to type
    }

    /**
     * Decides debit or credit by whichever keyword sits closest to the amount.
     * "Rs 500 credited to your a/c linked to debit card 1234" is a credit, because
     * "credited" is nearer the amount. On an exact tie, debit wins.
     * Returns null when the message has no debit or credit keyword at all.
     */
    fun detectType(cleaned: String, lower: String, amountRange: IntRange): String? =
        nearestType(cleaned, lower, amountRange)?.first

    private fun nearestType(cleaned: String, lower: String, amountRange: IntRange): Pair<String, Int>? {
        var bestType: String? = null
        var bestDistance = Int.MAX_VALUE

        fun consider(type: String, range: IntRange, penalty: Int = 0) {
            val distance = gap(range, amountRange) + penalty
            if (distance < bestDistance || (distance == bestDistance && type == "DEBIT")) {
                bestDistance = distance
                bestType = type
            }
        }

        for (regex in debitRegexes) {
            regex.findAll(lower).forEach { consider("DEBIT", it.range) }
        }
        for (regex in weakDebitRegexes) {
            regex.findAll(lower).forEach { consider("DEBIT", it.range, WEAK_PENALTY) }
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
        val type = bestType ?: return null
        return type to bestDistance
    }

    /** What the payment means for spending: see [TxKind]. [lower] is the lower-cased message. */
    fun classify(lower: String, type: String): String {
        val onCreditCard = creditCardSignal.containsMatchIn(lower)
        val isRefund = reversalPatterns.any { it.containsMatchIn(lower) }
        if (type == "DEBIT") {
            if (cardBillSignal.containsMatchIn(lower) && !purchaseSignal.containsMatchIn(lower)) return TxKind.CARD_BILL
            if (onCreditCard) return TxKind.CARD_SPEND
            if (selfTransferSignal.containsMatchIn(lower)) return TxKind.SELF_TRANSFER
            if (investmentSignal.containsMatchIn(lower)) return TxKind.INVESTMENT
            return TxKind.SPEND
        }
        if (onCreditCard) {
            return if (!isRefund && cardPaymentSignal.containsMatchIn(lower)) TxKind.CARD_PAYMENT else TxKind.CARD_REFUND
        }
        if (selfTransferSignal.containsMatchIn(lower)) return TxKind.SELF_TRANSFER
        if (isRefund) return TxKind.REFUND
        return TxKind.INCOME
    }

    fun categoryFor(kind: String, text: String): String = when (kind) {
        TxKind.CARD_BILL, TxKind.CARD_PAYMENT -> CARD_BILL_CATEGORY
        TxKind.INVESTMENT -> INVESTMENT_CATEGORY
        TxKind.SELF_TRANSFER -> OWN_TRANSFER_CATEGORY
        TxKind.INCOME, TxKind.REFUND, TxKind.CARD_REFUND -> INCOME_CATEGORY
        else -> if (cashSignal.containsMatchIn(text.lowercase(Locale.ROOT))) "Cash" else categorize(text)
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

    /** The last four digits of the first account or card the message names. */
    fun extractAccount(text: String): String? =
        accountRegex.find(text)?.groupValues?.get(1)?.takeLast(4)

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
        return sender.ifBlank { "Bank or UPI payment" }.take(36)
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
