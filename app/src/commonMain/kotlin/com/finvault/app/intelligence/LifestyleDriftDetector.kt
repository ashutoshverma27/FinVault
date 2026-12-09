package com.finvault.app.intelligence

import com.finvault.app.platform.monthNumberCompat
import com.finvault.app.platform.toLocalDate
import kotlin.math.pow

internal fun monthIndexOf(millis: Long, cfg: IntelligenceConfig): Int {
    val d = millis.toLocalDate(cfg.zone)
    return d.year * 12 + d.monthNumberCompat - 1
}

/**
 * Compares a habit's recent behaviour with its own earlier behaviour. Only repeated, persistent
 * changes are reported; a single large purchase never forms a habit, so it can never trigger this.
 */
object LifestyleDriftDetector {

    fun detect(
        habits: List<Habit>,
        flows: List<MonthFlow>,
        goalsBehind: Boolean,
        now: Long,
        cfg: IntelligenceConfig
    ): List<DriftInsight> = habits.mapNotNull { detectOne(it, flows, goalsBehind, now, cfg) }
        .sortedByDescending { it.incrementalMonthlyMinor }

    private fun detectOne(h: Habit, flows: List<MonthFlow>, goalsBehind: Boolean, now: Long, cfg: IntelligenceConfig): DriftInsight? {
        val events = h.events
        val last = events.last().occurredAt
        if (now - last > 35 * DAY_MS) return null // habit has stopped; nothing to act on

        val recentStart = last - cfg.recentWeeks * WEEK_MS + 1
        val baselineEnd = events.first().occurredAt + cfg.baselineWeeks * WEEK_MS
        if (baselineEnd >= recentStart) return null // not enough history to compare two separate periods

        val baseline = events.filter { it.occurredAt < baselineEnd }
        val recent = events.filter { it.occurredAt >= recentStart }
        if (baseline.size < 3 || recent.size < 3) return null

        val b = median(baseline.map { it.amountMinor })
        val r = median(recent.map { it.amountMinor })
        val fB = baseline.size.toDouble() / cfg.baselineWeeks
        val fR = recent.size.toDouble() / cfg.recentWeeks

        // Prices rise over time: compare against the baseline as it would cost today.
        val midBaseline = (events.first().occurredAt + baselineEnd) / 2
        val midRecent = (recentStart + last) / 2
        val gapYears = (midRecent - midBaseline) / (365.25 * DAY_MS)
        val bAdj = (b * (1 + cfg.inflationPct / 100).pow(gapYears)).toLong()

        val amountRise = r.toDouble() / bAdj.coerceAtLeast(1) - 1
        val freqRise = fR / fB
        val amountUp = amountRise >= cfg.minAmountRise
        val freqUp = freqRise >= cfg.minFrequencyRise
        if (!amountUp && !freqUp) return null

        val recentMonthly = r * fR * WEEKS_PER_MONTH
        val baselineMonthly = bAdj * fB * WEEKS_PER_MONTH
        val incremental = (recentMonthly - baselineMonthly).toLong()
        if (incremental <= 0) return null

        val typicalExpense = median(flows.map { it.expenseMinor })
        // Material = noticeable against this person's own monthly spending (or at least ₹100 with no history).
        val materialFloor = if (typicalExpense > 0) typicalExpense / 50 else 10_000L
        if (incremental < materialFloor) return null

        val persistent = isPersistent(recent, recentStart, last, bAdj, fB, amountUp, cfg)
        val confidence = (
            (h.activeWeeks / 16.0).coerceAtMost(1.0) * 0.4 +
                h.coverage * 0.3 +
                (if (persistent) 0.2 else 0.0) +
                (if (h.joinedByTiming) 0.0 else 0.1)
            ).coerceIn(0.0, 1.0)

        val context = assess(incremental, midBaseline, flows, goalsBehind, cfg)
        val shouldAlert = context.first >= Verdict.WORTH_A_LOOK && persistent &&
            h.maturity >= DataMaturity.EMERGING && confidence >= 0.5

        return DriftInsight(
            key = h.key,
            label = h.label,
            categoryName = h.categoryName,
            typicalHour = h.typicalHour,
            perWeek = fR,
            maturity = h.maturity,
            confidence = confidence,
            baselineAmountMinor = b,
            baselineAdjustedMinor = bAdj,
            recentAmountMinor = r,
            baselinePerWeek = fB,
            recentPerWeek = fR,
            incrementalMonthlyMinor = incremental,
            incrementalYearlyMinor = incremental * 12,
            stages = SpendingBehaviourAnalyzer.stages(events),
            persistent = persistent,
            joinedByTiming = h.joinedByTiming,
            occurrences = events.size,
            firstAt = events.first().occurredAt,
            lastAt = last,
            evidence = events.takeLast(6).reversed(),
            verdict = context.first,
            reasons = context.second,
            shouldAlert = shouldAlert,
            opportunityCost = WealthMath.opportunityCost(incremental, cfg)
        )
    }

    private fun isPersistent(
        recent: List<SpendEvent>, recentStart: Long, last: Long,
        bAdj: Long, fB: Double, amountUp: Boolean, cfg: IntelligenceConfig
    ): Boolean {
        if (amountUp) {
            val mid = (recentStart + last) / 2
            val first = recent.filter { it.occurredAt < mid }
            val second = recent.filter { it.occurredAt >= mid }
            if (first.isEmpty() || second.isEmpty()) return false
            val floor = bAdj * (1 + cfg.minAmountRise / 2)
            return median(first.map { it.amountMinor }) >= floor && median(second.map { it.amountMinor }) >= floor
        }
        val lastWeek = last.floorDiv(WEEK_MS)
        val counts = (0..2).map { k -> recent.count { it.occurredAt.floorDiv(WEEK_MS) == lastWeek - k } }
        return counts.all { it >= fB } && counts.average() >= fB * 1.25
    }

    /** Judges the change against this person's own income, surplus and goals, not against a fixed rule. */
    private fun assess(
        incrementalMonthly: Long, baselineMid: Long, flows: List<MonthFlow>, goalsBehind: Boolean, cfg: IntelligenceConfig
    ): Pair<Verdict, List<String>> {
        val withIncome = flows.filter { it.incomeMinor > 0 }
        if (withIncome.size < 3) return Verdict.NOTED to listOf("Not enough income history to judge affordability yet.")
        val now3 = flows.takeLast(3)
        val surplusNow = now3.map { it.surplusMinor }.average().toLong()
        val incomeNow = now3.map { it.incomeMinor }.average().toLong()
        val bm = monthIndexOf(baselineMid, cfg)
        val then = flows.filter { it.monthIndex in (bm - 1)..(bm + 1) }
        val surplusThen = then.takeIf { it.isNotEmpty() }?.map { it.surplusMinor }?.average()?.toLong()
        val incomeThen = then.takeIf { it.isNotEmpty() }?.map { it.incomeMinor }?.average()?.toLong()
        val reasons = mutableListOf<String>()

        if (surplusNow <= 0) {
            reasons += "Recent months left no surplus after expenses, so every repeated cost counts."
            return Verdict.CONCERNING to reasons
        }
        if (incomeThen != null && surplusThen != null && incomeNow - incomeThen >= 2 * incrementalMonthly && surplusNow >= surplusThen * 0.9) {
            reasons += "Your income has grown by more than twice this increase and your monthly surplus has held up."
            return Verdict.AFFORDABLE to reasons
        }
        val share = incrementalMonthly.toDouble() / surplusNow
        if (share >= 0.25) {
            reasons += "This is about ${(share * 100).toInt()}% of what you typically have left each month."
            val surplusFell = surplusThen != null && surplusNow < surplusThen * 0.75
            if (surplusFell) reasons += "Your monthly surplus is lower than it was when this habit began."
            if (goalsBehind) reasons += "At least one goal is behind schedule."
            return (if (surplusFell || goalsBehind) Verdict.CONCERNING else Verdict.WORTH_A_LOOK) to reasons
        }
        reasons += "This is about ${(share * 100).toInt()}% of your usual monthly surplus: small next to what you save."
        if (goalsBehind) {
            reasons += "At least one goal is behind schedule, so small amounts still help."
            return Verdict.WORTH_A_LOOK to reasons
        }
        return Verdict.NOTED to reasons
    }
}
