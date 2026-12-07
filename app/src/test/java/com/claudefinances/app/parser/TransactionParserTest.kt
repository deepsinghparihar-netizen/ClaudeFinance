package com.claudefinances.app.parser

import com.claudefinances.app.data.Ledger
import com.claudefinances.app.model.Transaction
import com.claudefinances.app.model.TxKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Sample alerts written the way Indian banks, card issuers and UPI apps send them.
 * Each test says what the message is and what should happen to it.
 */
class TransactionParserTest {

    private val bank = "AX-HDFCBK-S"
    private fun sms(body: String, sender: String = bank) = TransactionParser.parse(body, sender, 1_765_000_000_000L, "SMS")

    private fun assertSpend(body: String, amount: Double, kind: String, sender: String = bank): Transaction {
        val tx = sms(body, sender)
        assertNotNull("should be read: $body", tx)
        assertEquals("amount for: $body", amount, tx!!.amount, 0.001)
        assertEquals("kind for: $body", kind, tx.kind)
        return tx
    }

    private fun assertSkipped(body: String, sender: String = bank) {
        assertNull("should be skipped: $body", sms(body, sender))
    }

    @Test fun upiPaymentFromBank() {
        val tx = assertSpend(
            "Sent Rs.500.00 From HDFC Bank A/C *1234 To SWIGGY On 07/12/26 Ref 433212345678 Not You? Call 18002586161/SMS BLOCK UPI to 7308080808",
            500.0, TxKind.SPEND
        )
        assertEquals("1234", tx.account)
        assertEquals("DEBIT", tx.type)
    }

    @Test fun balanceIsNeverTheAmount() {
        assertSpend("Rs 2,000.00 debited from A/c XX1234 on 07-Dec-26 at AMAZON. Avl Bal Rs 1,23,456.00", 2000.0, TxKind.SPEND)
        assertSkipped("Available balance in your A/c XX1234 is Rs 1,72,000.00 as on 07-Dec-26")
    }

    @Test fun creditCardPurchaseIsKeptApart() {
        assertSpend("Rs.1,250.00 spent on your SBI Credit Card ending 5678 at ZOMATO on 07/12/26. Avl Lmt: Rs.98,750", 1250.0, TxKind.CARD_SPEND, "JD-SBICRD-S")
        assertSpend("INR 3,499.00 spent using ICICI Bank Card XX9012 on 07-Dec-26 on AMAZON. Avl Limit: INR 1,46,501.00. If not you, call 1800 2662/SMS BLOCK 9012 to 9215676766.", 3499.0, TxKind.CARD_SPEND, "VM-ICICIT-S")
        assertSpend("Rs 640 debited from your RuPay Credit Card XX4321 via UPI to BLINKIT", 640.0, TxKind.CARD_SPEND)
    }

    @Test fun debitCardPurchaseIsSpending() {
        assertSpend("Rs 450 spent on HDFC Bank Debit Card XX1234 at DMART on 2026-12-07. Avl bal: Rs 20,000", 450.0, TxKind.SPEND)
    }

    @Test fun cardBillFromBankCounts() {
        assertSpend("Rs 25,000.00 debited from A/c XX1234 towards HDFC Bank Credit Card XX5678 payment", 25000.0, TxKind.CARD_BILL)
        assertSpend("Rs 12,000 debited from A/c XX1234 to CRED Club. UPI Ref 123456789012", 12000.0, TxKind.CARD_BILL)
    }

    @Test fun cardIssuerReceiptIsTheOtherHalf() {
        val tx = assertSpend("Payment of Rs 25,000.00 received on your SBI Credit Card ending 5678 on 05/12/26. Thank you.", 25000.0, TxKind.CARD_PAYMENT, "JD-SBICRD-S")
        assertEquals("CREDIT", tx.type)
    }

    @Test fun cardRefund() {
        assertSpend("Refund of Rs 499 credited to your credit card XX5678 from AMAZON", 499.0, TxKind.CARD_REFUND)
    }

    @Test fun statementsBillsAndRemindersAreSkipped() {
        assertSkipped("Your SBI Card statement for Dec has been generated. Total Amt Due Rs 1,72,000. Min Amt Due Rs 8,600. Due date 25-Dec")
        assertSkipped("Your credit card bill of Rs 12,000 is due on 25 Dec. Pay now")
        assertSkipped("You have spent Rs 45,000 on your card so far this month")
    }

    @Test fun codesAreSkippedButWarningsAreNot() {
        assertSkipped("123456 is your OTP for txn of Rs 5,000 at AMAZON on HDFC Bank card. Do not share.")
        assertSpend("Rs 300 debited from A/c XX1234 to UBER. Never share OTP with anyone", 300.0, TxKind.SPEND)
    }

    @Test fun failedPaymentsAreSkippedAndReversalsAreRefunds() {
        assertSkipped("Your UPI txn of Rs 800 to ABC failed. Amount if debited will be refunded")
        assertSpend("Rs 800 credited back to your A/c XX1234 as the UPI txn failed. Ref 123456789", 800.0, TxKind.REFUND)
    }

    @Test fun requestsMandatesAndOffersAreSkipped() {
        assertSkipped("ABC has requested money Rs 500 from you on Google Pay")
        assertSkipped("UPI mandate created for Netflix for Rs 649")
        assertSkipped("Rs 499 will be debited from your A/c XX1234 on 10-Dec for Netflix")
        assertSkipped("Pre-approved loan of Rs 5,00,000 is ready. Apply now")
    }

    @Test fun peopleAndAdvertsAreNotBanks() {
        assertSkipped("I sent you Rs 500", "+919876543210")
        assertSkipped("Rs 200 cashback credited on recharge", "VM-AIRTEL-P")
        assertEquals(true, TransactionParser.isBusinessSender("JM-SBIUPI-S"))
    }

    @Test fun incomeCashAndInvestments() {
        assertSpend("Rs 85,000.00 credited to A/c XX1234 on 01-Dec-26 by NEFT SALARY ACME", 85000.0, TxKind.INCOME)
        val cash = assertSpend("Rs 5,000 withdrawn at ATM from A/c XX1234. Avl Bal Rs 10,000", 5000.0, TxKind.SPEND)
        assertEquals("Cash", cash.category)
        assertSpend("Rs 5,000 debited from A/c XX1234 for SIP Zerodha Coin", 5000.0, TxKind.INVESTMENT)
    }

    @Test fun doctorsAreNotDebits() {
        assertSpend("Rs 600 paid to Dr. Sharma Clinic from A/c XX1234", 600.0, TxKind.SPEND)
    }

    @Test fun billCountedOnceWhenBothHalvesArrive() {
        val day = 24L * 60L * 60L * 1000L
        val bill = sms("Rs 25,000.00 debited from A/c XX1234 towards HDFC Bank Credit Card XX5678 payment")!!
        val receipt = TransactionParser.parse("Payment of Rs 25,000.00 received on your HDFC Bank Credit Card XX5678. Thank you.", bank, bill.timestamp + day, "SMS")!!
        val purchase = sms("Rs.1,250.00 spent on your HDFC Bank Credit Card ending 5678 at ZOMATO. Avl Lmt: Rs.98,750")!!
        val totals = Ledger.totals(listOf(bill, receipt, purchase), 0L)
        assertEquals(25000.0, totals.spent, 0.001)
        assertEquals(1250.0, totals.cardSpent, 0.001)

        val onlyReceipt = Ledger.totals(listOf(receipt, purchase), 0L)
        assertEquals(25000.0, onlyReceipt.spent, 0.001)
    }
}
