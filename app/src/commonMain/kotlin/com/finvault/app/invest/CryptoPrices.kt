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

    fun symbol(id: String) = COINS.firstOrNull { it.first == id }?.second ?: id.uppercase()

    /** Price per coin in ₹ for each CoinGecko [ids]. */
    suspend fun fetch(ids: Collection<String>): Map<String, Quote> {
        if (ids.isEmpty()) return emptyMap()
        val url = "https://api.coingecko.com/api/v3/simple/price?vs_currencies=inr&ids=" + ids.distinct().joinToString(",")
        val json = httpJson(url).jsonObject
        val stamp = priceStamp()
        return ids.mapNotNull { id ->
            (json[id] as? kotlinx.serialization.json.JsonObject)?.get("inr")?.jsonPrimitive?.doubleOrNull?.takeIf { !it.isNaN() && it > 0 }?.let { id to Quote(it, stamp) }
        }.toMap()
    }
}

/** "05-Jan 14:30" (or "05-Jan-2026 14:30") in [zone]. */
internal fun priceStamp(zone: TimeZone = TimeZone.currentSystemDefault(), withYear: Boolean = false): String {
    val t = nowMillis().toLocalDateTime(zone)
    return "${pad2(t.day)}-${monthShort(t.month.ordinal + 1)}" + (if (withYear) "-${t.year}" else "") +
            " ${pad2(t.hour)}:${pad2(t.minute)}"
}
