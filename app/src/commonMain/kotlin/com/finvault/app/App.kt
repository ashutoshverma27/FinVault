package com.finvault.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.finvault.app.ui.HomeScreen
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
    PORTFOLIO("Wealth", "Investments", Icons.Rounded.AccountBalance)
}

private enum class InsightsView(val label: String) { MONTHLY("Overview"), TRANSACTIONS("Transactions") }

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
    val portfolioBusy by portfolioViewModel.busy.collectAsStateWithLifecycle()
    val portfolioRefreshing by portfolioViewModel.refreshing.collectAsStateWithLifecycle()
    val balances by viewModel.balances.collectAsStateWithLifecycle()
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
            }.onFailure { notify(it.message ?: "Couldn't ignore message") }
        }
    }

    CompositionLocalProvider(LocalHideAmounts provides hideAmounts) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        if (tab == Tab.INSIGHTS) {
                            SingleChoiceSegmentedButtonRow {
                                InsightsView.entries.forEachIndexed { index, view ->
                                    SegmentedButton(
                                        selected = insightsView == view,
                                        onClick = { insightsView = view },
                                        shape = SegmentedButtonDefaults.itemShape(index, InsightsView.entries.size),
                                        icon = {}
                                    ) { Text(view.label) }
                                }
                            }
                        } else Text(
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
                        scrolledContainerColor = MaterialTheme.colorScheme.background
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
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add transaction")
                    }
                }
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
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
                            label = { Text(item.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        )
                    }
                }
            }
        ) { padding ->
            Crossfade(targetState = if (tab == Tab.INSIGHTS) "INSIGHTS_${insightsView.name}" else tab.name, label = "tab") { current ->
                when (current) {
                    Tab.HOME.name -> HomeScreen(
                        holdingsValueMinor = holdings.sumOf { it.valueMinor },
                        balances = balances.map { b ->
                            // Cards: what's really owed now (unpaid bill + new spends), not lifetime history.
                            accountHealth[b.accountId]?.dueNowMinor
                                ?.takeIf { b.accountType == "LIABILITY" }
                                ?.let { b.copy(balanceMinor = it) } ?: b
                        },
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

                    "INSIGHTS_TRANSACTIONS" -> ActivityScreen(
                        transactions = transactions,
                        contentPadding = padding,
                        onTransactionClick = { selectedTransaction = it }
                    )

                    "INSIGHTS_MONTHLY" -> InsightsScreen(
                        month = month,
                        summary = summary,
                        categories = categories,
                        trend = trend,
                        pendingSms = if (Features.AUTO_IMPORT) monthPendingSms else monthPendingSms.copy(pendingCount = 0),
                        monthTransactions = monthTransactions,
                        contentPadding = padding,
                        onPreviousMonth = monthlyViewModel::previousMonth,
                        onNextMonth = monthlyViewModel::nextMonth,
                        onSelectMonth = monthlyViewModel::selectMonth,
                        onOpenSms = { tab = Tab.INBOX },
                        onTransactionClick = { selectedTransaction = it }
                    )

                    Tab.CARDS.name -> com.finvault.app.ui.CardsScreen(
                        balances = balances,
                        health = accountHealth,
                        transactions = transactions,
                        contentPadding = padding,
                        onSetChargeDue = { cardId, txId, due, all ->
                            viewModel.setChargeDue(cardId, txId, due, all)
                            notify(if (due) "Counted in this card's due again" else if (all) "Spends at this merchant won't count in this card's due" else "Won't count in this card's due")
                        },
                        onSetCardDue = { cardId, minor ->
                            viewModel.setCardDue(cardId, minor) { result ->
                                result.onSuccess { notify("Due updated. New spends will be added on top.") }
                                    .onFailure { notify(it.message ?: "Couldn't update due") }
                            }
                        },
                        onSetBillingDay = { cardId, day ->
                            viewModel.setBillingDay(cardId, day)
                            notify(if (day == null) "Billing date removed" else "Billing date saved. Spends after it go on the next bill.")
                        },
                        onTransactionClick = { selectedTransaction = it },
                        onAddCard = { addingAccount = true },
                        onDeleteCard = { deletingAccount = it }
                    )

                    Tab.PORTFOLIO.name -> com.finvault.app.ui.PortfolioScreen(
                        holdings = holdings,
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
                                        notify(it.message ?: "Couldn't import CAS")
                                    }
                            }
                        },
                        onRefreshPrices = {
                            portfolioViewModel.refreshPrices { result ->
                                result.onSuccess { notify(if (it > 0) "Prices updated for $it holding${if (it == 1) "" else "s"}" else "Prices are already up to date") }
                                    .onFailure { notify(it.message ?: "Couldn't update prices") }
                            }
                        },
                        notify = { notify(it) },
                        onAddMetal = { metal, grams, purity, label ->
                            portfolioViewModel.addMetal(metal, grams, purity, label) { result ->
                                result.onSuccess { notify("Holding added") }.onFailure { notify(it.message ?: "Couldn't add") }
                            }
                        },
                        onDeleteHolding = { portfolioViewModel.deleteHolding(it.id) },
                        onSearchFunds = portfolioViewModel::searchFunds,
                        onSearchStocks = portfolioViewModel::searchStocks,
                        onAddManualHolding = { type, match, units ->
                            portfolioViewModel.addManualHolding(type, match, units) { result ->
                                result.onSuccess { notify("Added ${match.name.substringBefore(" - ").take(40)}") }
                                    .onFailure { notify(it.message ?: "Couldn't add") }
                            }
                        },
                        onLiveMetalRefresh = portfolioViewModel::refreshMetalsQuietly,
                        onLiveCryptoRefresh = portfolioViewModel::refreshCryptoQuietly,
                        onLiveUsRefresh = portfolioViewModel::refreshUsQuietly,
                        onAddUsStock = { ticker, shares ->
                            portfolioViewModel.addUsStock(ticker, shares) { result ->
                                result.onSuccess { notify("Added $ticker") }.onFailure { notify(it.message ?: "Couldn't add") }
                            }
                        },
                        onAddCrypto = { coin, quantity, label ->
                            portfolioViewModel.addCrypto(coin, quantity, label) { result ->
                                result.onSuccess { notify("Holding added") }.onFailure { notify(it.message ?: "Couldn't add") }
                            }
                        },
                        balances = balances,
                        onAccountClick = { balanceAccount = it },
                        health = accountHealth,
                        onMatchReported = { account ->
                            viewModel.matchReported(account.accountId) { result ->
                                result.onSuccess { notify("${account.name} now matches your statement") }
                                    .onFailure { notify(it.message ?: "Couldn't match") }
                            }
                        },
                        onAddBank = { addingAccount = false },
                        refreshing = portfolioRefreshing,
                        onOpened = {
                            portfolioViewModel.refreshIfStale { result ->
                                result.onFailure { notify(it.message ?: "Couldn't update prices") }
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

        if (showAddSheet) {
            TransactionSheet(
                title = "New transaction",
                draft = remember { TransactionDraft() },
                accounts = accounts,
                submitLabel = "Save",
                onDismiss = { showAddSheet = false },
                onSubmit = { command, done ->
                    viewModel.addTransaction(command) { result ->
                        result.onSuccess {
                            done(null)
                            showAddSheet = false
                            notify("Transaction saved")
                        }.onFailure { done(it.message ?: "Couldn't save transaction.") }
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
                            notify("“${command.title}” added")
                        }.onFailure { done(it.message ?: "Couldn't add transaction.") }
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
                        }.onFailure { done(it.message ?: "Couldn't update transaction.") }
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
                        }.onFailure { addAccountError = it.message ?: "Couldn't add" }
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
                            }.onFailure { notify(it.message ?: "Couldn't delete") }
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
                        }.onFailure { notify(it.message ?: "Couldn't merge accounts") }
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
                        }.onFailure { notify(it.message ?: "Couldn't update balance") }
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
                                notify("Transaction deleted. The SMS won't be added again.", "Undo") { viewModel.restoreRemovedSms(smsId) }
                            } else {
                                notify("Transaction deleted")
                            }
                        }.onFailure { notify(it.message ?: "Couldn't delete transaction") }
                    }
                },
                onChangeCategory = { categoryId, applyAll ->
                    viewModel.changeCategory(item.id, categoryId, applyAll) { result ->
                        result.onSuccess { count ->
                            selectedTransaction = null
                            notify(if (count > 1) "Category updated for $count transactions" else "Category updated")
                        }.onFailure { notify(it.message ?: "Couldn't change category") }
                    }
                },
                onMarkOwnTransfer = { accountId, remember ->
                    viewModel.convertToOwnTransfer(item.id, accountId, remember) { result ->
                        result.onSuccess {
                            selectedTransaction = null
                            notify("Saved as a transfer between your accounts")
                        }.onFailure { notify(it.message ?: "Couldn't convert to transfer") }
                    }
                }
            )
        }
    }
}
