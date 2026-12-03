package com.finvault.app.invest

import com.finvault.app.platform.monthShort
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.pad2
import com.finvault.app.platform.toLocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** US stock / ETF prices (Yahoo Finance, USD) converted to ₹ at the live USD/INR rate. */
object UsStockPrices {

    data class UsQuote(val usd: Double, val inr: Double, val name: String?, val date: String)

    private suspend fun usdInr(): Double =
        httpJson("https://open.er-api.com/v6/latest/USD").jsonObject["rates"]!!.jsonObject["INR"]!!.jsonPrimitive.double

    private suspend fun usd(ticker: String): Pair<Double, String?> {
        val json = httpJson("https://query1.finance.yahoo.com/v8/finance/chart/${ticker.uppercase()}?range=1d&interval=1d").jsonObject
        val meta = json["chart"]!!.jsonObject["result"]!!.jsonArray[0].jsonObject["meta"]!!.jsonObject
        val price = meta["regularMarketPrice"]!!.jsonPrimitive.double
        fun text(key: String) = meta[key]?.jsonPrimitive?.contentOrNull.orEmpty()
        val name = text("longName").ifBlank { text("shortName") }.ifBlank { null }
        return price to name
    }

    suspend fun fetch(tickers: Collection<String>): Map<String, UsQuote> {
        if (tickers.isEmpty()) return emptyMap()
        val rate = usdInr()
        val stamp = priceStamp()
        return tickers.distinct().mapNotNull { t ->
            runCatching { usd(t) }.getOrNull()?.let { (price, name) -> t to UsQuote(price, price * rate, name, stamp) }
        }.toMap()
    }
}
