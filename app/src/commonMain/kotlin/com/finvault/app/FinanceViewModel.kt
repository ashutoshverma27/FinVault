
package com.finvault.app

import com.finvault.app.reports.Report
import com.finvault.app.reports.ReportKind
import com.finvault.app.platform.plusDays
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.toLocalDate
import kotlinx.datetime.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.finvault.app.data.local.AccountBalance
import com.finvault.app.data.local.AccountEntity
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.FinancialTransactionEntity
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.platform.Platform
import com.finvault.app.platform.keyValueStore
import kotlinx.coroutines.flow.SharingStarted
import com.finvault.app.data.local.WealthChange
import com.finvault.app.data.local.withCardDues
import com.finvault.app.data.local.wealthSnapshot
import com.finvault.app.finance.EpfMath
import com.finvault.app.platform.today
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FinanceViewModel : ViewModel() {

    private val database = FinVaultDatabase.getInstance()
    private val repository = FinVaultRepository(database)

    internal val reports = database.reportDao().observe().map { rows ->
        withContext(Dispatchers.Default) { rows.map { it.read() } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    internal suspend fun saveReport(report: Report) = withContext(Dispatchers.Default) {
        val stored = report.stored()
        require(stored.data.encodeToByteArray().size < 1_500_000) { "Split this report into smaller periods." }
        database.reportDao().save(stored) != -1L
    }

    internal suspend fun deleteReport(id: String) = database.reportDao().delete(id)

    internal suspend fun reportBalance(report: Report): Long? {
        val dao = database.reconciliationDao()
        val end = LocalDate.parse(report.day)
        if (report.kind == ReportKind.BANK) return dao.bankBalanceAt(report.subject, end.plusDays(1).startMillis())
        return dao.statementsFor(report.subject).singleOrNull { bill ->
            !bill.isReminder && (bill.periodEndMillis?.toLocalDate() == end ||
                (bill.datePrinted && bill.statementAtMillis.toLocalDate() == end))
        }?.totalDueMinor
    }

    internal suspend fun reportReferences(items: List<TransactionListItem>): Map<String, String> = buildMap {
        for (item in items) {
            if (item.note.startsWith("Statement reference ")) {
                put(item.id, item.note.removePrefix("Statement reference "))
                continue
            }
            val sms = item.sourceObservationId ?: continue
            repository.statementReference(sms)?.let { put(item.id, it) }
        }
    }

    val balances: StateFlow<List<AccountBalance>> =
        repository.observeBalances().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )

    val transactions: StateFlow<List<FinancialTransactionEntity>> =
        repository.observeTransactions().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )

    /** Bank-reported balance / card statement vs app balance, per account. Recomputed when balances change. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val healthTick = kotlinx.coroutines.flow.MutableStateFlow(0)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val reconciled = combine(repository.observeBalances(), healthTick) { balances, _ -> balances }
        .mapLatest { balances ->
            runCatching { repository.refreshAccountOwnership() }
            balances to runCatching { repository.accountHealth() }.getOrNull()
        }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    val accountHealth = reconciled.map { it.second.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    // Wait for real Room emissions from all sources before recording a day's latest observation.
    val wealthChange = combine(reconciled, database.holdingDao().observeAll(), database.epfDao().observeAll()) {
            (balances, health), holdings, epf ->
        if (health == null || holdings.any { it.units > 0 && it.price <= 0 }) return@combine null
        val snapshot = wealthSnapshot(
            today().toString(), balances.withCardDues(health),
            holdings.sumOf { it.valueMinor }, epf.sumOf { EpfMath.confirmedMinor(it) }
        )
        snapshot.takeUnless { it.cash == 0L && it.investments == 0L && it.epf == 0L && it.cards == 0L && it.loans == 0L }
    }.distinctUntilChanged().map { snapshot ->
        if (snapshot == null) return@map null
        val dao = database.wealthSnapshotDao()
        dao.save(snapshot)
        dao.previous(snapshot.day)?.let { WealthChange(it, snapshot) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setChargeDue(cardId: String, transactionId: String, due: Boolean, allFromMerchant: Boolean) {
        viewModelScope.launch {
            runCatching { repository.setChargeDue(cardId, transactionId, due, allFromMerchant) }
            healthTick.value++
        }
    }

    fun setCardDue(cardId: String, dueMinor: Long, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.setCardDue(cardId, dueMinor) })
            healthTick.value++
        }
    }

    fun setBillingDay(cardId: String, day: Int?) {
        viewModelScope.launch {
            runCatching { repository.setBillingDay(cardId, day) }
            healthTick.value++
        }
    }

    fun matchReported(accountId: String, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { repository.matchReported(accountId) }) }
    }

    val accounts: StateFlow<List<AccountEntity>> =
        repository.observeAccounts().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )

    val transactionItems: StateFlow<List<TransactionListItem>> =
        repository.observeTransactionItems().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )

    val autoPostedSms: StateFlow<List<SmsObservationEntity>> =
        repository.observeAutoPostedSms().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )

    val autoPostedSmsCount: StateFlow<Int> =
        repository.observeAutoPostedSmsCount().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            0
        )

    val pendingSmsCount: StateFlow<Int> =
        repository.observePendingSmsCount().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            0
        )

    val pendingSms: StateFlow<List<SmsObservationEntity>> =
        repository.observePendingSms().stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )

    init {
        viewModelScope.launch {
            repository.seedDefaults()
            val prefs = keyValueStore("finvault_ledger")
            if (prefs.getInt(KEY_SMS_MAPPING_VERSION, 1) < SMS_MAPPING_VERSION) {
                // Re-post auto-added SMS with the current rules: per-bank accounts,
                // self-transfer pairing (incl. UPI / IMPS reference matching),
                // duplicate alerts and refunds. Then move "General" SMS expenses
                // that now have a recognisable merchant.
                repository.remapAutoPostedSms()
                repository.recategorizeGeneralSmsExpenses()
                repository.removeEmailDuplicates()
                repository.mergeDuplicateAccounts()
                repository.removeRejectedPostedSms()
                repository.removeEmptyAccounts()
                prefs.putInt(KEY_SMS_MAPPING_VERSION, SMS_MAPPING_VERSION)
            } else {
                // Anything detected while the app was closed goes into the ledger now.
                repository.autoPostPendingSms()
            }
        }
    }

    fun addTransaction(
        command: TransactionCommand,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(
                runCatching {
                    repository.record(command)
                }
            )
        }
    }

    fun importExistingSms(
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            val result = runCatching {
                Platform.hooks.enqueueFullSmsImport()
            }

            onResult(result)
        }
    }

    fun approveSms(
        smsId: String,
        command: TransactionCommand,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(
                runCatching {
                    repository.recordFromSms(command, smsId)
                }
            )
        }
    }

    fun deleteTransaction(
        transactionId: String,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.deleteTransactionByUser(transactionId) })
        }
    }

    /** Result is the number of transactions that moved. */
    fun changeCategory(
        transactionId: String,
        categoryId: String,
        applyToMerchant: Boolean,
        onResult: (Result<Int>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.changeCategory(transactionId, categoryId, applyToMerchant) })
        }
    }

    fun convertToOwnTransfer(
        transactionId: String,
        otherAccountId: String,
        remember: Boolean,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.convertToOwnTransfer(transactionId, otherAccountId, remember) })
        }
    }

    /** User's answer for a possible account: mine (counts), or not mine (merged into the bank's account). */
    fun setAccountMine(accountId: String, mine: Boolean) {
        viewModelScope.launch {
            runCatching { repository.setAccountMine(accountId, mine) }
            healthTick.value++
        }
    }

    fun mergeAccounts(fromId: String, intoId: String, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { repository.mergeAccounts(fromId, intoId) }) }
    }

    fun addManualAccount(isCard: Boolean, bank: String, last4: String, amountMinor: Long, billingDay: Int?, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.addManualAccount(isCard, bank, last4, amountMinor, billingDay) })
            healthTick.value++
        }
    }

    fun deleteAccount(accountId: String, onResult: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.deleteUserAccount(accountId) })
            healthTick.value++
        }
    }

    private val loanEpf = com.finvault.app.data.repository.LoanEpfRepository(FinVaultDatabase.getInstance(), repository)

    val loans: StateFlow<List<com.finvault.app.data.local.LoanEntity>> =
        loanEpf.observeLoans().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val epfAccounts: StateFlow<List<com.finvault.app.data.local.EpfAccountEntity>> =
        loanEpf.observeEpf().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun addLoan(
        kind: String, lender: String, outstandingMinor: Long, rateBp: Int, emiMinor: Long, emiDay: Int, payFrom: String,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { loanEpf.addLoan(kind, lender, outstandingMinor, rateBp, emiMinor, emiDay, payFrom); Unit })
        }
    }

    fun updateLoan(loan: com.finvault.app.data.local.LoanEntity, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { loanEpf.updateLoan(loan) }) }
    }

    fun setLoanOutstanding(loanId: String, outstandingMinor: Long, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { loanEpf.setOutstanding(loanId, outstandingMinor) }) }
    }

    fun deleteLoan(loanId: String, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { loanEpf.deleteLoan(loanId); Unit }) }
    }

    /** Adds any EMIs whose date has passed (run when the app opens). */
    fun postDueEmis() {
        viewModelScope.launch { runCatching { loanEpf.postDueEmis() } }
    }

    fun saveEpf(account: com.finvault.app.data.local.EpfAccountEntity, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { loanEpf.saveEpf(account) }) }
    }

    fun deleteEpf(id: String) {
        viewModelScope.launch { runCatching { loanEpf.deleteEpf(id) } }
    }

    fun importEpfPassbook(pdf: ByteArray, password: String, onResult: (Result<com.finvault.app.data.local.EpfAccountEntity>) -> Unit) {
        viewModelScope.launch { onResult(runCatching { loanEpf.importPassbook(pdf, password) }) }
    }

    fun setAccountBalance(accountId: String, balanceMinor: Long, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.setAccountBalance(accountId, balanceMinor) })
        }
    }

    fun confirmSms(smsId: String) {
        viewModelScope.launch { runCatching { repository.confirmSms(smsId) } }
    }

    fun confirmAllAutoPosted() {
        viewModelScope.launch { runCatching { repository.confirmAllAutoPosted() } }
    }

    fun removeSmsTransaction(smsId: String, onResult: (Result<Unit>) -> Unit) {
        viewModelScope.launch {
            onResult(runCatching { repository.removeSmsTransaction(smsId) })
        }
    }

    /** Undo for [removeSmsTransaction]: put the SMS back into the ledger. */
    fun restoreRemovedSms(smsId: String) {
        viewModelScope.launch {
            runCatching {
                repository.restoreSms(smsId)
                repository.autoPostSmsById(smsId)
            }
        }
    }

    fun replaceSmsTransaction(
        smsId: String,
        command: TransactionCommand,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(runCatching { repository.replaceSmsTransaction(smsId, command) })
        }
    }

    fun restoreSms(smsId: String) {
        viewModelScope.launch {
            runCatching { repository.restoreSms(smsId) }
        }
    }

    fun ignoreSms(
        smsId: String,
        onResult: (Result<Unit>) -> Unit
    ) {
        viewModelScope.launch {
            onResult(
                runCatching {
                    repository.markSmsIgnored(smsId)
                }
            )
        }
    }

    private companion object {
        const val KEY_SMS_MAPPING_VERSION = "sms_mapping_version"
        const val SMS_MAPPING_VERSION = 23
    }
}
