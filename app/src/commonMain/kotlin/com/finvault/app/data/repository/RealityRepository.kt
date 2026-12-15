package com.finvault.app.data.repository

import com.finvault.app.data.local.BalanceCheckpointEntity
import com.finvault.app.data.local.EventEvidenceEntity
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.FinancialEventEntity
import com.finvault.app.data.local.FinancialTransactionEntity
import com.finvault.app.data.local.MerchantRuleEntity
import com.finvault.app.data.local.ObservationFactEntity
import com.finvault.app.data.local.ReconciliationFindingEntity
import com.finvault.app.data.local.UserCorrectionEntity
import com.finvault.app.data.local.withTransaction
import com.finvault.app.platform.Platform
import com.finvault.app.platform.keyValueStore
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.randomId
import com.finvault.app.reality.BalanceVerifier
import com.finvault.app.reality.Checkpoint
import com.finvault.app.reality.EventKind
import com.finvault.app.reality.EventOverride
import com.finvault.app.reality.EventResolver
import com.finvault.app.reality.FactExtractor
import com.finvault.app.reality.InvestmentLinker
import com.finvault.app.reality.Movement
import com.finvault.app.reality.ResolveOutput
import com.finvault.app.reality.SimilarFinder
import com.finvault.app.reality.TruthReport
import com.finvault.app.reality.Trust
import com.finvault.app.reality.stableHash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * The Financial Reality layer (docs/FINANCIAL_REALITY_ENGINE_SPEC.md): persists what each alert proves,
 * resolves alerts into financial events, checks balances, annotates the ledger and reports what disagrees.
 * It never changes amounts, accounts or postings in the ledger.
 */
class RealityRepository(private val database: FinVaultDatabase) {

    companion object {
        const val STORE = "finvault_reality"
        const val KEY_COVERAGE = "ledger_coverage"
        const val KEY_REPORT = "truth_report"
        private const val BATCH = 200
        private val refreshMutex = Mutex()

        /** 0..1 share of consecutive bank balances the ledger explains, or null when unknown. */
        fun storedCoverage(): Double? = keyValueStore(STORE).getString(KEY_COVERAGE)?.toDoubleOrNull()
    }

    private val dao get() = database.realityDao()

    // ---- R1: persisted evidence ----

    /** Parses every alert that has no facts at the current parser version. Returns how many were written. */
    suspend fun backfillFacts(): Int = withContext(Dispatchers.IO) {
        val owners = FinVaultRepository.ownerNames()
        var written = 0
        while (true) {
            val batch = dao.observationsWithoutFacts(FactExtractor.PARSER_VERSION, BATCH)
            if (batch.isEmpty()) break
            val facts = batch.mapNotNull { item ->
                runCatching { FactExtractor.extract(item, Platform.hooks.decryptSms(item.body), owners) }.getOrNull()
            }
            // An alert that can't be read still gets a row, so the loop always finishes.
            val readable = facts.map { it.observationId }.toSet()
            val placeholders = batch.filter { it.id !in readable }.map { item ->
                ObservationFactEntity(
                    observationId = item.id, parserVersion = FactExtractor.PARSER_VERSION, disposition = "NOT_FINANCIAL",
                    direction = "UNKNOWN", parsedType = item.suggestedType, amountMinor = item.suggestedAmountMinor,
                    occurredAt = item.receivedAt, receivedAt = item.receivedAt, rail = "OTHER", sender = item.sender,
                    isEmail = item.sender.startsWith("EMAIL:"), bankKey = "", ownAccountId = FinVaultRepository.BANK,
                    counterAccountId = null, accountHint = null, accountIsDebitCard = false, otherAccountHints = "",
                    referenceIds = null, balanceAfterMinor = null, counterpartyKey = null, counterpartyKind = "UNKNOWN",
                    title = item.suggestedTitle, categoryId = null, natureHint = "NONE", confidence = item.confidence
                )
            }
            database.withTransaction { dao.upsertFacts(facts + placeholders) }
            written += batch.size
        }
        written
    }

    // ---- R2: events ----

    private class AccountView(val owned: Map<String, Boolean>, val alias: Map<String, String>) {
        fun canonical(id: String?): String? = id?.let { alias[it] ?: it }
        fun isOwned(id: String): Boolean? = owned[canonical(id)]
    }

    private suspend fun accountView(): AccountView {
        val accounts = database.accountDao().getOwnSmsAccounts()
        val alias = database.merchantRuleDao().getAll(MerchantRuleEntity.ACCOUNT_ALIAS)
            .associate { it.merchantKey.removePrefix("acct:") to it.targetId }
        return AccountView(accounts.associate { it.id to it.isOwned }, alias)
    }

    /** Resolves every stored fact into events and stores them (the events tables are fully derived, so this is repeatable). */
    suspend fun resolveEvents(): ResolveOutput = withContext(Dispatchers.IO) {
        val view = accountView()
        val facts = dao.allFacts().map {
            it.copy(ownAccountId = view.canonical(it.ownAccountId)!!, counterAccountId = view.canonical(it.counterAccountId))
        }
        val overrides = dao.allCorrections().filter { it.observationId != null && (it.field == "KIND" || it.field == "NATURE") }
            .map { EventOverride(it.observationId!!, it.field, it.newValue) }
        val output = EventResolver.resolve(facts, view::isOwned, overrides, nowMillis())
        database.withTransaction {
            dao.clearEvidence()
            dao.clearEvents()
            output.events.chunked(BATCH).forEach { chunk ->
                dao.insertEvents(chunk.map { it.event })
                dao.insertEvidence(chunk.flatMap { it.evidence })
            }
        }
        output
    }

    // ---- R3: verification ----

    private class Verification(val ledgerCoverage: Double?, val eventCoverage: Double?)

    private suspend fun verifyBalances(output: ResolveOutput): Verification {
        val view = accountView()
        val factsById = output.events.flatMap { it.facts }.associateBy { it.observationId }
        val checkpoints = ArrayList<Checkpoint>()
        val eventMoves = ArrayList<Movement>()
        output.events.forEach { r ->
            val e = r.event
            val byAccount = r.facts.groupBy { it.ownAccountId }
            fun timeOn(account: String?): Long =
                byAccount[account]?.minOf { it.receivedAt } ?: e.occurredAt
            e.fromAccountId?.takeIf { it.startsWith("bank_") }?.let { eventMoves += Movement(it, timeOn(it), -e.amountMinor, e.id) }
            e.toAccountId?.takeIf { it.startsWith("bank_") }?.let { eventMoves += Movement(it, timeOn(it), e.amountMinor, e.id) }
            byAccount.forEach { (account, facts) ->
                if (!account.startsWith("bank_")) return@forEach
                facts.filter { it.balanceAfterMinor != null }.minByOrNull { it.receivedAt }?.let { f ->
                    checkpoints += Checkpoint(account, f.receivedAt, f.balanceAfterMinor!!, e.id)
                }
            }
        }
        val byEvents = BalanceVerifier.verify(checkpoints, eventMoves)

        val links = dao.ledgerLinks().groupBy({ it.transactionId }, { it.observationId })
        val ledgerMoves = ArrayList<Movement>()
        dao.ledgerTransactions().forEach { t ->
            val at = links[t.id]?.mapNotNull { factsById[it]?.receivedAt }?.minOrNull() ?: t.occurredAt
            val estimate = t.note.startsWith("Estimated salary gap:")
            val adjustment = t.type == "ADJUSTMENT"
            view.canonical(t.fromAccountId)?.takeIf { it.startsWith("bank_") }
                ?.let { ledgerMoves += Movement(it, at, -t.amountMinor, t.id, estimate, adjustment) }
            view.canonical(t.toAccountId)?.takeIf { it.startsWith("bank_") }
                ?.let { ledgerMoves += Movement(it, at, t.amountMinor, t.id, estimate, adjustment) }
        }
        val byLedger = BalanceVerifier.verify(checkpoints, ledgerMoves)

        val now = nowMillis()
        fun findings(source: String, gaps: List<com.finvault.app.reality.Gap>) = gaps.map { g ->
            ReconciliationFindingEntity(
                id = "rf_" + stableHash("$source|${g.accountId}|${g.fromAt}|${g.toAt}"),
                accountId = g.accountId, source = source, fromAtMillis = g.fromAt, toAtMillis = g.toAt,
                expectedDeltaMinor = g.expectedMinor, actualDeltaMinor = g.actualMinor, gapMinor = g.gapMinor,
                cause = g.cause, refId = g.refId, createdAt = now
            )
        }
        database.withTransaction {
            dao.clearCheckpoints()
            dao.clearFindings()
            checkpoints.chunked(BATCH).forEach { chunk ->
                dao.insertCheckpoints(chunk.map {
                    BalanceCheckpointEntity("cp_" + stableHash("${it.accountId}|${it.at}|${it.ref}"), it.accountId, it.at, it.balanceMinor, "ALERT", it.ref)
                })
            }
            (findings("EVENTS", byEvents.gaps) + findings("LEDGER", byLedger.gaps)).chunked(BATCH).forEach { dao.insertFindings(it) }
            val proven = byEvents.provenRefs.filter { it.startsWith("ev_") }
            proven.chunked(500).forEach { dao.markBalanceProven(it); dao.upgradeTrust(it) }
        }
        return Verification(byLedger.coverage ?: byEvents.coverage, byEvents.coverage)
    }

    // ---- R4: annotate the ledger (amounts, accounts and postings are never touched) ----

    private class Annotation(val ledgerWithoutEvent: Int, val coversMany: Int, val split: Int, val splitSamples: List<String>)

    private suspend fun annotateLedger(): Annotation {
        val events = dao.allEvents().associateBy { it.id }
        val evidence = dao.allEvidence()
        val links = dao.ledgerLinks()
        val txByObs = links.groupBy({ it.observationId }, { it.transactionId })
        val eventsByTx = HashMap<String, MutableSet<String>>()
        val txByEvent = HashMap<String, MutableSet<String>>()
        evidence.forEach { ev ->
            txByObs[ev.observationId].orEmpty().forEach { tx ->
                eventsByTx.getOrPut(tx) { HashSet() } += ev.eventId
                txByEvent.getOrPut(ev.eventId) { HashSet() } += tx
            }
        }
        val txIds = dao.ledgerTransactions().filter { it.type != "ADJUSTMENT" }.map { it.id }
        val now = nowMillis()
        database.withTransaction {
            dao.clearEventKeys()
            eventsByTx.forEach { (tx, evs) ->
                val eventId = evs.singleOrNull() ?: return@forEach
                val event = events[eventId] ?: return@forEach
                if ((txByEvent[eventId]?.size ?: 0) != 1) return@forEach
                val related = event.relatedEventId?.let { txByEvent[it]?.singleOrNull() }
                val confidence = when (event.trust) { Trust.VERIFIED -> "HIGH"; Trust.PROBABLE -> "MEDIUM"; else -> "LOW" }
                dao.annotate(tx, eventId, confidence, "${event.kind}:${event.reasonCode}", event.trust == Trust.UNCERTAIN, related, now)
            }
        }
        val split = txByEvent.filter { it.value.size > 1 }
        return Annotation(
            ledgerWithoutEvent = txIds.count { eventsByTx[it].isNullOrEmpty() },
            coversMany = eventsByTx.count { it.value.size > 1 },
            split = split.size,
            splitSamples = split.entries.take(5).map { (event, txs) -> "${events[event]?.kind} ₹${(events[event]?.amountMinor ?: 0) / 100} in ${txs.size} rows" }
        )
    }

    // ---- R6: investments ----

    private class InvestmentSummary(val purchases: Int, val costMinor: Long, val linked: Int, val ambiguous: Int, val unlinked: Int, val holdings: Int)

    private suspend fun linkInvestments(output: ResolveOutput): InvestmentSummary {
        val purchases = output.events.filter { it.event.kind == EventKind.INVESTMENT_PURCHASE }
        val holdings = database.holdingDao().getAll()
        val links = InvestmentLinker.link(purchases.map { it.event }, purchases.associate { it.event.id to it.facts.first().title }, holdings)
        database.withTransaction { links.linked.forEach { (eventId, holdingId) -> dao.setHolding(eventId, holdingId) } }
        return InvestmentSummary(purchases.size, purchases.sumOf { it.event.amountMinor }, links.linked.size, links.ambiguous.size, links.unlinked.size, holdings.size)
    }

    // ---- everything, in order ----

    /** Runs the whole layer and returns the truth report. Safe to call repeatedly; skips if a run is already going. */
    suspend fun refresh(): TruthReport? = withContext(Dispatchers.IO) {
        if (!refreshMutex.tryLock()) return@withContext null
        try {
            backfillFacts()
            val output = resolveEvents()
            val verification = verifyBalances(output)
            val investments = linkInvestments(output)
            val annotation = annotateLedger()
            val report = buildReport(output, verification, annotation, investments)
            val store = keyValueStore(STORE)
            verification.ledgerCoverage?.let { store.putString(KEY_COVERAGE, it.toString()) }
            store.putString(KEY_REPORT, report.render())
            report
        } finally {
            refreshMutex.unlock()
        }
    }

    private suspend fun buildReport(output: ResolveOutput, v: Verification, a: Annotation, inv: InvestmentSummary): TruthReport {
        val events = dao.allEvents()
        val byId = events.associateBy { it.id }
        val evidence = dao.allEvidence()
        val links = dao.ledgerLinks().groupBy({ it.observationId }, { it.transactionId })
        val eventsByTx = HashMap<String, MutableSet<String>>()
        evidence.forEach { ev -> links[ev.observationId].orEmpty().forEach { eventsByTx.getOrPut(it) { HashSet() } += ev.eventId } }
        val txs = dao.ledgerTransactions().filter { it.type != "ADJUSTMENT" }
        val facts = dao.allFacts()

        val mismatches = HashMap<String, Int>()
        var personCount = 0; var personMinor = 0L; var redemption = 0L
        txs.forEach { t ->
            val event = eventsByTx[t.id]?.singleOrNull()?.let(byId::get) ?: return@forEach
            val expected = EventKind.ledgerType(event.kind)
            if (expected != null && expected != t.type) mismatches.merge("${t.type}->${event.kind}", 1, Int::plus)
            if (t.type == "INCOME" && event.kind == EventKind.RECEIPT_FROM_PERSON) { personCount++; personMinor += t.amountMinor }
            if (t.type == "INCOME" && (event.kind == EventKind.INVESTMENT_REDEMPTION || event.kind == EventKind.LOAN_DISBURSEMENT)) redemption += t.amountMinor
        }
        val estimates = txs.filter { it.note.startsWith("Estimated salary gap:") }
        val findings = dao.allFindings()
        return TruthReport(
            factsTotal = facts.size,
            factsNotFinancial = facts.count { it.disposition != "EVENT" },
            eventsByKind = events.groupingBy { it.kind }.eachCount(),
            eventsByTrust = events.groupingBy { it.trust }.eachCount(),
            balanceProvenEvents = dao.allEvents().count { it.balanceProven },
            ledgerTransactions = txs.size,
            ledgerWithoutEvent = a.ledgerWithoutEvent,
            ledgerCoversManyEvents = a.coversMany,
            eventSplitInLedger = a.split,
            splitSamples = a.splitSamples,
            kindMismatches = mismatches,
            personReceiptsAsIncomeCount = personCount,
            personReceiptsAsIncomeMinor = personMinor,
            estimatesInLedgerCount = estimates.size,
            estimatesInLedgerMinor = estimates.sumOf { it.amountMinor },
            redemptionsAsIncomeMinor = redemption,
            unpairedTransfers = events.count { it.kind == EventKind.SELF_TRANSFER && it.trust != Trust.VERIFIED && it.evidenceCount <= 1 },
            blockedSelfTransfers = output.blockedSelfTransfers,
            adjustmentTotalMinor = dao.adjustmentTotalMinor(),
            findingsByCause = findings.filter { it.source == "LEDGER" }.groupingBy { it.cause }.eachCount(),
            ledgerCoverage = v.ledgerCoverage,
            eventCoverage = v.eventCoverage,
            investmentPurchases = inv.purchases,
            investmentCostMinor = inv.costMinor,
            investmentLinked = inv.linked,
            investmentAmbiguous = inv.ambiguous,
            investmentUnlinked = inv.unlinked,
            holdings = inv.holdings,
            generatedAt = nowMillis()
        )
    }

    // ---- R7: corrections ----

    /** Remembers what the user changed. [field] is CATEGORY, SELF_TRANSFER, KIND or NATURE. */
    suspend fun logCorrection(transaction: FinancialTransactionEntity, field: String, oldValue: String, newValue: String) {
        dao.insertCorrection(
            UserCorrectionEntity(
                id = randomId(),
                observationId = transaction.sourceObservationId,
                transactionId = transaction.id,
                field = field, oldValue = oldValue, newValue = newValue,
                counterpartyKey = com.finvault.app.sms.MerchantKey.fromTitle(transaction.title),
                amountMinor = transaction.amountMinor,
                createdAt = nowMillis()
            )
        )
    }

    /** Past transactions the correction probably applies to. Nothing changes until [applyToSimilar] is called. */
    suspend fun similarTo(correctionId: String): List<FinancialTransactionEntity> {
        val correction = dao.getCorrection(correctionId) ?: return emptyList()
        return SimilarFinder.find(correction, dao.ledgerTransactions())
    }

    /** Applies a confirmed correction to the chosen similar transactions. Returns how many changed. */
    suspend fun applyToSimilar(correctionId: String, transactionIds: List<String>): Int {
        val correction = dao.getCorrection(correctionId) ?: return 0
        val repository = FinVaultRepository(database)
        var changed = 0
        transactionIds.forEach { id ->
            runCatching {
                when (correction.field) {
                    SimilarFinder.CATEGORY -> changed += repository.changeCategory(id, correction.newValue, applyToMerchant = false)
                    SimilarFinder.SELF_TRANSFER -> { repository.convertToOwnTransfer(id, correction.newValue, remember = false); changed++ }
                }
            }
        }
        return changed
    }

    /** The user says money received from a person is income: it then counts in the intelligence figures. */
    suspend fun confirmReceiptAsIncome(transactionId: String) = withContext(Dispatchers.IO) {
        val transaction = dao.ledgerTransactions().firstOrNull { it.id == transactionId } ?: return@withContext
        logCorrection(transaction, "KIND", EventKind.RECEIPT_FROM_PERSON, EventKind.INCOME_OTHER)
        refresh()
    }
}
