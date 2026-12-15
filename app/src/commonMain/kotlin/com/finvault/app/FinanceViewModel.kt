
package com.finvault.app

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
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class FinanceViewModel : ViewModel() {

    private val repository =
        FinVaultRepository(FinVaultDatabase.getInstance())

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

    val accountHealth: StateFlow<Map<String, com.finvault.app.data.local.AccountHealth>> =
        kotlinx.coroutines.flow.combine(repository.observeBalances(), healthTick) { _, _ -> }
            .mapLatest {
                // Only writes accounts whose status really changed, so this settles after one pass.
                runCatching { repository.refreshAccountOwnership() }
                runCatching { repository.accountHealth() }.getOrDefault(emptyMap())
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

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
                if (prefs.getInt(KEY_SMS_REMAP_RESET, 1) < SMS_MAPPING_VERSION) {
                    repository.resetAutoPostedSms()
                    prefs.putInt(KEY_SMS_REMAP_RESET, SMS_MAPPING_VERSION)
                }
                repository.autoPostPendingSms()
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
            // Shadow pass: records what each alert proves and what really happened; never changes amounts or postings.
            runCatching { com.finvault.app.data.repository.RealityRepository(FinVaultDatabase.getInstance()).refresh()?.let { println(it.render()) } }
        }
    }

    private val _ownerName = kotlinx.coroutines.flow.MutableStateFlow(FinVaultRepository.ownerName())

    /** The account holder's full name, used to recognise transfers between own accounts. Blank until set. */
    val ownerName: StateFlow<String> = _ownerName

    fun setOwnerName(name: String, onResult: (Result<Unit>) -> Unit = {}) {
        viewModelScope.launch {
            val result = runCatching { repository.setOwnerName(name) }
            _ownerName.value = FinVaultRepository.ownerName()
            onResult(result)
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
        const val KEY_SMS_REMAP_RESET = "sms_remap_reset_version"
        const val SMS_MAPPING_VERSION = 16
    }
}
