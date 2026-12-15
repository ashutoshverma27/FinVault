package com.finvault.app.reality

import com.finvault.app.data.local.FinancialTransactionEntity
import com.finvault.app.data.local.ObservationFactEntity
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.data.local.UserCorrectionEntity
import com.finvault.app.intelligence.DataMaturity
import com.finvault.app.intelligence.FinancialFeatureEngine
import com.finvault.app.intelligence.FlowTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealityEngineTest {

    private val t0 = 1_780_000_000_000L
    private val minute = 60_000L
    private val owned = mapOf("bank_axis_1234" to true, "bank_hdfc_5678" to true, "bank_icici_9999" to false, "card_hdfc_4321" to true)
    private val isOwned: (String) -> Boolean? = { owned[it] }

    private fun fact(
        id: String, direction: String, amount: Long, at: Long, own: String, ref: String? = null,
        type: String = if (direction == "DEBIT") "EXPENSE" else "INCOME", email: Boolean = false,
        balance: Long? = null, hint: String? = own.substringAfterLast('_').takeIf { own.startsWith("bank_") || own.startsWith("card_") },
        kind: String = CounterpartyKind.UNKNOWN, nature: String = "NONE", title: String = "Payment", merchant: String? = null,
        counter: String? = null, sender: String = "AX-AXISBK"
    ) = ObservationFactEntity(
        observationId = id, parserVersion = 1, disposition = "EVENT", direction = direction, parsedType = type,
        amountMinor = amount, occurredAt = at, receivedAt = at, rail = "UPI", sender = if (email) "EMAIL:axisbank.com" else sender,
        isEmail = email, bankKey = "x", ownAccountId = own, counterAccountId = counter, accountHint = hint,
        accountIsDebitCard = false, otherAccountHints = "", referenceIds = ref, balanceAfterMinor = balance,
        counterpartyKey = merchant, counterpartyKind = kind, title = title, categoryId = null, natureHint = nature, confidence = 85
    )

    private fun resolve(facts: List<ObservationFactEntity>) = EventResolver.resolve(facts, isOwned, emptyList(), t0)

    // 1. Axis debit + HDFC credit, same UPI ref, both owned: one self-transfer, whichever arrives first.
    @Test fun selfTransferIsOneEventInAnyOrder() {
        val debit = fact("a", "DEBIT", 450_000, t0, "bank_axis_1234", "123456789012")
        val credit = fact("b", "CREDIT", 450_000, t0 + 2 * minute, "bank_hdfc_5678", "123456789012")
        val one = resolve(listOf(debit, credit))
        val two = resolve(listOf(credit, debit))
        assertEquals(1, one.events.size)
        assertEquals(EventKind.SELF_TRANSFER, one.events.single().event.kind)
        assertEquals(Trust.VERIFIED, one.events.single().event.trust)
        assertEquals("bank_axis_1234", one.events.single().event.fromAccountId)
        assertEquals("bank_hdfc_5678", one.events.single().event.toAccountId)
        assertEquals(2, one.events.single().evidence.size)
        assertEquals(one.events.map { it.event.id }, two.events.map { it.event.id })
    }

    // 2. The same pair when one account is not proven the user's: not a transfer.
    @Test fun unprovenAccountNeverCompletesATransfer() {
        val debit = fact("a", "DEBIT", 450_000, t0, "bank_axis_1234", "123456789012")
        val credit = fact("b", "CREDIT", 450_000, t0 + minute, "bank_icici_9999", "123456789012")
        val out = resolve(listOf(debit, credit))
        assertEquals(2, out.events.size)
        assertTrue(out.events.none { it.event.kind == EventKind.SELF_TRANSFER && it.event.evidenceCount == 2 })
        assertEquals(1, out.blockedSelfTransfers)
    }

    // 3. SMS + email for one debit are one event with two pieces of evidence.
    @Test fun smsAndEmailOfOnePaymentAreOneEvent() {
        val sms = fact("s", "DEBIT", 250_000, t0, "bank_axis_1234", "UTR998877665544", merchant = "swiggy")
        val mail = fact("m", "DEBIT", 250_000, t0 + 90 * minute, "bank_axis_1234", "UTR998877665544|ORDER55667788", email = true, merchant = "swiggy")
        val out = resolve(listOf(mail, sms))
        assertEquals(1, out.events.size)
        assertEquals(2, out.events.single().evidence.size)
        assertEquals(Trust.VERIFIED, out.events.single().event.trust)
    }

    // 4. Two identical SIPs with different references or balances stay two events.
    @Test fun identicalPaymentsStayTwo() {
        val a = fact("a", "DEBIT", 350_000, t0, "bank_axis_1234", "111111111111", balance = 1_000_000, title = "Investment · Groww", nature = "INVESTMENT", type = "TRANSFER", counter = "account_investments")
        val b = fact("b", "DEBIT", 350_000, t0 + 5 * minute, "bank_axis_1234", "222222222222", balance = 650_000, title = "Investment · Groww", nature = "INVESTMENT", type = "TRANSFER", counter = "account_investments")
        val c = fact("c", "DEBIT", 350_000, t0 + 5 * minute, "bank_axis_1234", null, balance = 300_000)
        val d = fact("d", "DEBIT", 350_000, t0 + 6 * minute, "bank_axis_1234", null, balance = 650_000)
        assertEquals(2, resolve(listOf(a, b)).events.size)
        assertEquals(2, resolve(listOf(c, d)).events.size)
        assertEquals(EventKind.INVESTMENT_PURCHASE, resolve(listOf(a)).events.single().event.kind)
    }

    // 5. Card purchase then bill payment: one expense, one settlement (not an expense).
    @Test fun cardPurchaseAndBillPaymentAreSeparate() {
        val purchase = fact("p", "DEBIT", 300_000, t0, "card_hdfc_4321", "CARDTXN000111")
        val billBank = fact("b1", "DEBIT", 1_200_000, t0 + 1000 * minute, "bank_axis_1234", "NEFT000999888", type = "TRANSFER", nature = "CARD_BILL", counter = "account_credit_card")
        val billCard = fact("b2", "CREDIT", 1_200_000, t0 + 1010 * minute, "card_hdfc_4321", null, type = "TRANSFER", nature = "CARD_BILL")
        val out = resolve(listOf(purchase, billBank, billCard))
        assertEquals(setOf(EventKind.CARD_PURCHASE, EventKind.CARD_BILL_PAYMENT), out.events.map { it.event.kind }.toSet())
        assertEquals(2, out.events.size)
        assertEquals(2, out.events.first { it.event.kind == EventKind.CARD_BILL_PAYMENT }.evidence.size)
    }

    // 6. A message the parser no longer accepts creates no event.
    @Test fun informationalMessagesCreateNoEvent() {
        val info = fact("i", "DEBIT", 500_000, t0, "bank_axis_1234").copy(disposition = "NOT_FINANCIAL")
        assertTrue(resolve(listOf(info)).events.isEmpty())
    }

    // 7. Salary vs money from a person.
    @Test fun salaryAndPersonReceiptsAreDifferentKinds() {
        val salary = fact("s", "CREDIT", 9_000_000, t0, "bank_axis_1234", nature = "SALARY", kind = CounterpartyKind.ORGANISATION, title = "Salary")
        val friend = fact("f", "CREDIT", 200_000, t0 + 100 * minute, "bank_axis_1234", kind = CounterpartyKind.PERSON, title = "From Rahul Sharma")
        val out = resolve(listOf(salary, friend)).events.associateBy { it.event.amountMinor }
        assertEquals(EventKind.INCOME_SALARY, out[9_000_000]!!.event.kind)
        assertEquals(EventKind.RECEIPT_FROM_PERSON, out[200_000]!!.event.kind)
        assertEquals(Nature.PERSON, out[200_000]!!.event.nature)
    }

    @Test fun monthlyOrganisationCreditBecomesSalary() {
        val day = 30L * 24 * 60 * minute
        val credits = (0..2).map {
            fact("c$it", "CREDIT", 8_000_000, t0 + it * day, "bank_axis_1234", kind = CounterpartyKind.ORGANISATION, title = "From ACME TECHNOLOGIES PVT LTD")
        }
        val kinds = resolve(credits).events.map { it.event.kind }
        assertTrue(kinds.all { it == EventKind.INCOME_SALARY })
    }

    // 8. A refund points at the payment it cancels and is not income.
    @Test fun refundLinksToOriginalPayment() {
        val spend = fact("e", "DEBIT", 129_900, t0, "bank_axis_1234", "AMZ1234567890", merchant = "amazon")
        val refund = fact("r", "CREDIT", 129_900, t0 + 3L * 24 * 60 * minute, "bank_axis_1234", "AMZ1234567890", type = "REFUND", nature = "REFUND", merchant = "amazon")
        val out = resolve(listOf(spend, refund)).events
        val r = out.first { it.event.kind == EventKind.REFUND }
        assertEquals(out.first { it.event.kind == EventKind.EXPENSE }.event.id, r.event.relatedEventId)
    }

    // 9. Replaying the same facts in a different order gives identical events.
    @Test fun resolutionDoesNotDependOnArrivalOrder() {
        val facts = listOf(
            fact("a", "DEBIT", 450_000, t0, "bank_axis_1234", "123456789012"),
            fact("b", "CREDIT", 450_000, t0 + minute, "bank_hdfc_5678", "123456789012"),
            fact("c", "DEBIT", 99_900, t0 + 5 * minute, "bank_axis_1234", "UTR111222333444", merchant = "netflix"),
            fact("d", "DEBIT", 99_900, t0 + 7 * minute, "bank_axis_1234", "UTR111222333444", email = true, merchant = "netflix")
        )
        fun sig(l: List<ObservationFactEntity>) = resolve(l).events.map { it.event.id to it.event.kind }.sortedBy { it.first }
        assertEquals(sig(facts), sig(facts.reversed()))
        assertEquals(sig(facts), sig(facts.shuffled(kotlin.random.Random(7))))
    }

    @Test fun userOverrideWinsAndSurvivesReResolution() {
        val friend = fact("f", "CREDIT", 200_000, t0, "bank_axis_1234", kind = CounterpartyKind.PERSON, title = "From Rahul Sharma")
        val out = EventResolver.resolve(listOf(friend), isOwned, listOf(EventOverride("f", "KIND", EventKind.INCOME_OTHER)), t0)
        assertEquals(EventKind.INCOME_OTHER, out.events.single().event.kind)
        assertEquals("USER_OVERRIDE", out.events.single().event.reasonCode)
    }

    // 10. Estimates and unconfirmed person receipts stay out of income; confirmed ones count.
    private fun tx(id: String, type: String, amount: Long, note: String = "") = FinancialTransactionEntity(
        id = id, title = id, amountMinor = amount, type = type, fromAccountId = null, toAccountId = "bank_axis_1234",
        categoryAccountId = null, occurredAt = t0, note = note
    )

    @Test fun incomeFiguresExcludeEstimatesAndUnconfirmedReceipts() {
        val txs = listOf(
            tx("salary", "INCOME", 100), tx("friend", "INCOME", 20), tx("est", "INCOME", 100, "Estimated salary gap: Nov 2026"),
            tx("redeem", "INCOME", 50), tx("confirmed", "INCOME", 30), tx("spend", "EXPENSE", 10)
        )
        val tags = mapOf(
            "friend" to FlowTag(EventKind.RECEIPT_FROM_PERSON, Nature.PERSON, Trust.PROBABLE),
            "redeem" to FlowTag(EventKind.INVESTMENT_REDEMPTION, Nature.NONE, Trust.PROBABLE),
            "confirmed" to FlowTag(EventKind.INCOME_OTHER, Nature.OTHER, Trust.VERIFIED)
        )
        assertEquals(setOf("salary", "confirmed", "spend"), FinancialFeatureEngine.verifiedTransactions(txs, tags).map { it.id }.toSet())
        val q = FinancialFeatureEngine.quality(txs, tags)
        assertEquals(20L, q.unconfirmedPersonMinor); assertEquals(100L, q.estimatedMinor); assertEquals(50L, q.notIncomeMinor)
    }

    @Test fun poorBalanceCoverageCapsMaturity() {
        assertEquals(DataMaturity.EARLY, FinancialFeatureEngine.cappedMaturity(DataMaturity.ESTABLISHED, 0.1))
        assertEquals(DataMaturity.EMERGING, FinancialFeatureEngine.cappedMaturity(DataMaturity.ESTABLISHED, 0.4))
        assertEquals(DataMaturity.ESTABLISHED, FinancialFeatureEngine.cappedMaturity(DataMaturity.ESTABLISHED, null))
        assertEquals(DataMaturity.EARLY, FinancialFeatureEngine.cappedMaturity(DataMaturity.EARLY, 0.9))
    }

    // 11/14. Balance chains: clean, duplicate and missing.
    private val acct = "bank_axis_1234"

    @Test fun cleanBalanceChainIsProven() {
        val cps = listOf(Checkpoint(acct, 100, 10_000, "e1"), Checkpoint(acct, 200, 7_000, "e2"))
        val r = BalanceVerifier.verify(cps, listOf(Movement(acct, 150, -3_000, "e2")))
        assertTrue(r.gaps.isEmpty()); assertEquals(1.0, r.coverage!!, 0.0); assertTrue("e2" in r.provenRefs)
    }

    @Test fun duplicateIsExplained() {
        val cps = listOf(Checkpoint(acct, 100, 10_000, "e1"), Checkpoint(acct, 200, 7_000, "e3"))
        val moves = listOf(Movement(acct, 150, -3_000, "e2"), Movement(acct, 160, -3_000, "e2dup"))
        val gap = BalanceVerifier.verify(cps, moves).gaps.single()
        assertEquals("DUPLICATE", gap.cause); assertEquals(3_000L, gap.gapMinor)
    }

    @Test fun missingEventIsExplained() {
        val cps = listOf(Checkpoint(acct, 100, 10_000, "e1"), Checkpoint(acct, 200, 6_000, "e2"))
        val gap = BalanceVerifier.verify(cps, emptyList()).gaps.single()
        assertEquals("MISSING_EVENT", gap.cause); assertEquals(-4_000L, gap.gapMinor)
    }

    @Test fun estimateAndAdjustmentAreNamed() {
        val cps = listOf(Checkpoint(acct, 100, 10_000, "e1"), Checkpoint(acct, 200, 10_000, "e2"))
        assertEquals("ESTIMATE_IN_LEDGER", BalanceVerifier.verify(cps, listOf(Movement(acct, 150, 5_000, "est", estimate = true))).gaps.single().cause)
        assertEquals("ADJUSTMENT_IN_WINDOW", BalanceVerifier.verify(cps, listOf(Movement(acct, 150, 5_000, "adj", adjustment = true))).gaps.single().cause)
    }

    // 6 (investments). Confirmations and linking.
    @Test fun confirmationParserReadsAPurchase() {
        val c = ConfirmationParser.parse("Your purchase of Rs 5,000.00 in Parag Parikh Flexi Cap Fund Direct Growth is confirmed. 61.234 units allotted at NAV 81.66")
        assertNotNull(c); assertEquals(500_000L, c!!.amountMinor); assertEquals(61.234, c.units!!, 0.0001); assertEquals(81.66, c.nav!!, 0.001)
        assertNull(ConfirmationParser.parse("Your redemption of Rs 5,000 in Parag Parikh Flexi Cap Fund has been processed"))
    }

    // 13. A correction produces proposals for similar history, never changes anything itself.
    @Test fun similarFinderProposesSameMerchantOnly() {
        val correction = UserCorrectionEntity("c", "o", "t1", "CATEGORY", "expense_general", "expense_food", "swiggy", 25_000, t0)
        val txs = listOf(
            tx("t1", "EXPENSE", 25_000).copy(title = "Swiggy", categoryAccountId = "expense_food"),
            tx("t2", "EXPENSE", 31_000).copy(title = "Swiggy", categoryAccountId = "expense_general"),
            tx("t3", "EXPENSE", 31_000).copy(title = "Uber", categoryAccountId = "expense_general"),
            tx("t4", "EXPENSE", 31_000).copy(title = "Swiggy", categoryAccountId = "expense_food")
        )
        assertEquals(listOf("t2"), SimilarFinder.find(correction, txs).map { it.id })
    }

    @Test fun counterpartyClassifier() {
        assertEquals(CounterpartyKind.PERSON, CounterpartyClassifier.classify("Rahul Sharma", emptyList()))
        assertEquals(CounterpartyKind.ORGANISATION, CounterpartyClassifier.classify("ACME TECHNOLOGIES PVT LTD", emptyList()))
        assertEquals(CounterpartyKind.BROKER, CounterpartyClassifier.classify("Groww", emptyList()))
        assertEquals(CounterpartyKind.OWNER, CounterpartyClassifier.classify("ASHUTOSH VERMA", listOf("Ashutosh Verma")))
        assertEquals(CounterpartyKind.PERSON, CounterpartyClassifier.classify("9876543210@ybl", emptyList()))
        assertFalse(CounterpartyClassifier.classify("Zomato", emptyList()) == CounterpartyKind.PERSON)
    }

    // End to end through the real parser: the user's Axis ₹4,500 / HDFC ₹4,500 example.
    @Test fun parsedAlertsPairIntoOneSelfTransfer() {
        val axis = "Rs 4500.00 debited from A/c XX1234 on 12-12-26 and credited to VPA self@okhdfcbank (UPI Ref 612345678901). Avl Bal Rs 20000.00 -Axis Bank"
        val hdfc = "Rs 4500.00 credited to your A/c XX5678 on 12-12-26 by UPI Ref 612345678901 from VPA self@okaxis. Avl Bal Rs 90000.00 -HDFC Bank"
        fun item(id: String, sender: String, body: String, at: Long): SmsObservationEntity {
            val p = com.finvault.app.sms.SmsParser.parse(body)!!
            return SmsObservationEntity(id, sender, body, at, p.amountMinor, p.suggestedType, p.title, p.confidence, "", false)
        }
        val a = FactExtractor.extract(item("a", "AX-AXISBK", axis, t0), axis, emptyList())
        val h = FactExtractor.extract(item("h", "HD-HDFCBK", hdfc, t0 + minute), hdfc, emptyList())
        assertEquals("DEBIT", a.direction); assertEquals("CREDIT", h.direction)
        assertEquals("bank_axis_1234", a.ownAccountId); assertEquals("bank_hdfc_5678", h.ownAccountId)
        assertEquals(2_000_000L, a.balanceAfterMinor); assertTrue(a.referenceIds!!.contains("612345678901"))
        val out = resolve(listOf(h, a))
        assertEquals(1, out.events.size)
        assertEquals(EventKind.SELF_TRANSFER, out.events.single().event.kind)
    }
}
