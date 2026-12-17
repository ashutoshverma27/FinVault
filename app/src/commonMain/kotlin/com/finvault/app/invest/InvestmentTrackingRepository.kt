package com.finvault.app.invest

import com.finvault.app.data.local.EpfAccountEntity
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.data.local.InvestmentSnapshotEntity
import com.finvault.app.data.local.InvestmentTxnEntity
import com.finvault.app.data.local.withTransaction
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.finance.EpfPassbookParser
import com.finvault.app.finance.EpfoSmsParser
import com.finvault.app.invest.PositionEngine.EPF
import com.finvault.app.invest.PositionEngine.MF
import com.finvault.app.invest.PositionEngine.MISMATCH
import com.finvault.app.invest.PositionEngine.OK
import com.finvault.app.invest.PositionEngine.OPENING
import com.finvault.app.invest.PositionEngine.PENDING_REVIEW
import com.finvault.app.invest.PositionEngine.POSTED
import com.finvault.app.invest.PositionEngine.SUPERSEDED
import com.finvault.app.invest.PositionEngine.VERIFIED
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.toLocalDate
import com.finvault.app.platform.today
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlin.math.abs

/**
 * Forward-only investment and EPF tracking: one opening snapshot per account (first CAS / passbook),
 * then only new posted transactions (statements, RTA / AMC confirmations, EPFO SMS). Later statements
 * reconcile; they're never added on top. `holdings` and `epf_accounts` hold the calculated position.
 */
class InvestmentTrackingRepository(private val database: FinVaultDatabase = FinVaultDatabase.getInstance()) {

    private val dao = database.investmentDao()
    private val holdings = database.holdingDao()

    data class ImportSummary(
        val asOf: LocalDate?,
        val openings: Int = 0,
        val added: Int = 0,
        val confirmed: Int = 0,
        val alreadyRecorded: Int = 0,
        val mismatches: Int = 0,
        val olderThanOpening: Int = 0
    )

    // ------------------------------------------------------------------ mutual funds

    /** MF part of a CAS import. [fallback] are holdings read without folio detail (demat / summary CAS). */
    suspend fun importCas(statement: CasParser.CasStatement, fallback: List<CasHolding>, sourceRef: String): ImportSummary =
        withContext(Dispatchers.IO) {
            val asOf = statement.periodEnd ?: statement.schemes.mapNotNull { it.navDate }.maxOrNull()
                ?: fallback.mapNotNull { CasParser.parseCasDate(it.priceDate) }.maxOrNull() ?: today()
            val blocks = if (statement.schemes.isNotEmpty()) statement.schemes.map { s ->
                Block(ref(s.folio, s.isin), s.folio, s.isin, s.name, s.closingUnits, s.nav, s.txns)
            } else fallback.filter { it.assetType == "MF" }.map { h ->
                Block(ref(null, h.isin), null, h.isin, h.name, h.units, h.price, emptyList())
            }
            var summary = ImportSummary(asOf)
            database.withTransaction {
                val snapshots = dao.snapshots(MF).groupBy { it.accountRef }
                val txns = dao.txns(MF)
                blocks.forEach { b ->
                    val opening = PositionEngine.opening(snapshots[b.ref].orEmpty())
                    if (opening == null) {
                        dao.upsertSnapshot(
                            InvestmentSnapshotEntity(
                                id = "MF|${b.ref}|$asOf|opening", kind = MF, accountRef = b.ref, isin = b.isin, folio = b.folio,
                                name = b.name, asOfDate = asOf.toString(), units = b.closing, source = "CAS",
                                role = OPENING, status = OPENING, note = sourceRef
                            )
                        )
                        summary = summary.copy(openings = summary.openings + 1)
                        return@forEach
                    }
                    if (asOf.toString() <= opening.asOfDate) {
                        summary = summary.copy(olderThanOpening = summary.olderThanOpening + 1)
                        return@forEach
                    }
                    val statementTxns = PositionEngine.casEntries(b.ref, b.folio, b.isin, b.txns, opening.asOfDate, asOf.toString(), sourceRef)
                    val recorded = txns.filter { it.accountRef == b.ref || (it.status == PENDING_REVIEW && AllotmentParser.folioMatches(it.folio, b.folio)) }
                    val plan = PositionEngine.reconcile(recorded, statementTxns)
                    plan.inserts.forEach { dao.insertTxn(it) }
                    plan.supersede.forEach { (old, by) ->
                        dao.upsertTxn(old.copy(status = SUPERSEDED, replacedBy = by, note = (old.note + " · confirmed by CAS to $asOf").trim(' ', '·')))
                    }
                    val after = dao.txns(MF).filter { it.accountRef == b.ref }
                    val calculated = PositionEngine.units(opening, after, upTo = asOf.toString())
                    val matches = PositionEngine.unitsMatch(calculated, b.closing)
                    dao.upsertSnapshot(
                        InvestmentSnapshotEntity(
                            id = "MF|${b.ref}|$asOf|verified", kind = MF, accountRef = b.ref, isin = b.isin, folio = b.folio,
                            name = b.name, asOfDate = asOf.toString(), units = b.closing, source = "CAS", role = VERIFIED,
                            calculatedUnits = calculated, status = if (matches) OK else MISMATCH,
                            note = if (matches) sourceRef else "CAS shows ${b.closing}, app has $calculated · $sourceRef"
                        )
                    )
                    summary = summary.copy(
                        added = summary.added + plan.inserts.size - plan.supersede.size,
                        confirmed = summary.confirmed + plan.supersede.size,
                        alreadyRecorded = summary.alreadyRecorded + plan.alreadyRecorded,
                        mismatches = summary.mismatches + if (matches) 0 else 1
                    )
                }
                linkBankDebits()
                refreshMfHoldings(navs = blocks.associate { it.isin to (it.nav to asOf) }, dropUntracked = true)
            }
            summary
        }

    private data class Block(
        val ref: String, val folio: String?, val isin: String, val name: String, val closing: Double,
        val nav: Double?, val txns: List<CasParser.CasTxn>
    )

    /** "<folio digits>|<ISIN>"; demat / summary statements without folios use "DEMAT|<ISIN>". */
    fun ref(folio: String?, isin: String) = "${folio?.substringBefore('/')?.filter { it.isDigit() }?.ifEmpty { null } ?: "DEMAT"}|$isin"

    /** An RTA / AMC confirmation. Returns true if it was an MF message (recorded, pending review or already known). */
    suspend fun captureAllotment(sender: String, text: String, receivedAt: Long, isEmail: Boolean): Boolean = withContext(Dispatchers.IO) {
        val a = AllotmentParser.parse(sender, text) ?: return@withContext false
        val date = a.date?.takeIf { it <= today() } ?: receivedAt.toLocalDate()
        val openings = dao.snapshots(MF).filter { it.role == OPENING }
        val account = openings.filter { o -> a.isin != null && o.isin == a.isin && (a.folio == null || AllotmentParser.folioMatches(a.folio, o.folio)) }
            .ifEmpty { openings.filter { AllotmentParser.folioMatches(a.folio, it.folio) } }
            .let { c ->
                if (c.map { it.accountRef }.distinct().size <= 1) c.firstOrNull()
                else {
                    val scored = c.map { it to AllotmentParser.nameScore(a.schemeText, it.name.orEmpty()) }
                    val best = scored.maxOf { it.second }
                    scored.filter { it.second == best && best > 0 }.takeIf { it.size == 1 }?.first()?.first
                }
            }
        val status = when {
            a.type == "FAILED" -> PositionEngine.FAILED
            account == null -> PENDING_REVIEW
            else -> POSTED
        }
        val type = if (a.type == "FAILED") "PURCHASE" else a.type
        val txn = InvestmentTxnEntity(
            id = PositionEngine.mfKey(a.folio, account?.isin ?: a.isin, a.type, date.toString(), a.units, a.amountMinor),
            kind = MF, accountRef = account?.accountRef ?: "UNMATCHED|${a.folio.orEmpty()}",
            isin = account?.isin ?: a.isin, folio = account?.folio ?: a.folio, type = type,
            tradeDate = date.toString(), postedDate = date.toString(), units = a.units, nav = a.nav, amountMinor = a.amountMinor,
            source = if (isEmail) "EMAIL" else "SMS", sourceRef = sender, status = status,
            note = listOfNotNull(a.schemeText, if (status == PositionEngine.FAILED) "not processed" else null).joinToString(" · ")
        )
        database.withTransaction {
            // The same allotment by SMS and by email, or already confirmed by a CAS: keep one.
            val existing = dao.txns(MF).firstOrNull { it.id != txn.id && it.status != SUPERSEDED && it.source != "CAS" &&
                it.accountRef == txn.accountRef && PositionEngine.sameMovement(it, txn) } ?:
                dao.txns(MF).firstOrNull { it.source == "CAS" && it.accountRef == txn.accountRef && PositionEngine.sameMovement(it, txn) }
            if (existing == null) dao.insertTxn(txn)
            linkBankDebits()
            refreshMfHoldings(emptyMap(), dropUntracked = false)
        }
        true
    }

    /** Bank debits for investments (ledger) that an allotment has paid for. */
    private suspend fun linkBankDebits() {
        val since = com.finvault.app.finance.Activation.firstLaunchMillis() - 7 * DAY
        val debits = dao.investmentDebits(FinVaultRepository.INVESTMENTS, since)
        val all = dao.txns(MF)
        val linked = all.mapNotNull { it.ledgerTransactionId }.toMutableSet()
        all.filter { it.ledgerTransactionId == null && it.status == POSTED && (it.type == "SIP" || it.type == "PURCHASE") && it.amountMinor != null }
            .sortedBy { it.postedDate }
            .forEach { t ->
                val at = LocalDate.parse(t.postedDate).startMillis()
                val debit = debits.filter { it.id !in linked && it.occurredAt in (at - 7 * DAY)..(at + 2 * DAY) &&
                    abs(it.amountMinor - t.amountMinor!!) <= maxOf(200L, it.amountMinor / 200) }
                    .minByOrNull { abs(it.occurredAt - at) } ?: return@forEach
                linked += debit.id
                dao.upsertTxn(t.copy(ledgerTransactionId = debit.id))
            }
    }

    /** Bank debits for investments since activation that no allotment has confirmed yet (no units added). */
    suspend fun awaitingAllotment(): List<Pair<Long, Long>> = withContext(Dispatchers.IO) {
        val since = maxOf(com.finvault.app.finance.Activation.firstLaunchMillis(), com.finvault.app.platform.nowMillis() - 30 * DAY)
        database.withTransaction { linkBankDebits() }
        val linked = dao.txns(MF).mapNotNull { it.ledgerTransactionId }.toSet()
        dao.investmentDebits(FinVaultRepository.INVESTMENTS, since).filter { it.id !in linked }.map { it.amountMinor to it.occurredAt }
    }

    data class MfStatus(
        val openingUnits: Double,
        val openingDate: String,
        val sinceUnits: Double,
        /** Latest statement check, when it disagreed with the calculated units. */
        val mismatch: InvestmentSnapshotEntity?
    )

    data class MfOverview(
        val byIsin: Map<String, MfStatus> = emptyMap(),
        /** Bank debits for investments (amount, at) with no allotment yet: no units added for them. */
        val awaiting: List<Pair<Long, Long>> = emptyList(),
        val needsReview: Int = 0
    )

    fun observeMf(): kotlinx.coroutines.flow.Flow<MfOverview> =
        kotlinx.coroutines.flow.combine(dao.observeSnapshots(), dao.observeTxns()) { s, t -> s to t }.map { (snaps, txns) ->
            val mfSnaps = snaps.filter { it.kind == MF }.groupBy { it.accountRef }
            val mfTxns = txns.filter { it.kind == MF }.groupBy { it.accountRef }
            val statuses = mfSnaps.mapNotNull { (ref, list) ->
                val opening = PositionEngine.opening(list) ?: return@mapNotNull null
                val latest = list.filter { it.role == VERIFIED }.maxByOrNull { it.asOfDate }
                (opening.isin ?: return@mapNotNull null) to MfStatus(
                    openingUnits = opening.units ?: 0.0, openingDate = opening.asOfDate,
                    sinceUnits = PositionEngine.units(opening, mfTxns[ref].orEmpty()) - (opening.units ?: 0.0),
                    mismatch = latest?.takeIf { it.status == MISMATCH }
                )
            }.groupBy({ it.first }, { it.second }).mapValues { (_, l) ->
                l.reduce { a, b -> MfStatus(a.openingUnits + b.openingUnits, minOf(a.openingDate, b.openingDate), a.sinceUnits + b.sinceUnits, a.mismatch ?: b.mismatch) }
            }
            MfOverview(
                byIsin = statuses,
                awaiting = runCatching { awaitingAllotment() }.getOrDefault(emptyList()),
                needsReview = txns.count { it.kind == MF && it.status == PENDING_REVIEW } + statuses.values.count { it.mismatch != null }
            )
        }

    /** Writes each tracked scheme's calculated units (summed over folios) to `holdings`. */
    private suspend fun refreshMfHoldings(navs: Map<String, Pair<Double?, LocalDate>>, dropUntracked: Boolean) {
        val snapshots = dao.snapshots(MF).groupBy { it.accountRef }
        val txns = dao.txns(MF).groupBy { it.accountRef }
        val byIsin = HashMap<String, Pair<Double, InvestmentSnapshotEntity>>()
        snapshots.forEach { (ref, list) ->
            val opening = PositionEngine.opening(list) ?: return@forEach
            val isin = opening.isin ?: return@forEach
            val units = PositionEngine.units(opening, txns[ref].orEmpty())
            byIsin[isin] = ((byIsin[isin]?.first ?: 0.0) + units) to opening
        }
        if (dropUntracked) {
            holdings.getAll().filter { it.assetType == "MF" && it.source != "Manual" && it.isin !in byIsin }.forEach { holdings.deleteById(it.id) }
        }
        byIsin.forEach { (isin, pair) ->
            val (units, opening) = pair
            val id = "MF_$isin"
            val existing = holdings.get(id)
            if (units <= 0.0005) { if (existing != null && existing.source != "Manual") holdings.deleteById(id); return@forEach }
            val nav = navs[isin]
            holdings.upsertAll(
                listOf(
                    existing?.copy(
                        units = PositionEngine.round3(units), updatedAt = com.finvault.app.platform.nowMillis(),
                        price = nav?.first ?: existing.price, priceDate = nav?.first?.let { nav.second.toString() } ?: existing.priceDate
                    ) ?: HoldingEntity(
                        id = id, isin = isin, name = opening.name ?: isin, assetType = "MF", units = PositionEngine.round3(units),
                        price = nav?.first ?: 0.0, priceDate = nav?.second?.toString().orEmpty(), source = "CAS"
                    )
                )
            )
        }
    }

    // ------------------------------------------------------------------ EPF

    /** Passbook import: first one is the opening; later ones add only new entries and reconcile. */
    suspend fun importPassbook(book: EpfPassbookParser.Passbook, account: EpfAccountEntity): ImportSummary = withContext(Dispatchers.IO) {
        val asOf = book.asOf ?: today()
        val ref = account.id
        var summary = ImportSummary(asOf)
        database.withTransaction {
            val existing = database.epfDao().get(ref)
            database.epfDao().upsert(
                existing?.copy(label = account.label, monthlyEmployeeMinor = account.monthlyEmployeeMinor,
                    monthlyEmployerMinor = account.monthlyEmployerMinor, monthlyPensionMinor = account.monthlyPensionMinor, source = "PASSBOOK")
                    ?: account
            )
            val opening = PositionEngine.opening(dao.snapshots(EPF).filter { it.accountRef == ref })
            if (opening == null) {
                dao.upsertSnapshot(
                    InvestmentSnapshotEntity(
                        id = "EPF|$ref|$asOf|opening", kind = EPF, accountRef = ref, name = account.label, asOfDate = asOf.toString(),
                        employeeMinor = book.employeeMinor, employerMinor = book.employerMinor, pensionMinor = book.pensionMinor,
                        source = "PASSBOOK", role = OPENING, status = OPENING
                    )
                )
                summary = summary.copy(openings = 1)
            } else if (asOf.toString() <= opening.asOfDate) {
                summary = summary.copy(olderThanOpening = 1)
            } else {
                val entries = PositionEngine.passbookEntries(ref, book.entries, opening.asOfDate, asOf.toString())
                val recorded = dao.txns(EPF).filter { it.accountRef == ref }
                val plan = PositionEngine.reconcile(recorded, entries)
                plan.inserts.forEach { dao.insertTxn(it) }
                plan.supersede.forEach { (old, by) ->
                    dao.upsertTxn(old.copy(status = SUPERSEDED, replacedBy = by, note = "split confirmed by passbook to $asOf"))
                }
                val calc = PositionEngine.epf(opening, dao.txns(EPF).filter { it.accountRef == ref }, upTo = asOf.toString())
                val matches = calc.employeeMinor == book.employeeMinor && calc.employerMinor == book.employerMinor &&
                    calc.pensionMinor == book.pensionMinor && calc.unsplitMinor == 0L
                dao.upsertSnapshot(
                    InvestmentSnapshotEntity(
                        id = "EPF|$ref|$asOf|verified", kind = EPF, accountRef = ref, name = account.label, asOfDate = asOf.toString(),
                        employeeMinor = book.employeeMinor, employerMinor = book.employerMinor, pensionMinor = book.pensionMinor,
                        source = "PASSBOOK", role = VERIFIED, calculatedMinor = calc.countedMinor,
                        status = if (matches) OK else MISMATCH,
                        note = if (matches) "" else "Passbook ${book.employeeMinor + book.employerMinor}, app ${calc.countedMinor}"
                    )
                )
                summary = summary.copy(
                    added = plan.inserts.size - plan.supersede.size, confirmed = plan.supersede.size,
                    alreadyRecorded = plan.alreadyRecorded, mismatches = if (matches) 0 else 1
                )
            }
            refreshEpf(ref)
        }
        summary
    }

    /** EPFO contribution SMS: a confirmed credit, split not stated until the passbook shows it. */
    suspend fun captureEpfo(sender: String, text: String, receivedAt: Long): Boolean = withContext(Dispatchers.IO) {
        val c = EpfoSmsParser.parse(sender, text) ?: return@withContext false
        val accounts = database.epfDao().getAll()
        val account = accounts.firstOrNull { c.memberId != null && it.id == c.memberId } ?: accounts.singleOrNull()
        val ref = account?.id ?: "UNMATCHED"
        val posted = receivedAt.toLocalDate()
        val txn = PositionEngine.epfoEntry(ref, c, posted.toString(), sender, matched = account != null)
        database.withTransaction {
            val known = dao.txns(EPF).any { it.accountRef == ref && it.status != SUPERSEDED && it.id != txn.id && PositionEngine.sameMovement(it, txn) }
            if (!known) dao.insertTxn(txn)
            if (account != null) {
                c.balanceMinor?.let { quoted ->
                    val opening = PositionEngine.opening(dao.snapshots(EPF).filter { it.accountRef == ref })
                    val calc = opening?.let { PositionEngine.epf(it, dao.txns(EPF).filter { t -> t.accountRef == ref }).countedMinor }
                    dao.upsertSnapshot(
                        InvestmentSnapshotEntity(
                            id = "EPF|$ref|$posted|sms", kind = EPF, accountRef = ref, name = account.label, asOfDate = posted.toString(),
                            employeeMinor = quoted, source = "EPFO_SMS", role = VERIFIED, calculatedMinor = calc,
                            status = "INFO", note = "EPFO quoted passbook balance"
                        )
                    )
                }
                refreshEpf(ref)
            }
        }
        true
    }

    /** A balance typed by hand is an explicit new opening (only when it differs from the calculated one). */
    suspend fun manualEpf(account: EpfAccountEntity) = withContext(Dispatchers.IO) {
        database.withTransaction {
            val asOf = account.asOfMillis.toLocalDate()
            val list = dao.snapshots(EPF).filter { it.accountRef == account.id }
            val opening = PositionEngine.opening(list)
            val current = opening?.let { PositionEngine.epf(it, dao.txns(EPF).filter { t -> t.accountRef == account.id }) }
            val same = current != null && current.employeeMinor == account.employeeMinor && current.employerMinor == account.employerMinor &&
                current.pensionMinor == account.pensionMinor && current.unsplitMinor == account.unsplitMinor
            database.epfDao().upsert(account)
            if (!same) {
                dao.upsertSnapshot(
                    InvestmentSnapshotEntity(
                        id = "EPF|${account.id}|$asOf|manual|${com.finvault.app.platform.nowMillis()}", kind = EPF, accountRef = account.id,
                        name = account.label, asOfDate = asOf.toString(), employeeMinor = account.employeeMinor + account.unsplitMinor,
                        employerMinor = account.employerMinor, pensionMinor = account.pensionMinor, source = "MANUAL",
                        role = OPENING, status = OPENING, note = "Entered by hand"
                    )
                )
            }
            refreshEpf(account.id)
        }
    }

    suspend fun deleteEpf(id: String) = withContext(Dispatchers.IO) {
        dao.deleteSnapshots(EPF, id)
        dao.deleteTxns(EPF, id)
    }

    /** Writes the confirmed EPF position (opening + posted entries) to `epf_accounts`. */
    private suspend fun refreshEpf(ref: String) {
        val account = database.epfDao().get(ref) ?: return
        val opening = PositionEngine.opening(dao.snapshots(EPF).filter { it.accountRef == ref }) ?: return
        val txns = dao.txns(EPF).filter { it.accountRef == ref }
        val shares = PositionEngine.epf(opening, txns)
        val latest = (PositionEngine.counted(opening, txns).map { it.postedDate } + opening.asOfDate).max()
        database.epfDao().upsert(
            account.copy(
                employeeMinor = shares.employeeMinor, employerMinor = shares.employerMinor, pensionMinor = shares.pensionMinor,
                unsplitMinor = shares.unsplitMinor, asOfMillis = LocalDate.parse(latest).startMillis()
            )
        )
    }

    companion object {
        private const val DAY = 24L * 60 * 60 * 1000
    }
}
