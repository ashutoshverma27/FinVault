package com.finvault.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import com.finvault.app.platform.dayMonthLabel
import com.finvault.app.platform.groupDigits
import com.finvault.app.platform.shortLabel
import com.finvault.app.platform.timeLabel
import com.finvault.app.platform.today
import com.finvault.app.platform.toLocalDateTime
import com.finvault.app.platform.toLocalDate as platformToLocalDate
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlin.math.abs

/** "₹1,250" for whole rupees, "₹1,250.50" otherwise (Indian grouping: ₹1,23,456). */
fun formatInr(amountMinor: Long): String {
    val sign = if (amountMinor < 0) "-" else ""
    val absMinor = abs(amountMinor)
    val rupees = groupDigits((absMinor / 100).toString(), indian = true)
    val paise = absMinor % 100
    return "$sign₹$rupees" + if (paise == 0L) "" else "." + paise.toString().padStart(2, '0')
}

/** Compact label for charts: ₹950, ₹12.5K, ₹1.2L, ₹3.4Cr. */
fun formatInrCompact(amountMinor: Long): String {
    val rupees = abs(amountMinor) / 100.0
    val sign = if (amountMinor < 0) "-" else ""
    val text = when {
        rupees >= 1_00_00_000 -> trim(rupees / 1_00_00_000) + "Cr"
        rupees >= 1_00_000 -> trim(rupees / 1_00_000) + "L"
        rupees >= 1_000 -> trim(rupees / 1_000) + "K"
        else -> trim(rupees)
    }
    return "$sign₹$text"
}

/** One decimal, half-up, trailing ".0" dropped: 12.0 -> "12", 12.46 -> "12.5". */
private fun trim(value: Double): String {
    val tenths = (value * 10 + 1e-9).let { kotlin.math.floor(it + 0.5).toLong() }
    return if (tenths % 10 == 0L) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
}

/** Formats an amount, honouring privacy mode. */
@Composable
@ReadOnlyComposable
fun money(amountMinor: Long, compact: Boolean = false): String =
    if (LocalHideAmounts.current) "₹ ••••"
    else if (compact) formatInrCompact(amountMinor)
    else formatInr(amountMinor)

fun parseAmountInput(value: String): Long? {
    val text = value.trim().replace(",", "").replace("₹", "")
    val match = Regex("""([+-]?)(\d*)(?:\.(\d*))?""").matchEntire(text) ?: return null
    val (sign, whole, fraction) = match.destructured
    if (whole.isEmpty() && fraction.isEmpty()) return null
    if (fraction.length > 2 && fraction.drop(2).any { it != '0' }) return null
    if (whole.length > 16) return null
    val minor = (whole.ifEmpty { "0" }.toLong() * 100) + fraction.take(2).padEnd(2, '0').toLong()
    return (if (sign == "-") -minor else minor).takeIf { it > 0 }
}

fun amountForInput(amountMinor: Long): String {
    val sign = if (amountMinor < 0) "-" else ""
    val absMinor = abs(amountMinor)
    val paise = absMinor % 100
    val fraction = when {
        paise == 0L -> ""
        paise % 10 == 0L -> "." + (paise / 10)
        else -> "." + paise.toString().padStart(2, '0')
    }
    return sign + (absMinor / 100) + fraction
}

fun Long.toLocalDate(): LocalDate = platformToLocalDate()

fun dayLabel(date: LocalDate): String {
    val today = today()
    return when (date) {
        today -> "Today"
        today.minus(DatePeriod(days = 1)) -> "Yesterday"
        else -> date.dayMonthLabel(withYear = date.year != today.year)
    }
}

fun shortDate(timestamp: Long): String {
    val date = timestamp.toLocalDate()
    val today = today()
    return when (date) {
        today -> "Today"
        today.minus(DatePeriod(days = 1)) -> "Yesterday"
        else -> date.shortLabel()
    }
}

fun timeOfDay(timestamp: Long): String = timestamp.toLocalDateTime().timeLabel()

fun dateTimeLabel(timestamp: Long): String =
    "${dayLabel(timestamp.toLocalDate())}, ${timeOfDay(timestamp)}"

/** "VM-HDFCBK-S" -> "HDFCBK". Leaves phone numbers and short codes alone. */
fun prettySender(sender: String): String {
    if (sender.startsWith("EMAIL:")) return com.finvault.app.sms.SmsTransactionMapper.bankName(sender) + " · Email"
    val parts = sender.trim().split('-')
    val core = when {
        parts.size >= 2 && parts[0].length == 2 && parts[1].any { it.isLetter() } -> parts[1]
        else -> sender.trim()
    }
    return core.ifBlank { "Unknown sender" }
}
