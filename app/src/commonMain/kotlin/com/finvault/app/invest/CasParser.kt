package com.finvault.app.invest

import kotlin.math.abs
import kotlin.math.roundToLong


/** A holding read from a CAS statement's text. */
data class CasHolding(
    val isin: String,
    val name: String,
    /** MF or STOCK */
    val assetType: String,
    val units: Double,
    val price: Double,
    val priceDate: String
)

/**
 * Reads holdings out of the text of a Consolidated Account Statement.
 *
 *  - CAMS / KFintech / MF Central detailed CAS: each scheme block has
 *    "... - ISIN: INF179K01VQ8 ..." followed later by
 *    "Closing Unit Balance: 1,234.567  NAV on 24-Nov-2026: INR 456.789".
 *  - CDSL / NSDL CAS and summary statements: one row per holding with the
 *    ISIN and numbers where quantity x price ~= value.
 *
 * Mutual fund ISINs start with "INF"; equity ISINs with "INE".
 */
object CasParser {

    private val etfName = Regex("""(?i)\betf\b|bees\b|exchange traded""")
    private val fundOfFunds = Regex("""(?i)\bfo\s?f\b|fund of funds?""")

    /** Exchange-traded fund (listed like a stock): "Nippon India ETF Nifty BeES". An ETF fund-of-funds is a mutual fund. */
    fun isEtf(name: String): Boolean = etfName.containsMatchIn(name) && !fundOfFunds.containsMatchIn(name)


    private val isinPattern = Regex("""\b(IN[EF][A-Z0-9]{9})\b""")
    private val closingUnitsPattern = Regex("""(?i)closing\s+unit\s+balance\s*:?\s*([0-9][0-9,]*\.?[0-9]*)""")
    private val navPattern = Regex("""(?i)\bNAV\s+on\s+([0-9]{1,2}[-/ ][A-Za-z0-9]{2,3}[-/ ][0-9]{2,4})\s*:?\s*(?:INR|Rs\.?|₹)?\s*([0-9][0-9,]*\.?[0-9]*)""")
    private val numberPattern = Regex("""(?<![A-Za-z0-9])([0-9]{1,3}(?:,[0-9]{2,3})+(?:\.[0-9]+)?|[0-9]+(?:\.[0-9]+)?)(?![A-Za-z0-9])""")
    private val asOnPattern = Regex("""(?i)\bas on\s+([0-9]{1,2}[-/ ](?:[A-Za-z]{3}|[0-9]{2})[-/ ][0-9]{4})""")
    private val rowEndPattern = Regex("""(?i)portfolio value|dp name|total value|grand total|\bpage \d|statement of|holding statement""")
    private val datePattern = Regex("""\b([0-9]{1,2}[-/ ](?:[A-Za-z]{3}|[0-9]{2})[-/ ][0-9]{4})\b""")

    fun parse(text: String): List<CasHolding> {
        val detailed = parseDetailedMf(text)
        val rows = parseRows(text).filter { row -> detailed.none { it.isin == row.isin } }
        return merge(detailed) + rows.filter { it.units > 0.0005 }
    }

    /** Same ISIN in several folios / demat accounts: add the units up. */
    private fun merge(items: List<CasHolding>): List<CasHolding> =
        items.groupBy { it.isin }.map { (_, list) ->
            list.first().copy(units = list.sumOf { it.units })
        }.filter { it.units > 0.0005 }

    private fun parseDetailedMf(text: String): List<CasHolding> {
        val result = mutableListOf<CasHolding>()
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var isin: String? = null
        var name = ""
        var units: Double? = null

        for ((index, line) in lines.withIndex()) {
            val isinMatch = isinPattern.find(line)
            if (isinMatch != null && isinMatch.value.startsWith("INF") && line.contains("ISIN", ignoreCase = true)) {
                isin = isinMatch.value
                name = schemeName(line, lines.getOrNull(index - 1))
                units = null
            }
            closingUnitsPattern.find(line)?.let { units = toDouble(it.groupValues[1]) }
            val nav = navPattern.find(line)
            val currentIsin = isin
            val currentUnits = units
            if (nav != null && currentIsin != null && currentUnits != null) {
                val price = toDouble(nav.groupValues[2])
                if (price != null) {
                    result += CasHolding(currentIsin, name, "MF", currentUnits, price, nav.groupValues[1])
                }
                isin = null
                units = null
            }
        }
        return result
    }

    private fun schemeName(line: String, previous: String?): String {
        var name = line.substringBefore("ISIN", line).trim().trimEnd('-', ' ', '(')
        // "B205RG-HDFC Balanced Advantage Fund - Direct Growth" -> drop the scheme code.
        name = name.replace(Regex("""^[A-Z0-9]{2,10}-"""), "").trim()
        if (name.length < 4 && previous != null) name = previous
        return name.take(80)
    }

    /**
     * Holding rows from NSDL / CDSL / summary statements, e.g.
     * "INE002A01018 RELIANCE INDUSTRIES LTD 10.00 10 1,234.50 12,345.00".
     * PDF text often wraps a row over several lines or puts the ISIN after the
     * name, so each holding is read from its ISIN up to the next ISIN, ignoring
     * line breaks. If an ISIN appears more than once (holdings table and a
     * transactions section), the largest holding row is kept.
     */
    private fun parseRows(text: String): List<CasHolding> {
        val flat = text.replace(Regex("""\s+"""), " ")
        val statementDate = asOnPattern.find(flat)?.groupValues?.get(1)
            ?: datePattern.find(flat)?.groupValues?.get(1).orEmpty()
        val isins = isinPattern.findAll(flat).toList()
        val best = LinkedHashMap<String, CasHolding>()

        isins.forEachIndexed { i, isinMatch ->
            val isin = isinMatch.value
            val start = isinMatch.range.last + 1
            val end = minOf(isins.getOrNull(i + 1)?.range?.first ?: flat.length, start + 400)
            if (end <= start) return@forEachIndexed
            // Stop at the account total / next section so "Portfolio Value ₹ 94,454.94" isn't read as a row value.
            val window = flat.substring(start, end).let { w ->
                rowEndPattern.find(w)?.let { w.substring(0, it.range.first) } ?: w
            }
            // Face values inside the security name ("RS. 5/-", "RE. 1/-") are not quantities.
            val numberMatches = numberPattern.findAll(window).filter { m ->
                !window.startsWith("/-", m.range.last + 1) && !window.startsWith("/", m.range.last + 1)
            }.toList()
            if (numberMatches.isEmpty()) return@forEachIndexed
            val numbers = numberMatches.mapNotNull { toDouble(it.value) }.take(14)
            if (numbers.size < 3) return@forEachIndexed
            val match = quantityTimesPrice(numbers) ?: return@forEachIndexed

            // Name: text right after the ISIN, or the text before it if the ISIN column comes last.
            val after = window.substring(0, numberMatches.first().range.first)
            val before = flat.substring(maxOf(isins.getOrNull(i - 1)?.range?.last?.plus(1) ?: 0, isinMatch.range.first - 80), isinMatch.range.first).replace(numberPattern, " ")
            val name = (after.takeIf { it.count(Char::isLetter) >= 3 } ?: before)
                .replace(Regex("""[#*|:]"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .take(80)
                .ifBlank { isin }

            val holding = CasHolding(
                isin = isin,
                name = name,
                assetType = if (isin.startsWith("INF") && !isEtf(name)) "MF" else "STOCK",
                units = match.first,
                price = match.second,
                priceDate = statementDate
            )
            val existing = best[isin]
            if (existing == null || holding.units * holding.price > existing.units * existing.price) best[isin] = holding
        }
        return best.values.toList()
    }

    // ------------------------------------------------------------ statement + transactions

    data class CasTxn(
        val date: kotlinx.datetime.LocalDate,
        val description: String,
        /** PURCHASE, SIP, REDEMPTION, SWITCH_IN, SWITCH_OUT, DIV_REINVEST, BONUS, TRANSFER_IN, TRANSFER_OUT */
        val type: String,
        val amountMinor: Long?,
        /** Positive; [type] gives the direction. */
        val units: Double,
        val nav: Double?,
        val balanceAfter: Double?
    )

    data class CasScheme(
        val folio: String?,
        val isin: String,
        val name: String,
        val openingUnits: Double?,
        val closingUnits: Double,
        val nav: Double?,
        val navDate: kotlinx.datetime.LocalDate?,
        val txns: List<CasTxn>
    )

    data class CasStatement(
        val periodStart: kotlinx.datetime.LocalDate?,
        val periodEnd: kotlinx.datetime.LocalDate?,
        val schemes: List<CasScheme>
    )

    private val periodPattern = Regex(
        """(?i)\b([0-9]{1,2}[-/ ](?:[A-Za-z]{3,9}|[0-9]{2})[-/ ][0-9]{4})\s*(?:to|till|-|–)\s*([0-9]{1,2}[-/ ](?:[A-Za-z]{3,9}|[0-9]{2})[-/ ][0-9]{4})\b"""
    )
    private val folioPattern = Regex("""(?i)\bfolio\s*(?:no\.?|number)?\s*[:.]?\s*([0-9][0-9 /]{2,24}[0-9])""")
    private val openingUnitsPattern = Regex("""(?i)opening\s+unit\s+balance\s*:?\s*([0-9][0-9,]*\.?[0-9]*)""")
    private val txnDatePattern = Regex("""^([0-9]{2}[-/](?:[A-Za-z]{3}|[0-9]{2})[-/][0-9]{4})\s+(.*)$""")
    private val signedNumber = Regex("""\(?-?[0-9][0-9,]*\.[0-9]+\)?|\(?-?[0-9]{1,3}(?:,[0-9]{2,3})+\)?""")

    /** Day the CAS balances are as of: the period end ("01-Nov-2026 To 30-Nov-2026" → 30 Nov). */
    fun statementPeriod(text: String): Pair<kotlinx.datetime.LocalDate?, kotlinx.datetime.LocalDate?> {
        val m = periodPattern.find(text.replace(Regex("""\s+"""), " ")) ?: return null to null
        return parseCasDate(m.groupValues[1]) to parseCasDate(m.groupValues[2])
    }

    /** "30-Nov-2026", "30/11/2026", "30 Nov 2026", "30-November-2026". */
    fun parseCasDate(text: String): kotlinx.datetime.LocalDate? {
        val parts = text.trim().split(Regex("[-/ ]")).filter { it.isNotEmpty() }
        if (parts.size != 3) return null
        val day = parts[0].toIntOrNull() ?: return null
        val year = parts[2].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: com.finvault.app.platform.MONTH_NAMES
            .indexOfFirst { it.take(3).equals(parts[1].take(3), ignoreCase = true) }.takeIf { it >= 0 }?.plus(1) ?: return null
        return runCatching { kotlinx.datetime.LocalDate(year, month, day) }.getOrNull()
    }

    /** Transaction type from a CAS / RTA description. */
    fun txnType(description: String, outflow: Boolean): String? {
        val d = description.lowercase()
        return when {
            "stamp duty" in d || "stt" == d.trim() || "tds" in d -> null
            "switch" in d && (outflow || "out" in d || "switched out" in d) -> "SWITCH_OUT"
            "switch" in d -> "SWITCH_IN"
            Regex("redemption|redeem|repurchase|withdraw|\\bswp\\b").containsMatchIn(d) -> "REDEMPTION"
            Regex("reinvest|idcw.*re-?invest|dividend").containsMatchIn(d) && !outflow -> "DIV_REINVEST"
            "bonus" in d -> "BONUS"
            Regex("transfer.?in|transmission in").containsMatchIn(d) -> "TRANSFER_IN"
            Regex("transfer.?out|transmission out").containsMatchIn(d) -> "TRANSFER_OUT"
            Regex("\\bsip\\b|systematic").containsMatchIn(d) && !outflow -> "SIP"
            Regex("purchase|allot|nfo|investment").containsMatchIn(d) && !outflow -> "PURCHASE"
            outflow -> "REDEMPTION"
            else -> null
        }
    }

    /**
     * Folio + scheme blocks of a detailed CAMS / KFintech / MF Central CAS, with their transactions:
     * "Folio No: 1234567 / 89" … "<scheme> - ISIN: INF…" … "Opening Unit Balance: 100.000"
     * "02-Dec-2026 Systematic Investment Purchase 3,500.00 19.419 180.2340 119.419" …
     * "Closing Unit Balance: 119.419 NAV on 30-Nov-2026: INR 181.10".
     * Amount / units of redemptions are often in brackets.
     */
    fun parseStatement(text: String): CasStatement {
        val (start, end) = statementPeriod(text)
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val schemes = mutableListOf<CasScheme>()
        var folio: String? = null
        var isin: String? = null
        var name = ""
        var opening: Double? = null
        var units: Double? = null
        var txns = mutableListOf<CasTxn>()

        for ((index, line) in lines.withIndex()) {
            folioPattern.find(line)?.let { folio = it.groupValues[1].replace(" ", "") }
            val isinMatch = isinPattern.find(line)
            if (isinMatch != null && isinMatch.value.startsWith("INF") && line.contains("ISIN", ignoreCase = true)) {
                isin = isinMatch.value
                name = schemeName(line, lines.getOrNull(index - 1))
                opening = null; units = null; txns = mutableListOf()
                continue
            }
            if (isin == null) continue
            openingUnitsPattern.find(line)?.let { opening = toDouble(it.groupValues[1]) }
            txnRow(line)?.let { txns += it }
            closingUnitsPattern.find(line)?.let { units = toDouble(it.groupValues[1]) }
            val nav = navPattern.find(line)
            val closing = units
            if (closing != null && (nav != null || lines.getOrNull(index + 1)?.let { navPattern.containsMatchIn(it) } != true)) {
                schemes += CasScheme(
                    folio = folio, isin = isin!!, name = name, openingUnits = opening, closingUnits = closing,
                    nav = nav?.groupValues?.get(2)?.let(::toDouble), navDate = nav?.groupValues?.get(1)?.let(::parseCasDate),
                    txns = txns.toList()
                )
                isin = null; units = null; opening = null; txns = mutableListOf()
            }
        }
        return CasStatement(start, end, schemes)
    }

    /** One dated transaction row, or null (headers, stamp duty, text). */
    fun txnRow(line: String): CasTxn? {
        val m = txnDatePattern.find(line) ?: return null
        val date = parseCasDate(m.groupValues[1]) ?: return null
        val rest = m.groupValues[2]
        val numbers = signedNumber.findAll(rest).toList()
        if (numbers.size < 2) return null
        val description = rest.substring(0, numbers.first().range.first).trim().trimEnd('-', '*').trim()
        val values = numbers.map { n ->
            val t = n.value
            val negative = t.startsWith("(") || t.startsWith("-")
            val v = t.trim('(', ')', '-').replace(",", "").toDoubleOrNull() ?: return null
            if (negative) -v else v
        }
        // Amount, Units, NAV, Unit balance (last column may be missing).
        val (amount, unitsSigned, nav, balance) = when {
            values.size >= 4 -> values.takeLast(4).let { Quad(it[0], it[1], it[2], it[3]) }
            values.size == 3 -> Quad(values[0], values[1], values[2], null)
            else -> Quad(values[0], values[1], null, null)
        }
        if (nav != null && nav > 0 && abs(abs(amount) - abs(unitsSigned) * nav) > maxOf(2.0, abs(amount) * 0.02)) {
            // Columns didn't line up as amount / units / NAV: not a unit transaction row.
            return null
        }
        if (abs(unitsSigned) < 0.0005) return null
        val outflow = unitsSigned < 0 || amount < 0
        val type = txnType(description, outflow) ?: return null
        return CasTxn(date, description.take(80), type, (abs(amount) * 100).roundToLong(), abs(unitsSigned), nav, balance)
    }

    private data class Quad(val a: Double, val b: Double, val c: Double?, val d: Double?)

    /** Equity ISINs present in the text (to tell "no stocks" apart from "stocks not readable"). */
    fun stockIsinCount(text: String): Int =
        isinPattern.findAll(text).map { it.value }.filter { it.startsWith("INE") }.distinct().count()

    /** Finds quantity and price among the numbers such that quantity x price ~= one of the later values. */
    private fun quantityTimesPrice(numbers: List<Double>): Pair<Double, Double>? {
        for (v in numbers.indices.reversed()) {
            val value = numbers[v]
            if (value <= 0) continue
            for (q in 0 until v) for (p in 0 until v) {
                if (q == p) continue
                val qty = numbers[q]
                val price = numbers[p]
                if (qty <= 0 || price <= 0) continue
                if (kotlin.math.abs(qty * price - value) <= maxOf(1.0, value * 0.005)) return qty to price
            }
        }
        return null
    }

    private fun toDouble(text: String): Double? = text.replace(",", "").trimEnd('.').toDoubleOrNull()

    fun normaliseIsin(isin: String) = isin.trim().uppercase()
}
