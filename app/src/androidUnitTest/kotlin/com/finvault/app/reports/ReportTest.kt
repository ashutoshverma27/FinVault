package com.finvault.app.reports

import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.platform.startMillis
import com.finvault.app.ui.findings
import com.finvault.app.ui.forecastChecks
import com.finvault.app.ui.spendingAnswer
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import org.junit.Assert.*
import org.junit.Test

class ReportTest {
    private val day = "2026-11-15"
    private val bank = Report(ReportKind.BANK, "bank", day, "Bank")
    private fun tx(id: String, amount: Long = 10000, date: String = day, type: String = "EXPENSE") =
        TransactionListItem(id, "Coffee", amount, type, LocalDate.parse(date).startMillis(), "", null, null,
            if (type == "REFUND") "bank" else null, if (type == "REFUND") null else "bank", "Food", null, null)

    @Test fun statementColumnsAndReview() {
        val report = bank.parseText("""Date,Narration,Withdrawal Amt.,Deposit Amt.,Chq./Ref.No.,Closing Balance
            |14/11/26,"Store, Delhi","1,100.00",,AA,1700
            |15-Nov-2026,Refund,,100,BB,1800
            |15/11/2026,Invalid,200,100,XX,500
            |16/11/26,Future,100,,ZZ,1400""".trimMargin())
        assertEquals(2, report.skipped)
        assertEquals(-110000L, report.entries.first().delta)
        assertEquals("Store, Delhi", report.entries.first().description)
        val result = report.compare(listOf(tx("refund", type = "REFUND")), mapOf("refund" to "BB"), day, 180100)
        assertEquals(listOf(Match.HISTORICAL, Match.REFERENCE), result.status)
        assertNull(result.gap)
        val complete = report.copy(skipped = 0).compare(emptyList(), emptyMap(), day, 180100)
        assertEquals(100L, complete.gap)
        assertEquals(1, result.eligible)
        assertEquals(report, report.stored().read())
    }

    @Test fun textPdfRequiresDirectionForBank() {
        val text = "15/11/26 Shop 100.00 DR 200.00\n15/11/26 Cafe 50.00 150.00\n15/11/26 Refund 30.00 CR"
        assertEquals(listOf(-10000L, 3000L), bank.parseText(text).entries.map { it.delta })
        val card = bank.copy(kind = ReportKind.CARD).parseText(text)
        assertEquals(listOf(-10000L, -5000L, 3000L), card.entries.map { it.delta })
    }

    @Test fun runningBalancesAndCardCutoffs() {
        val bankRows = bank.parseText("Date,Description,Amount,Balance\n15-11-26,Lunch,-40,60\n15-11-26,Tea,-20,100")
        val result = bankRows.compare(emptyList(), emptyMap(), day, 6100L)
        assertEquals(100L, result.gap)
        val card = bankRows.copy(kind = ReportKind.CARD, amounts = mapOf("Statement due" to 20000L))
        assertEquals(-100L, card.compare(emptyList(), emptyMap(), day, 19900L).gap)
        val other = card.copy(values = mapOf("Statement date" to "2026-11-01"))
        assertNull(other.compare(emptyList(), emptyMap(), day, 19900L).gap)
    }

    @Test fun repeatedAmountsAndConflicts() {
        val line = StatementLine(day, "Coffee", -10000, "A")
        val report = bank.copy(entries = listOf(line, line.copy(reference = "B")))
        val ledger = listOf(tx("1"), tx("2"), tx("3").copy(fromAccountId = "another"))
        assertEquals(0, report.compare(ledger, emptyMap(), day).matched)
        assertEquals(2, report.compare(ledger, mapOf("1" to "B", "2" to "A"), day).matched)
        val mixed = report.compare(ledger, mapOf("1" to "A", "2" to "C"), day)
        assertEquals(listOf(Match.REFERENCE, Match.CONFLICT), mixed.status)
        assertEquals("2", mixed.unmatched.single().id)
        assertEquals(0, report.compare(emptyList(), emptyMap(), day).matched)
    }

    @Test fun fundLookThroughAndDateAlignment() {
        val csv = "ISIN,Name of Instrument,Industry,% to Net Assets\nINE123456789,Alpha,Banks,12%\nINE123456789,Alpha,Banks,3%\nINE123456780,Beta,Auto,30%"
        val fund = bank.copy(kind = ReportKind.FUND).parseText(csv)
        val other = fund.copy(subject = "other").parseText(csv.replace("12%", "4%"))
        assertEquals(37.0, fund.overlap(other)!!, 0.001)
        assertNull(fund.overlap(other.copy(day = "2026-10-01")))
        val holding = HoldingEntity("bank", "MF", "Growth", "MF", 10.0, 100.0, day, "Test")
        val stock = holding.copy(id = "direct", isin = "INE123456789", assetType = "STOCK", units = 1.0)
        val parts = exposures(listOf(holding, stock), listOf(fund))
        assertEquals(25000L, parts.filter { it.sector == "Banks" }.sumOf { it.amount })
    }

    @Test fun xlsxHandlesGapsSharedStringsAndPercentages() {
        val stream = ByteArrayOutputStream()
        ZipOutputStream(stream).use { zip ->
            fun add(path: String, xml: String) {
                zip.putNextEntry(ZipEntry("xl/$path.xml"))
                zip.write(xml.toByteArray())
                zip.closeEntry()
            }
            add("sharedStrings", "<sst><si><t>ISIN</t></si><si><t>Name</t></si><si><t>% of NAV</t></si></sst>")
            add("styles", """<cellXfs><xf numFmtId="0"/><xf numFmtId="10"/></cellXfs>""")
            add("worksheets/sheet2", """<sheetData><row><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="D1" t="s"><v>2</v></c></row>
                <row><c r="A2" t="inlineStr"><is><t>INE123456789</t></is></c><c r="B2" t="inlineStr"><is><t>Alpha</t></is></c><c r="D2" s="1"><v>0.071</v></c></row></sheetData>""")
        }
        val report = bank.copy(kind = ReportKind.FUND).parse(stream.toByteArray(), "", 2)
        assertEquals(7.1, report.allocations.single().weight, 0.001)
    }

    @Test fun labelledReportsAndDuplicateFields() {
        fun parse(kind: ReportKind, text: String) = bank.copy(kind = kind).parseText(text)
        val credit = parse(ReportKind.CREDIT, "Credit score: 744\nCredit limit: ₹2,00,000\nOutstanding: 50,000\nEMI 500\nEMI 600")
        assertEquals(2, credit.skipped)
        assertTrue(credit.findings(emptyList(), emptyList()).single().contains("25.00%"))
        assertEquals(12300L, parse(ReportKind.TAX, "TDS,123").amounts["TDS"])
        assertEquals(day, parse(ReportKind.POLICY, "Expiry date: 15 Nov 2026").values["Expiry"])
        assertEquals(day, parse(ReportKind.INVOICE, "Warranty expires: 15/11/2026").values["Warranty"])
        assertEquals(100000L, parse(ReportKind.SALARY, "Net pay: 1,000").amounts["Net pay"])
        assertEquals("7.5%", parse(ReportKind.LOAN, "Rate of interest: 7.5%").values["Interest rate"])
        assertEquals("120", parse(ReportKind.POWER, "Units consumed: 120 kWh").values["Units"])
        assertEquals(325L, parse(ReportKind.MARKET, "Dividend per share: 3.25").amounts["Dividend per share"])
    }

    @Test fun replayExcludesFutureTransfersAndPartialMonths() {
        val rows = (7..11).flatMap { month ->
            val prefix = "2026-${month.toString().padStart(2, '0')}"
            listOf(tx("early", date = "$prefix-10"), tx("late", if (month == 11) 25000 else 15000, "$prefix-20"),
                tx("transfer", 100000, "$prefix-20", "TRANSFER"))
        }
        val activation = LocalDate(2026, 7, 12).startMillis()
        val check = forecastChecks(rows, activation, YearMonth(2026, 12)).single()
        assertEquals(25000L, check.estimate)
        assertEquals(35000L, check.actual)
        val answer = spendingAnswer("How much did I spend on food?", rows + tx("refund", 3000, type = "REFUND"), activation, LocalDate.parse(day).startMillis())
        assertTrue(answer.contains("₹70 "))
    }
}
