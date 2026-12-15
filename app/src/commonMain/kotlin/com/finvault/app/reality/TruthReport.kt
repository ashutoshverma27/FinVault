package com.finvault.app.reality

/** What the reality layer found when it compared its events with the ledger. Counts and ids only, no message text. */
data class TruthReport(
    val factsTotal: Int,
    val factsNotFinancial: Int,
    val eventsByKind: Map<String, Int>,
    val eventsByTrust: Map<String, Int>,
    val balanceProvenEvents: Int,
    val ledgerTransactions: Int,
    val ledgerWithoutEvent: Int,
    /** One ledger transaction that covers more than one event. */
    val ledgerCoversManyEvents: Int,
    /** One event the ledger split into several transactions (duplicates, or a transfer left in two halves). */
    val eventSplitInLedger: Int,
    val splitSamples: List<String>,
    /** "ledger type -> event kind" with counts, where they disagree. */
    val kindMismatches: Map<String, Int>,
    val personReceiptsAsIncomeCount: Int,
    val personReceiptsAsIncomeMinor: Long,
    val estimatesInLedgerCount: Int,
    val estimatesInLedgerMinor: Long,
    val redemptionsAsIncomeMinor: Long,
    val unpairedTransfers: Int,
    val blockedSelfTransfers: Int,
    val adjustmentTotalMinor: Long,
    val findingsByCause: Map<String, Int>,
    val ledgerCoverage: Double?,
    val eventCoverage: Double?,
    val investmentPurchases: Int,
    val investmentCostMinor: Long,
    val investmentLinked: Int,
    val investmentAmbiguous: Int,
    val investmentUnlinked: Int,
    val holdings: Int,
    val generatedAt: Long
) {
    fun render(): String = buildString {
        fun rupees(minor: Long) = "₹" + (minor / 100)
        appendLine("OwnWealth truth report (shadow: the ledger was not changed)")
        appendLine("Alerts read: $factsTotal (${factsNotFinancial} no longer accepted by the parser)")
        appendLine("Events: ${eventsByKind.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" }}")
        appendLine("Trust: ${eventsByTrust.entries.joinToString { "${it.key} ${it.value}" }}; balance-proven $balanceProvenEvents")
        appendLine("Ledger: $ledgerTransactions transactions, $ledgerWithoutEvent with no alert behind them (manual / estimated)")
        appendLine("Ledger rows covering more than one event: $ledgerCoversManyEvents")
        appendLine("Events split over several ledger rows (possible duplicates / unmerged transfers): $eventSplitInLedger" +
            splitSamples.takeIf { it.isNotEmpty() }?.let { " e.g. " + it.joinToString("; ") }.orEmpty())
        appendLine("Ledger type vs event kind disagreements: " +
            (kindMismatches.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" }.ifBlank { "none" }))
        appendLine("Money from a person counted as income: $personReceiptsAsIncomeCount (${rupees(personReceiptsAsIncomeMinor)})")
        appendLine("Estimated salary in the ledger: $estimatesInLedgerCount (${rupees(estimatesInLedgerMinor)})")
        appendLine("Investment redemptions / loan money counted as income: ${rupees(redemptionsAsIncomeMinor)}")
        appendLine("Transfers still waiting for their other half: $unpairedTransfers; possible transfers blocked because an account isn't proven yours: $blockedSelfTransfers")
        appendLine("Balance adjustments plugged into the ledger: ${rupees(adjustmentTotalMinor)}")
        appendLine("Balance checks: ledger ${ledgerCoverage?.let { "${(it * 100).toInt()}% agree" } ?: "n/a"}, alerts ${eventCoverage?.let { "${(it * 100).toInt()}% agree" } ?: "n/a"}")
        appendLine("Balance gaps by suspected cause: " + (findingsByCause.entries.joinToString { "${it.key} ${it.value}" }.ifBlank { "none" }))
        appendLine("Investments: $investmentPurchases purchases (${rupees(investmentCostMinor)}); linked $investmentLinked, ambiguous $investmentAmbiguous, unlinked $investmentUnlinked; holdings $holdings")
    }
}
