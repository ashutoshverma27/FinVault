package com.finvault.app.data.repository

import com.finvault.app.data.local.CardEntity
import com.finvault.app.data.local.CardStatementEntity
import com.finvault.app.platform.atDay
import com.finvault.app.platform.isAfter
import com.finvault.app.platform.lengthOfMonth
import com.finvault.app.platform.minusMonths
import com.finvault.app.platform.plusDays
import com.finvault.app.platform.plusMonths
import com.finvault.app.platform.startOfDayMillis
import com.finvault.app.platform.toLocalDate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.yearMonth

/** One money movement on a card: a charge, a refund / cashback credit, or a bill payment. */
data class CardMove(val id: String, val amountMinor: Long, val at: Long)

data class CardDueInput(
    val card: CardEntity?,
    /** The card's bills, any order. */
    val statements: List<CardStatementEntity>,
    /** Spends charged to the card (not excluded ones' filtering: see [excludedIds]). */
    val charges: List<CardMove>,
    /** Refunds / cashback credited to the card. */
    val credits: List<CardMove>,
    /** Bill payments into the card (including unnamed ones attributed to it). */
    val payments: List<CardMove>,
    /** Charges the user said are not owed. */
    val excludedIds: Set<String> = emptySet(),
    /** When the card bill was last paid, for cards with no bill seen yet. */
    val lastPaymentAt: Long? = null,
    val now: Long,
    val zone: TimeZone
)

data class CardDue(
    /** Unpaid part of the current bill. */
    val billDueMinor: Long,
    val minDueRemainingMinor: Long?,
    val dueDateMillis: Long?,
    val status: String,
    /** The bill used (real, manual or an "Estimated" one built from spends). Null: no billing day known. */
    val statement: CardStatementEntity?,
    val paidMinor: Long,
    /** Spends after the bill date, net of refunds and overpayment; goes on the next bill. */
    val unbilledMinor: Long,
    /** Gross spends after the bill date (counted ones only). */
    val unbilledChargesMinor: Long,
    /** Spends after this moment are "after bill". */
    val sinceMillis: Long,
    /** Charges on the current bill are those in (billFromMillis, billToMillis]. */
    val billFromMillis: Long?,
    val billToMillis: Long?,
    val nextBillMillis: Long?,
    val billingDay: Int?,
    val countedPaymentIds: Set<String>,
    val usedLimitMinor: Long,
    val availableLimitMinor: Long?
)

/**
 * Credit card due, from bills + ledger movements. Pure: no database or Android, so every
 * rule in USER_CONCERNS "Credit card dues" is unit-tested (CardDueCalculatorTest).
 *
 * Cards bill monthly on a fixed day. Charges up to the end of the bill date are on that
 * bill; later charges go on the next one. Payments after the bill date pay the bill first;
 * any extra (overpayment) and leftover refunds reduce what's spent after the bill.
 */
object CardDueCalculator {

    const val PAID = "PAID"
    const val UNPAID = "UNPAID"
    const val MIN_PAID = "MIN_PAID"
    const val OVERDUE = "OVERDUE"
    const val NO_BILL_YET = "NO_BILL_YET"

    private const val DAY = 24L * 60 * 60 * 1000
    const val DEFAULT_DUE_GAP_DAYS = 20

    fun compute(input: CardDueInput): CardDue {
        val zone = input.zone
        val today = input.now.toLocalDate(zone)
        val charges = input.charges.filter { it.id !in input.excludedIds }
        val real = input.statements.filter { it.source != "Manual" && it.source != "Estimated" }
            .sortedByDescending { it.statementAtMillis }
        val latestReal = real.firstOrNull()
        val billingDay = input.card?.billingDay
            ?: latestReal?.let { dayOf(it.periodEndMillis ?: it.statementAtMillis, zone) }
        val gapDays = (input.card?.dueGapDays ?: DEFAULT_DUE_GAP_DAYS).toLong()

        if (billingDay == null) return noBill(input, charges, today)

        val lastBill = lastBillDate(billingDay, today)
        val prevBill = billDate(billingDay, lastBill.yearMonth.minusMonths(1))
        val nextBill = billDate(billingDay, lastBill.yearMonth.plusMonths(1))
        // A bill printed "period ending" a day early / late still belongs to this cycle.
        val cycleStatement = real.firstOrNull { it.statementAtMillis >= endOf(lastBill, zone) - 6 * DAY }
        val billTo = cycleStatement?.periodEndMillis ?: endOf(lastBill, zone)
        val billFrom = endOf(prevBill, zone)
        val manual = input.statements.filter { it.source == "Manual" && it.statementAtMillis > billTo }
            .maxByOrNull { it.statementAtMillis }

        val statement: CardStatementEntity
        val since: Long
        when {
            manual != null -> { statement = manual; since = manual.statementAtMillis }
            cycleStatement != null -> { statement = cycleStatement; since = billTo }
            else -> {
                // No bill seen for this cycle: it is what was charged in it, plus anything
                // left unpaid on the previous bill.
                val previous = real.firstOrNull { it.statementAtMillis >= billFrom - 6 * DAY && it.statementAtMillis < billTo - 6 * DAY }
                val carry = previous?.let { p ->
                    (p.totalDueMinor - input.payments.filter { it.at > (p.periodEndMillis ?: billFrom) && it.at <= billTo }
                        .sumOf { it.amountMinor }).coerceAtLeast(0)
                } ?: 0L
                val billed = charges.inWindow(billFrom, billTo) - input.credits.inWindow(billFrom, billTo)
                statement = CardStatementEntity(
                    id = "${input.card?.accountId}|estimated", cardAccountId = input.card?.accountId.orEmpty(),
                    totalDueMinor = (carry + billed).coerceAtLeast(0), minDueMinor = null,
                    dueDateMillis = endOf(lastBill.plusDays(gapDays), zone),
                    statementAtMillis = billTo, source = "Estimated"
                )
                since = billTo
            }
        }

        val payments = input.payments.filter { it.at > since }
        val afterCharges = charges.filter { it.at > since }.sumOf { it.amountMinor }
        val afterCredits = input.credits.filter { it.at > since }.sumOf { it.amountMinor }
        // Refunds beyond the new spends count like a payment towards the bill.
        val extraCredit = (afterCredits - afterCharges).coerceAtLeast(0)
        val paid = payments.sumOf { it.amountMinor } + extraCredit
        val total = statement.totalDueMinor
        val billDue = (total - paid).coerceAtLeast(0)
        val overpaid = (paid - total).coerceAtLeast(0)
        val unbilled = (afterCharges - afterCredits - overpaid).coerceAtLeast(0)
        val dueDate = statement.dueDateMillis
            ?: if (statement.source == "Manual") null else endOf(lastBill.plusDays(gapDays), zone)
        val minRemaining = statement.minDueMinor?.let { (it - paid).coerceAtLeast(0) }
        val status = when {
            billDue == 0L -> PAID
            dueDate != null && input.now > dueDate -> OVERDUE
            statement.minDueMinor != null && paid >= statement.minDueMinor -> MIN_PAID
            else -> UNPAID
        }
        return CardDue(
            billDueMinor = billDue,
            minDueRemainingMinor = minRemaining,
            dueDateMillis = dueDate,
            status = status,
            statement = statement,
            paidMinor = paid,
            unbilledMinor = unbilled,
            unbilledChargesMinor = afterCharges,
            sinceMillis = since,
            billFromMillis = if (statement.source == "Manual") null else billFrom,
            billToMillis = if (statement.source == "Manual") null else billTo,
            nextBillMillis = endOf(nextBill, zone),
            billingDay = billingDay,
            countedPaymentIds = payments.map { it.id }.toSet(),
            usedLimitMinor = billDue + unbilled,
            availableLimitMinor = input.card?.availableLimitMinor
        )
    }

    /** No bill and no billing day: only spends since the last payment (at most a month back) are owed. */
    private fun noBill(input: CardDueInput, charges: List<CardMove>, today: LocalDate): CardDue {
        input.statements.filter { it.source == "Manual" }.maxByOrNull { it.statementAtMillis }?.let { manual ->
            val since = manual.statementAtMillis
            val payments = input.payments.filter { it.at > since }
            val afterCharges = charges.filter { it.at > since }.sumOf { it.amountMinor }
            val afterCredits = input.credits.filter { it.at > since }.sumOf { it.amountMinor }
            val paid = payments.sumOf { it.amountMinor } + (afterCredits - afterCharges).coerceAtLeast(0)
            val billDue = (manual.totalDueMinor - paid).coerceAtLeast(0)
            val overpaid = (paid - manual.totalDueMinor).coerceAtLeast(0)
            val unbilled = (afterCharges - afterCredits - overpaid).coerceAtLeast(0)
            return CardDue(
                billDueMinor = billDue, minDueRemainingMinor = null, dueDateMillis = null,
                status = if (billDue == 0L) PAID else UNPAID,
                statement = manual, paidMinor = paid, unbilledMinor = unbilled, unbilledChargesMinor = afterCharges,
                sinceMillis = since, billFromMillis = null, billToMillis = null, nextBillMillis = null,
                billingDay = null, countedPaymentIds = payments.map { it.id }.toSet(),
                usedLimitMinor = billDue + unbilled, availableLimitMinor = input.card?.availableLimitMinor
            )
        }
        val monthAgo = input.now - 30 * DAY
        val since = maxOf(input.lastPaymentAt ?: monthAgo, monthAgo)
        val charged = charges.filter { it.at > since }.sumOf { it.amountMinor }
        val credited = input.credits.filter { it.at > since }.sumOf { it.amountMinor }
        val payments = input.payments.filter { it.at > since }
        val unbilled = (charged - credited - payments.sumOf { it.amountMinor }).coerceAtLeast(0)
        return CardDue(
            billDueMinor = 0, minDueRemainingMinor = null, dueDateMillis = null, status = NO_BILL_YET,
            statement = null, paidMinor = 0, unbilledMinor = unbilled, unbilledChargesMinor = charged,
            sinceMillis = since, billFromMillis = null, billToMillis = null, nextBillMillis = null,
            billingDay = null, countedPaymentIds = payments.map { it.id }.toSet(),
            usedLimitMinor = unbilled, availableLimitMinor = input.card?.availableLimitMinor
        )
    }

    /** Bill day in [month], clamped to its length (31st → 30th / 28th). */
    fun billDate(day: Int, month: YearMonth): LocalDate = month.atDay(minOf(day.coerceIn(1, 31), month.lengthOfMonth()))

    /** The latest bill date before today (a bill is generated at the end of its day). */
    fun lastBillDate(day: Int, today: LocalDate): LocalDate {
        val thisMonth = billDate(day, today.yearMonth)
        return if (today.isAfter(thisMonth)) thisMonth else billDate(day, today.yearMonth.minusMonths(1))
    }

    /** Last millisecond of [date]. */
    fun endOf(date: LocalDate, zone: TimeZone): Long = date.plusDays(1).startOfDayMillis(zone) - 1

    private fun dayOf(millis: Long, zone: TimeZone) = millis.toLocalDate(zone).day

    private fun List<CardMove>.inWindow(after: Long, upTo: Long) = filter { it.at > after && it.at <= upTo }.sumOf { it.amountMinor }
}
