package com.finvault.app.invest

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.email.GmailSync
import com.finvault.app.email.GmailSyncWorker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PortfolioViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = PortfolioRepository(application)

    val holdings: StateFlow<List<HoldingEntity>> =
        repository.observeHoldings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val gmailConnectedFlow = MutableStateFlow(GmailSync.isConnected(application))
    val gmailConnected = gmailConnectedFlow.asStateFlow()

    init {
        // ETFs from an older demat CAS import were filed under mutual funds.
        viewModelScope.launch { runCatching { repository.moveEtfsToStocks() } }
    }

    private val busyFlow = MutableStateFlow(false)
    val busy = busyFlow.asStateFlow()

    fun importCas(uri: Uri, password: String, onResult: (Result<CasImportResult>) -> Unit) = run {
        onResult(runCatching { repository.importCas(uri, password) })
    }

    fun refreshPrices(onResult: (Result<Int>) -> Unit) = run { onResult(runCatching { repository.refreshPrices() }) }

    fun addMetal(metal: String, grams: Double, purity: Double, label: String, onResult: (Result<Unit>) -> Unit) =
        run { onResult(runCatching { repository.addMetal(metal, grams, purity, label) }) }

    fun addCrypto(coinId: String, quantity: Double, label: String, onResult: (Result<Unit>) -> Unit) =
        run { onResult(runCatching { repository.addCrypto(coinId, quantity, label) }) }

    fun addUsStock(ticker: String, shares: Double, onResult: (Result<Unit>) -> Unit) =
        run { onResult(runCatching { repository.addUsStock(ticker, shares) }) }

    fun refreshUsQuietly() { viewModelScope.launch { runCatching { repository.refreshUsStocks() } } }

    fun refreshCryptoQuietly() { viewModelScope.launch { runCatching { repository.refreshCrypto() } } }

    fun deleteHolding(id: String) { viewModelScope.launch { repository.deleteHolding(id) } }

    /** Silent live refresh while the Gold & Silver tab is visible. */
    fun refreshMetalsQuietly() { viewModelScope.launch { runCatching { repository.refreshMetals() } } }

    /** Called when the Wealth tab opens: refresh if prices are older than 12 hours. */
    fun refreshIfStale(onResult: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            if (holdings.value.isNotEmpty() && repository.pricesDue()) refreshPrices(onResult)
        }
    }

    fun onGmailAuthorized() {
        val app = getApplication<Application>()
        GmailSync.markConnected(app)
        gmailConnectedFlow.value = true
        GmailSyncWorker.schedule(app)
        GmailSyncWorker.syncNow(app)
    }

    fun syncGmailNow() = GmailSyncWorker.syncNow(getApplication())

    fun disconnectGmail() {
        val app = getApplication<Application>()
        GmailSyncWorker.cancel(app)
        GmailSync.disconnect(app)
        gmailConnectedFlow.value = false
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            busyFlow.value = true
            try { block() } finally { busyFlow.value = false }
        }
    }
}
