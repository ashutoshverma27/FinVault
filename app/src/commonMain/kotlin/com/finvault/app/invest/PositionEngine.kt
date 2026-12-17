package com.finvault.app.invest

import com.finvault.app.data.local.InvestmentSnapshotEntity
import com.finvault.app.data.local.InvestmentTxnEntity
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Current position = opening snapshot + posted transactions dated after it.
 *
 * Pure (no database), so every rule is unit-tested. Mutual funds work in units per folio + scheme;
 * EPF in employee / employer / pension (EPS) shares, plus contributions whose split wasn't stated.
 */
object PositionEngine {

    const val MF = "MF"
    const val EPF = "EPF"

    const val OPENING = "OPENING"
    const val VERIFIED = "VERIFIED"
    const val OK = "OK"
    const val MISMATCH = "MISMATCH"

    const val POSTED = "POSTED"
    const val PENDING_REVIEW = "PENDING_REVIEW"
    const val FAILED = "FAILED"
    const val SUPERSEDED = "SUPERSEDED"

    private val UNIT_IN = setOf("PURCHASE", "SIP", "SWITCH_IN", "DIV_REINVEST", "TRANSFER_IN", "BONUS")
    private val UNIT_OUT = setOf("REDEMPTION", "SWITCH_OUT", "TRANSFER_OUT")
    private val MONEY_IN = setOf("CONTRIBUTION", "INTEREST", "TRANSFER_IN")
    private val MONEY_OUT = setOf("WITHDRAWAL", "TRANSFER_OUT")

    /** Units can differ in the last decimal between an SMS and the CAS. */
    const val UNIT_TOLERANCE = 0.002

    data class EpfShares(val employeeMinor: Long, val employerMinor: Long, val pensionMinor: Long, val unsplitMinor: Long) {
        /** What counts in net worth: everything but the pension (EPS). */
        val countedMinor: Long get() = employeeMinor + employerMinor + unsplitMinor
    }

    /** The base: the latest opening snapshot of the account. */
    fun opening(snapshots: List<InvestmentSnapshotEntity>): InvestmentSnapshotEntity? =
        snapshots.filter { it.role == OPENING }.maxWithOrNull(compareBy({ it.asOfDate }, { it.importedAt }))

    /** Transactions that move the position: posted, after the opening, up to [upTo] (ISO date, inclusive). */
    fun counted(opening: InvestmentSnapshotEntity, txns: List<InvestmentTxnEntity>, upTo: String? = null) =
        txns.filter { it.status == POSTED && !it.estimated && it.postedDate > opening.asOfDate && (upTo == null || it.postedDate <= upTo) }

    fun signedUnits(txn: InvestmentTxnEntity): Double {
        val u = txn.units ?: 0.0
        return when (txn.type) {
            in UNIT_IN -> abs(u)
            in UNIT_OUT -> -abs(u)
            "ADJUSTMENT" -> u
            else -> 0.0
        }
    }

    fun units(opening: InvestmentSnapshotEntity, txns: List<InvestmentTxnEntity>, upTo: String? = null): Double =
        round3((opening.units ?: 0.0) + counted(opening, txns, upTo).sumOf(::signedUnits))

    fun epf(opening: InvestmentSnapshotEntity, txns: List<InvestmentTxnEntity>, upTo: String? = null): EpfShares {
        var ee = opening.employeeMinor ?: 0
        var er = opening.employerMinor ?: 0
        var eps = opening.pensionMinor ?: 0
        var unsplit = 0L
        counted(opening, txns, upTo).forEach { t ->
            // ADJUSTMENT amounts are signed as written; other types take their direction from the type.
            fun signed(v: Long?): Long = when (t.type) {
                in MONEY_IN -> abs(v ?: 0)
                in MONEY_OUT -> -abs(v ?: 0)
                "ADJUSTMENT" -> v ?: 0
                else -> 0
            }
            val split = t.employeeMinor != null || t.employerMinor != null || t.pensionMinor != null
            if (split) {
                ee += signed(t.employeeMinor)
                er += signed(t.employerMinor)
                eps += signed(t.pensionMinor)
            } else {
                unsplit += signed(t.amountMinor)
            }
        }
        return EpfShares(ee, er, eps, unsplit)
    }

    /** What to write after comparing a statement's entries with what is already recorded. */
    data class Plan(
        /** New entries to insert (statement entries not seen before). */
        val inserts: List<InvestmentTxnEntity>,
        /** Recorded entries (from SMS / email) the statement confirms: mark SUPERSEDED, replaced by the statement entry. */
        val supersede: List<Pair<InvestmentTxnEntity, String>>,
        /** Statement entries already recorded with the same key. */
        val alreadyRecorded: Int
    )

    /**
     * Reconciles one account's statement entries (dated after the opening) with what's recorded.
     * Same key → already there. An SMS / email entry for the same movement (same direction, close
     * date, same units or amount) is replaced by the statement's, so it's counted once with the
     * statement's figures. Anything else is new.
     */
    fun reconcile(recorded: List<InvestmentTxnEntity>, statement: List<InvestmentTxnEntity>): Plan {
        val inserts = mutableListOf<InvestmentTxnEntity>()
        val supersede = mutableListOf<Pair<InvestmentTxnEntity, String>>()
        var already = 0
        val used = mutableSetOf<String>()
        val byId = recorded.associateBy { it.id }
        statement.forEach { s ->
            if (byId.containsKey(s.id)) { already++; return@forEach }
            val match = recorded.firstOrNull { r ->
                r.id !in used && r.source != s.source && (r.status == POSTED || r.status == PENDING_REVIEW) &&
                    sameMovement(r, s)
            }
            if (match != null) {
                used += match.id
                supersede += match to s.id
                inserts += s.copy(ledgerTransactionId = s.ledgerTransactionId ?: match.ledgerTransactionId)
            } else {
                inserts += s
            }
        }
        return Plan(inserts, supersede, already)
    }

    /** Same money movement reported by two sources. */
    fun sameMovement(a: InvestmentTxnEntity, b: InvestmentTxnEntity): Boolean {
        if (a.kind != b.kind) return false
        return if (a.kind == EPF) {
            val wageMatch = a.wageMonth != null && a.wageMonth == b.wageMonth
            wageMatch && direction(a) == direction(b) && (amountOf(a) == amountOf(b) || eeEr(a) == eeEr(b) || eeEr(a) == amountOf(b) || amountOf(a) == eeEr(b))
        } else {
            if (a.isin != null && b.isin != null && a.isin != b.isin) return false
            if (a.folio != null && b.folio != null && digits(a.folio) != digits(b.folio)) return false
            if (direction(a) != direction(b)) return false
            if (daysBetween(a.postedDate, b.postedDate) > 5 && daysBetween(a.tradeDate, b.tradeDate) > 5) return false
            val ua = a.units; val ub = b.units
            val unitsMatch = ua != null && ub != null && abs(abs(ua) - abs(ub)) <= maxOf(UNIT_TOLERANCE, abs(ub) * 0.001)
            val amountsMatch = a.amountMinor != null && b.amountMinor != null &&
                abs(abs(a.amountMinor) - abs(b.amountMinor)) <= maxOf(200L, abs(b.amountMinor) / 200)
            unitsMatch || (amountsMatch && (ua == null || ub == null))
        }
    }

    /** Statement closing vs what the app calculated for the same date. */
    fun unitsMatch(calculated: Double, verified: Double) = abs(calculated - verified) <= UNIT_TOLERANCE

    private fun direction(t: InvestmentTxnEntity) = when (t.type) {
        in UNIT_IN, in MONEY_IN -> 1
        in UNIT_OUT, in MONEY_OUT -> -1
        else -> 0
    }

    private fun amountOf(t: InvestmentTxnEntity): Long? =
        t.amountMinor ?: listOfNotNull(t.employeeMinor, t.employerMinor, t.pensionMinor).takeIf { it.isNotEmpty() }?.sum()

    private fun eeEr(t: InvestmentTxnEntity): Long? =
        if (t.employeeMinor == null && t.employerMinor == null) null else (t.employeeMinor ?: 0) + (t.employerMinor ?: 0)

    private fun digits(s: String) = s.filter { it.isDigit() }

    private fun daysBetween(a: String, b: String): Long = runCatching {
        abs(kotlinx.datetime.LocalDate.parse(a).toEpochDays().toLong() - kotlinx.datetime.LocalDate.parse(b).toEpochDays().toLong())
    }.getOrDefault(Long.MAX_VALUE)

    fun round3(v: Double) = (v * 1000).roundToLong() / 1000.0

    /** A CAS scheme's rows dated after the opening, up to [asOf], as keyed entries (repeats numbered). */
    fun casEntries(
        ref: String, folio: String?, isin: String, rows: List<CasParser.CasTxn>, openingDate: String, asOf: String, sourceRef: String
    ): List<InvestmentTxnEntity> {
        val seen = HashMap<String, Int>()
        return rows.filter { it.date.toString() > openingDate && it.date.toString() <= asOf }.map { t ->
            val base = mfKey(folio, isin, t.type, t.date.toString(), t.units, t.amountMinor)
            val n = seen.getOrElse(base) { 0 }.also { seen[base] = it + 1 }
            InvestmentTxnEntity(
                id = mfKey(folio, isin, t.type, t.date.toString(), t.units, t.amountMinor, n), kind = MF, accountRef = ref,
                isin = isin, folio = folio, type = t.type, tradeDate = t.date.toString(), postedDate = t.date.toString(),
                units = t.units, nav = t.nav, amountMinor = t.amountMinor, source = "CAS", sourceRef = sourceRef,
                status = POSTED, note = t.description
            )
        }
    }

    /** A passbook's entries dated after the opening, up to [asOf], as keyed entries (repeats numbered). */
    fun passbookEntries(ref: String, entries: List<com.finvault.app.finance.EpfPassbookParser.Entry>, openingDate: String, asOf: String): List<InvestmentTxnEntity> {
        val seen = HashMap<String, Int>()
        return entries.filter { it.date.toString() > openingDate && it.date.toString() <= asOf }.map { e ->
            val month = e.wageMonth ?: e.date.toString()
            val base = epfKey(ref, e.type, month, e.employeeMinor, e.employerMinor, e.pensionMinor, null)
            val n = seen.getOrElse(base) { 0 }.also { seen[base] = it + 1 }
            InvestmentTxnEntity(
                id = epfKey(ref, e.type, month, e.employeeMinor, e.employerMinor, e.pensionMinor, null, n), kind = EPF, accountRef = ref,
                type = e.type, tradeDate = e.date.toString(), postedDate = e.date.toString(), wageMonth = e.wageMonth,
                employeeMinor = e.employeeMinor, employerMinor = e.employerMinor, pensionMinor = e.pensionMinor,
                source = "PASSBOOK", status = POSTED
            )
        }
    }

    /** An EPFO contribution SMS as an entry: confirmed amount, split not stated. */
    fun epfoEntry(ref: String, c: com.finvault.app.finance.EpfoSmsParser.Contribution, postedDate: String, sender: String, matched: Boolean) =
        InvestmentTxnEntity(
            id = epfKey(ref, "CONTRIBUTION", c.wageMonth, null, null, null, c.amountMinor),
            kind = EPF, accountRef = ref, type = "CONTRIBUTION", tradeDate = postedDate, postedDate = postedDate,
            wageMonth = c.wageMonth, amountMinor = c.amountMinor, source = "SMS", sourceRef = sender,
            status = if (matched) POSTED else PENDING_REVIEW, note = "EPFO SMS · split not stated"
        )

    /** De-duplication keys: the same statement row or message always gives the same key. */
    fun mfKey(folio: String?, isin: String?, type: String, date: String, units: Double?, amountMinor: Long?, occurrence: Int = 0) =
        "MF|${folio?.let(::digits).orEmpty()}|${isin.orEmpty()}|$type|$date|${units?.let { round3(abs(it)) } ?: "-"}|${amountMinor?.let(::abs) ?: "-"}" +
            if (occurrence > 0) "#$occurrence" else ""

    fun epfKey(accountRef: String, type: String, wageMonthOrDate: String, ee: Long?, er: Long?, eps: Long?, amount: Long?, occurrence: Int = 0) =
        "EPF|$accountRef|$type|$wageMonthOrDate|${ee ?: "-"}|${er ?: "-"}|${eps ?: "-"}|${amount ?: "-"}" + if (occurrence > 0) "#$occurrence" else ""
}
