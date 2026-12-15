package com.finvault.app.intelligence

import com.finvault.app.data.local.FinancialTransactionEntity
import com.finvault.app.data.local.ForecastLogEntity
import com.finvault.app.data.local.GoalEntity
import com.finvault.app.data.local.InsightFeedbackEntity
import com.finvault.app.data.local.IntelligenceSettingsEntity
import kotlin.math.abs

data class EngineInput(
    val transactions: List<FinancialTransactionEntity>,
    val categoryNames: Map<String, String>,
    val goals: List<GoalEntity>,
    val feedback: List<InsightFeedbackEntity>,
    val settings: IntelligenceSettingsEntity?,
    val forecasts: List<ForecastLogEntity>,
    val investableMinor: Long,
    val liquidMinor: Long,
    val commitmentsMinor: Long = 0,
    val now: Long,
    val cfg: IntelligenceConfig,
    /** What the reality layer concluded per ledger transaction id; empty = trust the ledger as it is. */
    val flowTags: Map<String, FlowTag> = emptyMap(),
    /** Share of bank balances the ledger explains (0..1), or null when unknown. */
    val realityCoverage: Double? = null
)

/** Reads the ledger and produces everything the Mentor tab shows. Pure: no database, no UI. */
object IntelligenceEngine {

    fun monthFlows(transactions: List<FinancialTransactionEntity>, cfg: IntelligenceConfig): List<MonthFlow> =
        transactions.filter { it.type == "EXPENSE" || it.type == "REFUND" || it.type == "INCOME" }
            .groupBy { monthIndexOf(it.occurredAt, cfg) }
            .map { (idx, list) ->
                var income = 0L; var expense = 0L
                for (t in list) when (t.type) {
                    "INCOME" -> income += t.amountMinor
                    "EXPENSE" -> expense += t.amountMinor
                    "REFUND" -> expense -= t.amountMinor
                }
                MonthFlow(idx, income, expense.coerceAtLeast(0))
            }
            .sortedBy { it.monthIndex }

    fun analyse(input: EngineInput): IntelligenceReport {
        val cfg = input.cfg
        val transactions = FinancialFeatureEngine.verifiedTransactions(input.transactions, input.flowTags)
        val quality = FinancialFeatureEngine.quality(input.transactions, input.flowTags)
        val currentIdx = monthIndexOf(input.now, cfg)
        val all = monthFlows(transactions, cfg)
        val closed = all.filter { it.monthIndex < currentIdx && it.expenseMinor > 0 }
        val current = all.firstOrNull { it.monthIndex == currentIdx }
        val months = closed.size

        val s = input.settings
        val assumptions = FireAssumptions(
            expectedReturnPct = (s?.expectedReturnBp ?: 1100) / 100.0,
            inflationPct = (s?.inflationBp ?: 600) / 100.0,
            withdrawalRatePct = (s?.withdrawalRateBp ?: 400) / 100.0
        )
        val planCfg = cfg.copy(expectedReturnPct = assumptions.expectedReturnPct, inflationPct = assumptions.inflationPct)

        val goals = WealthMath.goalProgress(input.goals, input.now, planCfg)
        val goalsBehind = goals.any { it.status == GoalStatus.BEHIND }

        val events = transactions.filter { it.type == "EXPENSE" }.map {
            SpendEvent(it.id, it.title, it.amountMinor, it.occurredAt, it.categoryAccountId?.let(input.categoryNames::get))
        }
        val habits = SpendingBehaviourAnalyzer.findHabits(events, planCfg)
        val feedback = input.feedback.associateBy { it.insightKey }
        val insights = LifestyleDriftDetector.detect(habits, closed, goalsBehind, input.now, planCfg)
            .filter { feedback[it.key]?.status != InsightFeedbackEntity.DISMISSED }
            .map { i ->
                val f = feedback[i.key]
                i.copy(
                    label = f?.label?.takeIf { it.isNotBlank() } ?: i.label,
                    confirmed = f?.status == InsightFeedbackEntity.CONFIRMED
                )
            }

        val recentClosed = closed.takeLast(6)
        val avgSurplus = recentClosed.takeIf { it.isNotEmpty() }?.map { it.surplusMinor }?.average()?.toLong() ?: 0L

        val monthlyExpense = (s?.monthlyExpenseOverrideMinor ?: 0L).takeIf { it > 0 } ?: median(recentClosed.map { it.expenseMinor })
        val autoInvest = avgSurplus.coerceAtLeast(0)
        val monthlyInvest = (s?.monthlyInvestMinor ?: 0L).takeIf { it > 0 } ?: autoInvest
        val fire = WealthMath.fireFor(
            input.investableMinor, monthlyInvest, (s?.monthlyInvestMinor ?: 0L) <= 0, monthlyExpense * 12, assumptions, months,
            hasOverride = (s?.monthlyExpenseOverrideMinor ?: 0L) > 0
        )

        val forecast = forecast(closed, current, input.liquidMinor)
        val checks = input.forecasts.mapNotNull { f ->
            val idx = f.monthKey.toIntOrNull() ?: return@mapNotNull null
            val actual = closed.firstOrNull { it.monthIndex == idx } ?: return@mapNotNull null
            ForecastCheck(f.monthKey, f.predictedMinor, actual.expenseMinor)
        }.takeLast(3)

        return IntelligenceReport(
            monthsOfHistory = months,
            maturity = FinancialFeatureEngine.cappedMaturity(
                when { months < 2 -> DataMaturity.INSUFFICIENT; months < 4 -> DataMaturity.EARLY; months < 9 -> DataMaturity.EMERGING; else -> DataMaturity.ESTABLISHED },
                input.realityCoverage
            ),
            realityCoverage = input.realityCoverage,
            excludedIncome = quality,
            habitCount = habits.size,
            insights = insights,
            flows = closed,
            avgMonthlySurplusMinor = avgSurplus,
            goals = goals,
            fire = fire,
            forecast = forecast,
            forecastChecks = checks,
            assumptions = assumptions,
            investableMinor = input.investableMinor,
            liquidMinor = input.liquidMinor,
            commitmentsMinor = input.commitmentsMinor,
            projectedInvestable = WealthMath.projectCorpus(input.investableMinor, monthlyInvest, planCfg, listOf(1, 5, 10))
        )
    }

    /** Expected spending from the user's own recent months: median, with a range from how much those months vary. */
    private fun forecast(closed: List<MonthFlow>, current: MonthFlow?, liquid: Long): ExpenseForecast {
        val recent = closed.takeLast(6).map { it.expenseMinor }
        val spent = current?.expenseMinor ?: 0L
        if (recent.size < 3) return ExpenseForecast(false, recent.size, 0, 0, 0, spent, null)
        val med = median(recent)
        val mad = median(recent.map { abs(it - med) })
        val spread = (mad * 1.4826 * 1.5).toLong()
        val incomeMed = median(closed.takeLast(6).map { it.incomeMinor })
        val remainingSpend = (med - spent).coerceAtLeast(0)
        val remainingIncome = (incomeMed - (current?.incomeMinor ?: 0L)).coerceAtLeast(0)
        return ExpenseForecast(
            ready = true,
            monthsOfHistory = recent.size,
            expectedMinor = med,
            lowMinor = (med - spread).coerceAtLeast(0),
            highMinor = med + spread,
            spentSoFarMinor = spent,
            projectedMonthEndLiquidMinor = liquid - remainingSpend + remainingIncome
        )
    }
}
