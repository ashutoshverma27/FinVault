package com.finvault.app.ui

import com.finvault.app.data.local.AccountBalance
import com.finvault.app.data.local.AccountHealth
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.data.local.WealthChange
import com.finvault.app.data.local.wealthSnapshot
import com.finvault.app.data.local.withCardDues
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.finance.LoanMath
import com.finvault.app.platform.addMonths
import com.finvault.app.platform.atDay
import com.finvault.app.platform.startMillis
import kotlinx.datetime.YearMonth
import org.junit.Assert.*
import org.junit.Test

class MoneyInsightsTest {
    private val month = YearMonth(2026, 12)
    private val now = month.atDay(15).startMillis()
    private val start = month.addMonths(-3).startMillis()
    private val bank = AccountBalance("bank", "Bank", "ASSET", 100_000)
    private val card = AccountBalance("card", "Card", "LIABILITY", 80_000)
    private val inputs = InsightSources(emptyList(), listOf(bank, card),
        mapOf("card" to AccountHealth("card", dueNowMinor = 10_000, billDueMinor = 5_000)),
        emptyList(), emptyList(), 0)

    private fun row(offset: Int, day: Int, title: String, amount: Long, type: String = "EXPENSE", to: String? = null) =
        TransactionListItem("$offset-$day-$title", title, amount, type, month.addMonths(offset).atDay(day).startMillis(),
            "", null, if (type == "INCOME") FinVaultRepository.SALARY_INCOME else "bills", to,
            categoryName = "Bills", fromName = null, toName = null)

    private val history = (-3..-1).flatMap { offset -> listOf(
        row(offset, 2, "Netflix", 10_000), row(offset, 4, "Hotstar", 10_000),
        row(offset, 6, "Refund", 5_000, "REFUND"), row(offset, 20, "Food", 10_000),
        row(offset, 3, "Principal", 5_000, "TRANSFER", "loan_home"),
        row(offset, 8, "Payment", 20_000, "TRANSFER", "card"),
        row(offset, 7, "Investment", 80_000, "TRANSFER", FinVaultRepository.INVESTMENTS)
    ) }

    @Test fun runwayIncludesPrincipalAndRefundsAndReservesOnlyActualCardDebt() {
        val other = listOf(bank.copy(accountId = FinVaultRepository.OTHER_OWN),
            bank.copy(accountId = FinVaultRepository.INVESTMENTS), bank.copy(ownership = "POSSIBLE"))
        val results = inputs.copy(transactions = history, balances = inputs.balances + other).insights(month, start, now)
        val runway = results.single { it.topic == "Cash runway" }
        assertTrue(runway.headline.contains("3.0 months"))
        assertEquals(15, runway.evidence.size)
        assertTrue(results.single { it.topic == "Card bills" }.headline.contains("₹950"))
        assertTrue(results.single { it.topic == "Recurring payments" }.headline.contains("streaming"))
    }

    @Test fun skipPartialOrMissingMonthsAndUnreconciledCash() {
        val sources = inputs.copy(transactions = history)
        assertFalse(sources.insights(month, start + 1, now).any { it.topic == "Cash runway" || it.topic == "Recurring payments" })
        assertFalse(inputs.copy(transactions = history.filterNot { it.id.startsWith("-2-") })
            .insights(month, start, now).any { it.topic == "Cash runway" })
        val mismatch = sources.copy(health = mapOf("bank" to AccountHealth("bank", differenceMinor = 100)))
            .insights(month, start, now)
        assertEquals("Balance check", mismatch.first().topic)
        assertFalse(mismatch.any { it.topic == "Cash runway" })
    }

    @Test fun compareTheSameDaysAndProjectOnlyFutureDays() {
        val rows = history + listOf(row(-1, 1, "Salary", 100_000, "INCOME"), row(0, 1, "Salary", 120_000, "INCOME"),
            row(0, 10, "Electricity", 50_000), row(0, 16, "Future", 100_000))
        val results = inputs.copy(transactions = rows).insights(month, start, now)
        assertTrue(results.single { it.topic == "Savings" }.headline.contains("₹150 less"))
        assertTrue(results.single { it.topic == "Month-end estimate" }.headline.contains("₹600"))
        assertTrue(results.single { it.topic == "Unusual spending" }.headline.contains("₹250"))
        assertFalse(results.flatMap { it.evidence }.any { it.occurredAt > now })
        assertEquals(15_000L, previousMonthToDate(rows, month.atDay(15)))
        assertEquals(0L, previousMonthToDate(rows, month.atDay(31)))
    }

    @Test fun genericPaymentsAndRefundedMerchantsDoNotCreateSubscriptions() {
        val generic = (-3..-1).flatMap { offset -> listOf(
            row(offset, 1, "UPI payment", 20_000),
            row(offset, 3, "Netflix", 10_000),
            row(offset, 4, "Refund · Netflix", 10_000, "REFUND")
        ) }
        assertFalse(inputs.copy(transactions = generic).insights(month, start, now).any { it.topic == "Recurring payments" })
    }

    @Test fun historicalMonthsNeverShowCurrentBalancesOrLaterPayments() {
        val results = inputs.copy(transactions = history).insights(month.addMonths(-2), start, now)
        assertFalse(results.any { it.topic == "Card bills" || it.topic == "Cash position" })
        assertTrue(results.isNotEmpty())
        assertTrue(results.flatMap { it.evidence }.all { it.occurredAt < month.addMonths(-1).startMillis() })
    }

    @Test fun feesAreNetAndInterestIsIncomeOnly() {
        val rows = listOf(row(0, 1, "Annual fee", 5000), row(0, 2, "Annual fee", 2000, "REFUND"),
            row(0, 3, "Loan interest", 10000), row(0, 4, "Bank interest", 500, "INCOME"))
        val result = inputs.copy(transactions = rows).insights(month, start, now).single { it.topic == "Fees and interest" }
        assertTrue(result.headline.contains("₹30"))
        assertTrue(result.details.contains("₹5 in income"))
        assertEquals(3, result.evidence.size)
    }

    @Test fun interestIncludesShortFinalInstalmentAndRejectsNonAmortizingLoans() {
        assertEquals(140L, LoanMath.payoffInterest(10_000, 1200, 6100))
        assertNull(LoanMath.payoffInterest(10_000, 1200, 100))
    }

    @Test fun netWorthUsesMarketValueOnceAndSubtractsLoansAndCurrentDues() {
        val balances = inputs.balances.withCardDues(inputs.health) + listOf(
            bank.copy(accountId = FinVaultRepository.INVESTMENTS),
            card.copy(accountId = "loan_home", balanceMinor = 50_000)
        )
        val latest = wealthSnapshot("2026-12-15", balances, 80_000, 20_000)
        assertEquals(140_000L, latest.netWorth)
        val previous = latest.copy(day = "2026-12-14", investments = 70_000, cash = 120_000)
        val change = inputs.copy(wealthChange = WealthChange(previous, latest)).insights(month, start, now)
        assertTrue(change.any { it.headline == "Investments rose ₹100, yet net worth fell ₹100" })
    }
}
