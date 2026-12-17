package com.finvault.app.invest

import kotlinx.datetime.LocalDate
import kotlin.math.roundToLong

/**
 * Mutual fund transaction confirmations from the RTA (CAMS, KFintech) or an AMC, by SMS or email:
 * "Your SIP purchase of Rs.3,500.00 in Folio 12345678/90 under HDFC Mid-Cap Opportunities Fund -
 * Direct Growth has been processed at NAV 180.234 for 19.419 units on 01-Dec-2026."
 *
 * Only a message that states units counts as an allotment. A bank debit never does.
 */
object AllotmentParser {

    data class Allotment(
        /** PURCHASE, SIP, REDEMPTION, SWITCH_IN, SWITCH_OUT, DIV_REINVEST, or FAILED */
        val type: String,
        val folio: String?,
        val isin: String?,
        /** Scheme name as written in the message, for matching. */
        val schemeText: String?,
        val units: Double?,
        val nav: Double?,
        val amountMinor: Long?,
        val date: LocalDate?
    )

    private val rtaSender = Regex("""(?i)cams|kfin|karvy|mfcentral|mfuindia|amc|mutual ?fund|\bmf\b|camsonline|kfintech""")
    private val mfContext = Regex("""(?i)\bfolio\b|mutual fund|\bunits?\b.*\bnav\b|\bnav\b.*\bunits?\b""")
    private val failed = Regex("""(?i)\b(rejected|unsuccessful|failed|not been processed|could not be processed|bounced|insufficient (?:funds|balance))\b""")
    private val unitsPattern = Regex("""(?i)([0-9][0-9,]*\.[0-9]{1,4})\s*units|units\s*(?:of|:|allotted|-)?\s*([0-9][0-9,]*\.[0-9]{1,4})""")
    private val navPattern = Regex("""(?i)\bnav\s*(?:of|:|@|at|is)?\s*(?:rs\.?|inr|₹)?\s*([0-9][0-9,]*\.[0-9]{1,4})""")
    private val amountPattern = Regex("""(?i)(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val folioPattern = Regex("""(?i)\bfolio\s*(?:no\.?|number|#)?\s*[:\-]?\s*([0-9X*][0-9X* /]{2,24}[0-9])""")
    private val isinPattern = Regex("""\b(INF[A-Z0-9]{9})\b""")
    private val datePattern = Regex("""\b([0-9]{1,2}[-/ ](?:[A-Za-z]{3,9}|[0-9]{2})[-/ ][0-9]{4})\b""")
    private val schemePattern = Regex("""(?i)\b(?:in|under|of|scheme[:\s])\s+([A-Z][A-Za-z0-9&().' -]{6,90}?(?:fund|plan|growth|idcw|direct|regular)[A-Za-z0-9 ()-]{0,30}?)(?=\s+(?:has|is|was|for|at|on|with|-\s*folio|folio|,|\.)|[,.]|$)""")

    fun isCandidate(sender: String, text: String): Boolean =
        (rtaSender.containsMatchIn(sender) || rtaSender.containsMatchIn(text)) && mfContext.containsMatchIn(text)

    fun parse(sender: String, text: String): Allotment? {
        if (!isCandidate(sender, text)) return null
        val flat = text.replace(Regex("""\s+"""), " ")
        val units = unitsPattern.find(flat)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).replace(",", "").toDoubleOrNull() }
        val nav = navPattern.find(flat)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
        val navRange = navPattern.find(flat)?.range
        val amount = amountPattern.findAll(flat).firstOrNull { navRange == null || it.range.first !in navRange }
            ?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { (it * 100).roundToLong() }
        val isFailed = failed.containsMatchIn(flat)
        if (units == null && !isFailed) return null
        val lower = flat.lowercase()
        val outflow = Regex("""redemption|redeemed|repurchase|switch(?:ed)? out|withdrawal|\bswp\b""").containsMatchIn(lower)
        val type = if (isFailed) "FAILED" else CasParser.txnType(flat, outflow) ?: if (outflow) "REDEMPTION" else "PURCHASE"
        return Allotment(
            type = type,
            folio = folioPattern.find(flat)?.groupValues?.get(1)?.replace(" ", ""),
            isin = isinPattern.find(flat)?.value,
            schemeText = schemePattern.find(flat)?.groupValues?.get(1)?.trim(),
            units = units,
            nav = nav,
            amountMinor = amount,
            date = datePattern.findAll(flat).mapNotNull { CasParser.parseCasDate(it.groupValues[1]) }.lastOrNull()
        )
    }

    /** Folio digits match, allowing a masked message folio ("XXXX5678" ↔ "12345678/90"). */
    fun folioMatches(message: String?, known: String?): Boolean {
        if (message == null || known == null) return false
        val m = message.substringBefore('/').filter { it.isDigit() }
        val k = known.substringBefore('/').filter { it.isDigit() }
        if (m.isEmpty() || k.isEmpty()) return false
        return if (message.any { it == 'X' || it == 'x' || it == '*' }) k.endsWith(m) else m == k
    }

    private val stop = setOf("fund", "plan", "the", "of", "and", "direct", "regular", "growth", "option", "scheme", "mutual", "-")

    /** How many meaningful words of a scheme name appear in the message's scheme text. */
    fun nameScore(messageScheme: String?, schemeName: String): Int {
        if (messageScheme == null) return 0
        val words = { s: String -> s.lowercase().split(Regex("""[^a-z0-9]+""")).filter { it.length > 1 && it !in stop }.toSet() }
        val a = words(messageScheme)
        val b = words(schemeName)
        return a.count { it in b }
    }
}
