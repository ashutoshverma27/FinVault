package com.finvault.app.invest

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.HoldingEntity
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

data class CasImportResult(
    val mutualFunds: Int,
    val stocks: Int,
    /** Stock ISINs seen in the PDF whose quantity couldn't be read. */
    val unreadableStocks: Int = 0
)

class PortfolioRepository(private val context: Context) {

    private val database = FinVaultDatabase.getInstance(context)
    private val dao = database.holdingDao()

    fun observeHoldings(): Flow<List<HoldingEntity>> = dao.observeAll()

    /**
     * Imports a CAS PDF. CAS files are password protected (usually your PAN,
     * or PAN + date of birth for some depositories). A CAS is a full snapshot,
     * so it replaces the holdings of the asset types it contains.
     */
    suspend fun importCas(uri: Uri, password: String): CasImportResult = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context)
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            PDDocument.load(input, password).use { document -> PDFTextStripper().getText(document) }
        } ?: error("Could not open the file.")

        val parsed = CasParser.parse(text)
        require(parsed.isNotEmpty()) {
            "No holdings found. Make sure this is a detailed CAS from MF Central / CAMS / KFintech or a CDSL / NSDL CAS."
        }
        val source = when {
            text.contains("CDSL", true) -> "CDSL CAS"
            text.contains("NSDL", true) -> "NSDL CAS"
            text.contains("KFIN", true) || text.contains("KARVY", true) -> "KFintech CAS"
            text.contains("MF Central", true) || text.contains("MFCentral", true) -> "MF Central CAS"
            else -> "CAMS CAS"
        }
        val holdings = parsed.map {
            HoldingEntity(
                id = "${it.assetType}_${it.isin}",
                isin = it.isin,
                name = it.name,
                assetType = it.assetType,
                units = it.units,
                price = it.price,
                priceDate = it.priceDate,
                source = source
            )
        }
        database.withTransaction {
            holdings.map { it.assetType }.distinct().forEach { dao.deleteType(it) }
            dao.upsertAll(holdings)
        }
        // Bring prices up to today straight away; ignore network failures here.
        runCatching { refreshPrices() }
        val stocks = holdings.count { it.assetType == "STOCK" }
        CasImportResult(
            mutualFunds = holdings.count { it.assetType == "MF" },
            stocks = stocks,
            unreadableStocks = (CasParser.stockIsinCount(text) - stocks).coerceAtLeast(0)
        )
    }

    /**
     * Adds gold or silver held as [grams] of [purity] (0.999 / 0.916 / 0.75).
     * Stored as fine-metal grams so it is valued at the 999 price.
     */
    suspend fun addMetal(metal: String, grams: Double, purity: Double, label: String) = withContext(Dispatchers.IO) {
        require(metal == "GOLD" || metal == "SILVER")
        require(grams > 0) { "Enter the weight in grams." }
        val karat = when (purity) { 0.916 -> " 22K"; 0.75 -> " 18K"; else -> if (metal == "GOLD") " 24K" else " 999" }
        val name = (label.trim().ifBlank { if (metal == "GOLD") "Gold" else "Silver" } + karat) +
                " · " + "%.3f g".format(java.util.Locale.US, grams)
        val quote = runCatching { MetalPrices.fetch()[metal] }.getOrNull()
        dao.upsertAll(listOf(HoldingEntity(
            id = "${metal}_${java.util.UUID.randomUUID()}",
            isin = if (metal == "GOLD") "XAU" else "XAG",
            name = name,
            assetType = metal,
            units = grams * purity,
            price = quote?.price ?: 0.0,
            priceDate = quote?.date ?: "",
            source = "Manual"
        )))
    }

    /** Adds a crypto holding: [coinId] is a CoinGecko id, [quantity] in coins. */
    suspend fun addCrypto(coinId: String, quantity: Double, label: String) = withContext(Dispatchers.IO) {
        require(quantity > 0) { "Enter the quantity." }
        val symbol = CryptoPrices.symbol(coinId)
        val quote = runCatching { CryptoPrices.fetch(listOf(coinId))[coinId] }.getOrNull()
        dao.upsertAll(listOf(HoldingEntity(
            id = "CRYPTO_${java.util.UUID.randomUUID()}",
            isin = coinId,
            name = label.trim().ifBlank { symbol } + " · " + "%,.8f".format(java.util.Locale.US, quantity).trimEnd('0').trimEnd('.') + " $symbol",
            assetType = "CRYPTO",
            units = quantity,
            price = quote?.price ?: 0.0,
            priceDate = quote?.date ?: "",
            source = "Manual"
        )))
    }

    /** Adds a US stock / ETF by ticker (e.g. AAPL, VOO) and number of shares. */
    suspend fun addUsStock(ticker: String, shares: Double) = withContext(Dispatchers.IO) {
        val symbol = ticker.trim().uppercase(java.util.Locale.ROOT)
        require(symbol.matches(Regex("[A-Z][A-Z0-9.\\-]{0,9}"))) { "Enter a ticker like AAPL or VOO." }
        require(shares > 0) { "Enter the number of shares." }
        val quote = UsStockPrices.fetch(listOf(symbol))[symbol] ?: error("Couldn't find $symbol. Check the ticker.")
        dao.upsertAll(listOf(HoldingEntity(
            id = "US_${symbol}_${java.util.UUID.randomUUID()}",
            isin = symbol,
            name = usStockName(symbol, quote.name, shares),
            assetType = "US_STOCK",
            units = shares,
            price = quote.inr,
            priceDate = "$${"%,.2f".format(java.util.Locale.US, quote.usd)} · ${quote.date}",
            source = "Manual"
        )))
    }

    private fun usStockName(symbol: String, name: String?, shares: Double) =
        "$symbol" + (name?.let { " · $it" } ?: "") + " · " +
                "%,.4f".format(java.util.Locale.US, shares).trimEnd('0').trimEnd('.') + " sh"

    suspend fun refreshUsStocks(): Int = withContext(Dispatchers.IO) {
        val us = dao.getAll().filter { it.assetType == "US_STOCK" }
        if (us.isEmpty()) return@withContext 0
        val prices = UsStockPrices.fetch(us.map { it.isin })
        us.count { h ->
            prices[h.isin]?.let { q ->
                dao.updatePrice(h.id, q.inr, "$${"%,.2f".format(java.util.Locale.US, q.usd)} · ${q.date}", h.name); true
            } ?: false
        }
    }

    /** Live crypto refresh (one request). Keeps the last price if it fails. */
    suspend fun refreshCrypto(): Int = withContext(Dispatchers.IO) {
        val coins = dao.getAll().filter { it.assetType == "CRYPTO" }
        if (coins.isEmpty()) return@withContext 0
        val prices = CryptoPrices.fetch(coins.map { it.isin })
        coins.count { h -> prices[h.isin]?.let { dao.updatePrice(h.id, it.price, it.date, h.name); true } ?: false }
    }

    suspend fun deleteHolding(id: String) = withContext(Dispatchers.IO) { dao.deleteById(id) }

    /** Live gold / silver refresh (two small requests). Keeps the last price if it fails. */
    suspend fun refreshMetals(): Int = withContext(Dispatchers.IO) {
        val metals = dao.getAll().filter { it.assetType == "GOLD" || it.assetType == "SILVER" }
        if (metals.isEmpty()) return@withContext 0
        val prices = MetalPrices.fetch()
        metals.forEach { h -> prices[h.assetType]?.let { dao.updatePrice(h.id, it.price, it.date, h.name) } }
        metals.size
    }

    /**
     * Updates every holding to the latest AMFI NAV / NSE end-of-day close and
     * the official scheme / company name. Returns how many holdings were priced.
     * Throws if a needed price source couldn't be reached.
     */
    /** ETFs imported as mutual funds from a demat CAS before they were told apart: move them to Stocks. */
    suspend fun moveEtfsToStocks(): Int = withContext(Dispatchers.IO) {
        val etfs = dao.getAll().filter { it.assetType == "MF" && it.id.startsWith("MF_") && CasParser.isEtf(it.name) &&
                (it.source.contains("CDSL") || it.source.contains("NSDL")) }
        if (etfs.isEmpty()) return@withContext 0
        database.withTransaction {
            etfs.forEach { dao.deleteById(it.id) }
            dao.upsertAll(etfs.map { it.copy(id = "STOCK_${it.isin}", assetType = "STOCK") })
        }
        etfs.size
    }

    suspend fun refreshPrices(): Int = withContext(Dispatchers.IO) {
        moveEtfsToStocks()
        val holdings = dao.getAll()
        if (holdings.isEmpty()) return@withContext 0
        val errors = mutableListOf<String>()
        val nav = if (holdings.any { it.assetType == "MF" }) {
            runCatching { AmfiNav.fetch() }.onFailure { errors += "AMFI NAV: ${it.message}" }.getOrDefault(emptyMap())
        } else emptyMap()
        // Demat ETFs have "INF" ISINs: NSE closing price, falling back to AMFI NAV.
        val stocks = if (holdings.any { it.assetType == "STOCK" || it.source.contains("CDSL") || it.source.contains("NSDL") }) {
            runCatching { NseBhavcopy.fetchLatest() }.onFailure { errors += "NSE prices: ${it.message}" }.getOrDefault(emptyMap())
                .also { if (it.isEmpty()) errors += "NSE prices: no bhavcopy for the last 7 days" }
        } else emptyMap()

        var priced = 0
        if (holdings.any { it.assetType == "GOLD" || it.assetType == "SILVER" }) {
            runCatching { priced += refreshMetals() }.onFailure { errors += "Gold / silver: ${it.message}" }
        }
        if (holdings.any { it.assetType == "US_STOCK" }) {
            runCatching { priced += refreshUsStocks() }.onFailure { errors += "US stocks: ${it.message}" }
        }
        if (holdings.any { it.assetType == "CRYPTO" }) {
            runCatching { priced += refreshCrypto() }.onFailure { errors += "Crypto: ${it.message}" }
        }
        holdings.filter { it.assetType == "MF" || it.assetType == "STOCK" }.forEach { holding ->
            val quote = (if (holding.assetType == "MF") nav[holding.isin] ?: stocks[holding.isin] else stocks[holding.isin])
                ?: return@forEach
            dao.updatePrice(holding.id, quote.price, quote.date, quote.name ?: holding.name)
            priced++
        }
        prefs.edit().putLong(KEY_LAST_REFRESH, System.currentTimeMillis()).apply()
        if (priced == 0 && errors.isNotEmpty()) error(errors.joinToString("; "))
        priced
    }

    /**
     * True when a newer AMFI NAV / NSE close should be out than what holdings have:
     * AMFI publishes ~9–11 PM IST, NSE bhavcopy ~6 PM IST, on trading days.
     */
    suspend fun pricesDue(): Boolean = withContext(Dispatchers.IO) {
        val ist = java.time.ZoneId.of("Asia/Kolkata")
        val now = java.time.LocalDateTime.now(ist)
        fun expected(publishHour: Int): java.time.LocalDate {
            var day = if (now.hour >= publishHour) now.toLocalDate() else now.toLocalDate().minusDays(1)
            while (day.dayOfWeek == java.time.DayOfWeek.SATURDAY || day.dayOfWeek == java.time.DayOfWeek.SUNDAY) day = day.minusDays(1)
            return day
        }
        val formats = listOf("dd-MMM-yyyy", "yyyy-MM-dd", "dd-MM-yyyy").map {
            java.time.format.DateTimeFormatter.ofPattern(it, java.util.Locale.ENGLISH)
        }
        fun parse(text: String) = formats.firstNotNullOfOrNull { f -> runCatching { java.time.LocalDate.parse(text.trim(), f) }.getOrNull() }
        dao.getAll().any { h ->
            val expected = when (h.assetType) { "MF" -> expected(21); "STOCK" -> expected(18); else -> return@any false }
            val date = parse(h.priceDate) ?: return@any true
            date < expected
        }
    }

    private val prefs = context.getSharedPreferences("finvault_portfolio", Context.MODE_PRIVATE)

    fun lastRefreshMillis() = prefs.getLong(KEY_LAST_REFRESH, 0L)

    private companion object {
        const val KEY_LAST_REFRESH = "last_price_refresh"
    }
}
