package com.finvault.app.sms

import kotlin.math.abs

/**
 * Money that arrives every month from an organisation is almost always salary, even when the
 * message never says so (employer emails, "NEFT from ACME TECHNOLOGIES PVT LTD"). Works from
 * the payer's name and the pattern; nothing leaves the phone.
 */
object SalaryDetector {

    data class Credit(val id: String, val title: String, val amountMinor: Long, val occurredAt: Long)

    private val organisation = Regex(
        """(?i)\b(pvt|private|ltd|limited|llp|llc|inc|corp|corporation|technologies|technology|tech|solutions|services|systems|software|softwares|consulting|consultancy|infotech|infosystems|labs|global|enterprises|industries|group|company|payroll|hr|networks|digital|analytics|ventures|studios|education|university|institute|hospital|school|foundation|trust|associates|partners|consultants|outsourcing|logistics|motors|pharma|healthcare|retail|foods|media|communications)\b"""
    )

    /** Payers that send regular money which is not pay. */
    private val notSalary = Regex(
        """(?i)\b(bank|interest|dividend|cashback|refund|reward|rewards|mutual fund|amc|zerodha|groww|upstox|kuvera|paytm|phonepe|gpay|google pay|amazon pay|insurance|lic|rent|emi|loan|gst|tax|income tax|reversal|reversed)\b"""
    )

    private const val DAY = 86_400_000L

    fun looksLikeOrganisation(payerTitle: String): Boolean {
        val name = payerTitle.removePrefix("From ").trim()
        return organisation.containsMatchIn(name) && !notSalary.containsMatchIn(name)
    }

    /** Ids of the credits that form a monthly payment from one organisation. */
    fun salaryCredits(credits: List<Credit>): Set<String> {
        val result = mutableSetOf<String>()
        val groups = credits.filter { looksLikeOrganisation(it.title) }
            .groupBy { MerchantKey.fromTitle(it.title) ?: return@groupBy null }
        for ((key, group) in groups) {
            if (key == null) continue
            val sorted = group.sortedBy { it.occurredAt }
            if (sorted.size < 2) continue
            val amounts = sorted.map { it.amountMinor }.sorted()
            val median = amounts[amounts.size / 2]
            val similar = sorted.filter { abs(it.amountMinor - median) <= median * 0.4 }
            if (similar.size < 2) continue
            // Monthly: consecutive credits 24-40 days apart (allows a weekend or holiday shift).
            val monthly = similar.zipWithNext().filter { (a, b) -> (b.occurredAt - a.occurredAt) in 24 * DAY..40 * DAY }
            if (monthly.isEmpty()) continue
            monthly.forEach { (a, b) -> result += a.id; result += b.id }
        }
        return result
    }
}
