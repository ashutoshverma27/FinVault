package com.finvault.app.finance

import com.finvault.app.data.local.EpfAccountEntity
import com.finvault.app.platform.toLocalDate
import kotlinx.datetime.LocalDate

/**
 * Today's estimated EPF value: balances on the "as of" date, plus the monthly contributions
 * since then, plus interest on the EPF part (employee + employer) at the yearly rate.
 * EPS (pension) earns no interest and isn't counted in net worth.
 */
object EpfMath {

    data class Value(
        val employeeMinor: Long,
        val employerMinor: Long,
        val pensionMinor: Long,
        val interestMinor: Long
    ) {
        /** What counts in net worth: employee + employer (+ estimated interest). Pension is excluded. */
        val countedMinor: Long get() = employeeMinor + employerMinor + interestMinor
    }

    fun value(account: EpfAccountEntity, today: LocalDate): Value {
        val months = monthsBetween(account.asOfMillis.toLocalDate(), today)
        var employee = account.employeeMinor
        var employer = account.employerMinor
        var interest = 0.0
        val monthlyRate = account.rateBp / 10_000.0 / 12.0
        repeat(months) {
            interest += (employee + employer) * monthlyRate
            employee += account.monthlyEmployeeMinor
            employer += account.monthlyEmployerMinor
        }
        return Value(
            employeeMinor = employee,
            employerMinor = employer,
            pensionMinor = account.pensionMinor + months * account.monthlyPensionMinor,
            interestMinor = kotlin.math.round(interest).toLong()
        )
    }

    /** Confirmed balance only: opening + posted EPFO entries. No monthly additions, no interest not yet credited. */
    fun confirmedMinor(account: EpfAccountEntity): Long = account.employeeMinor + account.employerMinor + account.unsplitMinor

    /** Interest accrued on the confirmed balance since its as-of date. An estimate: never counted in net worth. */
    fun estimatedInterestMinor(account: EpfAccountEntity, today: LocalDate): Long {
        val months = monthsBetween(account.asOfMillis.toLocalDate(), today)
        return kotlin.math.round(confirmedMinor(account) * account.rateBp / 10_000.0 / 12.0 * months).toLong()
    }

    /** Estimated counted value at the end of [targetYear], or null when that year has passed. */
    fun valueAtYear(account: EpfAccountEntity, today: LocalDate, targetYear: Int): Value? {
        if (targetYear < today.year) return null
        return value(account, LocalDate(targetYear, 12, 31))
    }

    /** Whole months from [from] to [to] (a month counts once its day is reached). */
    fun monthsBetween(from: LocalDate, to: LocalDate): Int {
        if (to <= from) return 0
        var months = (to.year - from.year) * 12 + (to.month.ordinal - from.month.ordinal)
        if (to.day < from.day) months--
        return months.coerceAtLeast(0)
    }
}
