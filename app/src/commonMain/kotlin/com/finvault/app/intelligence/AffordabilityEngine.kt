package com.finvault.app.intelligence

import com.finvault.app.ui.formatInr
import kotlin.math.pow
import com.finvault.app.ui.formatInrCompact

enum class AffordVerdict(val label: String) {
    COMFORTABLE("Comfortable"),
    MANAGEABLE("Manageable"),
    STRETCH("A stretch"),
    NOT_NOW("Not right now"),
    UNKNOWN("Need more data")
}

/** [upfrontMinor] is paid once, [monthlyMinor] every month (optionally for [tenureMonths]). */
data class PurchaseQuestion(val upfrontMinor: Long = 0, val monthlyMinor: Long = 0, val tenureMonths: Int? = null) {
    val hasBoth: Boolean get() = upfrontMinor > 0 && monthlyMinor > 0

    fun summary(): String = buildList {
        if (upfrontMinor > 0) add("${formatInrCompact(upfrontMinor)} now")
        if (monthlyMinor > 0) {
            val tenure = tenureMonths?.let { if (it % 12 == 0) " for ${it / 12} yr" else " for $it mo" } ?: ""
            add("${formatInrCompact(monthlyMinor)} a month$tenure")
        }
    }.joinToString(" + ")
}

data class AffordResult(
    val verdict: AffordVerdict,
    val headline: String,
    val points: List<String>,
    val options: List<String>
)

/**
 * Answers "can I afford X?" from the user's own cash, spending, surplus, goals and FIRE plan.
 * The 3-month cushion is a common rule of thumb used here as a default, shown in the answer.
 */
object AffordabilityEngine {

    private const val CUSHION_MONTHS = 3.0

    private val amountRegex = Regex("""(?:₹|rs\.?|inr)?\s*(\d[\d,]*(?:\.\d+)?)\s*(k|thousand|lakhs?|lacs?|l|crores?|cr)?\b""", RegexOption.IGNORE_CASE)
    private val tenureRegex = Regex("""(\d+(?:\.\d+)?)\s*(years?|yrs?|months?|mths?|mos?)\b""", RegexOption.IGNORE_CASE)
    private val monthlyWords = Regex("""\b(month|monthly|emi|emis|subscription|mth|installments?|rent)\b|/mo\b""", RegexOption.IGNORE_CASE)
    private val upfrontWords = Regex("""\b(down ?payment|upfront|up front|advance|deposit|initial|booking|one ?time|now|today)\b""", RegexOption.IGNORE_CASE)

    private fun toMinor(m: MatchResult): Long {
        val base = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return 0
        val factor = when (m.groupValues[2].lowercase()) {
            "k", "thousand" -> 1_000.0
            "l", "lac", "lacs", "lakh", "lakhs" -> 100_000.0
            "cr", "crore", "crores" -> 10_000_000.0
            else -> 1.0
        }
        return (base * factor * 100).toLong()
    }

    /**
     * Reads "can I afford a 20k phone", "EMI of ₹5,000 per month" or "down payment of 2L and afterwards
     * monthly EMI of 10k for 5 years". Each amount is labelled by the words just before it.
     */
    fun parse(text: String): PurchaseQuestion? {
        val tenures = tenureRegex.findAll(text).toList()
        val tenureMonths = tenures.firstOrNull()?.let {
            val n = it.groupValues[1].toDouble()
            (if (it.groupValues[2].lowercase().startsWith("y")) n * 12 else n).toInt().takeIf { m -> m > 0 }
        }
        val amounts = amountRegex.findAll(text)
            .filter { m -> tenures.none { t -> m.range.first <= t.range.last && m.range.last >= t.range.first } }
            .filter { toMinor(it) > 0 }
            .toList()
        if (amounts.isEmpty()) return null

        var upfront = 0L
        var monthly = 0L
        val undecided = mutableListOf<Long>()
        var previousEnd = 0
        for (m in amounts) {
            val lead = text.substring(previousEnd, m.range.first).takeLast(28)
            val tail = text.substring(m.range.last + 1).take(12)
            val value = toMinor(m)
            var consumed = m.range.last + 1
            val tailMonthly = monthlyWords.find(tail)
            val tailUpfront = upfrontWords.find(tail)
            val kind = when {
                monthlyWords.containsMatchIn(lead) && !upfrontWords.containsMatchIn(lead.substringAfterLast(" and ")) -> true
                upfrontWords.containsMatchIn(lead) -> false
                tailMonthly != null -> true.also { consumed += tailMonthly.range.last + 1 }
                tailUpfront != null -> false.also { consumed += tailUpfront.range.last + 1 }
                else -> null
            }
            when (kind) {
                true -> if (monthly == 0L) monthly = value
                false -> if (upfront == 0L) upfront = value
                null -> undecided += value
            }
            previousEnd = consumed
        }
        val anyMonthlyWord = monthlyWords.containsMatchIn(text)
        for (v in undecided) when {
            upfront == 0L && monthly == 0L -> if (anyMonthlyWord) monthly = v else upfront = v
            upfront == 0L -> upfront = v
            monthly == 0L && anyMonthlyWord -> monthly = v
        }
        return PurchaseQuestion(upfront, monthly, tenureMonths).takeIf { it.upfrontMinor > 0 || it.monthlyMinor > 0 }
    }

    fun assess(q: PurchaseQuestion, r: IntelligenceReport): AffordResult {
        val monthlyExpense = if (r.forecast.ready) r.forecast.expectedMinor else r.fire.annualExpenseMinor / 12
        if (r.monthsOfHistory < 2 || monthlyExpense <= 0) return balanceOnly(q, r)
        val upfront = if (q.upfrontMinor > 0) oneTime(q.upfrontMinor, r, monthlyExpense) else null
        val monthly = if (q.monthlyMinor > 0) recurring(q.monthlyMinor, r, monthlyExpense) else null
        val base = when {
            upfront != null && monthly != null -> combine(q, upfront, monthly)
            else -> (upfront ?: monthly)!!
        }
        val n = q.tenureMonths
        if (monthly == null || n == null) return base
        val total = q.upfrontMinor + q.monthlyMinor * n
        val i = r.assumptions.expectedReturnPct / 100 / 12
        val invested = (q.upfrontMinor * (1 + i).pow(n)).toLong() +
            if (i > 0) (q.monthlyMinor * ((1 + i).pow(n) - 1) / i).toLong() else q.monthlyMinor * n
        val extra = buildList {
            add("Total over $n months: ${formatInrCompact(total)}" +
                if (q.upfrontMinor > 0) " (${formatInrCompact(q.upfrontMinor)} now + ${formatInrCompact(q.monthlyMinor * n)} monthly)." else ".")
            add("Invested instead (${r.assumptions.expectedReturnPct.toInt()}%/yr): ~${formatInrCompact(invested)}. Illustration only.")
        }
        return base.copy(points = base.points + extra)
    }

    private fun combine(q: PurchaseQuestion, up: AffordResult, mo: AffordResult): AffordResult {
        val verdict = maxOf(up.verdict, mo.verdict)
        val worst = if (up.verdict >= mo.verdict) "the down payment" else "the monthly payment"
        val headline = when {
            up.verdict == mo.verdict -> "${verdict.label}: both the down payment and the monthly payment ${if (verdict <= AffordVerdict.MANAGEABLE) "fit" else "are tight"}."
            verdict == AffordVerdict.NOT_NOW -> "Not right now. $worst is the problem."
            else -> "${verdict.label}. $worst is what holds it back."
        }
        val points = buildList {
            add("Down payment ${formatInrCompact(q.upfrontMinor)}: ${up.verdict.label}.")
            addAll(up.points)
            add("Monthly payment ${formatInrCompact(q.monthlyMinor)}: ${mo.verdict.label}.")
            addAll(mo.points)
            if (q.tenureMonths == null) add("Add a duration, e.g. \"for 5 years\", for the total cost.")
        }
        return AffordResult(verdict, headline, points, (up.options + mo.options).distinct())
    }

    /**
     * With little history there is no "usual spending", but balance, card dues and EMIs are known.
     * Judges the one-time amount against free cash and says plainly what it can't see.
     */
    private fun balanceOnly(q: PurchaseQuestion, r: IntelligenceReport): AffordResult {
        val free = r.liquidMinor - r.commitmentsMinor
        val due = if (r.commitmentsMinor > 0) " (after ${formatInrCompact(r.commitmentsMinor)} of card dues and EMIs)" else ""
        val caveat = "I can't see your usual monthly bills yet, so check what's coming up first."
        if (q.upfrontMinor == 0L) {
            return AffordResult(
                AffordVerdict.UNKNOWN, "Can't judge a monthly cost yet.",
                listOf("Needs about 2 more months of history to see what you save each month."), emptyList()
            )
        }
        val share = if (free > 0) q.upfrontMinor.toDouble() / free else 2.0
        val verdict = when {
            q.upfrontMinor > free -> AffordVerdict.NOT_NOW
            share <= 0.10 -> AffordVerdict.COMFORTABLE
            share <= 0.35 -> AffordVerdict.MANAGEABLE
            else -> AffordVerdict.STRETCH
        }
        val headline = when (verdict) {
            AffordVerdict.COMFORTABLE -> "Yes. A small part of your free cash."
            AffordVerdict.MANAGEABLE -> "Yes, you can cover it. It uses a fair part of your free cash."
            AffordVerdict.STRETCH -> "You can cover it, but it takes most of your free cash."
            else -> "Not from your recorded cash."
        }
        val points = buildList {
            add("Free cash ${formatInrCompact(free)}$due.")
            if (verdict != AffordVerdict.NOT_NOW) add("After buying: ${formatInrCompact(free - q.upfrontMinor)} (${(share * 100).toInt()}% used).")
            if (q.monthlyMinor > 0) add("The ${formatInrCompact(q.monthlyMinor)}/month can't be judged yet.")
            add(caveat)
        }
        return AffordResult(verdict, headline, points, emptyList())
    }

    private fun oneTime(amount: Long, r: IntelligenceReport, monthlyExpense: Long): AffordResult {
        val points = mutableListOf<String>()
        val options = mutableListOf<String>()
        val liquid = r.liquidMinor - r.commitmentsMinor
        val after = liquid - amount
        val cushionBefore = liquid.toDouble() / monthlyExpense
        val cushionAfter = after.toDouble() / monthlyExpense
        val surplus = r.avgMonthlySurplusMinor

        if (after >= 0) points += "Free cash ${formatInrCompact(liquid)} → ${formatInrCompact(after)} (${one(cushionBefore)} → ${one(cushionAfter)} months of spending)."
        else points += "Free cash ${formatInrCompact(liquid)}; this is ${formatInrCompact(-after)} more."
        if (surplus > 0) points += "About ${one(amount.toDouble() / surplus)} months of your savings (${formatInrCompact(surplus)}/month)."
        else points += "No monthly surplus recently."

        if (r.forecast.ready) {
            val projected = r.forecast.spentSoFarMinor + amount
            if (projected > r.forecast.highMinor) {
                points += "Takes this month to ${formatInrCompact(projected)}, above your usual max of ${formatInrCompact(r.forecast.highMinor)}."
            }
        }
        val behind = r.goals.filter { it.status == GoalStatus.BEHIND }
        if (behind.isNotEmpty()) points += "Behind schedule: ${behind.joinToString { it.name }}."

        if (r.fire.ready) {
            val years = WealthMath.yearsToTarget(r.fire.investableMinor, r.fire.monthlyInvestMinor, r.fire.fireNumberMinor, r.assumptions.realReturn)
            val with = WealthMath.yearsToTarget(r.fire.investableMinor + amount, r.fire.monthlyInvestMinor, r.fire.fireNumberMinor, r.assumptions.realReturn)
            if (years != null && with != null && years - with >= 0.05) {
                points += "Invested instead: independence ~${one(years - with)} yrs sooner."
            }
        }

        val verdict = when {
            after < 0 -> AffordVerdict.NOT_NOW
            cushionAfter < 1 -> AffordVerdict.NOT_NOW
            cushionAfter < CUSHION_MONTHS -> AffordVerdict.STRETCH
            surplus > 0 && amount <= surplus && behind.isEmpty() -> AffordVerdict.COMFORTABLE
            else -> AffordVerdict.MANAGEABLE
        }
        val headline = when (verdict) {
            AffordVerdict.COMFORTABLE -> "Yes. Fits within a month's savings."
            AffordVerdict.MANAGEABLE -> "Affordable, but it dents your savings or goals."
            AffordVerdict.STRETCH -> "Possible, but leaves under $CUSHION_MONTHS months of cushion."
            AffordVerdict.NOT_NOW -> if (after < 0) "Not from your recorded cash." else "Not now. Leaves under a month of expenses."
            AffordVerdict.UNKNOWN -> ""
        }
        when (verdict) {
            AffordVerdict.COMFORTABLE -> options += "Buy it and keep investing as usual."
            AffordVerdict.MANAGEABLE -> {
                options += "Buy it, then trim extras for a few weeks."
                if (surplus > 0) options += "Or save ~${one(amount.toDouble() / surplus)} months first."
            }
            AffordVerdict.STRETCH, AffordVerdict.NOT_NOW -> {
                val shortfall = (CUSHION_MONTHS * monthlyExpense).toLong() + amount - liquid
                if (surplus > 0 && shortfall > 0) options += "Wait about ${kotlin.math.ceil(shortfall.toDouble() / surplus).toInt().coerceAtLeast(1)} month(s) of saving, then buy."
                options += "A cheaper option keeps your cushion."
                options += "Check any EMI against your monthly surplus."
            }
            AffordVerdict.UNKNOWN -> {}
        }
        options += "Based on tracked accounts only."
        return AffordResult(verdict, headline, points, options)
    }

    private fun recurring(monthly: Long, r: IntelligenceReport, monthlyExpense: Long): AffordResult {
        val points = mutableListOf<String>()
        val options = mutableListOf<String>()
        val surplus = r.avgMonthlySurplusMinor
        val yearly = monthly * 12
        points += "${formatInrCompact(monthly)}/month, ${formatInrCompact(yearly)}/year."
        if (surplus > 0) {
            val share = monthly.toDouble() / surplus
            points += "${(share * 100).toInt()}% of your monthly surplus (${formatInrCompact(surplus)})."
            points += "Surplus drops to ${formatInrCompact(surplus - monthly)}/month."
        } else {
            points += "No monthly surplus recently, so it would come from savings."
        }
        points += "Spending ${formatInrCompact(monthlyExpense)} → ${formatInrCompact(monthlyExpense + monthly)}/month."
        val cost = WealthMath.futureValueMinor(monthly, 10, r.assumptions.expectedReturnPct)
        points += "Invested instead (${r.assumptions.expectedReturnPct.toInt()}%/yr): ~${formatInrCompact(cost)} in 10 yrs."
        val behind = r.goals.filter { it.status == GoalStatus.BEHIND }
        if (behind.isNotEmpty()) points += "Behind schedule: ${behind.joinToString { it.name }}."
        WealthMath.yearsSaved(r.fire, monthly)?.takeIf { it >= 0.1 }?.let {
            points += "Invested instead: independence ~${one(it)} yrs sooner."
        }

        val share = if (surplus > 0) monthly.toDouble() / surplus else Double.MAX_VALUE
        val verdict = when {
            surplus <= 0 -> AffordVerdict.NOT_NOW
            share >= 0.75 -> AffordVerdict.STRETCH
            share >= 0.25 || behind.isNotEmpty() -> AffordVerdict.MANAGEABLE
            else -> AffordVerdict.COMFORTABLE
        }
        val headline = when (verdict) {
            AffordVerdict.COMFORTABLE -> "Yes. Small next to your monthly savings."
            AffordVerdict.MANAGEABLE -> "Doable, but takes a real share of your savings."
            AffordVerdict.STRETCH -> "A stretch. Uses most of your monthly savings."
            AffordVerdict.NOT_NOW -> "Not now. No monthly surplus to cover it."
            AffordVerdict.UNKNOWN -> ""
        }
        options += "Fine if it's worth it. Check how long it runs."
        if (verdict >= AffordVerdict.STRETCH) options += "A smaller plan or later start protects your goals."
        return AffordResult(verdict, headline, points, options)
    }

    private fun one(v: Double): String {
        val tenths = kotlin.math.round(v * 10).toLong()
        return if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    }
}
