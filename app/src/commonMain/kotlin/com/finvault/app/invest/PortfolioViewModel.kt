package com.finvault.app.invest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.platform.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PortfolioViewModel : ViewModel() {

    private val repository = PortfolioRepository()

    val holdings: StateFlow<List<HoldingEntity>> =
        repository.observeHoldings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val mfTracking: StateFlow<InvestmentTrackingRepository.MfOverview> =
        InvestmentTrackingRepository().observeMf()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InvestmentTrackingRepository.MfOverview())

    private val gmailConnectedFlow = MutableStateFlow(Platform.hooks.gmailConnected())
    val gmailConnected = gmailConnectedFlow.asStateFlow()

    init {
        // ETFs from an older demat CAS import were filed under mutual funds.
        viewModelScope.launch { runCatching { repository.moveEtfsToStocks() } }
    }

    private val busyFlow = MutableStateFlow(false)
    val busy = busyFlow.asStateFlow()

    fun importCas(pdf: ByteArray, password: String, onResult: (Result<CasImportResult>) -> Unit) = run {
        onResult(runCatching { repository.importCas(pdf, password) })
    }

    private val refreshingFlow = MutableStateFlow(false)
    val refreshing = refreshingFlow.asStateFlow()

    fun refreshPrices(onResult: (Result<Int>) -> Unit) = run {
        refreshingFlow.value = true
        try { onResult(runCatching { repository.refreshPrices() }) } finally { refreshingFlow.value = false }
    }

    fun addMetal(metal: String, grams: Double, purity: Double, label: String, onResult: (Result<Unit>) -> Unit) =
        run { onResult(runCatching { repository.addMetal(metal, grams, purity, label) }) }

    fun addCrypto(coinId: String, quantity: Double, label: String, onResult: (Result<Unit>) -> Unit) =
        run { onResult(runCatching { repository.addCrypto(coinId, quantity, label) }) }

    fun addUsStock(ticker: String, shares: Double, onResult: (Result<Unit>) -> Unit) =
        run { onResult(runCatching { repository.addUsStock(ticker, shares) }) }

    suspend fun searchFunds(query: String) = runCatching { repository.searchFunds(query) }

    suspend fun searchStocks(query: String) = runCatching { repository.searchStocks(query) }

    fun addManualHolding(assetType: String, match: InstrumentMatch, units: Double, onResult: (Result<Unit>) -> Unit) =
        run { onResult(runCatching { repository.addManualHolding(assetType, match, units) }) }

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
        Platform.hooks.gmailConnect()
        gmailConnectedFlow.value = true
    }

    fun syncGmailNow() = Platform.hooks.gmailSyncNow()

    fun disconnectGmail() {
        Platform.hooks.gmailDisconnect()
        gmailConnectedFlow.value = false
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            busyFlow.value = true
            try { block() } finally { busyFlow.value = false }
        }
    }
}
