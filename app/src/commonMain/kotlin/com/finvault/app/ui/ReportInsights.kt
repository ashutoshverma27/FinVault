package com.finvault.app.ui

import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.platform.formatDecimal
import com.finvault.app.reports.Report
import com.finvault.app.reports.ReportKind
import com.finvault.app.reports.exposures
import com.finvault.app.platform.plusDays
import kotlinx.datetime.LocalDate
import kotlin.math.abs
import kotlin.math.roundToLong

internal fun percent(value: Double) = formatDecimal(value, 2) + "%"

internal fun Report.findings(reports: List<Report>, rows: List<TransactionListItem>): List<String> = buildList {
    val previous = reports.filter { it.kind == kind && it.subject == subject && it.day < day }.maxByOrNull { it.day }
    val limit = amounts["Limit"]
    val used = amounts["Outstanding"]
    if (limit != null && limit > 0 && used != null) {
        add("Utilisation ${percent(100.0 * used / limit)} · ${formatInr(limit - used)} remaining")
    }
    if ((amounts["Overdue"] ?: 0L) > 0) add("Check the overdue balance with your lender")
    val score = values["Score"]?.toIntOrNull()
    val lastScore = previous?.values?.get("Score")?.toIntOrNull()
    if (score != null && lastScore != null) add("Score change ${score - lastScore} since ${previous.day}")
    val gross = amounts["Gross pay"]
    val net = amounts["Net pay"]
    if (gross != null && net != null) {
        add("Gross to take-home difference ${formatInr(gross - net)}")
        val deducted = amounts["Deductions"]
        if (deducted != null && gross - deducted != net) add("Check deductions and reimbursements against net pay")
    }
    val units = values["Units"]?.replace(",", "")?.toDoubleOrNull()
    val bill = amounts["Bill"]
    if (units != null && units > 0 && bill != null) add("Including charges · ${formatInr((bill / units).roundToLong())} per unit")
    val principal = amounts["Principal"]
    val rate = values["Interest rate"]?.removeSuffix("%")?.toDoubleOrNull()
    if (principal != null && rate != null) {
        val interest = (principal * rate / 1200).roundToLong()
        add("Estimated next month’s interest ${formatInr(interest)}")
        amounts["EMI"]?.let { add("Estimated principal reduction ${formatInr(it - interest)}") }
    }
    if (kind == ReportKind.TAX) {
        val other = reports.filter { it.kind == kind && it.subject != subject && it.day == day }
        for (source in other) for ((field, amount) in amounts) {
            val compared = source.amounts[field] ?: continue
            if (amount != compared) add("$field differs by ${formatInr(abs(amount - compared))} from ${source.name}. Check source coverage.")
        }
    }
    val target = net ?: amounts["Total"] ?: bill
    if (target != null) {
        val matches = rows.count { it.type == (if (net != null) "INCOME" else "EXPENSE") &&
            it.amountMinor == target && it.occurredAt.toLocalDate().toString().take(7) == day.take(7) }
        add("$matches ledger entries of the same amount in ${day.take(7)}")
    }
    previous?.let { prior ->
        for ((field, amount) in amounts) {
            val old = prior.amounts[field] ?: continue
            if (old != amount) add("$field ${if (amount > old) "up" else "down"} ${formatInr(abs(amount - old))} since ${prior.day}")
        }
    }
}

internal fun spendingAnswer(query: String, rows: List<TransactionListItem>, activatedAt: Long, now: Long): String {
    val terms = query.lowercase().split(Regex("""[\s?.,]+""")).filterNot {
        it in setOf("", "how", "much", "did", "i", "spend", "spent", "on", "at", "for", "my", "in", "this", "month")
    }
    val month = now.toLocalDate().toString().take(7)
    val hits = rows.filter { row ->
        row.occurredAt in activatedAt..now && row.type in listOf("EXPENSE", "REFUND") &&
            row.occurredAt.toLocalDate().toString().startsWith(month) &&
            terms.all { it in "${row.title} ${row.categoryName.orEmpty()}".lowercase() }
    }
    val total = hits.sumOf { if (it.type == "REFUND") -it.amountMinor else it.amountMinor }
    return "${formatInr(total)} net spending · ${hits.size} entries this month"
}

internal fun InsightSources.reportInsights(today: LocalDate): List<MoneyInsight> = buildList {
    val latest = reports.filter { it.day <= today.toString() }.groupBy { it.kind to it.subject }
        .values.map { group -> group.maxBy { it.day } }
    val horizon = today.plusDays(30).toString()
    for (report in latest) {
        val source = "${report.name} · ${report.day}"
        for ((event, date) in report.values) {
            if (event !in listOf("Due", "Expiry", "Warranty", "Renewal") || date !in today.toString()..horizon) continue
            val amount = report.amounts["Bill"] ?: report.amounts["Premium"]
            val extra = amount?.let { " · ${formatInr(it)}" }.orEmpty()
            add(MoneyInsight(report.kind.label, "${report.name} · $event $date", "From $source$extra. Check the latest payment or renewal status.", urgent = true))
        }
        if (report.kind == ReportKind.CREDIT) {
            val overdue = report.amounts["Overdue"] ?: 0
            if (overdue > 0) add(MoneyInsight("Credit report", "${formatInr(overdue)} reported overdue", source, urgent = true))
            else report.findings(reports, transactions).firstOrNull()?.let { add(MoneyInsight("Credit report", it, source)) }
        }
        if (report.kind == ReportKind.LOAN) {
            val rate = report.values["Interest rate"]?.removeSuffix("%")?.toDoubleOrNull() ?: continue
            val repo = latest.filter { it.values.containsKey("Repo rate") && it.day <= report.day }.maxByOrNull { it.day } ?: continue
            val benchmark = repo.values["Repo rate"]?.removeSuffix("%")?.toDoubleOrNull() ?: continue
            add(MoneyInsight("Loan rate", "${report.name} · ${formatDecimal(rate - benchmark, 2)} percentage points from repo",
                "$source · ${percent(rate)} interest compared with ${percent(benchmark)} repo from ${repo.name} on ${repo.day}."))
        }
    }
    val funds = latest.filter { it.kind == ReportKind.FUND && holdings.any { h -> h.id == it.subject && h.valueMinor > 0 } }
    val date = funds.maxOfOrNull { it.day } ?: return@buildList
    val snapshots = funds.filter { it.day == date }
    val combined = exposures(holdings, snapshots).groupBy { it.isin }.values.filter { it.size > 1 }
        .maxByOrNull { group -> group.sumOf { it.amount } } ?: return@buildList
    val detail = combined.joinToString("\n") { "${it.via} · ${formatInr(it.amount)}" }
    add(MoneyInsight("Shared holdings", "${formatInr(combined.sumOf { it.amount })} in ${combined.first().name} across ${combined.size} positions",
        "Estimated from current values and ${snapshots.size} fund disclosures dated $date.\n$detail"))
}
