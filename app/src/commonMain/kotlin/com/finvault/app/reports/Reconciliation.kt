package com.finvault.app.reports

import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.platform.toLocalDate

internal enum class Match(val label: String) {
    REFERENCE("Reference matched"), UNIQUE("Date and amount matched"), AMBIGUOUS("Possible duplicate"),
    CONFLICT("Check reference"), MISSING("Missing"), HISTORICAL("Before tracking")
}

internal data class Comparison(val status: List<Match>, val unmatched: List<TransactionListItem>, val gap: Long?) {
    val matched = status.count { it == Match.UNIQUE || it == Match.REFERENCE }
    val eligible = status.count { it != Match.HISTORICAL }
}

internal fun Report.compare(
    transactions: List<TransactionListItem>, references: Map<String, String>, firstDay: String,
    ledgerAtClose: Long? = null
): Comparison {
    val results = MutableList(entries.size) { Match.HISTORICAL }
    val eligible = entries.indices.filter { entries[it].day >= firstDay }
    val from = eligible.minOfOrNull { entries[it].day } ?: return Comparison(results, emptyList(), null)
    val ledger = transactions.filter {
        it.type != "ADJUSTMENT" && (it.fromAccountId == subject || it.toAccountId == subject) &&
            it.occurredAt.toLocalDate().toString() in from..day
    }.groupBy { it.occurredAt.toLocalDate().toString() to if (it.fromAccountId == subject) -it.amountMinor else it.amountMinor }
    val used = mutableSetOf<String>()
    for ((key, indices) in eligible.groupBy { entries[it].day to entries[it].delta }) {
        val candidates = ledger[key].orEmpty()
        val byReference = candidates.groupBy { references[it.id]?.uppercase() }
        val lines = indices.groupBy { entries[it].reference?.uppercase() }
        for ((ref, group) in lines) {
            if (ref == null || group.size != 1) continue
            val exact = byReference[ref]?.singleOrNull() ?: continue
            results[group.single()] = Match.REFERENCE
            used.add(exact.id)
        }
        val remaining = candidates.filterNot { it.id in used }
        val pending = indices.filterNot { results[it] == Match.REFERENCE }
        for (i in pending) {
            val candidate = remaining.singleOrNull()
            results[i] = when {
                pending.size > 1 || remaining.size > 1 || (remaining.isEmpty() && candidates.isNotEmpty()) -> Match.AMBIGUOUS
                candidate == null -> Match.MISSING
                entries[i].reference != null && references[candidate.id] != null -> Match.CONFLICT
                else -> { used.add(candidate.id); Match.UNIQUE }
            }
        }
    }
    val closing = if (kind == ReportKind.CARD) {
        amounts["Statement due"]?.takeIf { (values["Statement date"] ?: day) == day }
    } else bankClosingBalance()
    val gap = if (ledgerAtClose != null && closing != null) ledgerAtClose - closing else null
    return Comparison(results, ledger.values.flatten().filterNot { it.id in used }, gap)
}

/** Resolve row order from balances, including newest-first bank exports. */
private fun Report.bankClosingBalance(): Long? {
    if (skipped != 0) return null
    val lastDay = entries.filter { it.day == day }
    if (lastDay.size <= 1) return lastDay.singleOrNull()?.balance
    fun consistent(rows: List<StatementLine>) = rows.zipWithNext().all { (before, after) ->
        before.balance != null && after.balance != null && before.balance + after.delta == after.balance
    }
    val ascending = consistent(lastDay)
    val descending = consistent(lastDay.asReversed())
    return when {
        ascending == descending -> null
        ascending -> lastDay.last().balance
        else -> lastDay.first().balance
    }
}
