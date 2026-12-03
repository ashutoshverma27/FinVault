package com.finvault.app.data.repository

import com.finvault.app.data.local.CardEntity
import com.finvault.app.data.local.CardStatementEntity
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardDueCalculatorTest {

    private val zone = TimeZone.of("Asia/Kolkata")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = LocalDateTime(y, m, d, h, 0).toInstant(zone).toEpochMilliseconds()
    private val card = CardEntity("card_hdfc_1234", billingDay = 15)
    private val now = at(2026, 11, 25)

    private fun bill(total: Long, min: Long? = null, billDay: LocalDate = LocalDate(2026, 11, 15), due: LocalDate? = LocalDate(2026, 12, 5)) =
        CardStatementEntity(
            id = "s$total", cardAccountId = card.accountId, totalDueMinor = total, minDueMinor = min,
            dueDateMillis = due?.let { CardDueCalculator.endOf(it, zone) },
            statementAtMillis = CardDueCalculator.endOf(billDay, zone), source = "SMS"
        )

    private fun compute(
        statements: List<CardStatementEntity> = emptyList(),
        charges: List<CardMove> = emptyList(),
        credits: List<CardMove> = emptyList(),
        payments: List<CardMove> = emptyList(),
        excluded: Set<String> = emptySet(),
        cardEntity: CardEntity? = card,
        nowMillis: Long = now
    ) = CardDueCalculator.compute(CardDueInput(cardEntity, statements, charges, credits, payments, excluded, null, nowMillis, zone))

    @Test
    fun billAndSpendsAfterBill_areSeparate() {
        val due = compute(
            statements = listOf(bill(10_000_00)),
            charges = listOf(CardMove("old", 3_000_00, at(2026, 11, 10)), CardMove("new", 500_00, at(2026, 11, 20)))
        )
        assertEquals(10_000_00L, due.billDueMinor)
        assertEquals(500_00L, due.unbilledMinor)
        assertEquals(CardDueCalculator.UNPAID, due.status)
    }

    @Test
    fun fullPayment_isPaid_andOverpayReducesSpentAfterBill() {
        val due = compute(
            statements = listOf(bill(10_000_00)),
            charges = listOf(CardMove("new", 2_000_00, at(2026, 11, 20))),
            payments = listOf(CardMove("p", 10_500_00, at(2026, 11, 22)))
        )
        assertEquals(0L, due.billDueMinor)
        assertEquals(CardDueCalculator.PAID, due.status)
        assertEquals(1_500_00L, due.unbilledMinor)
    }

    @Test
    fun paymentAboveMinimum_isMinPaid() {
        val due = compute(statements = listOf(bill(10_000_00, min = 500_00)), payments = listOf(CardMove("p", 1_000_00, at(2026, 11, 22))))
        assertEquals(9_000_00L, due.billDueMinor)
        assertEquals(0L, due.minDueRemainingMinor)
        assertEquals(CardDueCalculator.MIN_PAID, due.status)
    }

    @Test
    fun pastDueDate_isOverdue() {
        val due = compute(statements = listOf(bill(10_000_00, due = LocalDate(2026, 11, 24))))
        assertEquals(CardDueCalculator.OVERDUE, due.status)
    }

    @Test
    fun chargeOnBillDate_isOnTheBill() {
        val due = compute(charges = listOf(CardMove("onBillDay", 700_00, at(2026, 11, 15, 22))))
        assertEquals("Estimated", due.statement?.source)
        assertEquals(700_00L, due.billDueMinor)
        assertEquals(0L, due.unbilledMinor)
    }

    @Test
    fun billingDay31_inFebruary() {
        assertEquals(LocalDate(2027, 2, 28), CardDueCalculator.billDate(31, YearMonth(2027, 2)))
        assertEquals(LocalDate(2027, 2, 28), CardDueCalculator.lastBillDate(31, LocalDate(2027, 3, 10)))
    }

    @Test
    fun refundAfterBill_reducesSpentAfterBill() {
        val due = compute(
            statements = listOf(bill(10_000_00)),
            charges = listOf(CardMove("new", 2_000_00, at(2026, 11, 20))),
            credits = listOf(CardMove("refund", 500_00, at(2026, 11, 21)))
        )
        assertEquals(1_500_00L, due.unbilledMinor)
        assertEquals(10_000_00L, due.billDueMinor)
    }

    @Test
    fun excludedCharges_areNotCounted() {
        val due = compute(
            statements = listOf(bill(10_000_00)),
            charges = listOf(CardMove("emi", 2_000_00, at(2026, 11, 20)), CardMove("food", 300_00, at(2026, 11, 21))),
            excluded = setOf("emi")
        )
        assertEquals(300_00L, due.unbilledMinor)
    }

    @Test
    fun noBillingDayAndNoBill_looksBackAtMostAMonth() {
        val due = compute(
            cardEntity = null,
            charges = listOf(CardMove("ancient", 9_000_00, at(2026, 9, 1)), CardMove("recent", 400_00, at(2026, 11, 20)))
        )
        assertEquals(CardDueCalculator.NO_BILL_YET, due.status)
        assertEquals(400_00L, due.unbilledMinor)
        assertNull(due.statement)
    }

    @Test
    fun noBillingDay_manualDueIsTheBill() {
        val manual = CardStatementEntity(
            id = "m", cardAccountId = "card_sc_5555", totalDueMinor = 1_45_000_00, minDueMinor = null,
            dueDateMillis = null, statementAtMillis = at(2026, 11, 20), source = "Manual"
        )
        val due = compute(
            cardEntity = null,
            statements = listOf(manual),
            charges = listOf(CardMove("before", 500_00, at(2026, 11, 18)), CardMove("after", 700_00, at(2026, 11, 22))),
            payments = listOf(CardMove("pay", 45_000_00, at(2026, 11, 23)))
        )
        assertEquals(1_00_000_00L, due.billDueMinor)
        assertEquals(700_00L, due.unbilledMinor)
        assertEquals(CardDueCalculator.UNPAID, due.status)
    }

    @Test
    fun billingDayDetectedFromLatestBill() {
        val due = compute(cardEntity = CardEntity("card_hdfc_1234"), statements = listOf(bill(5_000_00)))
        assertEquals(15, due.billingDay)
        assertEquals(5_000_00L, due.billDueMinor)
    }

    @Test
    fun estimatedBill_carriesUnpaidPreviousBill() {
        val oct = bill(4_000_00, billDay = LocalDate(2026, 10, 15), due = LocalDate(2026, 11, 4))
        val due = compute(
            statements = listOf(oct),
            charges = listOf(CardMove("c", 1_000_00, at(2026, 11, 1))),
            payments = listOf(CardMove("p", 3_000_00, at(2026, 11, 2)))
        )
        assertEquals("Estimated", due.statement?.source)
        assertEquals(2_000_00L, due.billDueMinor)
    }
}
