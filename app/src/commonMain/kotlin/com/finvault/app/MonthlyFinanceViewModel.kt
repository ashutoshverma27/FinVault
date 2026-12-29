
package com.finvault.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.MonthlyCategoryTotal
import com.finvault.app.data.local.MonthlyPendingSmsSummary
import com.finvault.app.data.local.MonthlySummary
import com.finvault.app.data.local.MonthlyTrendRow
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.platform.addMonths
import com.finvault.app.platform.currentYearMonth
import com.finvault.app.platform.startMillis as monthStartMillis
import kotlinx.datetime.YearMonth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import com.finvault.app.finance.Activation

@OptIn(ExperimentalCoroutinesApi::class)
class MonthlyFinanceViewModel : ViewModel() {

    private val database = FinVaultDatabase.getInstance()

    private val dao = database.monthlyOverviewDao()

    private val repository = FinVaultRepository(database)

    private val monthFlow = MutableStateFlow(currentYearMonth())

    val selectedMonth = monthFlow.asStateFlow()

    private fun startMillis(month: YearMonth): Long = month.monthStartMillis()

    private fun endMillis(month: YearMonth): Long = month.addMonths(1).monthStartMillis()

    val summary = monthFlow
        .flatMapLatest { month ->
            dao.observeMonthlySummary(
                startMillis = startMillis(month),
                endMillis = endMillis(month),
                investmentAccountId = FinVaultRepository.INVESTMENTS
            )
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            MonthlySummary()
        )

    val categories = monthFlow
        .flatMapLatest { month ->
            dao.observeMonthlyCategories(
                startMillis(month),
                endMillis(month)
            )
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList<MonthlyCategoryTotal>()
        )

    // Same 6-month window as the chart: it ends this month while the picked month is inside it,
    // so picking a month doesn't reload (or blank) the other bars.
    val spendingTrend = monthFlow
        .map { month -> com.finvault.app.ui.trendWindowEnd(month) }
        .distinctUntilChanged()
        .flatMapLatest { end ->
            dao.observeSpendingTrend(
                startMillis(end.addMonths(-5)),
                endMillis(end)
            )
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList<MonthlyTrendRow>()
        )

    val activatedAt = Activation.revision
        .flatMapLatest {
            dao.observeFirstRecordedAt().map { first ->
                Activation.resolve(Activation.firstLaunchMillis(), first)
            }
        }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            Activation.firstLaunchMillis()
        )

    val pendingSmsSummary = monthFlow
        .flatMapLatest { month ->
            dao.observePendingSmsSummary(
                startMillis(month),
                endMillis(month)
            )
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            MonthlyPendingSmsSummary()
        )

    val monthTransactions = monthFlow
        .flatMapLatest { month ->
            repository.observeTransactionItems(startMillis(month), endMillis(month))
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList<TransactionListItem>()
        )

    fun previousMonth() {
        monthFlow.value = monthFlow.value.addMonths(-1)
    }

    fun selectMonth(month: YearMonth) {
        if (month <= currentYearMonth()) {
            monthFlow.value = month
        }
    }

    fun nextMonth() {
        val next = monthFlow.value.addMonths(1)

        if (next <= currentYearMonth()) {
            monthFlow.value = next
        }
    }
}
