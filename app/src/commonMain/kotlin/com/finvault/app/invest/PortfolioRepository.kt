package com.finvault.app.invest

import com.finvault.app.data.local.withTransaction
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.platform.MONTH_NAMES
import com.finvault.app.platform.formatDecimal
import com.finvault.app.platform.keyValueStore
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.pdfText
import com.finvault.app.platform.randomId
import com.finvault.app.platform.toLocalDateTime
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

data class InstrumentMatch(
    val isin: String,
    val name: String,
    val price: Double,
    val date: String,
    /** Plan / option when the name doesn't include it, e.g. "Growth · likely Direct". */
    val detail: String? = null
)

/** Fund name without " - Direct Plan - Growth" etc, so a fund's plans sort together. */
private fun baseName(name: String) = name.substringBefore(" - ").trim().lowercase()

private val OPTION_WORDS = Regex("idcw|dividend|payout|reinvest|bonus|income distribution")

data class CasImportResult(
    val mutualFunds: Int,
    val stocks: Int,
    /** Stock ISINs seen in the PDF whose quantity couldn't be read. */
    val unreadableStocks: Int = 0,
    val tracking: InvestmentTrackingRepository.ImportSummary? = null
)

class PortfolioRepository {

    private val database = FinVaultDatabase.getInstance()
    private val dao = database.holdingDao()

    fun observeHoldings(): Flow<List<HoldingEntity>> = dao.observeAll()

    /**
     * Imports a CAS PDF. CAS files are password protected (usually your PAN,
     * or PAN + date of birth for some depositories). A CAS is a full snapshot,
     * so it replaces the holdings of the asset types it contains.
     */
    suspend fun importCas(pdf: ByteArray, password: String): CasImportResult = withContext(Dispatchers.IO) {
        val text = pdfText(pdf, password)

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
        val stockHoldings = holdings.filter { it.assetType != "MF" }
        database.withTransaction {
            stockHoldings.map { it.assetType }.distinct().forEach { dao.deleteImported(it) }
            dao.upsertAll(stockHoldings)
        }
        val tracking = if (parsed.any { it.assetType == "MF" })
            InvestmentTrackingRepository(database).importCas(CasParser.parseStatement(text), parsed, source)
        else null
        // Bring prices up to today straight away; ignore network failures here.
        runCatching { refreshPrices() }
        val stocks = holdings.count { it.assetType == "STOCK" }
        CasImportResult(
            mutualFunds = holdings.count { it.assetType == "MF" },
            stocks = stocks,
            unreadableStocks = (CasParser.stockIsinCount(text) - stocks).coerceAtLeast(0),
            tracking = tracking
        )
    }

    private var funds: List<FundScheme>? = null
    private var fundGroups: Map<Pair<String, Boolean>, List<FundScheme>> = emptyMap()
    private var stockList: Map<String, Quote>? = null

    /** Funds matching what the user typed, typos and short forms included. */
    suspend fun searchFunds(query: String): List<InstrumentMatch> = withContext(Dispatchers.IO) {
        val all = funds ?: AmfiNav.parseSchemes(AmfiNav.fetchText()).also { list ->
            funds = list
            fundGroups = list.groupBy { it.name to it.growth }
        }
        all.asSequence()
            .map { it to FuzzySearch.score(query, it.name) }
            .filter { it.second > 0 }
            .map { (s, score) -> Triple(s, score, fundVariant(s)) }
            .sortedWith(
                compareByDescending<Triple<FundScheme, Double, String?>> { it.second }
                    .thenBy { baseName(it.first.name).length }
                    .thenBy { baseName(it.first.name) }
                    .thenBy { !it.first.growth || OPTION_WORDS.containsMatchIn(it.first.name.lowercase()) }
                    .thenBy { "regular" in it.first.name.lowercase() || it.third?.contains("Regular") == true }
                    .thenByDescending { it.first.nav }
            )
            .take(20)
            .map { (s, _, variant) -> InstrumentMatch(s.isin, s.name, s.nav, s.date, variant) }
            .toList()
    }

    /**
     * Plan / option for AMFI rows whose name doesn't say it (about 40% of them). IDCW rows have
     * a reinvestment ISIN; between a fund's two growth rows the Direct plan has the higher NAV.
     */
    private fun fundVariant(s: FundScheme): String? {
        val n = s.name.lowercase()
        val option = if (OPTION_WORDS.containsMatchIn(n) || "growth" in n) null else if (s.growth) "Growth" else "IDCW"
        val plan = if ("direct" in n || "regular" in n) null else {
            val siblings = fundGroups[s.name to s.growth].orEmpty()
            if (siblings.size == 2) { if (s.nav >= siblings.maxOf { it.nav }) "likely Direct" else "likely Regular" } else null
        }
        return listOfNotNull(option, plan).joinToString(" · ").ifEmpty { null }
    }

    /** NSE-listed stocks / ETFs matching a symbol or company name. */
    suspend fun searchStocks(query: String): List<InstrumentMatch> = withContext(Dispatchers.IO) {
        val all = stockList ?: NseBhavcopy.fetchLatest().also { stockList = it }
        all.entries.asSequence()
            .filter { it.value.name != null }
            .map { it to FuzzySearch.score(query, it.value.name!!) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Map.Entry<String, Quote>, Double>> { it.second }.thenBy { it.first.value.name!!.length })
            .take(20)
            .map { (e, _) -> InstrumentMatch(e.key, e.value.name!!, e.value.price, e.value.date) }
            .toList()
    }

    /**
     * Adds a mutual fund ([assetType] "MF") or stock ("STOCK") by hand. Adding one you already
     * hold adds to its units. Prices update with the others; a CAS import keeps manual holdings.
     */
    suspend fun addManualHolding(assetType: String, match: InstrumentMatch, units: Double) = withContext(Dispatchers.IO) {
        require(assetType == "MF" || assetType == "STOCK")
        require(units > 0) { if (assetType == "MF") "Enter the units you hold." else "Enter the number of shares." }
        val id = "${assetType}_${match.isin}"
        val existing = dao.get(id)
        dao.upsertAll(listOf(HoldingEntity(
            id = id,
            isin = match.isin,
            name = existing?.name ?: (match.name + (match.detail?.let { " ($it)" } ?: "")),
            assetType = assetType,
            units = (existing?.units ?: 0.0) + units,
            price = match.price,
            priceDate = match.date,
            source = existing?.source ?: "Manual"
        )))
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
                " · " + formatDecimal(grams, 3, grouping = false) + " g"
        val quote = runCatching { MetalPrices.fetch()[metal] }.getOrNull()
        dao.upsertAll(listOf(HoldingEntity(
            id = "${metal}_${randomId()}",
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
            id = "CRYPTO_${randomId()}",
            isin = coinId,
            name = label.trim().ifBlank { symbol } + " · " + formatDecimal(quantity, 8).trimEnd('0').trimEnd('.') + " $symbol",
            assetType = "CRYPTO",
            units = quantity,
            price = quote?.price ?: 0.0,
            priceDate = quote?.date ?: "",
            source = "Manual"
        )))
    }

    /** Adds a US stock / ETF by ticker (e.g. AAPL, VOO) and number of shares. */
    suspend fun addUsStock(ticker: String, shares: Double) = withContext(Dispatchers.IO) {
        val symbol = ticker.trim().uppercase()
        require(symbol.matches(Regex("[A-Z][A-Z0-9.\\-]{0,9}"))) { "Enter a ticker like AAPL or VOO." }
        require(shares > 0) { "Enter the number of shares." }
        val quote = UsStockPrices.fetch(listOf(symbol))[symbol] ?: error("Couldn't find $symbol. Check the ticker.")
        dao.upsertAll(listOf(HoldingEntity(
            id = "US_${symbol}_${randomId()}",
            isin = symbol,
            name = usStockName(symbol, quote.name, shares),
            assetType = "US_STOCK",
            units = shares,
            price = quote.inr,
            priceDate = "$${formatDecimal(quote.usd, 2)} · ${quote.date}",
            source = "Manual"
        )))
    }

    private fun usStockName(symbol: String, name: String?, shares: Double) =
        "$symbol" + (name?.let { " · $it" } ?: "") + " · " +
                formatDecimal(shares, 4).trimEnd('0').trimEnd('.') + " sh"

    suspend fun refreshUsStocks(): Int = withContext(Dispatchers.IO) {
        val us = dao.getAll().filter { it.assetType == "US_STOCK" }
        if (us.isEmpty()) return@withContext 0
        val prices = UsStockPrices.fetch(us.map { it.isin })
        us.count { h ->
            prices[h.isin]?.let { q ->
                dao.updatePrice(h.id, q.inr, "$${formatDecimal(q.usd, 2)} · ${q.date}", h.name); true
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
            dao.updatePrice(holding.id, quote.price, quote.date, if (holding.source == "Manual") holding.name else quote.name ?: holding.name)
            priced++
        }
        prefs.putLong(KEY_LAST_REFRESH, nowMillis())
        if (priced == 0 && errors.isNotEmpty()) error(errors.joinToString("; "))
        priced
    }

    /**
     * True when a newer AMFI NAV / NSE close should be out than what holdings have:
     * AMFI publishes ~9–11 PM IST, NSE bhavcopy ~6 PM IST, on trading days.
     */
    suspend fun pricesDue(): Boolean = withContext(Dispatchers.IO) {
        val now = nowMillis().toLocalDateTime(TimeZone.of("Asia/Kolkata"))
        fun expected(publishHour: Int): LocalDate {
            var day = if (now.hour >= publishHour) now.date else now.date.minus(DatePeriod(days = 1))
            while (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY) day = day.minus(DatePeriod(days = 1))
            return day
        }
        fun parse(text: String) = parsePriceDate(text)
        dao.getAll().any { h ->
            val expected = when (h.assetType) { "MF" -> expected(21); "STOCK" -> expected(18); else -> return@any false }
            val date = parse(h.priceDate) ?: return@any true
            date < expected
        }
    }

    private val prefs = keyValueStore("finvault_portfolio")

    fun lastRefreshMillis() = prefs.getLong(KEY_LAST_REFRESH, 0L)

    private companion object {
        const val KEY_LAST_REFRESH = "last_price_refresh"
    }
}

/** "02-Dec-2026", "2026-12-02" or "02-12-2026" (whole string, like the old DateTimeFormatter parse). */
internal fun parsePriceDate(text: String): LocalDate? {
    val t = text.trim()
    Regex("""^(\d{2})-([A-Za-z]{3})-(\d{4})$""").find(t)?.let { m ->
        val month = MONTH_NAMES.indexOfFirst { it.take(3).equals(m.groupValues[2], ignoreCase = true) } + 1
        if (month > 0) return runCatching { LocalDate(m.groupValues[3].toInt(), month, m.groupValues[1].toInt()) }.getOrNull()
    }
    Regex("""^(\d{4})-(\d{2})-(\d{2})$""").find(t)?.let { m ->
        return runCatching { LocalDate(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
    }
    Regex("""^(\d{2})-(\d{2})-(\d{4})$""").find(t)?.let { m ->
        return runCatching { LocalDate(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt()) }.getOrNull()
    }
    return null
}
