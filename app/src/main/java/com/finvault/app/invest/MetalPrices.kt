package com.finvault.app.invest

import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Gold / silver in ₹ per gram (999 purity), incl. 3% GST.
 *
 * IBJA (India Bullion & Jewellers Association) publishes the Indian benchmark
 * rate twice a day on weekdays. International spot moves live. The live price
 * is spot × (IBJA ÷ spot), i.e. spot calibrated to the Indian level, so it
 * follows the market in real time but matches Indian rates.
 */
object MetalPrices {

    private const val GRAMS_PER_TROY_OUNCE = 31.1034768
    const val GST = 0.03
    /** Fallback premium over spot if IBJA can't be reached (import duty). */
    private const val FALLBACK_PREMIUM = 1.06
    private const val IBJA_CACHE_MS = 30 * 60_000L

    private data class Ibja(val gold999: Double, val silver999: Double, val fetchedAt: Long)
    @Volatile private var ibjaCache: Ibja? = null

    /** IBJA 999 gold (₹/g) and silver (₹/g; published per kg). */
    private fun ibja(): Ibja? {
        ibjaCache?.takeIf { System.currentTimeMillis() - it.fetchedAt < IBJA_CACHE_MS }?.let { return it }
        return runCatching {
            val html = httpGet("https://ibjarates.com/").decodeToString()
            val gold = Regex("""id="GoldRatesCompare999">\s*([0-9,.]+)""").find(html)!!.groupValues[1].replace(",", "").toDouble()
            val silverKg = Regex("""silverRate&quot;:\[([0-9,.\s]+)]""").find(html)!!.groupValues[1]
                .split(',').last().trim().toDouble()
            Ibja(gold, silverKg / 1000.0, System.currentTimeMillis())
        }.getOrNull()?.also { ibjaCache = it } ?: ibjaCache
    }

    fun fetch(): Map<String, Quote> {
        val usdInr = JSONObject(httpGet("https://open.er-api.com/v6/latest/USD").decodeToString())
            .getJSONObject("rates").getDouble("INR")
        val spot = mapOf("GOLD" to "XAU", "SILVER" to "XAG").mapValues { (_, symbol) ->
            JSONObject(httpGet("https://api.gold-api.com/price/$symbol").decodeToString()).getDouble("price") *
                    usdInr / GRAMS_PER_TROY_OUNCE
        }
        val benchmark = ibja()
        val stamp = LocalDateTime.now(ZoneId.of("Asia/Kolkata")).format(DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm"))
        return spot.mapValues { (metal, spotPerGram) ->
            val ibjaPerGram = if (metal == "GOLD") benchmark?.gold999 else benchmark?.silver999
            val factor = ibjaPerGram?.let { it / spotPerGram } ?: FALLBACK_PREMIUM
            Quote(spotPerGram * factor * (1 + GST), "live $stamp" + if (benchmark == null) " (IBJA unavailable)" else "")
        }
    }
}
