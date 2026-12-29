package com.finvault.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.finvault.app.data.local.MonthlySummary
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.invest.PortfolioViewModel
import com.finvault.app.platform.currentYearMonth
import com.finvault.app.ui.ActivityScreen
import com.finvault.app.ui.FinVaultTheme
import com.finvault.app.ui.FvInsetDivider
import com.finvault.app.ui.FvRadius
import com.finvault.app.ui.HomeScreen
import com.finvault.app.data.local.withCardDues
import com.finvault.app.ui.InsightsScreen
import com.finvault.app.ui.LocalHideAmounts
import com.finvault.app.ui.SheetSecondaryButton
import com.finvault.app.ui.SmsReviewHeader
import com.finvault.app.ui.TransactionDetailSheet
import com.finvault.app.ui.TransactionDraft
import com.finvault.app.ui.TransactionSheet
import com.finvault.app.ui.smsDetails
import com.finvault.app.ui.smsDraft
import com.finvault.app.ui.toLocalDate
import kotlinx.coroutines.launch
import kotlinx.datetime.YearMonth

/** What the platform's Inbox tab (SMS / email review, Android only) needs from the shared app. */
class InboxArgs(
    val contentPadding: PaddingValues,
    val notify: (message: String, actionLabel: String?, onAction: (() -> Unit)?) -> Unit,
    val onReview: (SmsObservationEntity) -> Unit,
    val onEditAutoPosted: (SmsObservationEntity) -> Unit,
    val onIgnore: (SmsObservationEntity) -> Unit
)

/** Shared entry point for Android and iOS. */
@Composable
fun App(inbox: (@Composable (InboxArgs) -> Unit)? = null) {
    FinVaultTheme {
        FinVaultApp(
            viewModel { FinanceViewModel() },
            viewModel { MonthlyFinanceViewModel() },
            viewModel { PortfolioViewModel() },
            inbox
        )
    }
}

/**
 * Flow: Home (where you stand) → Insights (monthly overview + transactions)
 * → Inbox (new alerts from SMS and email to check) → Wealth (accounts & investments).
 */
private enum class Tab(val label: String, val title: String, val icon: ImageVector) {
    HOME("Home", "FinVault", Icons.Rounded.Home),
    INSIGHTS("Insights", "Insights", Icons.Rounded.Insights),
    INBOX("Inbox", "Inbox", Icons.Rounded.Inbox),
    CARDS("Cards", "Credit cards", Icons.Rounded.CreditCard),
    PORTFOLIO("Wealth", "Wealth", Icons.Rounded.AccountBalance)
}

private enum class InsightsView(val label: String) { MONTHLY("Overview"), TRANSACTIONS("Transactions"), REPORTS("Reports") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinVaultApp(
    viewModel: FinanceViewModel,
    monthlyViewModel: MonthlyFinanceViewModel,
    portfolioViewModel: PortfolioViewModel,
    inbox: (@Composable (InboxArgs) -> Unit)? = null
) {
    val accountHealth by viewModel.accountHealth.collectAsStateWithLifecycle()
    val holdings by portfolioViewModel.holdings.collectAsStateWithLifecycle()
    val mfTracking by portfolioViewModel.mfTracking.collectAsStateWithLifecycle()
    val portfolioBusy by portfolioViewModel.busy.collectAsStateWithLifecycle()
    val portfolioRefreshing by portfolioViewModel.refreshing.collectAsStateWithLifecycle()
    val reports by viewModel.reports.collectAsStateWithLifecycle()
    val wealthChange by viewModel.wealthChange.collectAsStateWithLifecycle()
    val balances by viewModel.balances.collectAsStateWithLifecycle()
    val loans by viewModel.loans.collectAsStateWithLifecycle()
    val epfAccounts by viewModel.epfAccounts.collectAsStateWithLifecycle()
    var epfBusy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { viewModel.postDueEmis() }
    val transactions by viewModel.transactionItems.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val pendingSmsCount by viewModel.pendingSmsCount.collectAsStateWithLifecycle()
    val autoPostedSmsCount by viewModel.autoPostedSmsCount.collectAsStateWithLifecycle()
    val smsBadgeCount = if (Features.AUTO_IMPORT) pendingSmsCount + autoPostedSmsCount else 0

    val backupOffer by com.finvault.app.backup.LocalBackup.offer.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(transactions.size, holdings.size, accounts.size) {
        com.finvault.app.backup.LocalBackup.refresh()
    }

    val month by monthlyViewModel.selectedMonth.collectAsStateWithLifecycle()
    val summary by monthlyViewModel.summary.collectAsStateWithLifecycle()
    val categories by monthlyViewModel.categories.collectAsStateWithLifecycle()
    val trend by monthlyViewModel.spendingTrend.collectAsStateWithLifecycle()
    val activatedAt by monthlyViewModel.activatedAt.collectAsStateWithLifecycle()
    val trackingRevision by com.finvault.app.finance.Activation.revision.collectAsStateWithLifecycle()
    val needsTrackingStart = remember(trackingRevision) { com.finvault.app.finance.Activation.needsChoice() }
    val monthPendingSms by monthlyViewModel.pendingSmsSummary.collectAsStateWithLifecycle()
    val monthTransactions by monthlyViewModel.monthTransactions.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var insightsView by rememberSaveable { mutableStateOf(InsightsView.MONTHLY) }
    fun openInsights(view: InsightsView = InsightsView.MONTHLY) {
        if (view == InsightsView.MONTHLY) monthlyViewModel.selectMonth(currentYearMonth())
        insightsView = view
        tab = Tab.INSIGHTS
    }
    var hideAmounts by rememberSaveable { mutableStateOf(false) }
    var statementDraft by remember { mutableStateOf<TransactionDraft?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }
    var reviewingSms by remember { mutableStateOf<SmsObservationEntity?>(null) }
    var editingAutoSms by remember { mutableStateOf<SmsObservationEntity?>(null) }
    var selectedTransaction by remember { mutableStateOf<TransactionListItem?>(null) }
    var balanceAccount by remember { mutableStateOf<com.finvault.app.data.local.AccountBalance?>(null) }
    var addingAccount by remember { mutableStateOf<Boolean?>(null) }
    var deletingAccount by remember { mutableStateOf<com.finvault.app.data.local.AccountBalance?>(null) }
    var addAccountError by remember { mutableStateOf<String?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun notify(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = actionLabel,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
        }
    }

    // "This month" on Home always means the current calendar month,
    // independent of the month being browsed in Insights.
    val currentMonthSummary = remember(transactions) {
        val now = currentYearMonth()
        val inMonth = transactions.filter { it.occurredAt.toLocalDate().let { d -> YearMonth(d.year, d.month) } == now }
        MonthlySummary(
            expenseMinor = inMonth.filter { it.type == "EXPENSE" }.sumOf { it.amountMinor } -
                    inMonth.filter { it.type == "REFUND" }.sumOf { it.amountMinor },
            incomeMinor = inMonth.filter { it.type == "INCOME" }.sumOf { it.amountMinor },
            investmentMinor = inMonth.filter {
                it.type == "TRANSFER" && it.toAccountId == FinVaultRepository.INVESTMENTS
            }.sumOf { it.amountMinor }
        )
    }

    val currentMonthCategories = remember(transactions) {
        val now = currentYearMonth()
        val inMonth = transactions.filter { it.occurredAt.toLocalDate().let { d -> YearMonth(d.year, d.month) } == now }
        inMonth
            .filter { it.type == "EXPENSE" || it.type == "REFUND" }
            .groupBy { it.categoryId to (it.categoryName ?: "Uncategorised") }
            .map { (key, txs) ->
                val (catId, catName) = key
                val amount = txs.sumOf { if (it.type == "REFUND") -it.amountMinor else it.amountMinor }
                com.finvault.app.data.local.MonthlyCategoryTotal(catId, catName, amount)
            }
            .filter { it.amountMinor > 0 }
            .sortedByDescending { it.amountMinor }
    }

    val ignoreSms: (SmsObservationEntity) -> Unit = { item ->
        viewModel.ignoreSms(item.id) { result ->
            result.onSuccess {
                notify("Message ignored", "Undo") { viewModel.restoreSms(item.id) }
            }.onFailure { notify(it.message ?: "Could not ignore message") }
        }
    }

    CompositionLocalProvider(LocalHideAmounts provides hideAmounts) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            tab.title,
                            style = if (tab == Tab.HOME) MaterialTheme.typography.headlineMedium
                            else MaterialTheme.typography.headlineSmall
                        )
                    },
                    actions = {
                        IconButton(onClick = { hideAmounts = !hideAmounts }) {
                            Icon(
                                if (hideAmounts) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (hideAmounts) "Show amounts" else "Hide amounts"
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.surface
                    )
                )
            },
            floatingActionButton = {
                AnimatedVisibility(
                    visible = tab == Tab.HOME || (tab == Tab.INSIGHTS && insightsView == InsightsView.TRANSACTIONS),
                    enter = scaleIn(),
                    exit = scaleOut()
                ) {
                    FloatingActionButton(
                        onClick = { showAddSheet = true },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add transaction")
                    }
                }
            },
            bottomBar = {
                Column {
                    FvInsetDivider()
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        Tab.entries.filter { (Features.AUTO_IMPORT && inbox != null) || it != Tab.INBOX }.forEach { item ->
                            NavigationBarItem(
                                selected = tab == item,
                                onClick = { if (item == Tab.INSIGHTS) openInsights() else tab = item },
                                icon = {
                                    if (item == Tab.INBOX && smsBadgeCount > 0) {
                                        BadgedBox(badge = {
                                            Badge { Text(if (smsBadgeCount > 99) "99+" else smsBadgeCount.toString()) }
                                        }) {
                                            Icon(item.icon, contentDescription = item.label)
                                        }
                                    } else {
                                        Icon(item.icon, contentDescription = item.label)
                                    }
                                },
                                label = { Text(item.label, maxLines = 1, softWrap = false) },
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                    }
                }
            }
        ) { padding ->
            Crossfade(targetState = if (tab == Tab.INSIGHTS) "INSIGHTS_${insightsView.name}" else tab.name, label = "tab") { current ->
                when (current) {
                    Tab.HOME.name -> HomeScreen(
                        holdingsValueMinor = holdings.sumOf { it.valueMinor },
                        epfValueMinor = com.finvault.app.ui.epfCountedMinor(epfAccounts),
                        balances = balances.withCardDues(accountHealth),
                        recent = transactions,
                        topCard = when (backupOffer) {
                            com.finvault.app.backup.LocalBackup.Offer.RESTORE -> { { com.finvault.app.ui.RestoreBackupCard { notify(it) } } }
                            com.finvault.app.backup.LocalBackup.Offer.SETUP -> { { com.finvault.app.ui.BackupSetupCard { notify(it) } } }
                            com.finvault.app.backup.LocalBackup.Offer.NONE -> null
                        },
                        monthSummary = currentMonthSummary,
                        pendingSmsCount = smsBadgeCount,
                        contentPadding = padding,
                        onAddTransaction = { showAddSheet = true },
                        onOpenInsights = { openInsights() },
                        onOpenActivity = { openInsights(InsightsView.TRANSACTIONS) },
                        onOpenSms = { tab = Tab.INBOX },
                        onAddAccount = { addingAccount = false },
                        onTransactionClick = { selectedTransaction = it },
                        onAccountClick = { balanceAccount = it },
                        onAccountMine = viewModel::setAccountMine,
                        health = accountHealth,
                        categories = currentMonthCategories
                    )

                    "INSIGHTS_REPORTS" -> com.finvault.app.ui.ReportsScreen(
                        viewModel, reports, transactions, balances, holdings, activatedAt, padding,
                        onDraft = { statementDraft = it }, onTransaction = { selectedTransaction = it },
                        topSlot = { InsightsModeTabs(insightsView) { insightsView = it } }
                    )

                    "INSIGHTS_TRANSACTIONS" -> ActivityScreen(
                        transactions = transactions,
                        contentPadding = padding,
                        onTransactionClick = { selectedTransaction = it },
                        topSlot = { InsightsModeTabs(insightsView) { insightsView = it } }
                    )

                    "INSIGHTS_MONTHLY" -> InsightsScreen(
                        sources = com.finvault.app.ui.InsightSources(
                            transactions, balances, accountHealth, loans, holdings,
                            com.finvault.app.ui.epfCountedMinor(epfAccounts), wealthChange, reports
                        ),
                        month = month,
                        summary = summary,
                        categories = categories,
                        trend = trend,
                        activatedAt = activatedAt,
                        pendingSms = if (Features.AUTO_IMPORT) monthPendingSms else monthPendingSms.copy(pendingCount = 0),
                        monthTransactions = monthTransactions,
                        contentPadding = padding,
                        onPreviousMonth = monthlyViewModel::previousMonth,
                        onNextMonth = monthlyViewModel::nextMonth,
                        onSelectMonth = monthlyViewModel::selectMonth,
                        onOpenSms = { tab = Tab.INBOX },
                        onTransactionClick = { selectedTransaction = it },
                        topSlot = { InsightsModeTabs(insightsView) { insightsView = it } }
                    )

                    Tab.CARDS.name -> com.finvault.app.ui.CardsScreen(
                        balances = balances,
                        health = accountHealth,
                        transactions = transactions,
                        contentPadding = padding,
                        onSetChargeDue = { cardId, txId, due, all ->
                            viewModel.setChargeDue(cardId, txId, due, all)
                            notify(if (due) "Counted in this card's due again" else if (all) "Won't count this merchant on this card" else "Not counted in due")
                        },
                        onSetCardDue = { cardId, minor ->
                            viewModel.setCardDue(cardId, minor) { result ->
                                result.onSuccess { notify("Due updated. New spends will be added on top.") }
                                    .onFailure { notify(it.message ?: "Could not update due") }
                            }
                        },
                        onSetBillingDay = { cardId, day ->
                            viewModel.setBillingDay(cardId, day)
                            notify(if (day == null) "Billing date cleared" else "Billing date saved. Spends after it go on the next bill.")
                        },
                        onTransactionClick = { selectedTransaction = it },
                        onAddCard = { addingAccount = true },
                        onDeleteCard = { deletingAccount = it }
                    )

                    Tab.PORTFOLIO.name -> com.finvault.app.ui.PortfolioScreen(
                        holdings = holdings,
                        mfTracking = mfTracking,
                        busy = portfolioBusy,
                        contentPadding = padding,
                        onImportCas = { pdf, password ->
                            portfolioViewModel.importCas(pdf, password) { result ->
                                result.onSuccess {
                                    notify(
                                        "Imported ${it.mutualFunds} funds and ${it.stocks} stocks" +
                                                if (it.unreadableStocks > 0) " · ${it.unreadableStocks} stocks couldn't be read" else ""
                                    )
                                }
                                    .onFailure {
                                        notify(it.message ?: "Could not import CAS")
                                    }
                            }
                        },
                        onRefreshPrices = {
                            portfolioViewModel.refreshPrices { result ->
                                result.onSuccess { notify(if (it > 0) "Prices updated for $it holding${if (it == 1) "" else "s"}" else "Prices are up to date") }
                                    .onFailure { notify(it.message ?: "Could not update prices") }
                            }
                        },
                        notify = { notify(it) },
                        onAddMetal = { metal, grams, purity, label ->
                            portfolioViewModel.addMetal(metal, grams, purity, label) { result ->
                                result.onSuccess { notify("Holding added") }.onFailure { notify(it.message ?: "Could not add") }
                            }
                        },
                        onDeleteHolding = { portfolioViewModel.deleteHolding(it.id) },
                        onSearchFunds = portfolioViewModel::searchFunds,
                        onSearchStocks = portfolioViewModel::searchStocks,
                        onAddManualHolding = { type, match, units ->
                            portfolioViewModel.addManualHolding(type, match, units) { result ->
                                result.onSuccess { notify("Added ${match.name.substringBefore(" - ").take(40)}") }
                                    .onFailure { notify(it.message ?: "Could not add") }
                            }
                        },
                        onLiveMetalRefresh = portfolioViewModel::refreshMetalsQuietly,
                        onLiveCryptoRefresh = portfolioViewModel::refreshCryptoQuietly,
                        onLiveUsRefresh = portfolioViewModel::refreshUsQuietly,
                        onAddUsStock = { ticker, shares ->
                            portfolioViewModel.addUsStock(ticker, shares) { result ->
                                result.onSuccess { notify("Added $ticker") }.onFailure { notify(it.message ?: "Could not add") }
                            }
                        },
                        onAddCrypto = { coin, quantity, label ->
                            portfolioViewModel.addCrypto(coin, quantity, label) { result ->
                                result.onSuccess { notify("Holding added") }.onFailure { notify(it.message ?: "Could not add") }
                            }
                        },
                        balances = balances,
                        onAccountClick = { balanceAccount = it },
                        health = accountHealth,
                        onMatchReported = { account ->
                            viewModel.matchReported(account.accountId) { result ->
                                result.onSuccess { notify("${account.name} now matches your statement") }
                                    .onFailure { notify(it.message ?: "Could not match") }
                            }
                        },
                        onAddBank = { addingAccount = false },
                        refreshing = portfolioRefreshing,
                        epfMinor = com.finvault.app.ui.epfCountedMinor(epfAccounts),
                        epfContent = {
                            com.finvault.app.ui.EpfSection(
                                accounts = epfAccounts,
                                busy = epfBusy,
                                onSave = { account, done ->
                                    viewModel.saveEpf(account) { r -> r.onSuccess { notify("EPF saved") }; done(r) }
                                },
                                onDelete = { viewModel.deleteEpf(it.id); notify("${it.label} removed") },
                                onImportPassbook = { pdf, password, askPassword ->
                                    epfBusy = true
                                    viewModel.importEpfPassbook(pdf, password) { r ->
                                        epfBusy = false
                                        r.onSuccess { notify("Passbook imported: ${it.label}") }
                                            .onFailure {
                                                if (it is com.finvault.app.platform.PdfPasswordException) {
                                                    if (password.isNotEmpty()) notify("Wrong passbook password")
                                                    askPassword()
                                                } else notify(it.message ?: "Couldn't read the passbook")
                                            }
                                    }
                                }
                            )
                        },
                        loansContent = {
                            com.finvault.app.ui.LoansSection(
                                loans = loans,
                                balances = balances,
                                onAdd = { kind, lender, out, rate, emi, day, from, done ->
                                    viewModel.addLoan(kind, lender, out, rate, emi, day, from) { r -> r.onSuccess { notify("Loan added") }; done(r) }
                                },
                                onUpdate = { loan, done -> viewModel.updateLoan(loan) { r -> r.onSuccess { notify("Loan updated") }; done(r) } },
                                onSetOutstanding = { loan, minor, done ->
                                    viewModel.setLoanOutstanding(loan.accountId, minor) { r -> r.onSuccess { notify("Outstanding updated") }; done(r) }
                                },
                                onDelete = { loan ->
                                    viewModel.deleteLoan(loan.accountId) { r -> r.onSuccess { notify("Loan deleted") }.onFailure { notify(it.message ?: "Couldn't delete") } }
                                }
                            )
                        },
                        onOpened = {
                            portfolioViewModel.refreshIfStale { result ->
                                result.onFailure { notify(it.message ?: "Could not update prices") }
                            }
                        }
                    )

                    else -> inbox?.invoke(
                        InboxArgs(
                            contentPadding = padding,
                            notify = ::notify,
                            onReview = { reviewingSms = it },
                            onEditAutoPosted = { editingAutoSms = it },
                            onIgnore = ignoreSms
                        )
                    )
                }
            }
        }

        if (showAddSheet || statementDraft != null) {
            TransactionSheet(
                title = if (statementDraft != null) "Check transaction type and accounts" else "New transaction",
                draft = statementDraft ?: remember { TransactionDraft() },
                accounts = accounts,
                submitLabel = "Save",
                onDismiss = { showAddSheet = false; statementDraft = null },
                onSubmit = { command, done ->
                    viewModel.addTransaction(command) { result ->
                        result.onSuccess {
                            done(null)
                            statementDraft = null
                            showAddSheet = false
                            notify("Transaction saved")
                        }.onFailure { done(it.message ?: "Could not save transaction.") }
                    }
                }
            )
        }

        reviewingSms?.let { item ->
            val details = remember(item.id) { smsDetails(item) }
            val draft = remember(item.id) { smsDraft(item, details) }
            TransactionSheet(
                title = if (item.sender.startsWith("EMAIL:")) "Review email" else "Review SMS",
                draft = draft,
                accounts = accounts,
                submitLabel = "Add to ledger",
                autoFocusAmount = false,
                onDismiss = { reviewingSms = null },
                header = { SmsReviewHeader(item, details) },
                secondaryAction = {
                    SheetSecondaryButton("Ignore", onClick = {
                        reviewingSms = null
                        ignoreSms(item)
                    })
                },
                onSubmit = { command, done ->
                    viewModel.approveSms(item.id, command) { result ->
                        result.onSuccess {
                            done(null)
                            reviewingSms = null
                            notify("Added “${command.title}” to your ledger")
                        }.onFailure { done(it.message ?: "Could not add transaction.") }
                    }
                }
            )
        }

        editingAutoSms?.let { item ->
            val details = remember(item.id) { smsDetails(item) }
            val draft = remember(item.id) { smsDraft(item, details) }
            TransactionSheet(
                title = "Edit transaction",
                draft = draft,
                accounts = accounts,
                submitLabel = "Save",
                autoFocusAmount = false,
                onDismiss = { editingAutoSms = null },
                header = { SmsReviewHeader(item, details) },
                onSubmit = { command, done ->
                    viewModel.replaceSmsTransaction(item.id, command) { result ->
                        result.onSuccess {
                            done(null)
                            editingAutoSms = null
                            notify("Transaction updated")
                        }.onFailure { done(it.message ?: "Could not update transaction.") }
                    }
                }
            )
        }

        addingAccount?.let { isCard ->
            com.finvault.app.ui.AddAccountDialog(
                isCard = isCard,
                error = addAccountError,
                onDismiss = { addingAccount = null; addAccountError = null },
                onSave = { bank, last4, amount, day ->
                    viewModel.addManualAccount(isCard, bank, last4, amount, day) { result ->
                        result.onSuccess {
                            addingAccount = null
                            addAccountError = null
                            notify(if (isCard) "Card added" else "Account added")
                        }.onFailure { addAccountError = it.message ?: "Could not add" }
                    }
                }
            )
        }

        deletingAccount?.let { account ->
            val isCard = account.accountType == "LIABILITY"
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { deletingAccount = null },
                title = { Text(if (isCard) "Delete card?" else "Delete account?") },
                text = { Text("${account.name} and all its transactions will be permanently deleted. This can't be undone.") },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        deletingAccount = null
                        viewModel.deleteAccount(account.accountId) { result ->
                            result.onSuccess { n ->
                                notify("${account.name} deleted" + if (n > 0) " along with $n transaction${if (n == 1) "" else "s"}" else "")
                            }.onFailure { notify(it.message ?: "Could not delete") }
                        }
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { deletingAccount = null }) { Text("Cancel") }
                }
            )
        }

        balanceAccount?.let { account ->
            com.finvault.app.ui.SetBalanceDialog(
                account = account,
                onDismiss = { balanceAccount = null },
                mergeTargets = if (account.accountId.startsWith("bank_") || account.accountId.startsWith("card_") ||
                    account.accountId in setOf(FinVaultRepository.BANK, FinVaultRepository.CREDIT_CARD, FinVaultRepository.OTHER_OWN)
                ) {
                    balances.filter { it.accountId != account.accountId && it.accountType == account.accountType &&
                            (it.accountId.startsWith("bank_") || it.accountId.startsWith("card_")) }
                } else emptyList(),
                onMerge = { target ->
                    viewModel.mergeAccounts(account.accountId, target.accountId) { result ->
                        result.onSuccess {
                            balanceAccount = null
                            notify("Merged ${account.name} into ${target.name}")
                        }.onFailure { notify(it.message ?: "Could not merge accounts") }
                    }
                },
                onDelete = if (account.accountId.startsWith("bank_") || account.accountId.startsWith("card_") ||
                    account.accountId == FinVaultRepository.BANK || account.accountId == FinVaultRepository.CREDIT_CARD
                ) {
                    { balanceAccount = null; deletingAccount = account }
                } else null,
                onSave = { value ->
                    val done: (Result<Unit>) -> Unit = { result ->
                        result.onSuccess {
                            balanceAccount = null
                            notify(if (account.accountType == "LIABILITY") "${account.name} due updated" else "${account.name} balance updated")
                        }.onFailure { notify(it.message ?: "Could not update balance") }
                    }
                    if (account.accountType == "LIABILITY") viewModel.setCardDue(account.accountId, value, done)
                    else viewModel.setAccountBalance(account.accountId, value, done)
                }
            )
        }

        selectedTransaction?.let { item ->
            TransactionDetailSheet(
                item = item,
                accounts = accounts,
                onDismiss = { selectedTransaction = null },
                onDelete = {
                    viewModel.deleteTransaction(item.id) { result ->
                        result.onSuccess {
                            selectedTransaction = null
                            val smsId = item.sourceObservationId
                            if (smsId != null) {
                                notify("Deleted · SMS ignored", "Undo") { viewModel.restoreRemovedSms(smsId) }
                            } else {
                                notify("Transaction deleted")
                            }
                        }.onFailure { notify(it.message ?: "Could not delete transaction") }
                    }
                },
                onChangeCategory = { categoryId, applyAll ->
                    viewModel.changeCategory(item.id, categoryId, applyAll) { result ->
                        result.onSuccess { count ->
                            selectedTransaction = null
                            notify(if (count > 1) "Category updated for $count transactions" else "Category updated")
                        }.onFailure { notify(it.message ?: "Could not change category") }
                    }
                },
                onMarkOwnTransfer = { accountId, remember ->
                    viewModel.convertToOwnTransfer(item.id, accountId, remember) { result ->
                        result.onSuccess {
                            selectedTransaction = null
                            notify("Saved as a transfer between your accounts")
                        }.onFailure { notify(it.message ?: "Could not convert to transfer") }
                    }
                }
            )
        }
        if (needsTrackingStart) {
            com.finvault.app.ui.TrackingStartDialog { start ->
                if (com.finvault.app.finance.Activation.setOnce(start)) {
                    com.finvault.app.platform.Platform.hooks.onTrackingStartChosen()
                }
            }
        }
    }
}

@Composable
private fun InsightsModeTabs(selected: InsightsView, onSelect: (InsightsView) -> Unit) {
    val containerShape = RoundedCornerShape(FvRadius.Inner)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(containerShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), containerShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        InsightsView.entries.forEach { view ->
            val active = view == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (active) MaterialTheme.colorScheme.primary
                        else androidx.compose.ui.graphics.Color.Transparent
                    )
                    .clickable { onSelect(view) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    view.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}
