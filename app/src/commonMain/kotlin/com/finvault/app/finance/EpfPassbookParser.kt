package com.finvault.app.finance

import kotlinx.datetime.LocalDate

/**
 * Reads the text of an EPFO member passbook PDF (passbook.epfindia.gov.in).
 *
 * Each money row ends with three amounts: Employee share, Employer share, Pension (EPS).
 * The balance is the "Closing Balance" row if there is one; otherwise the opening balance
 * plus interest and contributions, minus withdrawals.
 */
object EpfPassbookParser {

    data class Passbook(
        val memberId: String?,
        val establishment: String?,
        val employeeMinor: Long,
        val employerMinor: Long,
        val pensionMinor: Long,
        val asOf: LocalDate?,
        /** Shares from the latest monthly contribution, used to keep the estimate growing. */
        val monthlyEmployeeMinor: Long,
        val monthlyEmployerMinor: Long,
        val monthlyPensionMinor: Long,
        /** Each money row: what incremental tracking de-duplicates and reconciles. */
        val entries: List<Entry> = emptyList()
    )

    /** One passbook row. Amounts are positive; [type] gives the direction. */
    data class Entry(
        val date: LocalDate,
        /** "2026-11" for a contribution's due (wage) month. */
        val wageMonth: String?,
        /** CONTRIBUTION, INTEREST, TRANSFER_IN, TRANSFER_OUT, WITHDRAWAL */
        val type: String,
        val employeeMinor: Long,
        val employerMinor: Long,
        val pensionMinor: Long
    )

    private val DUE_MONTH = Regex("""(?i)due[- ]?month\s*[:\-]?\s*(\d{2})[-/]?(\d{4})""")
    private val WAGE_MONTH = Regex("""^([A-Za-z]{3})[-/ ](\d{4})\b""")

    private fun wageMonthOf(line: String): String? {
        DUE_MONTH.find(line)?.let { m -> return "${m.groupValues[2]}-${m.groupValues[1]}" }
        WAGE_MONTH.find(line)?.let { m ->
            val month = com.finvault.app.platform.MONTH_NAMES.indexOfFirst { it.take(3).equals(m.groupValues[1], ignoreCase = true) } + 1
            if (month > 0) return "${m.groupValues[2]}-${month.toString().padStart(2, '0')}"
        }
        return null
    }

    private val THREE_AMOUNTS = Regex("""(-?[\d,]+(?:\.\d{1,2})?)\s+(-?[\d,]+(?:\.\d{1,2})?)\s+(-?[\d,]+(?:\.\d{1,2})?)\s*$""")
    private val MEMBER_ID = Regex("""\b([A-Z]{5}\d{17})\b""")
    private val ESTABLISHMENT = Regex("""Establishment\s*(?:ID\s*/\s*Name|Name)\s*[:\-]?\s*(?:[A-Z]{5}\d{7,10}\s*/\s*)?([^\n]+)""", RegexOption.IGNORE_CASE)
    private val DATE = Regex("""\b(\d{2})[-/](\d{2})[-/](\d{4})\b""")

    fun parse(text: String, today: LocalDate = com.finvault.app.platform.today()): Passbook {
        var opening: LongArray? = null
        var closing: LongArray? = null
        var closingDate: LocalDate? = null
        val running = LongArray(3)
        var latestContribution: LongArray? = null
        var latestDate: LocalDate? = null
        val entries = mutableListOf<Entry>()
        fun entry(type: String, date: LocalDate?, line: String, amounts: LongArray) {
            if (date != null) entries += Entry(date, wageMonthOf(line), type, kotlin.math.abs(amounts[0]), kotlin.math.abs(amounts[1]), kotlin.math.abs(amounts[2]))
        }

        text.lines().forEach { raw ->
            val line = raw.trim()
            val amounts = THREE_AMOUNTS.find(line)?.groupValues?.drop(1)?.map(::toMinor)?.toLongArray() ?: return@forEach
            val lower = line.lowercase()
            val date = DATE.findAll(line).lastOrNull()?.let(::toDate)
            when {
                lower.startsWith("total") || "grand total" in lower -> Unit
                "closing balance" in lower -> { closing = amounts; closingDate = date }
                lower.startsWith("ob ") || "opening balance" in lower || lower.startsWith("ob int") -> {
                    opening = amounts
                    if (date != null) latestDate = maxOf(latestDate ?: date, date)
                }
                "int. updated" in lower || "interest" in lower -> {
                    add(running, amounts)
                    entry("INTEREST", DATE.find(line)?.let(::toDate) ?: date, line, amounts)
                    if (date != null) latestDate = maxOf(latestDate ?: date, date)
                }
                " dr " in " $lower " || "claim" in lower || "withdraw" in lower || "settlement" in lower -> {
                    add(running, amounts.map { -kotlin.math.abs(it) }.toLongArray())
                    entry(if ("transfer" in lower) "TRANSFER_OUT" else "WITHDRAWAL", DATE.find(line)?.let(::toDate) ?: date, line, amounts)
                    if (date != null) latestDate = maxOf(latestDate ?: date, date)
                }
                "cont." in lower || "contribution" in lower || " cr " in " $lower " || "transfer" in lower -> {
                    add(running, amounts)
                    val txDate = DATE.find(line)?.let(::toDate)
                    entry(if ("transfer" in lower) "TRANSFER_IN" else "CONTRIBUTION", txDate ?: date, line, amounts)
                    if (txDate != null && (latestDate == null || txDate >= latestDate!!)) {
                        latestDate = txDate
                        if ("transfer" !in lower) latestContribution = amounts
                    } else if (latestContribution == null && "transfer" !in lower) latestContribution = amounts
                }
            }
        }

        val total = closing ?: LongArray(3) { (opening?.get(it) ?: 0L) + running[it] }
        require(opening != null || closing != null || running.any { it != 0L }) {
            "No EPF balances found. Download the member passbook PDF from passbook.epfindia.gov.in."
        }
        // A running-year passbook prints "Closing Balance as on 31/03/<year end>", a future date: its
        // balance is as of the latest entry, so that's the as-of date.
        val closedOn = closingDate?.takeIf { it <= today }
        val asOf = if (closing != null && (latestDate == null || closedOn != null && closedOn >= latestDate!!)) closedOn ?: latestDate else latestDate
        return Passbook(
            memberId = MEMBER_ID.find(text)?.groupValues?.get(1),
            establishment = ESTABLISHMENT.find(text)?.groupValues?.get(1)?.trim()?.take(60)?.ifBlank { null },
            employeeMinor = total[0],
            employerMinor = total[1],
            pensionMinor = total[2],
            asOf = asOf,
            monthlyEmployeeMinor = latestContribution?.get(0) ?: 0,
            monthlyEmployerMinor = latestContribution?.get(1) ?: 0,
            monthlyPensionMinor = latestContribution?.get(2) ?: 0,
            entries = entries
        )
    }

    private fun add(into: LongArray, amounts: LongArray) { for (i in 0..2) into[i] += amounts[i] }

    private fun toMinor(text: String): Long {
        val clean = text.replace(",", "")
        val negative = clean.startsWith("-")
        val (whole, fraction) = clean.removePrefix("-").split(".").let { it[0] to (it.getOrNull(1) ?: "") }
        val minor = whole.ifEmpty { "0" }.toLong() * 100 + fraction.padEnd(2, '0').take(2).toLong()
        return if (negative) -minor else minor
    }

    private fun toDate(m: MatchResult): LocalDate? = runCatching {
        LocalDate(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt())
    }.getOrNull()
}
