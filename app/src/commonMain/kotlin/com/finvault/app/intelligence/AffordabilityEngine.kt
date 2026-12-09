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
            add("Over $n months you would pay ${formatInr(total)} in total" +
                if (q.upfrontMinor > 0) " (${formatInr(q.upfrontMinor)} now + ${formatInr(q.monthlyMinor * n)} in monthly payments)." else ".")
            add("Invested instead at an assumed ${r.assumptions.expectedReturnPct.toInt()}% a year, that money could be about ${formatInrCompact(invested)} after $n months. An illustration, not a promise.")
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
            if (q.tenureMonths == null) add("I don't know how long the monthly payment runs. Add it, e.g. \"for 5 years\", to see the total cost.")
        }
        return AffordResult(verdict, headline, points, (up.options + mo.options).distinct())
    }

    /** Not enough history for spending and surplus, but the balance alone can still answer easy cases. */
    private fun balanceOnly(q: PurchaseQuestion, r: IntelligenceReport): AffordResult {
        val liquid = r.liquidMinor
        val note = "I only have ${r.monthsOfHistory} full month(s) of history, so I'm judging from your balance of ${formatInr(liquid)} alone."
        val biggest = maxOf(q.upfrontMinor, q.monthlyMinor)
        return when {
            q.upfrontMinor > liquid -> AffordResult(
                AffordVerdict.NOT_NOW, "Not from the cash you have recorded.",
                listOf(note, "The amount due now is ${formatInr(q.upfrontMinor - liquid)} more than that balance."), emptyList()
            )
            biggest * 50 <= liquid -> AffordResult(
                AffordVerdict.COMFORTABLE, "Yes. ${q.summary()} is small next to your balance.", listOf(note), emptyList()
            )
            else -> AffordResult(
                AffordVerdict.UNKNOWN, "I need a couple of months of history to answer this properly.",
                listOf(note, "I can't yet tell what you normally spend and save each month."), emptyList()
            )
        }
    }

    private fun oneTime(amount: Long, r: IntelligenceReport, monthlyExpense: Long): AffordResult {
        val points = mutableListOf<String>()
        val options = mutableListOf<String>()
        val liquid = r.liquidMinor
        val after = liquid - amount
        val cushionBefore = liquid.toDouble() / monthlyExpense
        val cushionAfter = after.toDouble() / monthlyExpense
        val surplus = r.avgMonthlySurplusMinor

        points += "Cash and bank balance: ${formatInr(liquid)} (about ${one(cushionBefore)} months of your spending)."
        if (after >= 0) points += "After this: ${formatInr(after)}, about ${one(cushionAfter)} months of spending."
        else points += "This is ${formatInr(-after)} more than the cash and bank balance you have recorded."
        if (surplus > 0) points += "That is ${one(amount.toDouble() / surplus)} months of your usual surplus (${formatInrCompact(surplus)} a month)."
        else points += "Recent months show no surplus after expenses, so there is no regular saving to replace it."

        if (r.forecast.ready) {
            val projected = r.forecast.spentSoFarMinor + amount
            if (projected > r.forecast.highMinor) {
                points += "This month's spending would reach ${formatInrCompact(projected)}, above your usual range of up to ${formatInrCompact(r.forecast.highMinor)}."
            }
        }
        val behind = r.goals.filter { it.status == GoalStatus.BEHIND }
        if (behind.isNotEmpty()) points += "${behind.joinToString { it.name }} ${if (behind.size == 1) "is" else "are"} already behind schedule."

        if (r.fire.ready) {
            val years = WealthMath.yearsToTarget(r.fire.investableMinor, r.fire.monthlyInvestMinor, r.fire.fireNumberMinor, r.assumptions.realReturn)
            val with = WealthMath.yearsToTarget(r.fire.investableMinor + amount, r.fire.monthlyInvestMinor, r.fire.fireNumberMinor, r.assumptions.realReturn)
            if (years != null && with != null && years - with >= 0.05) {
                points += "If you invested this instead, financial independence could arrive about ${one(years - with)} years sooner (an illustration, not a promise)."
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
            AffordVerdict.COMFORTABLE -> "Yes. ${formatInr(amount)} fits within what you normally save in a month."
            AffordVerdict.MANAGEABLE -> "You can afford it, but it will dent your savings or goals."
            AffordVerdict.STRETCH -> "Possible, but it leaves your safety cushion under $CUSHION_MONTHS months."
            AffordVerdict.NOT_NOW -> if (after < 0) "Not from the cash you have recorded." else "Not right now. It would leave you with under a month of expenses."
            AffordVerdict.UNKNOWN -> ""
        }
        when (verdict) {
            AffordVerdict.COMFORTABLE -> options += "Buy it, and keep your regular investing going."
            AffordVerdict.MANAGEABLE -> {
                options += "Buy it, and pause extra spending for a few weeks to rebuild the gap."
                if (surplus > 0) options += "Save for about ${one(amount.toDouble() / surplus)} months first and pay without touching your cushion."
            }
            AffordVerdict.STRETCH, AffordVerdict.NOT_NOW -> {
                val shortfall = (CUSHION_MONTHS * monthlyExpense).toLong() + amount - liquid
                if (surplus > 0 && shortfall > 0) options += "Wait about ${kotlin.math.ceil(shortfall.toDouble() / surplus).toInt().coerceAtLeast(1)} month(s) of saving, then buy."
                options += "If it's needed now, a cheaper option keeps your cushion intact."
                options += "Check any EMI against your monthly surplus, not just the price."
            }
            AffordVerdict.UNKNOWN -> {}
        }
        options += "These checks use your recorded balances. Add accounts that aren't tracked to make this more accurate."
        return AffordResult(verdict, headline, points, options)
    }

    private fun recurring(monthly: Long, r: IntelligenceReport, monthlyExpense: Long): AffordResult {
        val points = mutableListOf<String>()
        val options = mutableListOf<String>()
        val surplus = r.avgMonthlySurplusMinor
        val yearly = monthly * 12
        points += "It adds ${formatInr(monthly)} a month, ${formatInr(yearly)} a year."
        if (surplus > 0) {
            val share = monthly.toDouble() / surplus
            points += "That is ${(share * 100).toInt()}% of your usual monthly surplus (${formatInrCompact(surplus)})."
            points += "Your surplus would drop to ${formatInrCompact(surplus - monthly)} a month."
        } else {
            points += "Recent months show no surplus after expenses, so this would come from savings."
        }
        points += "Spending would rise from about ${formatInrCompact(monthlyExpense)} to ${formatInrCompact(monthlyExpense + monthly)} a month."
        val cost = WealthMath.futureValueMinor(monthly, 10, r.assumptions.expectedReturnPct)
        points += "Over 10 years that money could instead grow to about ${formatInrCompact(cost)} if invested at an assumed ${r.assumptions.expectedReturnPct.toInt()}% a year."
        val behind = r.goals.filter { it.status == GoalStatus.BEHIND }
        if (behind.isNotEmpty()) points += "${behind.joinToString { it.name }} ${if (behind.size == 1) "is" else "are"} already behind schedule."
        WealthMath.yearsSaved(r.fire, monthly)?.takeIf { it >= 0.1 }?.let {
            points += "Investing that amount instead could bring financial independence about ${one(it)} years sooner."
        }

        val share = if (surplus > 0) monthly.toDouble() / surplus else Double.MAX_VALUE
        val verdict = when {
            surplus <= 0 -> AffordVerdict.NOT_NOW
            share >= 0.75 -> AffordVerdict.STRETCH
            share >= 0.25 || behind.isNotEmpty() -> AffordVerdict.MANAGEABLE
            else -> AffordVerdict.COMFORTABLE
        }
        val headline = when (verdict) {
            AffordVerdict.COMFORTABLE -> "Yes. It's small next to what you save each month."
            AffordVerdict.MANAGEABLE -> "You can carry it, but it takes a real share of your savings."
            AffordVerdict.STRETCH -> "A stretch. It would use most of what you save each month."
            AffordVerdict.NOT_NOW -> "Not right now. You have no monthly surplus to cover it."
            AffordVerdict.UNKNOWN -> ""
        }
        options += "Fine if it's worth it to you. A monthly cost is a long commitment, so check how long it runs."
        if (verdict >= AffordVerdict.STRETCH) options += "A smaller plan, or a later start, keeps your goals on track."
        return AffordResult(verdict, headline, points, options)
    }

    private fun one(v: Double): String {
        val tenths = kotlin.math.round(v * 10).toLong()
        return if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    }
}
