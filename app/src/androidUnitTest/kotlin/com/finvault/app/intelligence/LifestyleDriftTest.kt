package com.finvault.app.intelligence

import com.finvault.app.data.local.FinancialTransactionEntity
import com.finvault.app.platform.startMillis
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Acceptance scenarios A-F from the product vision, on synthetic histories. */
class LifestyleDriftTest {

    private val cfg = IntelligenceConfig(zone = TimeZone.UTC)
    private val monday = 1_767_571_200_000L // 2026-01-05 00:00 UTC, a Monday
    private val now = monday + 40 * WEEK_MS
    private var seq = 0

    private fun tx(title: String, rupees: Long, type: String, at: Long) = FinancialTransactionEntity(
        id = "t${seq++}", title = title, amountMinor = rupees * 100, type = type,
        fromAccountId = null, toAccountId = null, categoryAccountId = null, occurredAt = at
    )

    /** Salary on the 1st and rent on the 3rd of every month from January to October 2026. */
    private fun baseLedger(incomeFor: (Int) -> Long): MutableList<FinancialTransactionEntity> {
        val list = mutableListOf<FinancialTransactionEntity>()
        for (m in 1..10) {
            list += tx("Salary", incomeFor(m), "INCOME", LocalDate(2026, m, 1).startMillis(TimeZone.UTC) + 3_600_000)
            list += tx("Landlord", 30_000, "EXPENSE", LocalDate(2026, m, 3).startMillis(TimeZone.UTC) + 10 * 3_600_000)
        }
        return list
    }

    /** Two weekday trips a day; the fare and merchant change by week: metro, then bike taxi, then cab. */
    private fun commute(list: MutableList<FinancialTransactionEntity>) {
        for (week in 0 until 40) for (day in 0 until 5) {
            val dayStart = monday + (week * 7L + day) * DAY_MS
            val (name, fare) = when {
                week < 12 -> "Metro" to 35L
                week < 26 -> "Rapido" to 65L
                else -> "Uber" to 115L
            }
            list += tx(name, fare, "EXPENSE", dayStart + 9 * 3_600_000)
            list += tx(name, fare, "EXPENSE", dayStart + 18 * 3_600_000 + 30 * 60_000)
        }
    }

    private fun analyse(list: List<FinancialTransactionEntity>) = IntelligenceEngine.analyse(
        EngineInput(list, emptyMap(), emptyList(), emptyList(), null, emptyList(), 0, 0, 0, now, cfg)
    )

    @Test fun a_gradualCommuteIncrease_isDetectedWithoutCategoryAndNotJudged() {
        val list = baseLedger { 100_000 }.also(::commute)
        val insight = analyse(list).insights.single()
        assertTrue(insight.stages.size >= 3)
        assertEquals(35_00L, insight.stages.first().medianMinor)
        assertEquals(115_00L, insight.stages.last().medianMinor)
        assertTrue(insight.joinedByTiming)
        // Roughly (115 - 35 adjusted for price rise) x 10 trips a week x 4.345 weeks.
        assertTrue(insight.incrementalMonthlyMinor in 3_000_00L..4_000_00L)
        assertTrue(insight.persistent)
        assertTrue(insight.opportunityCost.all { it.nominalMinor > it.todaysMoneyMinor })
        assertFalse(insight.verdict == Verdict.CONCERNING)
        assertTrue(MentorInsightEngine.message(insight, analyse(list).fire, analyse(list).assumptions).uncertain.contains("unknown"))
    }

    @Test fun b_oneTimeExpensivePurchase_neverFlagged() {
        val list = baseLedger { 100_000 }
        list += tx("Croma", 60_000, "EXPENSE", monday + 20 * WEEK_MS)
        assertTrue(analyse(list).insights.isEmpty())
    }

    @Test fun c_untitledDailyLunch_detectedWithoutMerchantOrCategory() {
        val list = baseLedger { 100_000 }
        for (week in 0 until 40) for (day in 0 until 5) {
            val fare = if (week < 20) 150L else 300L
            list += tx("UPI payment", fare, "EXPENSE", monday + (week * 7L + day) * DAY_MS + 13 * 3_600_000)
        }
        val insight = analyse(list).insights.single()
        assertEquals(13, insight.typicalHour)
        assertTrue(insight.incrementalMonthlyMinor > 0)
        assertEquals(null, insight.categoryName)
    }

    @Test fun d_sameSpendDifferentCircumstances_differentVerdicts() {
        val rich = baseLedger { 150_000 }.also(::commute)
        val tight = baseLedger { 40_000 }.also(::commute)
        val richInsight = analyse(rich).insights.single()
        val tightInsight = analyse(tight).insights.single()
        assertEquals(richInsight.incrementalMonthlyMinor, tightInsight.incrementalMonthlyMinor)
        assertTrue(tightInsight.verdict > richInsight.verdict)
        assertTrue(tightInsight.shouldAlert)
        assertFalse(richInsight.shouldAlert)
    }

    @Test fun e_incomeRise_isNotHarmfulInflation() {
        val list = baseLedger { if (it <= 5) 60_000 else 150_000 }.also(::commute)
        assertEquals(Verdict.AFFORDABLE, analyse(list).insights.single().verdict)
    }

    @Test fun f_oneOffEmergency_isNotARecurringProblem() {
        val list = baseLedger { 100_000 }
        list += tx("City Hospital", 200_000, "EXPENSE", monday + 24 * WEEK_MS)
        val report = analyse(list)
        assertTrue(report.insights.isEmpty())
        assertTrue(report.flows.any { it.expenseMinor >= 230_000_00L })
    }

    @Test fun g_downPaymentAndEmi_worstPartDecidesAndTotalCostShown() {
        val list = baseLedger { 100_000 }
        fun report(liquidRupees: Long) = IntelligenceEngine.analyse(
            EngineInput(list, emptyMap(), emptyList(), emptyList(), null, emptyList(), 0, liquidRupees * 100, 0, now, cfg)
        )
        val ok = AffordabilityEngine.assess(PurchaseQuestion(200_000_00, 10_000_00, 60), report(500_000))
        assertTrue(ok.verdict <= AffordVerdict.MANAGEABLE)
        assertTrue(ok.points.any { it.contains("Total over") })
        val heavyEmi = AffordabilityEngine.assess(PurchaseQuestion(200_000_00, 60_000_00, 60), report(500_000))
        assertTrue(heavyEmi.verdict >= AffordVerdict.STRETCH)
        val noCash = AffordabilityEngine.assess(PurchaseQuestion(200_000_00, 10_000_00, 60), report(150_000))
        assertEquals(AffordVerdict.NOT_NOW, noCash.verdict)
    }

    @Test fun h_littleHistory_hidesTargetAndForecastButStillAnswersFromFreeCash() {
        val list = baseLedger { 100_000 }.filter { it.occurredAt < monday + 3 * WEEK_MS }
        val r = IntelligenceEngine.analyse(
            EngineInput(list, emptyMap(), emptyList(), emptyList(), null, emptyList(), 0, 200_000_00, 10_000_00, now, cfg)
        )
        assertFalse(r.fire.ready)
        assertFalse(r.forecast.ready)
        val a = AffordabilityEngine.assess(PurchaseQuestion(25_000_00), r)
        assertEquals(AffordVerdict.MANAGEABLE, a.verdict)
        assertTrue(a.points.any { it.contains("Free cash") })
        assertEquals(AffordVerdict.NOT_NOW, AffordabilityEngine.assess(PurchaseQuestion(195_000_00), r).verdict)
    }

    @Test fun shortHistory_isNotTreatedAsEstablished() {
        val list = baseLedger { 100_000 }.filter { it.occurredAt < monday + 3 * WEEK_MS }
        val report = analyse(list)
        assertTrue(report.maturity < DataMaturity.ESTABLISHED)
        assertFalse(report.forecast.ready)
    }

    @Test fun opportunityCost_matchesCompoundFormula() {
        // 1,000 a month for 1 year at 12% (1% a month) = 12,682.50
        assertEquals(12_682_50L, WealthMath.futureValueMinor(1_000_00, 1, 12.0))
    }
}

class AffordabilityParseTest {
    @Test fun parsesAmountsAndIntent() {
        val a = AffordabilityEngine.parse("Can I afford a 20k phone?")!!
        assertEquals(2_000_000L, a.upfrontMinor); assertEquals(0L, a.monthlyMinor)
        assertEquals(15_000_000L, AffordabilityEngine.parse("laptop for 1.5 lakh")!!.upfrontMinor)
        val e = AffordabilityEngine.parse("EMI of ₹5,000 per month")!!
        assertEquals(500_000L, e.monthlyMinor); assertEquals(0L, e.upfrontMinor)
        assertEquals(null, AffordabilityEngine.parse("can I afford it"))
        assertEquals(1_000L, AffordabilityEngine.parse("can I buy a tea of 10 inr")!!.upfrontMinor)
        assertEquals(0L, AffordabilityEngine.parse("a different current phone for 20k")!!.monthlyMinor)
    }

    @Test fun parsesDownPaymentPlusEmiAndTenure() {
        val q = AffordabilityEngine.parse("down payment of 2L and afterwards monthly emi of 10k for 5 years")!!
        assertEquals(20_000_000L, q.upfrontMinor)
        assertEquals(1_000_000L, q.monthlyMinor)
        assertEquals(60, q.tenureMonths)
        val r = AffordabilityEngine.parse("pay 50,000 upfront then 4,000 per month for 36 months")!!
        assertEquals(5_000_000L, r.upfrontMinor); assertEquals(400_000L, r.monthlyMinor); assertEquals(36, r.tenureMonths)
    }
}
