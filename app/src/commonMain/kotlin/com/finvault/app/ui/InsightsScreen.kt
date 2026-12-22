@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.finvault.app.ui

import com.finvault.app.data.repository.FinVaultRepository
import androidx.compose.material3.Icon
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.getValue
import androidx.compose.animation.animateContentSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.finvault.app.data.local.MonthlyCategoryTotal
import com.finvault.app.data.local.MonthlyPendingSmsSummary
import com.finvault.app.data.local.MonthlySummary
import com.finvault.app.data.local.MonthlyTrendRow
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.finance.Activation
import com.finvault.app.platform.addMonths
import com.finvault.app.platform.today
import com.finvault.app.platform.dayMonthLabel
import com.finvault.app.platform.monthNumberCompat
import com.finvault.app.platform.toLocalDate
import com.finvault.app.platform.label
import com.finvault.app.platform.monthName
import com.finvault.app.platform.monthShort
import kotlinx.datetime.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun InsightsScreen(
    sources: InsightSources,
    month: YearMonth,
    summary: MonthlySummary,
    categories: List<MonthlyCategoryTotal>,
    trend: List<MonthlyTrendRow>,
    activatedAt: Long,
    pendingSms: MonthlyPendingSmsSummary,
    monthTransactions: List<TransactionListItem>,
    contentPadding: PaddingValues,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectMonth: (YearMonth) -> Unit,
    onOpenSms: () -> Unit,
    onTransactionClick: (TransactionListItem) -> Unit,
    topSlot: (@Composable () -> Unit)? = null
) {
    val trendByMonth = trend.associate { it.monthKey to it.expenseMinor }
    val chartMonths = (5 downTo 0).map { trendWindowEnd(month).addMonths(-it) }
    val today = today()
    val live = month == YearMonth(today.year, today.month)
    val previousExpense = if (live) remember(sources.transactions, today) {
        previousMonthToDate(sources.transactions, today)
    } else trendByMonth[month.addMonths(-1).toString()] ?: 0L
    val comparableFrom = Activation.firstComparableMonth(activatedAt)
    val activationMonth = Activation.activationMonth(activatedAt)
    val comparisonNote = if (month >= activationMonth && month < comparableFrom) "Comparison from ${monthShort(comparableFrom.monthNumberCompat)}" else null
    var sort by rememberSaveable { mutableStateOf(TransactionSort.NEWEST) }
    var openCategory by remember { mutableStateOf<MonthlyCategoryTotal?>(null) }
    var openMetric by remember { mutableStateOf<String?>(null) }
    val sortedTransactions = remember(monthTransactions, sort) { sort.apply(monthTransactions) }
    val showInsights = !LocalHideAmounts.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (topSlot != null) item { topSlot() }
        item {
            MonthSwitcher(month = month, onPrevious = onPreviousMonth, onNext = onNextMonth)
        }

        if (showInsights) item {
            InsightDeck(sources, month, activatedAt, onTransactionClick)
        }

        item { Box(Modifier.animateContentSize()) { SummaryCard(summary, previousExpense.takeIf { month >= comparableFrom } ?: 0L, comparisonNote, live, onIncomeClick = { openMetric = "INCOME" }, onInvestedClick = { openMetric = "INVESTED" }) } }

        if (pendingSms.pendingCount > 0) {
            item { PendingSmsCard(pendingSms, onOpenSms) }
        }

        item { Box(Modifier.animateContentSize()) { CategoryCard(categories, summary.expenseMinor, onCategoryClick = { openCategory = it }) } }

        item { Box(Modifier.animateContentSize()) { PaymentAccountCard(monthTransactions) } }

        item {
            TrendCard(
                months = chartMonths,
                values = chartMonths.map { if (it < activationMonth) null else trendByMonth[it.toString()] ?: 0L },
                fullMonths = chartMonths.map { Activation.isFullTrackedMonth(it, activatedAt) },
                trackingSince = activatedAt.toLocalDate().dayMonthLabel(withYear = true),
                selected = month,
                onSelect = onSelectMonth
            )
        }

        item {
            SectionHeader(
                "Transactions this month",
                trailing = if (monthTransactions.isNotEmpty()) monthTransactions.size.toString() else null
            )
        }

        if (monthTransactions.isNotEmpty()) {
            item { SortChips(sort) { sort = it } }
        }

        if (monthTransactions.isEmpty()) {
            item {
                FvCard {
                    EmptyState(
                        visual = Visual(Icons.Rounded.Insights, FvColors.Blue),
                        title = "Nothing recorded",
                        body = (if (com.finvault.app.Features.AUTO_IMPORT) "Transactions you add or approve from SMS for " else "Transactions you add for ") +
                                monthName(month.month.ordinal + 1) +
                                " will appear here."
                    )
                }
            }
        } else {
            item {
                FvCard(contentPadding = 6.dp) {
                    sortedTransactions.forEachIndexed { index, item ->
                        if (index > 0) FvInsetDivider(Modifier.padding(horizontal = 8.dp))
                        TransactionRow(item, onClick = { onTransactionClick(item) })
                    }
                }
            }
        }
    }

    val monthLabel = month.label()
    openMetric?.let { metric ->
        val income = metric == "INCOME"
        // Same rules as the monthly summary query: INCOME rows, or transfers into / out of Investments.
        val rows = monthTransactions.filter {
            if (income) it.type == "INCOME"
            else it.type == "TRANSFER" &&
                    (it.toAccountId == FinVaultRepository.INVESTMENTS || it.fromAccountId == FinVaultRepository.INVESTMENTS)
        }
        TransactionListSheet(
            title = if (income) "Income" else "Invested",
            subtitle = "$monthLabel · ${rows.size} transactions" +
                    if (!income && rows.any { it.fromAccountId == FinVaultRepository.INVESTMENTS }) " · withdrawals subtracted" else "",
            amount = money(if (income) summary.incomeMinor else summary.investmentMinor),
            visual = Visual(
                if (income) Icons.AutoMirrored.Rounded.TrendingUp else Icons.Rounded.Insights,
                if (income) FvColors.Income else FvColors.Invest
            ),
            transactions = rows,
            onDismiss = { openMetric = null },
            onTransactionClick = {
                openMetric = null
                onTransactionClick(it)
            }
        )
    }

    openCategory?.let { category ->
        CategoryTransactionsSheet(
            category = category,
            monthLabel = monthLabel,
            transactions = monthTransactions.filter {
                (it.type == "EXPENSE" || it.type == "REFUND") && it.categoryId == category.categoryId
            },
            onDismiss = { openCategory = null },
            onTransactionClick = {
                openCategory = null
                onTransactionClick(it)
            }
        )
    }
}

enum class TransactionSort(val label: String) {
    NEWEST("Newest"),
    OLDEST("Oldest"),
    HIGHEST("Highest"),
    LOWEST("Lowest");

    fun apply(items: List<TransactionListItem>): List<TransactionListItem> = when (this) {
        NEWEST -> items.sortedByDescending { it.occurredAt }
        OLDEST -> items.sortedBy { it.occurredAt }
        HIGHEST -> items.sortedWith(compareByDescending<TransactionListItem> { it.amountMinor }.thenByDescending { it.occurredAt })
        LOWEST -> items.sortedWith(compareBy<TransactionListItem> { it.amountMinor }.thenByDescending { it.occurredAt })
    }
}

@Composable
fun SortChips(selected: TransactionSort, onSelect: (TransactionSort) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(TransactionSort.entries) { option ->
            FilterChip(
                selected = option == selected,
                onClick = { onSelect(option) },
                label = { Text(option.label) },
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
}

@Composable
private fun CategoryTransactionsSheet(
    category: MonthlyCategoryTotal,
    monthLabel: String,
    transactions: List<TransactionListItem>,
    onDismiss: () -> Unit,
    onTransactionClick: (TransactionListItem) -> Unit
) {
    TransactionListSheet(
        title = category.categoryName,
        subtitle = "$monthLabel · ${transactions.size} transactions",
        amount = money(category.amountMinor),
        visual = categoryVisual(category.categoryId),
        transactions = transactions,
        onDismiss = onDismiss,
        onTransactionClick = onTransactionClick
    )
}

@Composable
private fun TransactionListSheet(
    title: String,
    subtitle: String,
    amount: String,
    visual: Visual,
    transactions: List<TransactionListItem>,
    onDismiss: () -> Unit,
    onTransactionClick: (TransactionListItem) -> Unit
) {
    var sort by rememberSaveable { mutableStateOf(TransactionSort.HIGHEST) }
    val sorted = remember(transactions, sort) { sort.apply(transactions) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(visual, size = 48.dp, iconSize = 24.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleLarge)
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(amount, style = MaterialTheme.typography.titleLarge, color = visual.color)
                }
            }
            item { SortChips(sort) { sort = it } }
            item {
                FvCard(contentPadding = 8.dp) {
                    if (sorted.isEmpty()) {
                        Text(
                            "No transactions.",
                            modifier = Modifier.padding(12.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    sorted.forEach { item ->
                        TransactionRow(item, onClick = { onTransactionClick(item) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(
    summary: MonthlySummary,
    previousExpense: Long,
    comparisonNote: String?,
    monthToDate: Boolean,
    onIncomeClick: () -> Unit,
    onInvestedClick: () -> Unit
) {
    val remaining = summary.incomeMinor - summary.expenseMinor - summary.investmentMinor
    val savingsRate = if (summary.incomeMinor > 0) {
        ((summary.incomeMinor - summary.expenseMinor).toFloat() / summary.incomeMinor).coerceIn(-1f, 1f)
    } else null

    FvCard {
        Text("SPENT", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FitText(
                money(summary.expenseMinor),
                style = MaterialTheme.typography.displaySmall.tabular(),
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(10.dp))
            if (comparisonNote != null) Pill(text = comparisonNote, color = FvColors.Slate)
            else ChangePill(summary.expenseMinor, previousExpense, monthToDate)
        }

        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Metric(Modifier.weight(1f), "Income", money(summary.incomeMinor), FvColors.Income, onIncomeClick)
            Metric(Modifier.weight(1f), "Invested", money(summary.investmentMinor), FvColors.Invest, onInvestedClick)
        }

        Spacer(Modifier.height(14.dp))
        FvInsetDivider()
        Spacer(Modifier.height(14.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Left after spending & investing",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FitText(
                    money(remaining),
                    style = MaterialTheme.typography.titleLarge.tabular(),
                    color = if (remaining >= 0) FvColors.Income else FvColors.Expense
                )
            }
            if (savingsRate != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        "Savings rate",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "${(savingsRate * 100).roundToInt()}%",
                        style = MaterialTheme.typography.titleLarge.tabular(),
                        color = if (savingsRate >= 0) FvColors.Income else FvColors.Expense
                    )
                }
            }
        }
        if (savingsRate != null) {
            Spacer(Modifier.height(10.dp))
            ProgressTrack(
                fraction = savingsRate.coerceAtLeast(0f),
                color = FvColors.Income
            )
        }
    }
}

@Composable
private fun ChangePill(current: Long, previous: Long, monthToDate: Boolean) {
    if (previous <= 0L || current <= 0L) return
    val change = (current - previous).toFloat() / previous
    val percent = abs(change * 100).roundToInt()
    if (percent == 0) return
    val up = change > 0
    Pill(
        text = if (monthToDate) "$percent% vs same days" else "$percent% vs last month",
        color = if (up) FvColors.Expense else FvColors.Income,
        icon = if (up) Icons.AutoMirrored.Rounded.TrendingUp else Icons.AutoMirrored.Rounded.TrendingDown
    )
}

@Composable
private fun Metric(modifier: Modifier, label: String, value: String, color: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(FvRadius.Inner)
    Column(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), shape)
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Show transactions",
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.height(4.dp))
        FitText(value, style = MaterialTheme.typography.titleMedium.tabular(), color = color)
    }
}

@Composable
private fun PendingSmsCard(pending: MonthlyPendingSmsSummary, onOpenSms: () -> Unit) {
    FvCard(containerColor = FvColors.AmberContainer, contentPadding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Visual(Icons.Rounded.MarkEmailUnread, FvColors.Amber))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${pending.pendingCount} SMS waiting for review",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    "Up to ${money(pending.candidateAmountMinor)} isn't counted above yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onOpenSms) { Text("Review") }
        }
    }
}

/** Net spending this month per card / bank account (expenses minus refunds). */
@Composable
private fun PaymentAccountCard(transactions: List<TransactionListItem>) {
    data class Row3(val id: String?, val name: String, val amount: Long)
    val rows = remember(transactions) {
        transactions.filter { it.type == "EXPENSE" || it.type == "REFUND" }
            .groupBy { if (it.type == "EXPENSE") it.fromAccountId to it.fromName else it.toAccountId to it.toName }
            .map { (key, items) ->
                Row3(key.first, key.second ?: "Unknown", items.sumOf { if (it.type == "EXPENSE") it.amountMinor else -it.amountMinor })
            }
            .filter { it.amount > 0 }
            .sortedByDescending { it.amount }
    }
    if (rows.isEmpty()) return
    val total = rows.sumOf { it.amount }.coerceAtLeast(1)
    val cardTotal = rows.filter { isCardAccount(it.id) }.sumOf { it.amount }

    FvCard {
        Text("SPENT BY CARD / ACCOUNT", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        Text(
            "Credit cards ${money(cardTotal)} · Bank & cash ${money(total - cardTotal)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        rows.forEach { row ->
            val visual = accountVisual(row.id)
            val share = row.amount.toFloat() / total
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconBadge(visual, size = 36.dp, iconSize = 18.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            row.name + if (isCardAccount(row.id)) " · Credit card" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            money(row.amount),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProgressTrack(fraction = share, color = visual.color, height = 6.dp, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "${(share * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(34.dp),
                            textAlign = TextAlign.End
                        )
                    }
                }
            }
        }
    }
}

private fun isCardAccount(id: String?) =
    id == com.finvault.app.data.repository.FinVaultRepository.CREDIT_CARD || id?.startsWith("card_") == true

@Composable
private fun CategoryCard(
    categories: List<MonthlyCategoryTotal>,
    totalExpense: Long,
    onCategoryClick: (MonthlyCategoryTotal) -> Unit
) {
    FvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("WHERE IT WENT", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (categories.isNotEmpty() && totalExpense > 0L) {
                Text("Tap row for details", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(14.dp))

        if (categories.isEmpty() || totalExpense <= 0L) {
            Text(
                "No expenses recorded for this month.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@FvCard
        }

        // Stacked share bar.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(CircleShape),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            categories.forEach { category ->
                val weight = (category.amountMinor.toFloat() / totalExpense).coerceAtLeast(0.01f)
                Box(
                    Modifier
                        .weight(weight)
                        .fillMaxHeight()
                        .background(categoryVisual(category.categoryId).color)
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        categories.forEach { category ->
            val share = category.amountMinor.toFloat() / totalExpense
            val visual = categoryVisual(category.categoryId)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(FvRadius.Inner))
                    .clickable { onCategoryClick(category) }
                    .padding(vertical = 7.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconBadge(visual, size = 36.dp, iconSize = 18.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            category.categoryName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            money(category.amountMinor),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1, softWrap = false
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProgressTrack(
                            fraction = share,
                            color = visual.color,
                            height = 6.dp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "${(share * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(34.dp),
                            textAlign = TextAlign.End
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrendCard(
    months: List<YearMonth>,
    values: List<Long?>,
    fullMonths: List<Boolean>,
    trackingSince: String,
    selected: YearMonth,
    onSelect: (YearMonth) -> Unit
) {
    val max = values.filterNotNull().maxOrNull()?.coerceAtLeast(1L) ?: 1L
    val baseline = values.filterIndexed { index, _ -> fullMonths[index] }.filterNotNull()
    val average = if (baseline.isEmpty()) null else baseline.sum() / baseline.size

    FvCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "6-MONTH SPENDING",
                style = EyebrowStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Pill(
                text = if (average == null) "Not enough data yet" else "Avg ${money(average, compact = true)}",
                color = FvColors.Slate
            )
        }
        Spacer(Modifier.height(18.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            months.forEachIndexed { index, month ->
                val tracked = values[index] != null
                val value = values[index] ?: 0L
                val isSelected = month == selected
                val fraction by androidx.compose.animation.core.animateFloatAsState(
                    (value.toFloat() / max).coerceIn(0f, 1f),
                    animationSpec = androidx.compose.animation.core.tween(350),
                    label = "bar"
                )
                val barColor by androidx.compose.animation.animateColorAsState(
                    if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceVariant,
                    animationSpec = androidx.compose.animation.core.tween(250),
                    label = "barColor"
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelect(month) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom
                ) {
                    Text(
                        if (value > 0) money(value, compact = true) else "",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .fillMaxHeight(if (tracked) fraction.coerceAtLeast(0.03f) else 0f)
                            .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 3.dp, bottomEnd = 3.dp))
                            .background(barColor)
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        monthShort(month.month.ordinal + 1),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Tracking since $trackingSince",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "Tap a month to view it.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Last month of the 6-month chart: this month while [selected] is within the last 6, else [selected]. */
fun trendWindowEnd(selected: YearMonth): YearMonth {
    val thisMonth = com.finvault.app.platform.currentYearMonth()
    return if (selected <= thisMonth && selected >= thisMonth.addMonths(-5)) thisMonth else selected
}
