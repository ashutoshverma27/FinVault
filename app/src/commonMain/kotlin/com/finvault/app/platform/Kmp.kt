package com.finvault.app.platform

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.Instant

fun nowMillis(): Long = Clock.System.now().toEpochMilliseconds()

val systemZone: TimeZone get() = TimeZone.currentSystemDefault()

fun today(zone: TimeZone = systemZone): LocalDate = Clock.System.todayIn(zone)

fun Long.toLocalDateTime(zone: TimeZone = systemZone): LocalDateTime =
    Instant.fromEpochMilliseconds(this).toLocalDateTime(zone)

fun Long.toLocalDate(zone: TimeZone = systemZone): LocalDate = toLocalDateTime(zone).date

fun LocalDate.startMillis(zone: TimeZone = systemZone): Long = atStartOfDayIn(zone).toEpochMilliseconds()

fun currentYearMonth(): YearMonth = today().let { YearMonth(it.year, it.month) }

val MONTH_NAMES = listOf(
    "January", "February", "March", "April", "May", "June",
    "July", "August", "September", "October", "November", "December"
)
private val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

fun monthName(month: Int): String = MONTH_NAMES[month - 1]
fun monthShort(month: Int): String = MONTH_NAMES[month - 1].take(3)

val LocalDate.monthNumberCompat: Int get() = month.ordinal + 1
val YearMonth.monthNumberCompat: Int get() = month.ordinal + 1

/** "Mon, 5 Jan" (+ " 2025" when [withYear]). */
fun LocalDate.dayMonthLabel(withYear: Boolean): String =
    "${DAY_NAMES[dayOfWeek.ordinal]}, $day ${monthShort(monthNumberCompat)}" + if (withYear) " $year" else ""

fun LocalDate.shortLabel(): String = "$day ${monthShort(monthNumberCompat)}"

fun YearMonth.label(): String = "${monthName(monthNumberCompat)} $year"

/** "3:05 PM". */
fun LocalDateTime.timeLabel(): String {
    val h = hour % 12
    return "${if (h == 0) 12 else h}:${minute.toString().padStart(2, '0')} ${if (hour < 12) "AM" else "PM"}"
}

fun pad2(value: Int): String = value.toString().padStart(2, '0')

/** Fixed decimals with optional thousands grouping: 1234.5 -> "1,234.50". Replaces "%,.2f".format(...). */
fun formatDecimal(value: Double, decimals: Int, grouping: Boolean = true, indian: Boolean = false): String {
    val factor = 10.0.pow(decimals)
    val scaled = (abs(value) * factor).roundToLong()
    val whole = scaled / factor.toLong()
    val fraction = scaled % factor.toLong()
    val wholeText = if (grouping) groupDigits(whole.toString(), indian) else whole.toString()
    val sign = if (value < 0 && scaled != 0L) "-" else ""
    return sign + wholeText + if (decimals > 0) "." + fraction.toString().padStart(decimals, '0') else ""
}

/** "1234567" -> "1,234,567" or Indian "12,34,567". */
fun groupDigits(digits: String, indian: Boolean): String {
    if (digits.length <= 3) return digits
    val last3 = digits.takeLast(3)
    val rest = digits.dropLast(3)
    val size = if (indian) 2 else 3
    val groups = rest.reversed().chunked(size).map { it.reversed() }.reversed()
    return groups.joinToString(",") + "," + last3
}

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
fun randomId(): String = kotlin.uuid.Uuid.random().toString()

fun YearMonth.addMonths(n: Int): YearMonth {
    val total = year * 12 + month.ordinal + n
    return YearMonth(total.floorDiv(12), total.mod(12) + 1)
}

fun YearMonth.startMillis(zone: TimeZone = systemZone): Long = LocalDate(year, month.ordinal + 1, 1).startMillis(zone)
