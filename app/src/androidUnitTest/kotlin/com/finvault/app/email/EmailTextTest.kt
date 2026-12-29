package com.finvault.app.email

import com.finvault.app.sms.SmsParser
import com.finvault.app.sms.SmsTransactionMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class EmailTextTest {

    @Test
    fun hdfcAlertEmail_parsesLikeSms_despiteOtpFooter() {
        val html = """
            <html><body><p>Dear Customer,</p>
            <p>Rs.1,499.00 has been debited from your HDFC Bank Credit Card ending 4321 towards MYNTRA on 25 Nov, 2026 at 10:15:22.</p>
            <p>Never share your OTP, PIN or password with anyone.</p>
            <p>Get 10% cashback offer - click here</p></body></html>
        """.trimIndent()
        val text = EmailText.clean("Alert : Update on your HDFC Bank Credit Card", EmailText.htmlToText(html))
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(149_900L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
        assertEquals("4321", parsed.accountHint)
    }

    @Test
    fun senderDomain_mapsToBank() {
        val sender = EmailText.sender("HDFC Bank InstaAlerts <alerts@hdfcbank.net>")
        assertEquals("EMAIL:hdfcbank.net", sender)
        assertEquals("HDFC", SmsTransactionMapper.bankName(sender))
        assertEquals("SBI", SmsTransactionMapper.bankName(EmailText.sender("SBI <donotreply.sbiatm@alerts.sbi.co.in>")))
        assertEquals("Kotak", SmsTransactionMapper.bankName(EmailText.sender("<BankAlerts@kotak.com>")))
    }

    @Test
    fun longHtmlEmail_keepsTransactionSentenceAndDecodesRupeeEntity() {
        val header = "<div>View in browser | Login | Help | Locate us | Contact us | Accounts | Cards | Loans | Insurance</div>".repeat(8)
        val html = header + """
            <p>Dear Customer,</p>
            <p>&#x20B9;2,100.00 has been debited from account XX2397 to VPA ashutosh@okicici on 25-11-26.</p>
            <p>Your UPI transaction reference number is 544462711967.</p>
            <p>If you did not authorize this transaction, call us. Never share your OTP.</p>
        """.trimIndent()
        val text = EmailText.clean("Account update", EmailText.htmlToText(html))
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(210_000L, parsed!!.amountMinor)
        assertEquals("2397", parsed.accountHint)
        assertEquals(text, "544462711967", parsed.referenceId)
    }

    @Test
    fun statementEmail_keepsTotalsNextToOfferText() {
        val html = """
            <html><body><p>Your Axis Bank Credit Card XX5678 statement is ready. Download your statement and enjoy exclusive offers. Total Amount Due: 15,230.00</p>
            <p>Minimum Amount Due: 762.00</p>
            <p>Payment Due Date: 08 Dec 2026</p>
            <p>Unsubscribe | Privacy</p></body></html>
        """.trimIndent()
        val text = EmailText.clean("Your Axis Bank Credit Card statement", EmailText.htmlToText(html))
        val bill = SmsParser.parseStatement(text, kotlinx.datetime.LocalDate(2026, 11, 18))
        assertNotNull(text, bill)
        assertEquals(1_523_000L, bill!!.totalDueMinor)
        assertEquals(76_200L, bill.minDueMinor)
        assertEquals(kotlinx.datetime.LocalDate(2026, 12, 8), bill.dueDate)
    }

    @Test
    fun splitReferenceRow_isKeptAndParsed() {
        val text = EmailText.clean(
            "Account alert",
            "INR 499 debited from your account XX1234\nMerchant: Zomato\nMode: UPI\nReference number:\n432112345678"
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals("432112345678", parsed!!.referenceId)
    }

    @Test
    fun goldDueEmail_isNotATransaction() {
        val text = EmailText.clean(
            "Gold SIP reminder",
            "Your daily gold SIP of Rs 50 shall be deducted from A/c XX1234 today.\nPlease maintain sufficient balance."
        )
        org.junit.Assert.assertNull(text, SmsParser.parse(text))
    }

    @Test
    fun completedGoldEmail_isInvestmentEvenWithNextDue() {
        val text = EmailText.clean(
            "Gold SIP debit",
            "INR 50.00 has been debited from your A/c XX1234 for gold purchase. UPI Ref 412345678901. Next SIP due on 31-12-26."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(5_000L, parsed!!.amountMinor)
        assertEquals("TRANSFER", parsed.suggestedType)
    }
}
