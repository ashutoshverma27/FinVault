package com.finvault.app.platform

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.yearMonth

/** java.time-style helpers on kotlinx-datetime, so ported logic reads the same. */
fun localDateOf(year: Int, month: Int, day: Int): LocalDate = LocalDate(year, month, day)

fun LocalDate.isBefore(other: LocalDate) = this < other
fun LocalDate.isAfter(other: LocalDate) = this > other
fun LocalDate.plusDays(n: Long): LocalDate = plus(DatePeriod(days = n.toInt()))
fun LocalDate.minusDays(n: Long): LocalDate = minus(DatePeriod(days = n.toInt()))
fun LocalDate.plusMonths(n: Long): LocalDate = plus(DatePeriod(months = n.toInt()))
fun LocalDate.minusMonths(n: Long): LocalDate = minus(DatePeriod(months = n.toInt()))
fun LocalDate.plusYears(n: Long): LocalDate = plus(DatePeriod(years = n.toInt()))
fun LocalDate.minusYears(n: Long): LocalDate = minus(DatePeriod(years = n.toInt()))

val LocalDate.monthValue: Int get() = month.ordinal + 1
val LocalDate.dayOfMonth: Int get() = day
val LocalDate.ym: YearMonth get() = yearMonth

fun YearMonth.lengthOfMonth(): Int = numberOfDays
fun YearMonth.atDay(day: Int): LocalDate = LocalDate(year, month.ordinal + 1, day)
fun YearMonth.plusMonths(n: Long): YearMonth = atDay(1).plusMonths(n).yearMonth
fun YearMonth.minusMonths(n: Long): YearMonth = atDay(1).minusMonths(n).yearMonth
val YearMonth.monthValue: Int get() = month.ordinal + 1
fun yearMonthOf(year: Int, month: Int): YearMonth = YearMonth(year, month)

/** Epoch millis at [hour]:[minute] on this date in [zone]. */
fun LocalDate.atTimeMillis(hour: Int, minute: Int, zone: TimeZone = systemZone, second: Int = 0, nanos: Int = 0): Long =
    LocalDateTime(year, month, day, hour, minute, second, nanos).toInstant(zone).toEpochMilliseconds()

fun LocalDate.startOfDayMillis(zone: TimeZone = systemZone): Long = atStartOfDayIn(zone).toEpochMilliseconds()

/**
 * Exact "1,234.5" -> 123450 (minor units), rounding half-up past 2 decimals,
 * like BigDecimal.setScale(2, HALF_UP). Null if not a plain decimal number.
 */
fun parseMinorUnits(raw: String): Long? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val negative = text.startsWith('-')
    val body = text.removePrefix("-").removePrefix("+")
    val parts = body.split('.')
    if (parts.size > 2) return null
    val whole = parts[0]
    val frac = parts.getOrElse(1) { "" }
    if (whole.isEmpty() && frac.isEmpty()) return null
    if (!whole.all { it.isDigit() } || !frac.all { it.isDigit() }) return null
    val wholeValue = if (whole.isEmpty()) 0L else whole.trimStart('0').ifEmpty { "0" }.let {
        if (it.length > 16) return null else it.toLong()
    }
    var cents = (frac + "00").take(2).toLong()
    if (frac.length > 2 && frac[2] >= '5') cents += 1
    val value = wholeValue * 100 + cents
    return if (negative) -value else value
}
