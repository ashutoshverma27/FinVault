package com.finvault.app.invest

import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Live gold / silver prices in ₹ per gram (999 purity).
 * International spot (gold-api.com, USD per troy ounce) × USD→INR, plus
 * India's import duty and GST so it is close to local market rates.
 */
object MetalPrices {

    private const val GRAMS_PER_TROY_OUNCE = 31.1034768
    /** Basic customs duty + AIDC on gold / silver (6%) and GST (3%). */
    const val INDIA_DUTY = 0.06
    const val INDIA_GST = 0.03

    fun fetch(): Map<String, Quote> {
        val usdInr = JSONObject(httpGet("https://open.er-api.com/v6/latest/USD").decodeToString())
            .getJSONObject("rates").getDouble("INR")
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm"))
        return mapOf("XAU" to "GOLD", "XAG" to "SILVER").map { (symbol, metal) ->
            val usdPerOunce = JSONObject(httpGet("https://api.gold-api.com/price/$symbol").decodeToString()).getDouble("price")
            val perGram = usdPerOunce * usdInr / GRAMS_PER_TROY_OUNCE * (1 + INDIA_DUTY) * (1 + INDIA_GST)
            metal to Quote(perGram, stamp)
        }.toMap()
    }
}
