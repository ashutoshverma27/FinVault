package com.finvault.app.reality

import com.finvault.app.data.local.EventEvidenceEntity
import com.finvault.app.data.local.FinancialEventEntity
import com.finvault.app.data.local.ObservationFactEntity
import com.finvault.app.data.repository.SameMovement
import com.finvault.app.sms.SalaryDetector
import com.finvault.app.sms.SmsParser
import com.finvault.app.sms.SmsTransactionMapper
import kotlin.math.abs

data class ResolvedEvent(
    val event: FinancialEventEntity,
    val evidence: List<EventEvidenceEntity>,
    val facts: List<ObservationFactEntity>
)

/** A user's decision about one alert's event; wins over every heuristic. [field] is KIND or NATURE. */
data class EventOverride(val observationId: String, val field: String, val value: String)

data class ResolveOutput(
    val events: List<ResolvedEvent>,
    /** Opposite-side pairs that matched on amount and time/reference but where an account isn't proven the user's. */
    val blockedSelfTransfers: Int
)

/**
 * Turns alerts into financial events. Pure and deterministic: the same facts give the same events in
 * any order. One scored matcher replaces the separate heuristics the ledger posting grew over time.
 */
object EventResolver {

    private class Candidate(val a: Int, val b: Int, val score: Int, val rule: String, val strong: Boolean)

    private class Group(val facts: List<ObservationFactEntity>, val rules: Map<String, String>) {
        val primary: ObservationFactEntity = facts.sortedWith(
            compareBy<ObservationFactEntity>({ it.isEmail }, { -it.confidence }, { it.receivedAt }, { it.observationId })
        ).first()
        val anchor: ObservationFactEntity = facts.minWith(compareBy({ it.receivedAt }, { it.observationId }))
        val direction get() = primary.direction
        val amount get() = primary.amountMinor
        val occurredAt: Long = facts.minOf { it.occurredAt }
        val own: String = facts.map { it.ownAccountId }.firstOrNull(::specific) ?: primary.ownAccountId
    }

    private class SidePair(val debit: Group, val credit: Group, val rule: String, val trust: String, val score: Int)

    private fun specific(id: String) = id.startsWith("bank_") || id.startsWith("card_")

    fun resolve(
        facts: List<ObservationFactEntity>,
        isOwned: (String) -> Boolean?,
        overrides: List<EventOverride> = emptyList(),
        now: Long
    ): ResolveOutput {
        val live = facts.filter { it.disposition == "EVENT" && it.amountMinor > 0 }
            .sortedWith(compareBy({ it.occurredAt }, { it.observationId }))
        val groups = groupAlerts(live)
        val (pairs, blocked) = pairGroups(groups, isOwned)
        val pairedGroups = HashSet<Group>().also { s -> pairs.forEach { s += it.debit; s += it.credit } }

        val built = ArrayList<ResolvedEvent>()
        pairs.forEach { built += buildPair(it, now) }
        groups.filter { it !in pairedGroups }.forEach { built += buildSingle(it, now) }

        val withSalary = markRecurringSalary(built)
        val linked = linkReversals(withSalary)
        return ResolveOutput(applyOverrides(linked, overrides).sortedBy { it.event.occurredAt }, blocked)
    }

    // ---- step 1: several alerts of one payment ----

    private fun refRelation(a: List<ObservationFactEntity>, b: List<ObservationFactEntity>): Boolean? {
        var anyComparable = false
        for (x in a) for (y in b) {
            when (SmsParser.referencesOverlap(x.referenceIds, y.referenceIds)) {
                true -> return true
                false -> anyComparable = true
                null -> {}
            }
        }
        return if (anyComparable) false else null
    }

    private fun duplicateCandidate(i: Int, j: Int, a: ObservationFactEntity, b: ObservationFactEntity): Candidate? {
        if (a.direction != b.direction) return null
        val gap = abs(a.occurredAt - b.occurredAt)
        if (gap > ResolverConfig.SAME_REFERENCE_WINDOW) return null
        if (!SameMovement.sameAccount(a.ownAccountId, b.ownAccountId, gap <= ResolverConfig.CROSS_CHANNEL_WINDOW)) return null
        if (a.balanceAfterMinor != null && b.balanceAfterMinor != null && a.accountHint != null &&
            a.accountHint == b.accountHint && a.balanceAfterMinor != b.balanceAfterMinor
        ) return null
        val cross = a.isEmail != b.isEmail
        val minutes = (gap / 60_000L).toInt()
        return when (SmsParser.referencesOverlap(a.referenceIds, b.referenceIds)) {
            true -> Candidate(i, j, 100_000 - minutes, "REFERENCE", true)
            false -> if (cross && gap <= ResolverConfig.CONFLICTING_REFERENCE_WINDOW)
                Candidate(i, j, 40_000 - minutes, "CHANNEL_CLOSE", false) else null
            null -> {
                val sameBalance = a.balanceAfterMinor != null && a.balanceAfterMinor == b.balanceAfterMinor &&
                        a.accountHint != null && a.accountHint == b.accountHint
                when {
                    sameBalance && gap <= (if (cross) ResolverConfig.CROSS_CHANNEL_WINDOW else ResolverConfig.SAME_CHANNEL_BALANCE_WINDOW) ->
                        Candidate(i, j, 80_000 - minutes, "BALANCE_EQUAL", false)
                    cross && gap <= ResolverConfig.CROSS_CHANNEL_WINDOW -> Candidate(i, j, 50_000 - minutes, "CHANNEL_CLOSE", false)
                    else -> null
                }
            }
        }
    }

    private fun groupAlerts(live: List<ObservationFactEntity>): List<Group> {
        val parent = IntArray(live.size) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var c = x
            while (parent[c] != r) { val n = parent[c]; parent[c] = r; c = n }
            return r
        }
        val candidates = ArrayList<Candidate>()
        live.indices.groupBy { live[it].amountMinor }.values.forEach { bucket ->
            for (x in bucket.indices) {
                for (y in x + 1 until bucket.size) {
                    val i = bucket[x]; val j = bucket[y]
                    if (live[j].occurredAt - live[i].occurredAt > ResolverConfig.SAME_REFERENCE_WINDOW) break
                    duplicateCandidate(i, j, live[i], live[j])?.let { candidates += it }
                }
            }
        }
        candidates.sortWith(compareByDescending<Candidate> { it.score }.thenBy { live[it.a].observationId }.thenBy { live[it.b].observationId })
        val joinedBy = HashMap<String, String>()
        candidates.forEach { c ->
            val ra = find(c.a); val rb = find(c.b)
            if (ra == rb) return@forEach
            if (!c.strong) {
                // Weak evidence (no shared reference): one alert per channel, so two identical payments stay two.
                val ma = live.indices.filter { find(it) == ra }
                val mb = live.indices.filter { find(it) == rb }
                val a = live[c.a]; val b = live[c.b]
                val ok = a.isEmail != b.isEmail && ma.none { live[it].isEmail == b.isEmail } && mb.none { live[it].isEmail == a.isEmail }
                val bothSingle = ma.size == 1 && mb.size == 1
                if (!ok && !(c.rule == "BALANCE_EQUAL" && bothSingle)) return@forEach
            }
            parent[rb] = ra
            joinedBy[live[c.b].observationId] = c.rule
            joinedBy[live[c.a].observationId] = joinedBy[live[c.a].observationId] ?: c.rule
        }
        return live.indices.groupBy { find(it) }.values.map { idx ->
            val fs = idx.map { live[it] }
            Group(fs, fs.associate { it.observationId to (joinedBy[it.observationId] ?: "ANCHOR") })
        }
    }

    // ---- step 2: the two sides of one transfer / card bill payment ----

    private fun pairGroups(groups: List<Group>, isOwned: (String) -> Boolean?): kotlin.Pair<List<SidePair>, Int> {
        val debits = groups.filter { it.direction == "DEBIT" }
        val credits = groups.filter { it.direction == "CREDIT" }
        val creditsByAmount = credits.groupBy { it.amount }
        val candidates = ArrayList<SidePair>()
        var blocked = 0
        for (d in debits) {
            for (c in creditsByAmount[d.amount].orEmpty()) {
                val gap = abs(d.occurredAt - c.occurredAt)
                if (gap > ResolverConfig.SAME_REFERENCE_WINDOW) continue
                val ref = refRelation(d.facts, c.facts)
                val minutes = (gap / 60_000L).toInt()
                val cardBill = d.primary.natureHint == "CARD_BILL" && c.primary.natureHint == "CARD_BILL"
                if (cardBill) {
                    if (ref != false && gap <= ResolverConfig.CARD_PAYMENT_WINDOW) {
                        candidates += SidePair(d, c, "CARD_BILL_PAIR", Trust.VERIFIED, 70_000 - minutes)
                    }
                    continue
                }
                val dKind = d.primary.natureHint; val cKind = c.primary.natureHint
                if (dKind in setOf("ATM", "INVESTMENT", "CARD_BILL") || cKind == "CARD_BILL") continue
                if (SameMovement.sameAccount(d.own, c.own, false) && specific(d.own)) continue
                if (!d.own.startsWith("bank_") && !c.own.startsWith("bank_")) continue
                val bothSpecific = d.own.startsWith("bank_") && c.own.startsWith("bank_")
                if (ref == false) continue
                if (bothSpecific) {
                    if (isOwned(d.own) != true || isOwned(c.own) != true) {
                        if ((ref == true && gap <= ResolverConfig.SAME_REFERENCE_WINDOW) ||
                            (ref == null && gap <= ResolverConfig.SELF_TRANSFER_WINDOW)
                        ) blocked++
                        continue
                    }
                    if (ref == true) candidates += SidePair(d, c, "SELF_REF", Trust.VERIFIED, 90_000 - minutes)
                    else if (gap <= ResolverConfig.SELF_TRANSFER_WINDOW) candidates += SidePair(d, c, "SELF_TIME", Trust.PROBABLE, 60_000 - minutes)
                } else if (ref == true) {
                    // One side didn't name its account (payment-app alert); the shared reference proves it's the same money.
                    val known = if (d.own.startsWith("bank_")) d.own else c.own
                    if (isOwned(known) == true) candidates += SidePair(d, c, "SELF_REF_ONE_GENERIC", Trust.PROBABLE, 55_000 - minutes)
                }
            }
        }
        candidates.sortWith(compareByDescending<SidePair> { it.score }.thenBy { it.debit.anchor.observationId }.thenBy { it.credit.anchor.observationId })
        val used = HashSet<Group>()
        val chosen = ArrayList<SidePair>()
        candidates.forEach { p ->
            if (p.debit in used || p.credit in used) return@forEach
            used += p.debit; used += p.credit; chosen += p
        }
        return chosen to blocked
    }

    // ---- step 3: what each event is ----

    private fun eventId(anchor: ObservationFactEntity) = "ev_" + stableHash(anchor.observationId)

    private fun evidenceFor(eventId: String, groups: List<Group>, pairRule: String?): List<EventEvidenceEntity> =
        groups.flatMapIndexed { index, g ->
            g.facts.map { f ->
                val role = when {
                    pairRule != null -> if (f.direction == "DEBIT") "DEBIT_SIDE" else "CREDIT_SIDE"
                    f.observationId == g.primary.observationId -> "PRIMARY"
                    else -> "CONFIRMING"
                }
                val rule = pairRule ?: g.rules[f.observationId] ?: "ANCHOR"
                EventEvidenceEntity(eventId, f.observationId, role, rule, if (index == 0) 100 else 90)
            }
        }

    private fun singleTrust(g: Group): kotlin.Pair<String, Int> {
        val strong = g.rules.values.any { it == "REFERENCE" }
        return when {
            g.facts.size >= 2 && strong -> Trust.VERIFIED to 95
            g.facts.size >= 2 -> Trust.PROBABLE to 75
            SmsTransactionMapper.knownBank(g.primary.sender) != null && g.primary.confidence >= 70 -> Trust.PROBABLE to 75
            else -> Trust.UNCERTAIN to 45
        }
    }

    private fun buildPair(p: SidePair, now: Long): ResolvedEvent {
        val all = listOf(p.debit, p.credit)
        val id = eventId(p.debit.anchor)
        val kind = if (p.rule == "CARD_BILL_PAIR") EventKind.CARD_BILL_PAYMENT else EventKind.SELF_TRANSFER
        val event = FinancialEventEntity(
            id = id, kind = kind, amountMinor = p.debit.amount,
            occurredAt = all.minOf { it.occurredAt },
            fromAccountId = p.debit.own, toAccountId = p.credit.own,
            counterpartyKey = null, nature = Nature.NONE, trust = p.trust,
            confidence = if (p.trust == Trust.VERIFIED) 95 else 75,
            reasonCode = p.rule, relatedEventId = null, linkedHoldingId = null, balanceProven = false,
            evidenceCount = all.sumOf { it.facts.size }, resolverVersion = ResolverConfig.VERSION, updatedAt = now
        )
        return ResolvedEvent(event, evidenceFor(id, all, p.rule), all.flatMap { it.facts })
    }

    private fun buildSingle(g: Group, now: Long): ResolvedEvent {
        val p = g.primary
        val credit = p.direction == "CREDIT"
        var nature = Nature.NONE
        var trust = singleTrust(g)
        var reason = if (g.facts.size > 1) "DUPLICATE_ALERTS" else "SINGLE_ALERT"
        val kind: String = when {
            p.natureHint == "CARD_BILL" -> EventKind.CARD_BILL_PAYMENT
            p.natureHint == "ATM" -> EventKind.ATM_WITHDRAWAL
            p.natureHint == "INVESTMENT" -> EventKind.INVESTMENT_PURCHASE
            p.natureHint == "REVERSAL" -> EventKind.REVERSAL
            p.natureHint == "REFUND" -> EventKind.REFUND
            p.counterpartyKind == CounterpartyKind.OWNER && p.parsedType != "REFUND" -> {
                reason = "OWNER_NAME"; trust = Trust.PROBABLE to 75
                EventKind.SELF_TRANSFER
            }
            p.natureHint == "SELF_HINT" || p.parsedType == "TRANSFER" -> {
                reason = "UNPAIRED_TRANSFER"; trust = Trust.UNCERTAIN to 45
                EventKind.SELF_TRANSFER
            }
            credit -> when {
                p.natureHint == "SALARY" -> { nature = Nature.SALARY; EventKind.INCOME_SALARY }
                p.natureHint == "DISBURSAL" -> EventKind.LOAN_DISBURSEMENT
                p.counterpartyKind == CounterpartyKind.BROKER -> EventKind.INVESTMENT_REDEMPTION
                p.natureHint == "INTEREST" -> { nature = Nature.INTEREST; EventKind.INTEREST }
                p.counterpartyKind == CounterpartyKind.PERSON -> { nature = Nature.PERSON; EventKind.RECEIPT_FROM_PERSON }
                else -> { nature = Nature.OTHER; EventKind.INCOME_OTHER }
            }
            p.natureHint == "EMI" -> EventKind.EMI
            p.natureHint == "FEE" -> EventKind.FEE
            p.ownAccountId.startsWith("card_") || p.ownAccountId == "account_credit_card" -> EventKind.CARD_PURCHASE
            else -> EventKind.EXPENSE
        }
        val id = eventId(g.anchor)
        val event = FinancialEventEntity(
            id = id, kind = kind, amountMinor = g.amount, occurredAt = g.occurredAt,
            fromAccountId = if (credit) p.counterAccountId else g.own,
            toAccountId = if (credit) g.own else p.counterAccountId,
            counterpartyKey = p.counterpartyKey, nature = nature, trust = trust.first, confidence = trust.second,
            reasonCode = reason, relatedEventId = null, linkedHoldingId = null, balanceProven = false,
            evidenceCount = g.facts.size, resolverVersion = ResolverConfig.VERSION, updatedAt = now
        )
        return ResolvedEvent(event, evidenceFor(id, listOf(g), null), g.facts)
    }

    // ---- step 4: context across events ----

    /** A monthly credit from an organisation is salary even when no message says so (existing SalaryDetector rules). */
    private fun markRecurringSalary(events: List<ResolvedEvent>): List<ResolvedEvent> {
        val credits = events.filter { it.event.kind == EventKind.INCOME_OTHER || it.event.kind == EventKind.INCOME_SALARY }
            .map {
                SalaryDetector.Credit(
                    id = it.event.id, title = it.facts.first().title, amountMinor = it.event.amountMinor,
                    occurredAt = it.event.occurredAt, organizationHint = it.facts.first().title,
                    salaryEvidence = it.event.kind == EventKind.INCOME_SALARY
                )
            }
        if (credits.isEmpty()) return events
        val salaryIds = SalaryDetector.salaryCredits(credits)
        return events.map {
            if (it.event.kind == EventKind.INCOME_OTHER && it.event.id in salaryIds) {
                it.copy(event = it.event.copy(kind = EventKind.INCOME_SALARY, nature = Nature.SALARY, reasonCode = "RECURRING_ORG"))
            } else it
        }
    }

    /** A refund or reversal points at the payment it cancels: same reference, else same merchant and amount, else same account. */
    private fun linkReversals(events: List<ResolvedEvent>): List<ResolvedEvent> {
        val spends = events.filter { it.event.kind in EventKind.spendKinds }.groupBy { it.event.amountMinor }
        return events.map { r ->
            if (r.event.kind != EventKind.REFUND && r.event.kind != EventKind.REVERSAL) return@map r
            val earlier = spends[r.event.amountMinor].orEmpty().filter {
                it.event.occurredAt <= r.event.occurredAt && r.event.occurredAt - it.event.occurredAt <= ResolverConfig.REVERSAL_LOOKBACK
            }.sortedByDescending { it.event.occurredAt }
            val match = earlier.firstOrNull { refRelation(it.facts, r.facts) == true }
                ?: earlier.firstOrNull { r.event.counterpartyKey != null && it.event.counterpartyKey == r.event.counterpartyKey }
                ?: earlier.firstOrNull {
                    it.event.fromAccountId == r.event.toAccountId &&
                        r.event.occurredAt - it.event.occurredAt <= ResolverConfig.REVERSAL_SAME_ACCOUNT_WINDOW
                }
            if (match == null) r else r.copy(event = r.event.copy(relatedEventId = match.event.id))
        }
    }

    private fun applyOverrides(events: List<ResolvedEvent>, overrides: List<EventOverride>): List<ResolvedEvent> {
        if (overrides.isEmpty()) return events
        val byObservation = overrides.groupBy { it.observationId }
        return events.map { r ->
            val mine = r.evidence.mapNotNull { byObservation[it.observationId] }.flatten()
            if (mine.isEmpty()) return@map r
            var e = r.event
            mine.filter { it.field == "KIND" }.lastOrNull()?.let { e = e.copy(kind = it.value) }
            mine.filter { it.field == "NATURE" }.lastOrNull()?.let { e = e.copy(nature = it.value) }
            r.copy(event = e.copy(trust = Trust.VERIFIED, confidence = 100, reasonCode = "USER_OVERRIDE"))
        }
    }
}
