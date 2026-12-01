package com.finvault.app.sms

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatementParserTest {

    private val nov20 = LocalDate.of(2026, 11, 20)

    private fun bill(body: String, on: LocalDate = nov20): ParsedStatement {
        val result = SmsParser.parseStatement(body, on)
        assertNotNull("Expected a bill for: $body", result)
        return result!!
    }

    @Test
    fun hdfcStatement_totalMinDueAndDate() {
        val b = bill(
            "Your HDFC Bank Credit Card XX1234 statement has been generated. Total Amount Due: Rs.12,345.67, " +
                    "Minimum Amount Due: Rs.620.00, Payment Due Date: 05th Dec 2026."
        )
        assertEquals("1234", b.cardHint)
        assertEquals(1_234_567L, b.totalDueMinor)
        assertEquals(62_000L, b.minDueMinor)
        assertEquals(LocalDate.of(2026, 12, 5), b.dueDate)
        assertTrue(b.isStatementAlert)
        assertFalse(b.isReminder)
    }

    @Test
    fun minimumWrittenFirst_isNeverTakenAsTotal() {
        val b = bill(
            "ICICI Bank Credit Card XX9876 statement is ready. Minimum amount due INR 1,000.00 and " +
                    "total amount due INR 20,000.00 payable by Dec 05, 2026."
        )
        assertEquals(2_000_000L, b.totalDueMinor)
        assertEquals(100_000L, b.minDueMinor)
        assertEquals(LocalDate.of(2026, 12, 5), b.dueDate)
    }

    @Test
    fun amountWithoutRupeeSign() {
        val b = bill("SBI Card ending 4455 e-statement: Total Amount Due 8,450.00, Min Amt Due 423.00, Due Date 08/12")
        assertEquals(845_000L, b.totalDueMinor)
        assertEquals(42_300L, b.minDueMinor)
        assertEquals(LocalDate.of(2026, 12, 8), b.dueDate)
    }

    @Test
    fun dueDateWithoutYear_rollsIntoNextYear() {
        val b = bill(
            "Axis Bank Credit Card XX1111 statement generated. Total due Rs 5,000. Due date 05/01.",
            on = LocalDate.of(2026, 12, 18)
        )
        assertEquals(LocalDate.of(2027, 1, 5), b.dueDate)
    }

    @Test
    fun statementPeriod_givesBillDate() {
        val b = bill(
            "Kotak Credit Card XX2222 statement for the period 16 Oct 26 to 15 Nov 26 is generated. " +
                    "Total Amount Due Rs 9,999.00 due by 05 Dec 26. Credit Limit Rs 2,00,000."
        )
        assertEquals(LocalDate.of(2026, 11, 15), b.periodEnd)
        assertEquals(LocalDate.of(2026, 10, 16), b.periodStart)
        assertEquals(20_000_000L, b.creditLimitMinor)
        assertEquals(LocalDate.of(2026, 12, 5), b.dueDate)
    }

    @Test
    fun nilDueStatement_isAZeroBill() {
        val b = bill("Your Amex Card XX3333 statement has been generated. Total amount due: NIL.")
        assertEquals(0L, b.totalDueMinor)
    }

    @Test
    fun reminderWithoutCardNumber() {
        val b = bill("Payment of Rs 4,500.00 for your HDFC Bank Credit Card is due on 05-12-2026. Please pay to avoid charges.")
        assertNull(b.cardHint)
        assertEquals(450_000L, b.totalDueMinor)
        assertTrue(b.isReminder)
    }

    @Test
    fun cardSpendAlert_isNotABill_butGivesAvailableLimit() {
        val spend = "Rs.1,250.00 spent on HDFC Bank Card x1234 at SWIGGY on 2026-11-25. Avl Lmt: Rs 48,750.00."
        val limit = SmsParser.parseAvailableLimit(spend)
        assertEquals("1234" to 4_875_000L, limit)
    }

    @Test
    fun bankAccountBalance_isNotAnAvailableLimit() {
        assertNull(SmsParser.parseAvailableLimit("Rs 500 debited from A/c XX9999. Avl Bal Rs 10,000.00"))
    }
}
