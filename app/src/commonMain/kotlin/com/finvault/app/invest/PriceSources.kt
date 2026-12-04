package com.finvault.app.invest

import com.finvault.app.platform.pad2
import com.finvault.app.platform.today
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.readRawBytes
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement


data class Quote(val price: Double, val date: String, val name: String? = null)

/** AMFI publishes every mutual fund's latest NAV once a day in NAVAll.txt. */
object AmfiNav {

    const val URL_NAV_ALL = "https://portal.amfiindia.com/spages/NAVAll.txt"

    /**
     * "Scheme Code;ISIN Div Payout/ ISIN Growth;ISIN Div Reinvestment;Scheme Name;[Plan;Option;]Net Asset Value;Date"
     * NAV and date are always the last two columns (AMFI added Plan / Option in 2026).
     */
    fun parse(text: String): Map<String, Quote> {
        val result = HashMap<String, Quote>()
        text.lineSequence().forEach { line ->
            val parts = line.split(';')
            if (parts.size < 6) return@forEach
            val nav = parts[parts.size - 2].trim().toDoubleOrNull() ?: return@forEach
            // Scheme name plus plan / option when AMFI lists them separately.
            val name = parts.subList(3, parts.size - 2).map { it.trim() }.filter { it.isNotEmpty() && it != "-" }
                .distinct().joinToString(" - ")
            val quote = Quote(nav, parts.last().trim(), name.ifBlank { null })
            listOf(parts[1], parts[2]).map { it.trim() }
                .filter { it.length == 12 && it.startsWith("INF") }
                .forEach { result[it] = quote }
        }
        return result
    }

    suspend fun fetch(): Map<String, Quote> = parse(fetchText())

    suspend fun fetchText(): String = httpGet(URL_NAV_ALL).decodeToString()

    /** One entry per AMFI row (plan / option kept apart), for searching. */
    fun parseSchemes(text: String): List<FundScheme> = text.lineSequence().mapNotNull { line ->
        val parts = line.split(';').map { it.trim() }
        if (parts.size < 6) return@mapNotNull null
        val nav = parts[parts.size - 2].toDoubleOrNull() ?: return@mapNotNull null
        val isin = listOf(parts[1], parts[2]).firstOrNull { it.length == 12 && it.startsWith("INF") } ?: return@mapNotNull null
        val name = parts.subList(3, parts.size - 2).filter { it.isNotEmpty() && it != "-" }.distinct().joinToString(" - ")
        if (name.isBlank()) return@mapNotNull null
        // Growth options have one ISIN; IDCW options also have a reinvestment ISIN.
        FundScheme(isin, name, nav, parts.last(), growth = parts[2].isEmpty() || parts[2] == "-")
    }.toList()
}

data class FundScheme(val isin: String, val name: String, val nav: Double, val date: String, val growth: Boolean)

/** NSE's daily equity bhavcopy (closing prices, with ISIN). */
object NseBhavcopy {

    private fun url(date: LocalDate) =
        "https://nsearchives.nseindia.com/content/cm/BhavCopy_NSE_CM_0_0_0_${date.year}${pad2(date.month.ordinal + 1)}${pad2(date.day)}_F_0000.csv.zip"

    /** Parses the CSV inside the zip: needs the ISIN and ClsPric columns. */
    fun parseCsv(csv: String): Map<String, Quote> {
        val lines = csv.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyMap()
        val header = lines.first().split(',').map { it.trim() }
        val isinCol = header.indexOf("ISIN")
        val closeCol = header.indexOf("ClsPric")
        val dateCol = header.indexOf("TradDt")
        val seriesCol = header.indexOf("SctySrs")
        val nameCol = header.indexOf("FinInstrmNm")
        val symbolCol = header.indexOf("TckrSymb")
        if (isinCol < 0 || closeCol < 0) return emptyMap()
        val result = HashMap<String, Quote>()
        lines.drop(1).forEach { line ->
            val cols = line.split(',')
            val isin = cols.getOrNull(isinCol)?.trim() ?: return@forEach
            val close = cols.getOrNull(closeCol)?.trim()?.toDoubleOrNull() ?: return@forEach
            val series = cols.getOrNull(seriesCol)?.trim()
            // Prefer the regular equity series when an ISIN trades in several.
            if (result.containsKey(isin) && series != "EQ") return@forEach
            val name = cols.getOrNull(nameCol)?.trim()?.takeIf { it.isNotEmpty() }
            val symbol = cols.getOrNull(symbolCol)?.trim()?.takeIf { it.isNotEmpty() }
            result[isin] = Quote(
                close, cols.getOrNull(dateCol)?.trim().orEmpty(),
                listOfNotNull(name, symbol?.let { "($it)" }).joinToString(" ").ifBlank { null }
            )
        }
        return result
    }

    /** Latest available trading day within the last week. */
    suspend fun fetchLatest(): Map<String, Quote> {
        var day = today(TimeZone.of("Asia/Kolkata"))
        repeat(7) {
            if (day.dayOfWeek != DayOfWeek.SATURDAY && day.dayOfWeek != DayOfWeek.SUNDAY) {
                val prices = runCatching { unzipCsv(httpGet(url(day))) }.getOrNull()?.let(::parseCsv)
                if (!prices.isNullOrEmpty()) return prices
            }
            day = day.minus(DatePeriod(days = 1))
        }
        return emptyMap()
    }

    private fun unzipCsv(bytes: ByteArray): String =
        Zip.firstEntry(bytes) { it.endsWith(".csv", true) }?.decodeToString() ?: error("No CSV in bhavcopy zip")
}

private val http by lazy {
    HttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = 20_000
            requestTimeoutMillis = 60_000
        }
    }
}

internal suspend fun httpGet(url: String): ByteArray {
    val response = http.get(url) {
        // NSE rejects requests without a browser-like user agent.
        header("User-Agent", "Mozilla/5.0 (Linux; Android 14) FinVault")
        header("Accept", "*/*")
    }
    check(response.status.value == 200) { "HTTP ${response.status.value} for $url" }
    return response.readRawBytes()
}

internal suspend fun httpJson(url: String): JsonElement = Json.parseToJsonElement(httpGet(url).decodeToString())
