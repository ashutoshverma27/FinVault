package com.finvault.app.invest

import com.finvault.app.data.local.InvestmentSnapshotEntity
import com.finvault.app.data.local.InvestmentTxnEntity
import com.finvault.app.finance.EpfPassbookParser
import com.finvault.app.finance.EpfoSmsParser
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The acceptance cases for forward-only tracking, run through the real parsers and PositionEngine.
 * [Store] applies plans the way InvestmentTrackingRepository does (insert-ignore by key, supersede).
 */
class IncrementalTrackingTest {

    private class Store {
        val snapshots = mutableListOf<InvestmentSnapshotEntity>()
        val txns = linkedMapOf<String, InvestmentTxnEntity>()

        fun insertIgnore(t: InvestmentTxnEntity) { txns.putIfAbsent(t.id, t) }

        fun opening(ref: String) = PositionEngine.opening(snapshots.filter { it.accountRef == ref })

        fun importCas(text: String): List<InvestmentSnapshotEntity> {
            val st = CasParser.parseStatement(text)
            val asOf = st.periodEnd!!.toString()
            return st.schemes.map { s ->
                val ref = "${s.folio!!.substringBefore('/').filter { it.isDigit() }}|${s.isin}"
                val opening = opening(ref)
                if (opening == null) {
                    InvestmentSnapshotEntity(
                        id = "MF|$ref|$asOf|opening", kind = "MF", accountRef = ref, isin = s.isin, folio = s.folio, name = s.name,
                        asOfDate = asOf, units = s.closingUnits, source = "CAS", role = "OPENING", status = "OPENING"
                    ).also { snapshots += it }
                } else {
                    val entries = PositionEngine.casEntries(ref, s.folio, s.isin, s.txns, opening.asOfDate, asOf, "test")
                    val plan = PositionEngine.reconcile(txns.values.filter { it.accountRef == ref }, entries)
                    plan.inserts.forEach(::insertIgnore)
                    plan.supersede.forEach { (old, by) -> txns[old.id] = old.copy(status = "SUPERSEDED", replacedBy = by) }
                    val calc = PositionEngine.units(opening, txns.values.toList(), upTo = asOf)
                    InvestmentSnapshotEntity(
                        id = "MF|$ref|$asOf|verified", kind = "MF", accountRef = ref, isin = s.isin, asOfDate = asOf,
                        units = s.closingUnits, source = "CAS", role = "VERIFIED", calculatedUnits = calc,
                        status = if (PositionEngine.unitsMatch(calc, s.closingUnits)) "OK" else "MISMATCH"
                    ).also { v -> snapshots.removeAll { it.id == v.id }; snapshots += v }
                }
            }
        }

        fun allotment(sender: String, text: String): Boolean {
            val a = AllotmentParser.parse(sender, text) ?: return false
            val account = snapshots.firstOrNull { it.role == "OPENING" && AllotmentParser.folioMatches(a.folio, it.folio) }
            val txn = InvestmentTxnEntity(
                id = PositionEngine.mfKey(a.folio, account?.isin, a.type, a.date.toString(), a.units, a.amountMinor),
                kind = "MF", accountRef = account?.accountRef ?: "UNMATCHED", isin = account?.isin, folio = a.folio,
                type = if (a.type == "FAILED") "PURCHASE" else a.type, tradeDate = a.date.toString(), postedDate = a.date.toString(),
                units = a.units, nav = a.nav, amountMinor = a.amountMinor, source = "SMS",
                status = when { a.type == "FAILED" -> "FAILED"; account == null -> "PENDING_REVIEW"; else -> "POSTED" }
            )
            val known = txns.values.any { it.id != txn.id && it.status != "SUPERSEDED" && it.accountRef == txn.accountRef && PositionEngine.sameMovement(it, txn) }
            if (!known) insertIgnore(txn)
            return true
        }

        fun units(ref: String) = PositionEngine.units(opening(ref)!!, txns.values.toList())

        fun importPassbook(book: EpfPassbookParser.Passbook, ref: String) {
            val asOf = book.asOf!!.toString()
            val opening = opening(ref)
            if (opening == null) {
                snapshots += InvestmentSnapshotEntity(
                    id = "EPF|$ref|$asOf|opening", kind = "EPF", accountRef = ref, asOfDate = asOf, employeeMinor = book.employeeMinor,
                    employerMinor = book.employerMinor, pensionMinor = book.pensionMinor, source = "PASSBOOK", role = "OPENING", status = "OPENING"
                )
                return
            }
            val entries = PositionEngine.passbookEntries(ref, book.entries, opening.asOfDate, asOf)
            val plan = PositionEngine.reconcile(txns.values.filter { it.accountRef == ref }, entries)
            plan.inserts.forEach(::insertIgnore)
            plan.supersede.forEach { (old, by) -> txns[old.id] = old.copy(status = "SUPERSEDED", replacedBy = by) }
        }

        fun epfo(text: String, received: LocalDate, ref: String): Boolean {
            val c = EpfoSmsParser.parse("AD-EPFOHO", text) ?: return false
            val txn = PositionEngine.epfoEntry(ref, c, received.toString(), "AD-EPFOHO", matched = true)
            val known = txns.values.any { it.accountRef == ref && it.status != "SUPERSEDED" && it.id != txn.id && PositionEngine.sameMovement(it, txn) }
            if (!known) insertIgnore(txn)
            return true
        }

        fun epf(ref: String) = PositionEngine.epf(opening(ref)!!, txns.values.toList())
    }

    private val ref = "12345678|INF179K01XQ0"

    private val casNov = """
        Consolidated Account Statement 01-Nov-2026 To 30-Nov-2026
        Folio No: 12345678 / 90
        HDFC Mid-Cap Opportunities Fund - Direct Growth - ISIN: INF179K01XQ0 Registrar : CAMS
        Opening Unit Balance: 80.000
        01-Nov-2026 Systematic Investment Purchase 3,500.00 20.000 175.0000 100.000
        Closing Unit Balance: 100.000 NAV on 30-Nov-2026: INR 176.00
    """.trimIndent()

    private fun sip(date: String, units: String, nav: String) =
        "Your SIP purchase of Rs.3,500.00 in Folio 12345678/90 under HDFC Mid-Cap Opportunities Fund - Direct Growth " +
            "has been processed at NAV $nav for $units units on $date."

    private fun withOpening() = Store().also { it.importCas(casNov) }

    // 1. CAS through Nov, then a Dec SIP allotment increases units.
    @Test
    fun decSipAllotmentAfterNovCas_addsUnits() {
        val s = withOpening()
        assertEquals(100.0, s.units(ref), 1e-9)
        assertTrue(s.allotment("VM-CAMSMF", sip("01-Dec-2026", "19.444", "180.0000")))
        assertEquals(119.444, s.units(ref), 1e-9)
    }

    // 2. Jan and Feb SIPs accumulate.
    @Test
    fun janAndFebSips_accumulate() {
        val s = withOpening()
        s.allotment("VM-CAMSMF", sip("01-Dec-2026", "19.444", "180.0000"))
        s.allotment("VM-CAMSMF", sip("01-Jan-2027", "18.919", "185.0000"))
        s.allotment("VM-CAMSMF", sip("01-Feb-2027", "18.421", "190.0000"))
        assertEquals(156.784, s.units(ref), 1e-9)
    }

    // 3. Re-importing an overlapping CAS with transactions already recorded adds no duplicates.
    @Test
    fun overlappingCas_reconcilesWithoutDuplicates() {
        val s = withOpening()
        s.allotment("VM-CAMSMF", sip("01-Dec-2026", "19.444", "180.0000"))
        s.allotment("VM-CAMSMF", sip("01-Jan-2027", "18.919", "185.0000"))
        val casJan = """
            Consolidated Account Statement 01-Nov-2026 To 31-Jan-2027
            Folio No: 12345678 / 90
            HDFC Mid-Cap Opportunities Fund - Direct Growth - ISIN: INF179K01XQ0 Registrar : CAMS
            Opening Unit Balance: 80.000
            01-Nov-2026 Systematic Investment Purchase 3,500.00 20.000 175.0000 100.000
            01-Dec-2026 Systematic Investment Purchase 3,499.83 19.444 180.0000 119.444
            01-Dec-2026 *** Stamp Duty *** 0.17
            01-Jan-2027 Systematic Investment Purchase 3,499.83 18.919 185.0000 138.363
            Closing Unit Balance: 138.363 NAV on 31-Jan-2027: INR 186.00
        """.trimIndent()
        val first = s.importCas(casJan).single()
        assertEquals("OK", first.status)
        assertEquals(138.363, s.units(ref), 1e-9)
        val again = s.importCas(casJan).single()
        assertEquals("OK", again.status)
        assertEquals(138.363, s.units(ref), 1e-9)
        assertEquals(2, s.txns.values.count { it.status == "POSTED" })
        assertEquals(2, s.txns.values.count { it.status == "SUPERSEDED" })
    }

    // 4. A redemption decreases units.
    @Test
    fun redemption_decreasesUnits() {
        val s = withOpening()
        s.allotment(
            "VM-KFINTK",
            "Redemption of 25.000 units in Folio 12345678/90 under HDFC Mid-Cap Opportunities Fund - Direct Growth " +
                "processed at NAV 182.0000 for Rs.4,550.00 on 10-Dec-2026."
        )
        assertEquals(75.0, s.units(ref), 1e-9)
    }

    // 5. A bank SIP debit before allotment adds no units; a failed SIP adds none either.
    @Test
    fun bankDebitAndFailedSip_addNoUnits() {
        val s = withOpening()
        assertNull(AllotmentParser.parse("AD-HDFCBK", "Rs.3,500.00 debited from A/c XX1234 on 01-Dec-26 towards HDFC Mutual Fund SIP. Avl bal Rs.50,000.00"))
        assertTrue(s.allotment("VM-CAMSMF", "Your SIP of Rs.3,500.00 in Folio 12345678/90 could not be processed due to insufficient balance on 01-Dec-2026."))
        assertEquals(100.0, s.units(ref), 1e-9)
    }

    private val epfRef = "MHBAN00123450000001234"
    private val today = LocalDate(2027, 3, 5)

    private val passbookNov = """
        Member ID: MHBAN00123450000001234
        Establishment ID/Name: MHBAN0012345 / ACME PVT LTD
        OB Int. Updated upto 31/03/2026 1,00,000 80,000 50,000
        Oct-2026 31-10-2026 Cont. For Due-Month 102026 1,800 1,500 300
        Nov-2026 30-11-2026 Cont. For Due-Month 112026 1,800 1,500 300
    """.trimIndent()

    private fun epfoSms(month: String, balance: String) =
        "Dear XXXXXXXX1234, your passbook balance against MHBAN00123450000001234 is Rs. $balance/-. " +
            "Contribution of Rs. 3,300/- for due month $month has been received."

    private fun epfOpening() = Store().also { it.importPassbook(EpfPassbookParser.parse(passbookNov, today), epfRef) }

    // 6. Passbook through Nov gives the Nov closing balance, as of 30 Nov.
    @Test
    fun novPassbook_isOpeningAtNovClosing() {
        val book = EpfPassbookParser.parse(passbookNov, today)
        assertEquals(LocalDate(2026, 11, 30), book.asOf)
        val s = epfOpening()
        val v = s.epf(epfRef)
        assertEquals(10_360_000L, v.employeeMinor)
        assertEquals(8_300_000L, v.employerMinor)
        assertEquals(5_060_000L, v.pensionMinor)
        assertEquals(18_660_000L, v.countedMinor)
    }

    // 7. Dec–Feb posted contributions update EPF incrementally.
    @Test
    fun decToFebContributions_addIncrementally() {
        val s = epfOpening()
        s.epfo(epfoSms("122026", "1,89,600"), LocalDate(2027, 1, 6), epfRef)
        assertEquals(18_990_000L, s.epf(epfRef).countedMinor)
        s.epfo(epfoSms("012027", "1,92,900"), LocalDate(2027, 2, 5), epfRef)
        s.epfo(epfoSms("022027", "1,96,200"), LocalDate(2027, 3, 4), epfRef)
        assertEquals(19_650_000L, s.epf(epfRef).countedMinor)
        assertEquals(990_000L, s.epf(epfRef).unsplitMinor)
    }

    // 8. A newer cumulative passbook reconciles without re-adding its closing balance.
    @Test
    fun newerPassbook_reconcilesWithoutReaddingClosing() {
        val s = epfOpening()
        s.epfo(epfoSms("122026", "1,89,600"), LocalDate(2027, 1, 6), epfRef)
        s.epfo(epfoSms("012027", "1,92,900"), LocalDate(2027, 2, 5), epfRef)
        val passbookFeb = passbookNov + """

            Dec-2026 31-12-2026 Cont. For Due-Month 122026 1,800 1,500 300
            Jan-2027 31-01-2027 Cont. For Due-Month 012027 1,800 1,500 300
            Feb-2027 28-02-2027 Cont. For Due-Month 022027 1,800 1,500 300
            Closing Balance as on 31/03/2027 1,09,000 87,500 51,500
        """.trimIndent()
        val book = EpfPassbookParser.parse(passbookFeb, today)
        assertEquals(LocalDate(2027, 2, 28), book.asOf)
        s.importPassbook(book, epfRef)
        val v = s.epf(epfRef)
        assertEquals(book.employeeMinor, v.employeeMinor)
        assertEquals(book.employerMinor, v.employerMinor)
        assertEquals(book.pensionMinor, v.pensionMinor)
        assertEquals(0L, v.unsplitMinor)
        assertEquals(19_650_000L, v.countedMinor)
    }

    // 9. A delayed EPFO posting doesn't fabricate a contribution; when it arrives it counts once.
    @Test
    fun delayedPosting_addsNothingUntilPosted() {
        val s = epfOpening()
        assertEquals(18_660_000L, s.epf(epfRef).countedMinor)
        val late = epfoSms("122026", "1,89,600")
        s.epfo(late, LocalDate(2027, 2, 20), epfRef)
        assertEquals(18_990_000L, s.epf(epfRef).countedMinor)
    }

    // 10. Running the same sync again leaves balances unchanged after the first run.
    @Test
    fun repeatedSync_isIdempotent() {
        val mf = withOpening()
        repeat(3) {
            mf.importCas(casNov)
            mf.allotment("VM-CAMSMF", sip("01-Dec-2026", "19.444", "180.0000"))
        }
        assertEquals(119.444, mf.units(ref), 1e-9)
        assertEquals(1, mf.txns.size)

        val epf = epfOpening()
        repeat(3) {
            epf.importPassbook(EpfPassbookParser.parse(passbookNov, today), epfRef)
            epf.epfo(epfoSms("122026", "1,89,600"), LocalDate(2027, 1, 6), epfRef)
        }
        assertEquals(18_990_000L, epf.epf(epfRef).countedMinor)
        assertEquals(1, epf.txns.size)
    }
}
