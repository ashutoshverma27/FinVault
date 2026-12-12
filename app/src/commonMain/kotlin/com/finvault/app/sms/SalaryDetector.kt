package com.finvault.app.sms

import kotlin.math.abs
import com.finvault.app.platform.toLocalDate

/**
 * Money that arrives every month from an organisation is almost always salary, even when the
 * message never says so (employer emails, "NEFT from ACME TECHNOLOGIES PVT LTD"). Works from
 * the payer's name and the pattern; nothing leaves the phone.
 */
object SalaryDetector {

    data class Credit(
        val id: String,
        val title: String,
        val amountMinor: Long,
        val occurredAt: Long,
        val organizationHint: String? = null,
        val organizationDomain: String? = null,
        val organizationKeyOverride: String? = null,
        val organizationNameOverride: String? = null,
        val salaryEvidence: Boolean = false,
        val estimated: Boolean = false
    )

    data class MissingMonth(
        val organizationKey: String,
        val organizationName: String,
        val year: Int,
        val month: Int,
        val amountMinor: Long,
        val previousAt: Long
    )

    private val organisation = Regex(
        """(?i)\b(pvt|private|ltd|limited|llp|llc|inc|corp|corporation|technologies|technology|tech|solutions|services|systems|software|softwares|consulting|consultancy|infotech|infosystems|labs|global|enterprises|industries|group|company|payroll|hr|networks|digital|analytics|ventures|studios|education|university|institute|hospital|school|foundation|trust|associates|partners|consultants|outsourcing|logistics|motors|pharma|healthcare|retail|foods|media|communications)\b"""
    )

    /** Payers that send regular money which is not pay. */
    private val notSalary = Regex(
        """(?i)\b(bank|interest|dividend|cashback|refund|reward|rewards|mutual fund|amc|zerodha|groww|upstox|kuvera|paytm|phonepe|gpay|google pay|amazon pay|insurance|lic|rent|emi|loan|gst|tax|income tax|reversal|reversed)\b"""
    )

    private const val DAY = 86_400_000L

    fun looksLikeOrganisation(payerTitle: String): Boolean {
        val name = payerTitle.replace(Regex("(?i)^from\\s+"), "").trim()
        return organisation.containsMatchIn(name) && !notSalary.containsMatchIn(name)
    }

    /** Ids of the credits that form a monthly payment from one organisation. */
    fun salaryCredits(credits: List<Credit>): Set<String> {
        val result = mutableSetOf<String>()
        credits.filterNot { it.estimated }
            .filter { it.salaryEvidence && organization(it) != null }
            .forEach { result += it.id }
        val groups = credits.filterNot { it.estimated }
            .mapNotNull { credit -> organization(credit)?.let { it.key to credit } }
            .groupBy({ it.first }, { it.second })
        for ((key, group) in groups) {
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
            // Once a monthly pair proves the employer's cadence, keep matching
            // similarly sized credits from that employer across up to two missed months.
            var changed: Boolean
            do {
                changed = false
                similar.zipWithNext().forEach { (a, b) ->
                    val aDate = a.occurredAt.toLocalDate()
                    val bDate = b.occurredAt.toLocalDate()
                    val monthDistance = (bDate.year - aDate.year) * 12 + bDate.month.ordinal - aDate.month.ordinal
                    if (monthDistance in 1..3 && (a.id in result || b.id in result)) {
                        changed = result.add(a.id) || changed
                        changed = result.add(b.id) || changed
                    }
                }
            } while (changed)
        }
        return result
    }

    /**
     * Fills only one or two missing months enclosed by real credits from the same
     * organization. A monthly pair must already establish the salary pattern, or
     * both enclosing credits must explicitly be salary. The latest real credit
     * before the gap supplies the amount; estimated rows never become evidence.
     */
    fun missingMonthlyCredits(credits: List<Credit>): List<MissingMonth> {
        val actual = credits.filterNot { it.estimated }
        val recurringIds = salaryCredits(actual)
        val grouped = actual.mapNotNull { credit -> organization(credit)?.let { org -> org.key to (credit to org) } }
            .groupBy({ it.first }, { it.second })
        val occupied = credits.mapNotNull { credit ->
            organization(credit)?.let { org ->
                val date = credit.occurredAt.toLocalDate()
                org.key to (date.year * 12 + date.month.ordinal)
            }
        }.toSet()

        val missing = mutableListOf<MissingMonth>()
        for ((_, rows) in grouped) {
            val sorted = rows.sortedBy { it.first.occurredAt }
            val recurringInOrganization = sorted.count { (credit, _) -> credit.id in recurringIds }
            val hasMonthlyPattern = recurringInOrganization >= 2
            val monthsWithCredits = sorted.mapTo(mutableSetOf()) { (credit, _) ->
                val date = credit.occurredAt.toLocalDate()
                date.year * 12 + date.month.ordinal
            }
            val evidenceCount = sorted.count { (credit, _) -> credit.salaryEvidence || credit.id in recurringIds }
            if (evidenceCount < 2) continue

            for ((before, after) in sorted.zipWithNext()) {
                val prior = before.first
                val later = after.first
                val priorDate = prior.occurredAt.toLocalDate()
                val laterDate = later.occurredAt.toLocalDate()
                val priorMonth = priorDate.year * 12 + priorDate.month.ordinal
                val laterMonth = laterDate.year * 12 + laterDate.month.ordinal
                val monthDistance = laterMonth - priorMonth
                if (monthDistance !in 2..3) continue
                if (abs(later.amountMinor - prior.amountMinor) > prior.amountMinor * 0.4) continue
                val priorConfirmed = prior.salaryEvidence || prior.id in recurringIds
                val laterConfirmed = later.salaryEvidence || hasMonthlyPattern
                if (!priorConfirmed || !laterConfirmed) continue
                val laterOrg = after.second
                for (offset in 1 until monthDistance) {
                    val monthIndex = priorMonth + offset
                    val year = monthIndex / 12
                    val month = monthIndex % 12 + 1
                    if (monthIndex in monthsWithCredits) continue
                    val identity = laterOrg
                    if ((identity.key to monthIndex) in occupied) continue
                    missing += MissingMonth(
                        organizationKey = identity.key,
                        organizationName = identity.name,
                        year = year,
                        month = month,
                        amountMinor = prior.amountMinor,
                        previousAt = prior.occurredAt
                    )
                }
            }
        }
        return missing.distinctBy { "${it.organizationKey}:${it.year}:${it.month}" }
    }

    private data class Organization(val key: String, val name: String)

    private val personalEmailDomains = setOf(
        "gmail.com", "googlemail.com", "yahoo.com", "yahoo.in", "outlook.com", "hotmail.com",
        "live.com", "icloud.com", "me.com", "aol.com", "proton.me", "protonmail.com", "rediffmail.com"
    )
    private val organizationDescriptors = setOf(
        "from", "the", "private", "pvt", "ltd", "limited", "llp", "llc", "inc", "corp", "corporation",
        "technologies", "technology", "tech", "solutions", "services", "systems", "software", "consulting",
        "consultancy", "infotech", "infosystems", "labs", "global", "enterprises", "industries", "group",
        "company", "payroll", "hr", "networks", "digital", "analytics", "ventures", "studios", "education",
        "university", "institute", "hospital", "school", "foundation", "trust", "associates", "partners",
        "consultants", "outsourcing", "logistics", "motors", "pharma", "healthcare", "retail", "foods", "media",
        "communications"
    )

    private fun organization(credit: Credit): Organization? {
        credit.organizationKeyOverride?.let { key ->
            return Organization(key, credit.organizationNameOverride ?: credit.title)
        }
        val name = listOfNotNull(credit.organizationHint, credit.title)
            .firstOrNull(::looksLikeOrganisation)
        if (name != null) {
            val brand = brand(name) ?: return null
            return Organization("org:$brand", name.replace(Regex("(?i)^from\\s+"), "").trim())
        }
        val domain = credit.organizationDomain?.lowercase()?.substringBefore('/')?.trim('.') ?: return null
        if (domain in personalEmailDomains || domain.isBlank()) return null
        val labels = domain.split('.').filter { it.isNotBlank() }
        if (labels.size < 2) return null
        val suffix = labels.takeLast(2).joinToString(".")
        val rootDomain = if (suffix in setOf("co.in", "com.in", "co.uk", "com.au", "co.nz")) {
            labels.takeLast(3).joinToString(".")
        } else suffix
        val brand = brand(rootDomain.substringBeforeLast('.'))
            ?: rootDomain.substringBeforeLast('.').replace(Regex("[^a-z0-9]"), "").let(::trimOrganizationSuffix)
        if (brand.length < 3) return null
        return Organization("org:$brand", brand.replaceFirstChar { it.uppercase() })
    }

    private fun brand(name: String): String? = name.lowercase()
        .split(Regex("[^a-z0-9]+"))
        .firstOrNull { it.length >= 3 && it !in organizationDescriptors }
        ?.let(::trimOrganizationSuffix)
        ?.takeIf { it.length >= 3 }

    private fun trimOrganizationSuffix(raw: String): String = listOf(
        "technologies", "technology", "solutions", "services", "systems", "software", "consulting", "consultancy",
        "infotech", "infosystems", "corporation", "limited", "company", "industries", "enterprises", "networks",
        "communications", "consultants", "outsourcing", "healthcare", "logistics", "ventures", "studios", "global",
        "private", "pvt", "ltd", "llp", "llc", "inc", "corp"
    ).firstNotNullOfOrNull { suffix -> raw.removeSuffix(suffix).takeIf { raw.endsWith(suffix) && it.length >= 3 } } ?: raw
}
