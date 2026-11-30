package com.finvault.app.invest

import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** US stock / ETF prices (Yahoo Finance, USD) converted to ₹ at the live USD/INR rate. */
object UsStockPrices {

    data class UsQuote(val usd: Double, val inr: Double, val name: String?, val date: String)

    private fun usdInr(): Double =
        JSONObject(httpGet("https://open.er-api.com/v6/latest/USD").decodeToString())
            .getJSONObject("rates").getDouble("INR")

    private fun usd(ticker: String): Pair<Double, String?> {
        val json = JSONObject(
            httpGet("https://query1.finance.yahoo.com/v8/finance/chart/${ticker.uppercase(Locale.ROOT)}?range=1d&interval=1d")
                .decodeToString()
        )
        val meta = json.getJSONObject("chart").getJSONArray("result").getJSONObject(0).getJSONObject("meta")
        val price = meta.getDouble("regularMarketPrice")
        val name = meta.optString("longName").ifBlank { meta.optString("shortName") }.ifBlank { null }
        return price to name
    }

    fun fetch(tickers: Collection<String>): Map<String, UsQuote> {
        if (tickers.isEmpty()) return emptyMap()
        val rate = usdInr()
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd-MMM HH:mm", Locale.ENGLISH))
        return tickers.distinct().mapNotNull { t ->
            runCatching { usd(t) }.getOrNull()?.let { (price, name) -> t to UsQuote(price, price * rate, name, stamp) }
        }.toMap()
    }
}
