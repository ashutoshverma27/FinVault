package com.finvault.app.finance

import kotlin.math.ceil
import kotlin.math.ln

/** EMI split and payoff for a reducing-balance loan. Amounts in paise, rate in basis points per year. */
object LoanMath {

    data class Split(val interestMinor: Long, val principalMinor: Long)

    /** Simulate monthly rounding and the smaller final instalment using the posting rules. */
    fun payoffInterest(outstandingMinor: Long, rateBp: Int, emiMinor: Long): Long? {
        if (outstandingMinor <= 0 || rateBp < 0 || emiMinor <= 0) return null
        var remaining = outstandingMinor
        var interest = 0L
        repeat(1200) {
            val payment = split(remaining, rateBp, emiMinor)
            if (payment.principalMinor == 0L) return null
            remaining -= payment.principalMinor
            interest += payment.interestMinor
            if (remaining == 0L) return interest
        }
        return null
    }

    /** One month's interest on [outstandingMinor]. */
    fun monthlyInterest(outstandingMinor: Long, rateBp: Int): Long =
        (outstandingMinor.toDouble() * rateBp / 10_000.0 / 12.0).let { kotlin.math.round(it).toLong() }

    /** How this month's EMI divides into interest and principal (principal never exceeds what's left). */
    fun split(outstandingMinor: Long, rateBp: Int, emiMinor: Long): Split {
        if (outstandingMinor <= 0) return Split(0, 0)
        val interest = monthlyInterest(outstandingMinor, rateBp).coerceAtMost(emiMinor)
        val principal = (emiMinor - interest).coerceIn(0, outstandingMinor)
        return Split(interest, principal)
    }

    /** EMIs left to clear the loan, or null if the EMI doesn't cover the interest. */
    fun monthsLeft(outstandingMinor: Long, rateBp: Int, emiMinor: Long): Int? {
        if (outstandingMinor <= 0) return 0
        if (emiMinor <= 0) return null
        val r = rateBp / 10_000.0 / 12.0
        if (r == 0.0) return ceil(outstandingMinor.toDouble() / emiMinor).toInt()
        val x = 1 - r * outstandingMinor / emiMinor
        if (x <= 0) return null
        return ceil(-ln(x) / ln(1 + r)).toInt()
    }
}
