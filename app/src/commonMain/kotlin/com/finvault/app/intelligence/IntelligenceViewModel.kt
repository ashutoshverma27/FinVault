package com.finvault.app.intelligence

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.ForecastLogEntity
import com.finvault.app.data.local.GoalEntity
import com.finvault.app.data.local.InsightFeedbackEntity
import com.finvault.app.data.local.IntelligenceSettingsEntity
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.randomId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class IntelligenceViewModel : ViewModel() {

    private val db = FinVaultDatabase.getInstance()
    private val dao = db.intelligenceDao()

    private data class Ledger(
        val transactions: List<com.finvault.app.data.local.FinancialTransactionEntity>,
        val categoryNames: Map<String, String>,
        val investable: Long,
        val liquid: Long,
        val commitments: Long
    )

    private data class UserData(
        val goals: List<GoalEntity>,
        val feedback: List<InsightFeedbackEntity>,
        val settings: IntelligenceSettingsEntity?,
        val forecasts: List<ForecastLogEntity>
    )

    private val ledger = combine(
        db.transactionDao().observeTransactions(),
        db.accountDao().observeAccountBalances(),
        db.holdingDao().observeAll(),
        db.epfDao().observeAll(),
        db.loanDao().observeAll()
    ) { tx, balances, holdings, epf, loans ->
        val investmentsAccount = balances.firstOrNull { it.accountId == FinVaultRepository.INVESTMENTS }?.balanceMinor ?: 0L
        val liquid = balances.filter {
            it.accountType == "ASSET" && it.isOwned && it.accountId != FinVaultRepository.INVESTMENTS &&
                !it.accountId.startsWith("loan_") && it.balanceMinor > 0
        }.sumOf { it.balanceMinor }
        // Money already spoken for: what is owed on cards, and next month's loan EMIs.
        val cardDues = balances.filter {
            it.accountType == "LIABILITY" && it.isOwned && !it.accountId.startsWith("loan_") && it.balanceMinor > 0
        }.sumOf { it.balanceMinor }
        Ledger(
            tx,
            balances.filter { it.accountType == "EXPENSE" }.associate { it.accountId to it.name },
            holdings.sumOf { it.valueMinor } + com.finvault.app.ui.epfCountedMinor(epf) + investmentsAccount.coerceAtLeast(0),
            liquid,
            cardDues + loans.sumOf { it.emiMinor }
        )
    }

    private val userData = combine(
        dao.observeGoals(), dao.observeFeedback(), dao.observeSettings(), dao.observeForecasts()
    ) { goals, feedback, settings, forecasts -> UserData(goals, feedback, settings, forecasts) }

    private val events = db.realityDao().observeEventSummaries()

    /** Null until the first analysis finishes. */
    val report: StateFlow<IntelligenceReport?> = combine(ledger, userData, events) { l, u, e -> Triple(l, u, e) }
        .mapLatest { (l, u, summaries) ->
            val byEvent = summaries.associateBy { it.id }
            val tags = l.transactions.mapNotNull { t ->
                t.canonicalKey?.let { byEvent[it] }?.let { t.id to FlowTag(it.kind, it.nature, it.trust) }
            }.toMap()
            val now = nowMillis()
            val cfg = IntelligenceConfig()
            val result = IntelligenceEngine.analyse(
                EngineInput(l.transactions, l.categoryNames, u.goals, u.feedback, u.settings, u.forecasts, l.investable, l.liquid, l.commitments, now, cfg,
                    tags, com.finvault.app.data.repository.RealityRepository.storedCoverage())
            )
            // Remember this month's forecast once so it can be checked against what really happens.
            if (result.forecast.ready) {
                val key = monthIndexOf(now, cfg).toString()
                if (u.forecasts.none { it.monthKey == key }) {
                    dao.logForecast(ForecastLogEntity(key, result.forecast.expectedMinor, result.forecast.lowMinor, result.forecast.highMinor))
                }
            }
            result
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val settings: StateFlow<IntelligenceSettingsEntity> = dao.observeSettings()
        .mapLatest { it ?: IntelligenceSettingsEntity() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), IntelligenceSettingsEntity())

    fun confirmInsight(key: String, label: String?) = viewModelScope.launch {
        dao.upsertFeedback(InsightFeedbackEntity(key, InsightFeedbackEntity.CONFIRMED, label))
    }

    fun dismissInsight(key: String) = viewModelScope.launch {
        dao.upsertFeedback(InsightFeedbackEntity(key, InsightFeedbackEntity.DISMISSED, null))
    }

    fun saveGoal(goal: GoalEntity) = viewModelScope.launch { dao.upsertGoal(goal) }

    fun newGoalId(): String = randomId()

    fun deleteGoal(id: String) = viewModelScope.launch { dao.deleteGoal(id) }

    fun saveSettings(settings: IntelligenceSettingsEntity) = viewModelScope.launch { dao.upsertSettings(settings) }
}
