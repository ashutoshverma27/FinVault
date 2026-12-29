package com.finvault.app.finance

import com.finvault.app.platform.addMonths
import com.finvault.app.platform.currentYearMonth
import com.finvault.app.platform.keyValueStore
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.systemZone
import com.finvault.app.platform.toLocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth

/**
 * Forward-only tracking: the app learns from what is recorded after activation. Baselines
 * (averages, month-on-month change) use only full calendar months that started on or after
 * activation, so a partial first month or a backdated entry never stands in for history.
 */
object Activation {
    private const val KEY = "activated_at"
    private const val CHOSEN = "tracking_start_chosen"
    private val prefs by lazy { keyValueStore("finvault_ledger") }
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** True after the one-time start date has been saved. */
    fun isChosen(): Boolean {
        if (prefs.getInt(CHOSEN, 0) == 1) return true
        // Older installs already stored a start on first launch; keep tracking on upgrade.
        if (prefs.getLong(KEY, 0L) > 0L) {
            prefs.putInt(CHOSEN, 1)
            return true
        }
        return false
    }

    fun needsChoice(): Boolean = !isChosen()

    /** Default shown on the one-time picker: a previously saved start, otherwise today. */
    fun suggestedStartMillis(): Long {
        val saved = prefs.getLong(KEY, 0L)
        return if (saved > 0L) saved else nowMillis()
    }

    /**
     * Tracking start. After the one-time choice this is that date. Before it, callers
     * must not import SMS or mail; the unsaved fallback is "now" so a stray query
     * cannot pull history.
     */
    fun firstLaunchMillis(): Long {
        val saved = prefs.getLong(KEY, 0L)
        if (saved > 0L) return saved
        return nowMillis()
    }

    /** Saves the start date once. Later calls are ignored. */
    fun setOnce(startMillis: Long): Boolean {
        if (isChosen()) return false
        val start = minOf(startMillis, nowMillis())
        prefs.putLong(KEY, start)
        prefs.putInt(CHOSEN, 1)
        _revision.value = _revision.value + 1
        return true
    }

    /**
     * After the start date is chosen, that date is activation. Until then, a restored
     * backup can still pull activation back to its first recorded entry.
     */
    fun resolve(firstLaunchMillis: Long, firstRecordedMillis: Long?): Long =
        if (isChosen()) firstLaunchMillis
        else minOf(firstLaunchMillis, firstRecordedMillis ?: firstLaunchMillis)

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
