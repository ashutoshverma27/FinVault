package com.finvault.app.finance

/**
 * EPFO's contribution SMS: "Dear XXXXXXXX1234, your passbook balance against MHBAN0012345000001234
 * is Rs. 2,04,800/-. Contribution of Rs. 4,800/- for due month 112026 has been received."
 *
 * It reports what EPFO actually credited, but not the employee / employer split.
 */
object EpfoSmsParser {

    data class Contribution(
        val memberId: String?,
        /** "2026-11" */
        val wageMonth: String,
        val amountMinor: Long,
        /** Passbook balance EPFO quotes in the same SMS, if any. */
        val balanceMinor: Long?
    )

    private val epfo = Regex("""(?i)\bepfo\b|epfoho|\bepf\b|provident fund|\buan\b""")
    private val contribution = Regex("""(?i)contribution\s*(?:of)?\s*(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val dueMonth = Regex("""(?i)(?:due|wage)\s*month\s*[:\-]?\s*([0-9]{2})[-/]?([0-9]{4})""")
    private val balance = Regex("""(?i)balance\s*(?:against\s*\S+\s*)?(?:is|of|:)?\s*(?:rs\.?|inr|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val member = Regex("""\b([A-Z]{5}\d{17})\b""")

    fun parse(sender: String, text: String): Contribution? {
        if (!epfo.containsMatchIn(sender) && !epfo.containsMatchIn(text)) return null
        val flat = text.replace(Regex("""\s+"""), " ")
        val amount = contribution.find(flat)?.groupValues?.get(1)?.let(::minor) ?: return null
        val due = dueMonth.find(flat) ?: return null
        val month = due.groupValues[1].toInt()
        if (month !in 1..12) return null
        return Contribution(
            memberId = member.find(flat)?.value,
            wageMonth = "${due.groupValues[2]}-${due.groupValues[1]}",
            amountMinor = amount,
            balanceMinor = balance.find(flat)?.groupValues?.get(1)?.let(::minor)
        )
    }

    private fun minor(text: String): Long? = text.replace(",", "").toDoubleOrNull()?.let { kotlin.math.round(it * 100).toLong() }
}
