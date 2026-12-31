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

    @Test
    fun hdfcSmallUpiEmail_parsesAsExpense() {
        val text = EmailText.clean(
            "UPI debit alert",
            "Dear Customer,\nRs.20.00 has been debited from account XX4821 to VPA chaiwala@ybl on 30-12-26. " +
                    "Your UPI transaction reference number is 621847362514.\n" +
                    "If you did not authorize this transaction, call 18002586161.\n" +
                    "This is a system-generated email. Please do not reply."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(2_000L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
        assertEquals("4821", parsed.accountHint)
        assertEquals("621847362514", parsed.referenceId)
    }

    @Test
    fun iciciSmallDebitEmail_parsesAsExpense() {
        val text = EmailText.clean(
            "Transaction alert",
            "Dear Customer,\nYour ICICI Bank Account XX123 has been debited with INR 35.00 on 30-Dec-26. " +
                    "Info: UPI/412345678901/CHAI POINT.\nNever share your OTP or PIN."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(3_500L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
        assertEquals("123", parsed.accountHint)
    }

    @Test
    fun kotakSmallDebitEmail_parsesAsExpense() {
        val text = EmailText.clean(
            "Kotak Bank account debit",
            "Dear Customer,\nRs. 15.00 is debited from your Kotak Bank Account XX8752 towards UPI transaction. " +
                    "UPI Ref: 412345678901.\nRegards, Kotak Bank"
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(1_500L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
        assertEquals("8752", parsed.accountHint)
    }

    @Test
    fun splitThirtyTwoCharReference_isKeptAndParsed() {
        val text = EmailText.clean(
            "Account alert",
            "INR 100.00 has been debited from your account XX8752 for SAFE GOLD\nReference number:\ne1b0936edc244a8fbe75e90f37fb8cc0"
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(10_000L, parsed!!.amountMinor)
        assertEquals("TRANSFER", parsed.suggestedType)
        assertEquals("E1B0936EDC244A8FBE75E90F37FB8CC0", parsed.referenceId)
    }

    @Test
    fun scheduledGoldEmail_isNotATransaction() {
        val text = EmailText.clean(
            "UPI Autopay reminder",
            "UPI Autopay debit of Rs.100.00 for SAFE GOLD is scheduled on 31-12-26. " +
                    "Ref no.e1b0936edc244a8fbe75e90f37fb8cc0. Maintain balance in Kotak Bank A/c XX8752."
        )
        org.junit.Assert.assertNull(text, SmsParser.parse(text))
    }

    @Test
    fun strayAmountEmail_isNotATransaction() {
        val text = EmailText.clean(
            "Order update",
            "Your order is confirmed. Amount Rs 20.00. Track your package."
        )
        org.junit.Assert.assertNull(text, SmsParser.parse(text))
    }

    @Test
    fun hdfcMaskedAccountWithoutLastFour_stillParsesSmallDebit() {
        val text = EmailText.clean(
            "UPI debit alert",
            "Dear Customer, Rs.20.00 has been debited from account xxxx to VPA chaiwala@ybl on 30-12-26. " +
                    "Your UPI transaction reference number is 621847362514."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(2_000L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
    }

    @Test
    fun htmlTableSmallDebitEmail_parsesAsExpense() {
        val html = """
            <html><body>
            <p>Dear Customer,</p>
            <table><tr><td>Amount</td><td>Rs. 20.00</td></tr>
            <tr><td>Account</td><td>XX4821</td></tr>
            <tr><td>Status</td><td>debited via UPI</td></tr>
            <tr><td>UPI Ref</td><td>621847362514</td></tr></table>
            <p>Never share your OTP.</p>
            </body></html>
        """.trimIndent()
        val text = EmailText.clean("Account alert", EmailText.htmlToText(html))
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(2_000L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
    }

    @Test
    fun sbiSmallDebitEmail_parsesAsExpense() {
        val text = EmailText.clean(
            "SBI debit alert",
            "Dear Customer, Your A/C XXXXX4821 is debited by Rs.20.00 on 30Dec26 trf to CHAIWALA Ref No 621847362514. -SBI"
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(2_000L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
    }

    @Test
    fun iciciOnlinePaymentEmail_parsesAsExpense() {
        val text = EmailText.clean(
            "Transaction alert for your ICICI Bank Internet Banking",
            "Dear Customer,\nYou have made an online payment of INR 20.0 towards CHAI4 from your Account XX185 on Dec 30, 2026 at 09:46 hours. The Transaction ID is 330709380010.\nNever share your OTP."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(2_000L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
        assertEquals("185", parsed.accountHint)
    }

    @Test
    fun kotakDebitCardProcessedEmail_parsesAsExpense() {
        val text = EmailText.clean(
            "Kotak Bank debit card alert",
            "Dear Customer, Your transaction of Rs.20.00 on IKM using Kotak Bank Debit Card XX1234 on 30/12/2026 11:51:09 from your account XX1234 has been processed. The transaction reference No is 606206861234."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(2_000L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
    }

    @Test
    fun completedKotakGoldEmail_isInvestment() {
        val text = EmailText.clean(
            "Kotak Bank debit",
            "Your Kotak Bank account has been successfully debited with Rs. 100.00 on 30-12-26 " +
                    "for UPI Autopay towards SAFE GOLD. Ref: UM no. e1b0936edc244a8fbe75e90f37fb8cc0. Regards, Kotak Bank."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(10_000L, parsed!!.amountMinor)
        assertEquals("TRANSFER", parsed.suggestedType)
        assertEquals("E1B0936EDC244A8FBE75E90F37FB8CC0", parsed.referenceId)
    }

    @Test
    fun bankUpiProcessedEmail_parsesAsExpense() {
        val body = """
            Dear ASHUTOSH VERMA,

            Greetings!

            Your fund transfer request through UPI has been processed successfully.

            Transaction Details
            1. Payee Name : Tapri Ch
            2. Amount : Rs. 15.00
            3. Channel : UPI
            4. Transaction ID/RRN : 678241399378
            5. Transaction Status : Success
            6. Transaction Date and Time : 29-12-2026 20:31:55
            7. Debit Account Number : *5589
        """.trimIndent()
        val text = EmailText.clean("Transaction Alert", body)
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(1_500L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
        assertEquals("678241399378", parsed.referenceId)
        assertEquals("5589", parsed.accountHint)
        assertEquals("Tapri Ch", parsed.merchant)
        org.junit.Assert.assertTrue(text, parsed.confidence >= 70)
    }

    @Test
    fun bankUpiProcessedHtmlEmail_parsesAsExpense() {
        val html = """
            <html><body>
            <p>Dear ASHUTOSH VERMA,</p>
            <p>Greetings!</p>
            <p>Your fund transfer request through UPI has been processed successfully.</p>
            <p>Transaction Details</p>
            <table>
            <tr><td>1. Payee Name</td><td>Tapri Ch</td></tr>
            <tr><td>2. Amount</td><td>Rs. 15.00</td></tr>
            <tr><td>3. Channel</td><td>UPI</td></tr>
            <tr><td>4. Transaction ID/RRN</td><td>678241399378</td></tr>
            <tr><td>5. Transaction Status</td><td>Success</td></tr>
            <tr><td>6. Transaction Date and Time</td><td>29-12-2026 20:31:55</td></tr>
            <tr><td>7. Debit Account Number</td><td>*5589</td></tr>
            </table>
            </body></html>
        """.trimIndent()
        val text = EmailText.clean("Transaction Alert", EmailText.htmlToText(html))
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(1_500L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
        assertEquals("678241399378", parsed.referenceId)
        assertEquals("5589", parsed.accountHint)
        assertEquals("Tapri Ch", parsed.merchant)
        org.junit.Assert.assertTrue(text, parsed.confidence >= 70)
    }

    @Test
    fun tapriChEmailOn31Dec_parsesAsExpense() {
        val body = """
            Dear ASHUTOSH VERMA,

            Greetings!

            Your fund transfer request through UPI has been processed successfully.

            Transaction Details
            1. Payee Name : Tapri Ch
            2. Amount : Rs. 15.00
            3. Channel : UPI
            4. Transaction ID/RRN : 128073344991
            5. Transaction Status : Success
            6. Transaction Date and Time : 31-12-2026 17:59:40
            7. Debit Account Number : *5589
        """.trimIndent()
        val text = EmailText.clean("Transaction Alert", body)
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(1_500L, parsed!!.amountMinor)
        assertEquals("128073344991", parsed.referenceId)
        assertEquals("Tapri Ch", parsed.merchant)
        assertEquals("5589", parsed.accountHint)
        org.junit.Assert.assertTrue(parsed.confidence >= 70)

        val html = EmailText.htmlToText(
            "<p>Dear ASHUTOSH VERMA,</p><p>Greetings!</p>" +
                    "<p>Your fund transfer request through UPI has been processed successfully.</p>" +
                    "<table><tr><td>1. Payee Name</td><td>Tapri Ch</td></tr>" +
                    "<tr><td>2. Amount</td><td>Rs. 15.00</td></tr>" +
                    "<tr><td>3. Channel</td><td>UPI</td></tr>" +
                    "<tr><td>4. Transaction ID/RRN</td><td>128073344991</td></tr>" +
                    "<tr><td>5. Transaction Status</td><td>Success</td></tr>" +
                    "<tr><td>6. Transaction Date and Time</td><td>31-12-2026 17:59:40</td></tr>" +
                    "<tr><td>7. Debit Account Number</td><td>*5589</td></tr></table>"
        )
        val htmlParsed = SmsParser.parse(EmailText.clean("Transaction Alert", html))
        assertNotNull(html, htmlParsed)
        assertEquals("128073344991", htmlParsed!!.referenceId)
        assertEquals("Tapri Ch", htmlParsed.merchant)
    }

    @Test
    fun completedGoldEmail_survivesReminderSubject() {
        val text = EmailText.clean(
            "UPI Autopay reminder",
            "Your Kotak Bank account has been successfully debited with Rs. 100.00 on 30-12-26 " +
                    "for UPI Autopay towards SAFE GOLD. Ref: UM no. e1b0936edc244a8fbe75e90f37fb8cc0."
        )
        val parsed = SmsParser.parse(text)
        assertNotNull(text, parsed)
        assertEquals(10_000L, parsed!!.amountMinor)
        assertEquals("TRANSFER", parsed.suggestedType)
    }

    @Test
    fun htmlDebit_usedWhenPlainPartIsStub() {
        val html = EmailText.htmlToText(
            "<p>Rs.20.00 has been debited from account XX4821 to VPA chaiwala@ybl on 30-12-26.</p>" +
                    "<p>Your UPI transaction reference number is 621847362514.</p>"
        )
        val body = EmailText.preferredBody("Transaction Alert", "Please view this email in HTML", html, "")
        val parsed = SmsParser.parse(EmailText.clean("Transaction Alert", body))
        assertNotNull(body, parsed)
        assertEquals(2_000L, parsed!!.amountMinor)
        assertEquals("EXPENSE", parsed.suggestedType)
    }
}
