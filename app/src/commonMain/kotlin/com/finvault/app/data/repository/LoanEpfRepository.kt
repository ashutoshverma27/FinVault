package com.finvault.app.data.repository

import com.finvault.app.data.local.AccountEntity
import com.finvault.app.data.local.EpfAccountEntity
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.LoanEntity
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.finance.EpfPassbookParser
import com.finvault.app.finance.LoanMath
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.today
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.number

/** Loans (with automatic EMI posting) and EPF accounts. */
class LoanEpfRepository(
    private val database: FinVaultDatabase,
    private val ledger: FinVaultRepository = FinVaultRepository(database)
) {
    fun observeLoans(): Flow<List<LoanEntity>> = database.loanDao().observeAll()
    fun observeEpf(): Flow<List<EpfAccountEntity>> = database.epfDao().observeAll()

    suspend fun addLoan(
        kind: String, lender: String, outstandingMinor: Long, rateBp: Int, emiMinor: Long, emiDay: Int, payFromAccountId: String
    ): String = withContext(Dispatchers.IO) {
        require(lender.isNotBlank()) { "Enter the lender's name." }
        require(outstandingMinor > 0) { "Enter the amount left to pay." }
        require(emiMinor > 0) { "Enter the EMI." }
        require(emiDay in 1..31) { "Enter the EMI date (1–31)." }
        require(rateBp in 0..5_000) { "Enter the interest rate, like 8.5." }
        val id = "loan_" + com.finvault.app.platform.randomId()
        val name = "${kindLabel(kind)} · ${lender.trim()}"
        database.accountDao().insertAccounts(listOf(AccountEntity(id, name, "LIABILITY", ownership = AccountEntity.MINE)))
        ledger.setAccountBalance(id, outstandingMinor)
        val now = today()
        // The amount entered is what's left today, so this month's EMI is already in it once its date has passed.
        val current = YearMonth(now.year, now.month)
        val last = if (now.day >= emiDay) current else current.minusMonth()
        database.loanDao().upsert(
            LoanEntity(id, kind, lender.trim(), rateBp, emiMinor, emiDay, payFromAccountId, last.toString())
        )
        id
    }

    suspend fun updateLoan(loan: LoanEntity) = withContext(Dispatchers.IO) { database.loanDao().upsert(loan) }

    suspend fun setOutstanding(loanId: String, outstandingMinor: Long) = ledger.setAccountBalance(loanId, outstandingMinor)

    suspend fun deleteLoan(loanId: String): Int = withContext(Dispatchers.IO) {
        database.loanDao().delete(loanId)
        ledger.deleteUserAccount(loanId)
    }

    /**
     * Adds every EMI whose date has passed since the last one posted: the interest as a spend
     * (Housing for a home loan) and the principal as a transfer that reduces the loan.
     */
    suspend fun postDueEmis(): Int = withContext(Dispatchers.IO) {
        val now = today()
        var posted = 0
        database.loanDao().getAll().forEach { loan ->
            var month = loan.lastPostedMonth?.let(YearMonth::parse)?.plusMonth() ?: YearMonth(now.year, now.month)
            var last = loan.lastPostedMonth
            while (true) {
                val day = minOf(loan.emiDay, month.numberOfDays)
                val date = LocalDate(month.year, month.month.number, day)
                if (date > now) break
                val outstanding = database.accountDao().getBalance(loan.accountId)
                if (outstanding <= 0) break
                val split = LoanMath.split(outstanding, loan.rateBp, loan.emiMinor)
                val at = date.startMillis() + 10 * 60 * 60 * 1000L
                val name = "${kindLabel(loan.kind)} · ${loan.lender}"
                if (split.interestMinor > 0) ledger.record(
                    TransactionCommand(
                        title = "$name interest", amountMinor = split.interestMinor, type = TransactionCommand.Type.EXPENSE,
                        fromAccountId = loan.payFromAccountId, categoryAccountId = categoryFor(loan.kind),
                        note = "EMI ${month}", occurredAt = at
                    )
                )
                if (split.principalMinor > 0) ledger.record(
                    TransactionCommand(
                        title = "$name EMI (principal)", amountMinor = split.principalMinor, type = TransactionCommand.Type.TRANSFER,
                        fromAccountId = loan.payFromAccountId, toAccountId = loan.accountId,
                        note = "EMI ${month}", occurredAt = at
                    )
                )
                last = month.toString()
                posted++
                month = month.plusMonth()
            }
            if (last != loan.lastPostedMonth) database.loanDao().upsert(loan.copy(lastPostedMonth = last))
        }
        posted
    }

    suspend fun saveEpf(account: EpfAccountEntity) = withContext(Dispatchers.IO) {
        require(account.employeeMinor >= 0 && account.employerMinor >= 0 && account.pensionMinor >= 0) { "Balances can't be negative." }
        com.finvault.app.invest.InvestmentTrackingRepository(database).manualEpf(account)
    }

    suspend fun deleteEpf(id: String) = withContext(Dispatchers.IO) {
        database.epfDao().delete(id)
        com.finvault.app.invest.InvestmentTrackingRepository(database).deleteEpf(id)
    }

    /** Reads an EPFO passbook PDF and saves (or updates) that member account. */
    suspend fun importPassbook(pdf: ByteArray, password: String = ""): EpfAccountEntity = withContext(Dispatchers.Default) {
        val text = com.finvault.app.platform.pdfText(pdf, password)
        val book = EpfPassbookParser.parse(text)
        val id = book.memberId ?: ("epf_" + com.finvault.app.platform.randomId())
        val account = EpfAccountEntity(
            id = id,
            label = book.establishment ?: book.memberId?.let { "EPF ••${it.takeLast(4)}" } ?: "EPF",
            employeeMinor = book.employeeMinor,
            employerMinor = book.employerMinor,
            pensionMinor = book.pensionMinor,
            asOfMillis = (book.asOf ?: today()).startMillis(),
            monthlyEmployeeMinor = book.monthlyEmployeeMinor,
            monthlyEmployerMinor = book.monthlyEmployerMinor,
            monthlyPensionMinor = book.monthlyPensionMinor,
            source = "PASSBOOK"
        )
        val tracking = com.finvault.app.invest.InvestmentTrackingRepository(database)
        tracking.importPassbook(book, account)
        withContext(Dispatchers.IO) { database.epfDao().get(id) } ?: account
    }

    companion object {
        val KINDS = listOf("HOME", "CAR", "PERSONAL", "EDUCATION", "OTHER")

        fun kindLabel(kind: String) = when (kind) {
            "HOME" -> "Home loan"
            "CAR" -> "Car loan"
            "PERSONAL" -> "Personal loan"
            "EDUCATION" -> "Education loan"
            else -> "Loan"
        }

        private fun categoryFor(kind: String) = when (kind) {
            "HOME" -> FinVaultRepository.HOUSING_EXPENSE
            "CAR" -> FinVaultRepository.TRANSPORT_EXPENSE
            else -> FinVaultRepository.GENERAL_EXPENSE
        }
    }
}

private fun YearMonth.plusMonth(): YearMonth = if (month.number == 12) YearMonth(year + 1, 1) else YearMonth(year, month.number + 1)
private fun YearMonth.minusMonth(): YearMonth = if (month.number == 1) YearMonth(year - 1, 12) else YearMonth(year, month.number - 1)
