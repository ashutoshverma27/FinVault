package com.finvault.app.invest

import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Live crypto prices in ₹ from CoinGecko's public API (no key, no account data sent). */
object CryptoPrices {

    /** CoinGecko id to display symbol. */
    val COINS: List<Pair<String, String>> = listOf(
        "bitcoin" to "BTC",
        "ethereum" to "ETH",
        "tether" to "USDT",
        "solana" to "SOL",
        "binancecoin" to "BNB",
        "ripple" to "XRP",
        "dogecoin" to "DOGE",
        "cardano" to "ADA",
        "polygon-ecosystem-token" to "POL",
        "tron" to "TRX",
        "shiba-inu" to "SHIB",
        "litecoin" to "LTC"
    )

    fun symbol(id: String) = COINS.firstOrNull { it.first == id }?.second ?: id.uppercase(Locale.ROOT)

    /** Price per coin in ₹ for each CoinGecko [ids]. */
    fun fetch(ids: Collection<String>): Map<String, Quote> {
        if (ids.isEmpty()) return emptyMap()
        val url = "https://api.coingecko.com/api/v3/simple/price?vs_currencies=inr&ids=" + ids.distinct().joinToString(",")
        val json = JSONObject(httpGet(url).decodeToString())
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd-MMM HH:mm", Locale.ENGLISH))
        return ids.mapNotNull { id ->
            json.optJSONObject(id)?.optDouble("inr")?.takeIf { !it.isNaN() && it > 0 }?.let { id to Quote(it, stamp) }
        }.toMap()
    }
}
