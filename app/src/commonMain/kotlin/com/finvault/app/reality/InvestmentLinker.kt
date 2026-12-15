package com.finvault.app.reality

import com.finvault.app.data.local.FinancialEventEntity
import com.finvault.app.data.local.HoldingEntity
import kotlin.math.abs
import kotlin.math.roundToLong

/** What a broker / AMC confirmation says was bought. Fields are null when the message doesn't state them. */
data class InvestmentConfirmation(
    val amountMinor: Long?,
    val units: Double?,
    val nav: Double?,
    val instrument: String?
)

/** Reads purchase confirmations ("units allotted", "order executed") so a bank debit can be tied to what it bought. */
object ConfirmationParser {

    private val purchase = Regex("""(?i)\b(units? (?:have been )?allot(?:ted|ment)|allotment|purchase (?:is )?(?:confirmed|successful)|order (?:has been )?(?:executed|placed successfully)|(?:bought|purchased)\b)""")
    private val notPurchase = Regex("""(?i)\b(redeem|redemption|sell|sold|withdraw)\b""")
    private val amount = Regex("""(?i)(?:₹|rs\.?|inr)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val units = Regex("""(?i)([0-9][0-9,]*(?:\.[0-9]+)?)\s*units?""")
    private val nav = Regex("""(?i)\bnav\b[^0-9]{0,12}([0-9][0-9,]*(?:\.[0-9]+)?)""")
    private val instrument = Regex("""(?i)\b(?:in|of)\s+([A-Z][A-Za-z0-9&'. -]{3,60}?(?:fund|etf|plan|bees|gold)[A-Za-z0-9 -]{0,30})""")

    fun parse(text: String): InvestmentConfirmation? {
        val body = text.replace(Regex("\\s+"), " ")
        if (!purchase.containsMatchIn(body) || notPurchase.containsMatchIn(body)) return null
        val amountMinor = amount.find(body)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { (it * 100).roundToLong() }
        val u = units.find(body)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
        val n = nav.find(body)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
        if (amountMinor == null && u == null) return null
        return InvestmentConfirmation(amountMinor, u, n, instrument.find(body)?.groupValues?.get(1)?.trim())
    }
}

data class InvestmentLinks(
    /** event id -> holding id, when exactly one holding fits. */
    val linked: Map<String, String>,
    val ambiguous: Set<String>,
    val unlinked: Set<String>
)

/** Ties bank debits that bought investments to the holdings (CAS / manual) they funded. Conservative: never guesses. */
object InvestmentLinker {

    private val stop = setOf(
        "mutual", "fund", "direct", "growth", "plan", "regular", "limited", "india", "bank", "investment", "from",
        "idcw", "dividend", "option", "scheme", "the", "and", "securities", "services", "broking", "payment", "sip"
    )

    private fun tokens(text: String): Set<String> =
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 4 && it !in stop }.toSet()

    fun link(purchases: List<FinancialEventEntity>, titles: Map<String, String>, holdings: List<HoldingEntity>): InvestmentLinks {
        val linked = HashMap<String, String>()
        val ambiguous = HashSet<String>()
        val unlinked = HashSet<String>()
        val holdingTokens = holdings.associate { it.id to tokens(it.name) }
        purchases.forEach { event ->
            val mine = tokens(titles[event.id].orEmpty()) + listOfNotNull(event.counterpartyKey).flatMap { tokens(it) }
            val matches = holdings.filter { h -> holdingTokens[h.id].orEmpty().any { it in mine } }
            when (matches.size) {
                0 -> unlinked += event.id
                1 -> linked[event.id] = matches.first().id
                else -> ambiguous += event.id
            }
        }
        return InvestmentLinks(linked, ambiguous, unlinked)
    }

    /** A confirmation for the same money within [windowMillis] of the debit (amount within one rupee). */
    fun matchConfirmation(
        purchase: FinancialEventEntity,
        confirmations: List<Pair<Long, InvestmentConfirmation>>,
        windowMillis: Long = 5L * 24 * 60 * 60_000
    ): InvestmentConfirmation? = confirmations.firstOrNull { (at, c) ->
        c.amountMinor != null && abs(c.amountMinor - purchase.amountMinor) <= 100 && abs(at - purchase.occurredAt) <= windowMillis
    }?.second
}
