package com.finvault.app.intelligence

import com.finvault.app.platform.systemZone
import kotlinx.datetime.TimeZone

/** One outgoing payment the engine looks at. Category and merchant are optional context, never required. */
data class SpendEvent(
    val id: String,
    val title: String,
    val amountMinor: Long,
    val occurredAt: Long,
    val categoryName: String? = null
)

/**
 * Tunable defaults. None of these judge an amount: they only decide what counts as a repeated
 * pattern (structure) and which assumptions the projections use. Whether a change matters is
 * decided against the user's own income, surplus and goals.
 */
data class IntelligenceConfig(
    val zone: TimeZone = systemZone,
    /** A habit needs at least this many payments, in this many distinct weeks, covering this share of its span. */
    val minOccurrences: Int = 6,
    val minActiveWeeks: Int = 4,
    val minWeeklyCoverage: Double = 0.6,
    /** Ratio between amount bands used when there is no merchant name to group by. */
    val amountBandRatio: Double = 1.35,
    val baselineWeeks: Int = 6,
    val recentWeeks: Int = 6,
    /** Per-payment amount must rise this much above the inflation-adjusted baseline (0.2 = 20%). */
    val minAmountRise: Double = 0.20,
    val minFrequencyRise: Double = 1.4,
    /** Assumptions shown with every projection. */
    val inflationPct: Double = 6.0,
    val expectedReturnPct: Double = 11.0
)

enum class DataMaturity(val label: String) {
    INSUFFICIENT("Not enough history yet"),
    EARLY("Early pattern"),
    EMERGING("Emerging pattern"),
    ESTABLISHED("Established pattern")
}

enum class Verdict(val label: String) {
    AFFORDABLE("Looks affordable"),
    NOTED("Noted"),
    WORTH_A_LOOK("Worth a look"),
    CONCERNING("Needs attention")
}

/** A repeated spending behaviour found without knowing merchant, category or purpose. */
data class Habit(
    val key: String,
    val label: String,
    val categoryName: String?,
    val events: List<SpendEvent>,
    val typicalHour: Int,
    val perWeek: Double,
    val activeWeeks: Int,
    val spanWeeks: Int,
    val coverage: Double,
    val maturity: DataMaturity,
    /** True when several merchants were joined into one habit because they replaced each other at the same time of day. */
    val joinedByTiming: Boolean
)

data class Stage(val fromAt: Long, val medianMinor: Long, val count: Int)

data class Projection(val years: Int, val nominalMinor: Long, val todaysMoneyMinor: Long)

data class DriftInsight(
    val key: String,
    val label: String,
    val categoryName: String?,
    val typicalHour: Int,
    val perWeek: Double,
    val maturity: DataMaturity,
    val confidence: Double,
    val baselineAmountMinor: Long,
    val baselineAdjustedMinor: Long,
    val recentAmountMinor: Long,
    val baselinePerWeek: Double,
    val recentPerWeek: Double,
    val incrementalMonthlyMinor: Long,
    val incrementalYearlyMinor: Long,
    val stages: List<Stage>,
    val persistent: Boolean,
    val joinedByTiming: Boolean,
    val occurrences: Int,
    val firstAt: Long,
    val lastAt: Long,
    val evidence: List<SpendEvent>,
    val verdict: Verdict,
    val reasons: List<String>,
    val shouldAlert: Boolean,
    val opportunityCost: List<Projection>,
    val confirmed: Boolean = false
)

data class MonthFlow(val monthIndex: Int, val incomeMinor: Long, val expenseMinor: Long) {
    val surplusMinor: Long get() = incomeMinor - expenseMinor
}

enum class GoalKind(val label: String) {
    GENERAL("Goal"), HOME("Home"), VEHICLE("Vehicle"), EMERGENCY("Emergency fund"),
    DEBT("Pay off debt"), EDUCATION("Education"), RETIREMENT("Retirement")
}

enum class GoalStatus(val label: String) {
    DONE("Reached"), ON_TRACK("On track"), CLOSE("Slightly behind"), BEHIND("Behind"), NO_DATE("Add a target date")
}

data class GoalProgress(
    val id: String,
    val name: String,
    val kind: String,
    val targetMinor: Long,
    val savedMinor: Long,
    val targetDateMillis: Long?,
    val monthlyContributionMinor: Long,
    val monthsLeft: Int?,
    val requiredMonthlyMinor: Long?,
    val status: GoalStatus,
    val assumedReturnPct: Double
)

data class FireAssumptions(
    val expectedReturnPct: Double,
    val inflationPct: Double,
    val withdrawalRatePct: Double
) {
    /** Real (inflation-adjusted) yearly return. */
    val realReturn: Double get() = (1 + expectedReturnPct / 100) / (1 + inflationPct / 100) - 1
}

data class FirePlan(
    val ready: Boolean,
    val notReadyReason: String?,
    val assumptions: FireAssumptions,
    val annualExpenseMinor: Long,
    val fireNumberMinor: Long,
    val investableMinor: Long,
    val monthlyInvestMinor: Long,
    val monthlyInvestIsAuto: Boolean,
    val progress: Double,
    val yearsToFire: Double?,
    val yearsOptimistic: Double?,
    val yearsPessimistic: Double?,
    /** Chance (0..1) of reaching the number within [horizonYears], from a seeded simulation of uncertain returns. */
    val probabilityWithinHorizon: Double?,
    val horizonYears: Int
)

data class ExpenseForecast(
    val ready: Boolean,
    val monthsOfHistory: Int,
    val expectedMinor: Long,
    val lowMinor: Long,
    val highMinor: Long,
    val spentSoFarMinor: Long,
    val projectedMonthEndLiquidMinor: Long?
)

data class ForecastCheck(val monthKey: String, val predictedMinor: Long, val actualMinor: Long) {
    val errorPct: Double get() = if (actualMinor == 0L) 0.0 else (predictedMinor - actualMinor).toDouble() / actualMinor * 100
}

data class IntelligenceReport(
    val monthsOfHistory: Int,
    val maturity: DataMaturity,
    val habitCount: Int,
    val insights: List<DriftInsight>,
    val flows: List<MonthFlow>,
    val avgMonthlySurplusMinor: Long,
    val goals: List<GoalProgress>,
    val fire: FirePlan,
    val forecast: ExpenseForecast,
    val forecastChecks: List<ForecastCheck>,
    val assumptions: FireAssumptions,
    val investableMinor: Long,
    val liquidMinor: Long,
    /** Card dues plus loan EMIs coming up: money already spoken for. */
    val commitmentsMinor: Long,
    val projectedInvestable: List<Projection>,
    /** Share of bank balances the ledger explains; low values cap [maturity]. Null = unknown. */
    val realityCoverage: Double? = null,
    /** Money kept out of income: unconfirmed receipts from people, estimates, investment / loan money back. */
    val excludedIncome: FeatureQuality = FeatureQuality()
)
