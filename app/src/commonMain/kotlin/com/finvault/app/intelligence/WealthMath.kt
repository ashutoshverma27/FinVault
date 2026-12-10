package com.finvault.app.intelligence

import com.finvault.app.platform.toLocalDate
import com.finvault.app.platform.monthNumberCompat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.random.Random

/** Deterministic money maths. Every projection is hypothetical and carries its assumptions. */
object WealthMath {

    /** Value of investing [monthlyMinor] every month for [years] at [annualReturnPct], compounded monthly. */
    fun futureValueMinor(monthlyMinor: Long, years: Int, annualReturnPct: Double): Long {
        val n = years * 12
        val i = annualReturnPct / 100 / 12
        if (i <= 0.0) return monthlyMinor * n
        return (monthlyMinor * ((1 + i).pow(n) - 1) / i).roundToLong()
    }

    fun opportunityCost(monthlyMinor: Long, cfg: IntelligenceConfig, horizons: List<Int> = listOf(5, 10, 20)): List<Projection> =
        horizons.map { y ->
            val nominal = futureValueMinor(monthlyMinor, y, cfg.expectedReturnPct)
            val real = (nominal / (1 + cfg.inflationPct / 100).pow(y)).roundToLong()
            Projection(y, nominal, real)
        }

    /** Corpus growth with a monthly contribution, in nominal terms. */
    fun projectCorpus(corpusMinor: Long, monthlyMinor: Long, cfg: IntelligenceConfig, horizons: List<Int>): List<Projection> =
        horizons.map { y ->
            val i = cfg.expectedReturnPct / 100 / 12
            val n = y * 12
            val nominal = (corpusMinor * (1 + i).pow(n)).roundToLong() + futureValueMinor(monthlyMinor, y, cfg.expectedReturnPct)
            Projection(y, nominal, (nominal / (1 + cfg.inflationPct / 100).pow(y)).roundToLong())
        }

    private fun monthsBetween(fromMillis: Long, toMillis: Long, cfg: IntelligenceConfig): Int {
        val a = fromMillis.toLocalDate(cfg.zone)
        val b = toMillis.toLocalDate(cfg.zone)
        return (b.year - a.year) * 12 + (b.monthNumberCompat - a.monthNumberCompat)
    }

    fun goalProgress(
        goals: List<com.finvault.app.data.local.GoalEntity>,
        now: Long,
        cfg: IntelligenceConfig
    ): List<GoalProgress> = goals.map { g ->
        val months = g.targetDateMillis?.let { monthsBetween(now, it, cfg).coerceAtLeast(0) }
        val years = (months ?: 0) / 12.0
        val returnPct = if (years < 3) 5.0 else cfg.expectedReturnPct
        val i = returnPct / 100 / 12
        val required = months?.let { n ->
            if (g.savedMinor >= g.targetMinor) 0L
            else if (n == 0) g.targetMinor - g.savedMinor
            else {
                val grown = g.savedMinor * (1 + i).pow(n)
                val need = (g.targetMinor - grown).coerceAtLeast(0.0)
                (need * i / ((1 + i).pow(n) - 1)).roundToLong()
            }
        }
        val status = when {
            g.savedMinor >= g.targetMinor -> GoalStatus.DONE
            required == null -> GoalStatus.NO_DATE
            g.monthlyContributionMinor >= required -> GoalStatus.ON_TRACK
            g.monthlyContributionMinor >= required * 0.8 -> GoalStatus.CLOSE
            else -> GoalStatus.BEHIND
        }
        GoalProgress(
            g.id, g.name, g.kind, g.targetMinor, g.savedMinor, g.targetDateMillis,
            g.monthlyContributionMinor, months, required, status, returnPct
        )
    }

    /**
     * Months until [corpusMinor] plus monthly saving reaches [targetMinor], in today's money
     * (real return), or null if it takes more than 60 years.
     */
    fun yearsToTarget(corpusMinor: Long, monthlyMinor: Long, targetMinor: Long, realReturn: Double): Double? {
        if (corpusMinor >= targetMinor) return 0.0
        val i = (1 + realReturn).pow(1.0 / 12) - 1
        var balance = corpusMinor.toDouble()
        for (m in 1..720) {
            balance = balance * (1 + i) + monthlyMinor
            if (balance >= targetMinor) return m / 12.0
        }
        return null
    }

    /**
     * Seeded simulation of uncertain returns (about 14% yearly volatility in real terms):
     * the share of runs that reach the target within [years]. A rough guide, not a promise.
     */
    fun probabilityWithin(corpusMinor: Long, monthlyMinor: Long, targetMinor: Long, realReturn: Double, years: Int, runs: Int = 1000): Double {
        if (corpusMinor >= targetMinor) return 1.0
        val rnd = Random(42)
        val mu = (1 + realReturn).pow(1.0 / 12) - 1
        val sigma = 0.14 / sqrt(12.0)
        var hits = 0
        repeat(runs) {
            var balance = corpusMinor.toDouble()
            for (m in 1..years * 12) {
                val z = sqrt(-2 * ln(1 - rnd.nextDouble())) * cos(2 * kotlin.math.PI * rnd.nextDouble())
                balance = (balance * (1 + mu + sigma * z)).coerceAtLeast(0.0) + monthlyMinor
            }
            if (balance >= targetMinor) hits++
        }
        return hits.toDouble() / runs
    }

    fun fireFor(
        investableMinor: Long,
        monthlyInvestMinor: Long,
        monthlyInvestIsAuto: Boolean,
        annualExpenseMinor: Long,
        assumptions: FireAssumptions,
        monthsOfHistory: Int,
        hasOverride: Boolean = false,
        horizonYears: Int = 15
    ): FirePlan {
        val number = (annualExpenseMinor / (assumptions.withdrawalRatePct / 100)).roundToLong()
        // Spending from under 3 months is too thin to base a target on: wait, or use the user's own figure.
        val notReady = when {
            !hasOverride && monthsOfHistory < 3 -> "Needs 3 months of history, or set your monthly spend in Settings."
            annualExpenseMinor <= 0 -> "Set your monthly spend in Settings."
            else -> null
        }
        if (notReady != null) {
            return FirePlan(false, notReady, assumptions, annualExpenseMinor, number, investableMinor, monthlyInvestMinor, monthlyInvestIsAuto, 0.0, null, null, null, null, horizonYears)
        }
        val real = assumptions.realReturn
        return FirePlan(
            ready = true,
            notReadyReason = null,
            assumptions = assumptions,
            annualExpenseMinor = annualExpenseMinor,
            fireNumberMinor = number,
            investableMinor = investableMinor,
            monthlyInvestMinor = monthlyInvestMinor,
            monthlyInvestIsAuto = monthlyInvestIsAuto,
            progress = (investableMinor.toDouble() / number).coerceIn(0.0, 1.0),
            yearsToFire = yearsToTarget(investableMinor, monthlyInvestMinor, number, real),
            yearsOptimistic = yearsToTarget(investableMinor, monthlyInvestMinor, number, real + 0.02),
            yearsPessimistic = yearsToTarget(investableMinor, monthlyInvestMinor, number, real - 0.02),
            probabilityWithinHorizon = probabilityWithin(investableMinor, monthlyInvestMinor, number, real, horizonYears),
            horizonYears = horizonYears
        )
    }

    /** Years sooner FIRE arrives if [extraMonthlyMinor] more were invested each month (positive = sooner). */
    fun yearsSaved(plan: FirePlan, extraMonthlyMinor: Long): Double? {
        if (!plan.ready || extraMonthlyMinor <= 0) return null
        val real = plan.assumptions.realReturn
        val base = yearsToTarget(plan.investableMinor, plan.monthlyInvestMinor, plan.fireNumberMinor, real) ?: return null
        val with = yearsToTarget(plan.investableMinor, plan.monthlyInvestMinor + extraMonthlyMinor, plan.fireNumberMinor, real) ?: return null
        return (base - with).takeIf { abs(it) > 0.01 }
    }
}
