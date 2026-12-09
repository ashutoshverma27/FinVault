package com.finvault.app.intelligence

import com.finvault.app.ui.formatInr
import com.finvault.app.ui.formatInrCompact

/** The six parts of a mentor message: what, versus before, why, long-term, choices, what is uncertain. */
data class MentorMessage(
    val headline: String,
    val observed: String,
    val versusBefore: String,
    val whyItMatters: String,
    val longTerm: String,
    val choices: List<String>,
    val uncertain: String
)

/**
 * Turns structured findings into plain language. Every number comes from the detector;
 * nothing here invents transactions, motives or predictions.
 */
object MentorInsightEngine {

    fun message(i: DriftInsight, fire: FirePlan, assumptions: FireAssumptions): MentorMessage {
        val freqChanged = i.recentPerWeek / i.baselinePerWeek.coerceAtLeast(0.01) >= 1.4
        val amountChanged = i.recentAmountMinor.toDouble() / i.baselineAdjustedMinor.coerceAtLeast(1) >= 1.2
        val staged = i.stages.size >= 2

        val observed = "You make about ${one(i.recentPerWeek)} payments a week around ${SpendingBehaviourAnalyzer.hourLabel(i.typicalHour)} " +
            "(${i.occurrences} so far). " + if (i.joinedByTiming) "These were grouped by timing, as one pattern replaced another." else ""

        val versus = buildString {
            if (staged) {
                append("A typical payment moved from ${formatInr(i.stages.first().medianMinor)} to ${formatInr(i.stages.last().medianMinor)}")
                append(" (${i.stages.joinToString(" → ") { formatInrCompact(it.medianMinor) }}). ")
            } else if (amountChanged) {
                append("A typical payment was ${formatInr(i.baselineAmountMinor)} and is now ${formatInr(i.recentAmountMinor)}. ")
            }
            if (freqChanged) append("It also happens more often: ${one(i.baselinePerWeek)} → ${one(i.recentPerWeek)} per week. ")
            if (amountChanged) append("After allowing ${assumptions.inflationPct.toInt()}% yearly price rise, the earlier cost would be about ${formatInr(i.baselineAdjustedMinor)} today.")
        }.trim()

        val why = "At this pace it adds roughly ${formatInr(i.incrementalMonthlyMinor)} a month (${formatInr(i.incrementalYearlyMinor)} a year). " +
            i.reasons.joinToString(" ")

        val tenYear = i.opportunityCost.firstOrNull { it.years == 10 }
        val twenty = i.opportunityCost.firstOrNull { it.years == 20 }
        val saved = WealthMath.yearsSaved(fire, i.incrementalMonthlyMinor)
        val longTerm = buildString {
            if (tenYear != null && twenty != null) {
                append("If that amount were invested instead at an assumed ${assumptions.expectedReturnPct.toInt()}% a year, it could grow to about ")
                append("${formatInrCompact(tenYear.nominalMinor)} in 10 years and ${formatInrCompact(twenty.nominalMinor)} in 20 ")
                append("(${formatInrCompact(twenty.todaysMoneyMinor)} in today's money). ")
            }
            if (saved != null && saved >= 0.1) append("It could bring your financial-independence date forward by about ${one(saved)} years. ")
            append("These are illustrations, not guarantees.")
        }

        val choices = buildList {
            add("Keep it: if the comfort, time or safety is worth it to you, that is a valid choice. Mark it \"Worth it\".")
            add("Trim it: mix cheaper options on some days and keep the convenient one for when it matters most.")
            add("Offset it: move ${formatInrCompact(i.incrementalMonthlyMinor / 2)} a month into your investments so the habit and your goals both stay on track.")
        }

        val uncertain = buildString {
            append("Based on repeated payments only; I don't know the exact purpose or place.")
            if (i.categoryName == null) append(" No category was needed to find this.")
            if (i.maturity < DataMaturity.ESTABLISHED) append(" The pattern is still ${i.maturity.label.lowercase()}.")
            append(" Confidence ${(i.confidence * 100).toInt()}%.")
        }

        val headline = when (i.verdict) {
            Verdict.AFFORDABLE -> "${i.label}: costs have risen, and your income has kept pace"
            Verdict.NOTED -> "${i.label}: a small, steady change"
            Verdict.WORTH_A_LOOK -> "${i.label}: gradually costing more"
            Verdict.CONCERNING -> "${i.label}: a rising cost while your surplus is under pressure"
        }
        return MentorMessage(headline, observed, versus, why, longTerm, choices, uncertain)
    }

    /** One calm line for the top of the screen. */
    fun overview(r: IntelligenceReport): String = when {
        r.monthsOfHistory < 2 -> "I'm still learning your normal. A couple more months of history and I can start spotting changes."
        r.insights.none { it.shouldAlert } -> "Nothing needs your attention. Your regular spending looks steady against your own history."
        else -> "${r.insights.count { it.shouldAlert }} repeated spending change(s) are worth a look."
    }

    private fun one(v: Double): String {
        val tenths = kotlin.math.round(v * 10).toLong()
        return if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    }
}
