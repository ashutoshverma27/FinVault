package com.finvault.app.finance

import com.finvault.app.platform.addMonths
import com.finvault.app.platform.currentYearMonth
import com.finvault.app.platform.keyValueStore
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.systemZone
import com.finvault.app.platform.toLocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth

/**
 * Forward-only tracking: the app learns from what is recorded after activation. Baselines
 * (averages, month-on-month change) use only full calendar months that started on or after
 * activation, so a partial first month or a backdated entry never stands in for history.
 */
object Activation {
    private const val KEY = "activated_at"
    private val prefs by lazy { keyValueStore("finvault_ledger") }

    /** First launch of this install; saved once. */
    fun firstLaunchMillis(): Long {
        val saved = prefs.getLong(KEY, 0L)
        if (saved > 0L) return saved
        val now = nowMillis()
        prefs.putLong(KEY, now)
        return now
    }

    /** Activation is the earlier of first launch and the first entry recorded (restored backups keep their start). */
    fun resolve(firstLaunchMillis: Long, firstRecordedMillis: Long?): Long =
        minOf(firstLaunchMillis, firstRecordedMillis ?: firstLaunchMillis)

    fun activationMonth(activatedAt: Long, zone: TimeZone = systemZone): YearMonth =
        activatedAt.toLocalDate(zone).let { YearMonth(it.year, it.month) }

    /** First calendar month tracked from its first day. */
    fun firstFullMonth(activatedAt: Long, zone: TimeZone = systemZone): YearMonth {
        val month = activationMonth(activatedAt, zone)
        return if (activatedAt <= month.startMillis(zone)) month else month.addMonths(1)
    }

    /** A completed month tracked from start to end. */
    fun isFullTrackedMonth(
        month: YearMonth,
        activatedAt: Long,
        current: YearMonth = currentYearMonth(),
        zone: TimeZone = systemZone
    ): Boolean = month >= firstFullMonth(activatedAt, zone) && month < current

    /** First month that can be compared with the one before it. */
    fun firstComparableMonth(activatedAt: Long, zone: TimeZone = systemZone): YearMonth =
        firstFullMonth(activatedAt, zone).addMonths(1)
}
