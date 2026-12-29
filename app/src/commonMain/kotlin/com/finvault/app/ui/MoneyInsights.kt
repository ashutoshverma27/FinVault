package com.finvault.app.ui

import com.finvault.app.data.local.WealthChange
import com.finvault.app.reports.Report
import com.finvault.app.sms.MerchantKey
import com.finvault.app.data.local.AccountBalance
import com.finvault.app.data.local.AccountHealth
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.data.local.LoanEntity
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.finance.Activation
import com.finvault.app.finance.LoanMath
import com.finvault.app.platform.addMonths
import com.finvault.app.platform.atDay
import com.finvault.app.platform.plusDays
import kotlinx.datetime.LocalDate
import com.finvault.app.platform.formatDecimal
import com.finvault.app.platform.label
import com.finvault.app.platform.shortLabel
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.toLocalDate
import kotlinx.datetime.YearMonth
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class MoneyInsight(
    val topic: String,
    val headline: String,
    val details: String,
    val evidence: List<TransactionListItem> = emptyList(),
    val urgent: Boolean = false
)

internal data class InsightSources(
    val transactions: List<TransactionListItem>,
    val balances: List<AccountBalance>,
    val health: Map<String, AccountHealth>,
    val loans: List<LoanEntity>,
    val holdings: List<HoldingEntity>,
    val epfMinor: Long,
    val wealthChange: WealthChange? = null,
    val reports: List<Report> = emptyList()
)

private fun TransactionListItem.spent() = when (type) {
    "EXPENSE" -> amountMinor
    "REFUND" -> -amountMinor
    else -> 0L
}

internal fun previousMonthToDate(rows: List<TransactionListItem>, today: LocalDate): Long {
    val prior = YearMonth(today.year, today.month).addMonths(-1)
    if (today.day > prior.numberOfDays) return 0L
    val from = prior.startMillis()
    val end = prior.atDay(today.day).plusDays(1).startMillis()
    return rows.sumOf { if (it.occurredAt in from until end) it.spent() else 0L }
}

private fun List<TransactionListItem>.income() = filter { it.type == "INCOME" }.sumOf { it.amountMinor }
private fun List<TransactionListItem>.spent() = sumOf { it.spent() }
private fun List<TransactionListItem>.cashCost() = spent() + filter {
    it.type == "TRANSFER" && it.toAccountId?.startsWith("loan_") == true
}.sumOf { it.amountMinor }

private val fee = Regex("""\b(late (payment )?fees?|annual (fees?|charges?)|bank charges?|overdraft fees?|forex markup|atm fees?|penalty)\b""", RegexOption.IGNORE_CASE)
private val interest = Regex("""\binterest\b""", RegexOption.IGNORE_CASE)
private val electricity = Regex("""\b(electricity|power bill|bescom|tata power|adani electricity)\b""", RegexOption.IGNORE_CASE)
private val streaming = Regex("""\b(netflix|hotstar|prime video|sony liv|sonyliv|zee5|jiohotstar|apple tv)\b""", RegexOption.IGNORE_CASE)

internal fun InsightSources.insights(month: YearMonth, activatedAt: Long, now: Long): List<MoneyInsight> = buildList {
    val today = now.toLocalDate()
    val current = YearMonth(today.year, today.month)
    if (month > current || month < Activation.activationMonth(activatedAt)) return@buildList
    val live = month == current
    val start = maxOf(activatedAt, month.addMonths(-12).startMillis())
    val end = month.addMonths(1).startMillis()
    val history = transactions.asSequence().filter { it.occurredAt in start until end && it.occurredAt <= now }
        .groupBy { it.occurredAt.toLocalDate().let { date -> YearMonth(date.year, date.month) } }
    val selected = history[month].orEmpty()
    val prior = (1..3).map { month.addMonths(-it) }
    val baseline = prior.takeWhile { Activation.isFullTrackedMonth(it, activatedAt, current) && !history[it].isNullOrEmpty() }
        .map { history.getValue(it) }
    if (live) {
        addAll(currentInsights(baseline))
        addAll(reportInsights(today))
    }
    val spending = selected.filter { it.spent() != 0L }
    val previous = baseline.firstOrNull().orEmpty().filter { !live || it.occurredAt.toLocalDate().day <= today.day }
    val flows = selected.filter { it.type == "INCOME" || it.spent() != 0L }
    val oldFlows = previous.filter { it.type == "INCOME" || it.spent() != 0L }
    val comparable = !live || today.day <= month.addMonths(-1).numberOfDays
    if (comparable && flows.income() > 0 && oldFlows.income() > 0) {
        val saved = flows.income() - flows.spent()
        val before = oldFlows.income() - oldFlows.spent()
        val salary = flows.filter { it.categoryId == FinVaultRepository.SALARY_INCOME }.income()
        val oldSalary = oldFlows.filter { it.categoryId == FinVaultRepository.SALARY_INCOME }.income()
        val driver = spending.groupBy { it.categoryId }.map { (id, rows) ->
            rows.first().categoryName to (rows.spent() - previous.filter { it.categoryId == id }.spent())
        }.maxByOrNull { it.second }
        val reason = if (driver != null && driver.second > 0 && driver.first != null) {
            " ${driver.first} rose most, by ${formatInr(driver.second)}."
        } else ""
        val period = if (live) "through day ${today.day} of each month" else "over both full months"
        val lead = if (oldSalary > 0 && salary > oldSalary && saved < before) {
            "Salary rose ${formatInr(salary - oldSalary)}, yet you saved ${formatInr(before - saved)} less"
        } else "You saved ${formatInr(abs(saved - before))} ${if (saved > before) "more" else "less"} than last month"
        if (saved != before) add(MoneyInsight("Savings", lead,
            "Income minus spending was ${formatInr(saved)} versus ${formatInr(before)} $period.$reason", flows + oldFlows))
    }
    if (baseline.size == 3 && baseline.all { it.spent() > 0 }) {
        val past = baseline.flatten()
        if (live && today.day < month.numberOfDays && spending.spent() > 0) {
            val later = past.filter { it.spent() != 0L && it.occurredAt.toLocalDate().day > today.day }
            val estimate = (later.spent() / 3.0).roundToLong()
            if (estimate > 0) add(MoneyInsight("Month-end estimate", "Spending could reach ${formatInr(spending.spent() + estimate)}",
                "${formatInr(spending.spent())} spent so far plus ${formatInr(estimate)} typically spent after day ${today.day} across the last three full months.",
                spending + later))
        }
        val jumps = spending.groupBy { it.categoryId }.mapNotNull { (id, rows) ->
            val name = rows.first().categoryName ?: return@mapNotNull null
            val samples = baseline.map { period -> period.filter { it.categoryId == id }.spent() }
            if (samples.any { it <= 0 } || rows.spent() <= samples.max()) return@mapNotNull null
            val average = samples.average().roundToLong()
            val increase = rows.spent() - average
            if (increase < average / 4) return@mapNotNull null
            increase to MoneyInsight("Unusual spending", "$name is ${formatInr(increase)} above average",
                "${formatInr(rows.spent())} this month exceeds each of the last three full months. Their average was ${formatInr(average)}.",
                rows + past.filter { it.categoryId == id && it.spent() != 0L })
        }
        jumps.maxByOrNull { it.first }?.let { add(it.second) }
        val recurring = recurringPayments(baseline, spending)
        if (recurring != null) add(recurring)
    }
    val lastYear = month.addMonths(-12)
    if (Activation.isFullTrackedMonth(lastYear, activatedAt, current)) {
        val bill = spending.filter { electricity.containsMatchIn(it.title) }
        val oldBill = history[lastYear].orEmpty().filter { it.spent() != 0L && electricity.containsMatchIn(it.title) }
        if (oldBill.spent() > 0 && bill.spent() > oldBill.spent()) add(MoneyInsight("Electricity",
            "Electricity spending is ${formatInr(bill.spent() - oldBill.spent())} higher than a year ago",
            "${formatInr(bill.spent())} recorded this month versus ${formatInr(oldBill.spent())} in ${lastYear.label()}.", bill + oldBill))
    }
    val yearStart = maxOf(activatedAt, YearMonth(month.year, 1).startMillis())
    val year = history.values.flatten().filter { it.occurredAt >= yearStart }
    val fees = year.filter { it.spent() != 0L && fee.containsMatchIn(it.title) }
    val earned = year.filter { it.type == "INCOME" && interest.containsMatchIn(it.title) }
    if (fees.spent() > 0) add(MoneyInsight("Fees and interest", "${formatInr(fees.spent())} in identifiable fees",
        "Since ${yearStart.toLocalDate().shortLabel()}, ${formatInr(earned.income())} in income was labelled interest. These totals use transaction titles.", fees + earned))
    if (isEmpty() && spending.spent() > 0) {
        val largest = spending.groupBy { it.categoryName ?: "Uncategorised" }.maxBy { it.value.spent() }
        add(MoneyInsight("Spending", "${largest.key} leads at ${formatInr(largest.value.spent())}",
            "Your largest category after refunds, out of ${formatInr(spending.spent())} spent this month.", largest.value))
    }
}.sortedByDescending { it.urgent }

private fun recurringPayments(history: List<List<TransactionListItem>>, selected: List<TransactionListItem>): MoneyInsight? {
    val groups = history.map { rows -> rows.groupBy { MerchantKey.fromTitle(it.title) } }
    val matches = groups.first().keys.mapNotNull { title ->
        if (title == null || title.length < 3 || title in setOf("expense", "payment", "upi", "card payment", "purchase")) return@mapNotNull null
        val series = groups.map { it[title]?.singleOrNull() ?: return@mapNotNull null }
        if (series.any { it.type != "EXPENSE" || it.amountMinor != series.first().amountMinor }) return@mapNotNull null
        val days = series.map { it.occurredAt.toLocalDate().day }
        if (days.max() - days.min() > 5) return@mapNotNull null
        series
    }
    if (matches.isEmpty()) return null
    val services = matches.filter { streaming.containsMatchIn(it.first().title) }
    val overlap = services.mapNotNull { streaming.find(it.first().title)?.value?.lowercase()?.replace("jiohotstar", "hotstar") }.distinct().size > 1
    val charges = if (overlap) services else matches
    val amount = charges.sumOf { it.first().amountMinor }
    val names = charges.map { it.first().title }
    val keys = names.map { MerchantKey.fromTitle(it) }.toSet()
    val recorded = selected.filter { MerchantKey.fromTitle(it.title) in keys }
    val headline = if (overlap) "Multiple streaming services cost ${formatInr(amount)} a month" else "${formatInr(amount)} repeated every month"
    return MoneyInsight("Recurring payments", headline,
        "${names.joinToString()} appeared once at the same price around the same date in each of the last three full months. This month so far: ${formatInr(recorded.spent())}.", recorded + charges.flatten())
}

private fun InsightSources.currentInsights(baseline: List<List<TransactionListItem>>) = buildList {
    val accounts = visibleMoneyAccounts(balances)
    val liquid = accounts.filter { it.accountType == "ASSET" && it.accountId != FinVaultRepository.OTHER_OWN }
    val cash = liquid.sumOf { it.balanceMinor }
    val cards = accounts.filter { it.accountType == "LIABILITY" }
    val debt = cards.sumOf { (health[it.accountId]?.dueNowMinor ?: it.balanceMinor).coerceAtLeast(0) }
    val unpaid = cards.mapNotNull { card ->
        val bill = health[card.accountId] ?: return@mapNotNull null
        if (bill.billDueMinor <= 0) return@mapNotNull null
        val date = bill.dueDateMillis?.toLocalDate()?.shortLabel()?.let { " due $it" }.orEmpty()
        bill.billDueMinor to "${card.name} ${formatInr(bill.billDueMinor)}$date"
    }
    val due = unpaid.sumOf { it.first }
    val differences = liquid.mapNotNull { account ->
        val difference = health[account.accountId]?.differenceMinor ?: return@mapNotNull null
        if (difference == 0L) return@mapNotNull null
        "${account.name} is ${formatInr(abs(difference))} ${if (difference > 0) "above" else "below"} the expected balance."
    }
    if (differences.isNotEmpty()) add(MoneyInsight("Balance check", "Your bank and tracked balances differ",
        differences.joinToString(" ") + " Check transactions since the last reported balance.", urgent = true))
    if (differences.isEmpty()) wealthChange?.let { (before, after) ->
        val change = after.netWorth - before.netWorth
        val invested = after.investments - before.investments
        if (change != 0L && before.marketValued == after.marketValued) {
            val lead = if (invested > 0 && change < 0) "Investments rose ${formatInr(invested)}, yet net worth fell"
                else if (change > 0) "Net worth rose" else "Net worth fell"
            add(MoneyInsight("Since ${before.day}", "$lead ${formatInr(abs(change))}",
                "Tracked net worth moved from ${formatInr(before.netWorth.coerceAtLeast(0L))} to ${formatInr(after.netWorth.coerceAtLeast(0L))}. Changes include deposits and edits.\n" +
                    "Cash  ${formatInr(after.cash - before.cash)}\nInvestments  ${formatInr(invested)}\n" +
                    "EPF  ${formatInr(after.epf - before.epf)}\nCard debt  ${formatInr(after.cards - before.cards)}\n" +
                    "Loan debt  ${formatInr(after.loans - before.loans)}"))
        }
    }
    val breakdown = liquid.joinToString("\n") { "${it.name}  ${formatInr(it.balanceMinor)}" }
    if (due > 0) {
        val headline = when {
            liquid.isEmpty() || differences.isNotEmpty() -> "${formatInr(due)} in unpaid card bills"
            due > cash -> "Card bills exceed tracked cash by ${formatInr(due - cash)}"
            else -> "${formatInr(cash - due)} left after paying billed dues"
        }
        add(MoneyInsight("Card bills", headline, unpaid.joinToString("\n") { it.second } + "\n" + breakdown,
            urgent = due > cash || cards.any { health[it.accountId]?.billStatus == "OVERDUE" }))
    }
    if (liquid.isNotEmpty() && differences.isEmpty() && cash > debt) {
        val available = cash - debt
        if (baseline.size == 3 && baseline.all { it.cashCost() > 0 }) {
            val average = baseline.map { it.cashCost() }.average()
            val months = formatDecimal(available / average, 1)
            val costs = baseline.flatten().filter { it.spent() != 0L || (it.type == "TRANSFER" && it.toAccountId?.startsWith("loan_") == true) }
            add(MoneyInsight("Cash runway", "About $months months without income",
                "${formatInr(cash)} in cash less ${formatInr(debt)} owed on cards, divided by ${formatInr(average.roundToLong())} per month. Uses three full months of net spending and loan principal. Excludes new investments.\n$breakdown", costs))
        } else if (liquid.size > 1 || debt > 0) {
            val title = if (debt > 0) "${formatInr(available)} after clearing all card balances"
                else "${formatInr(cash)} across ${liquid.size} cash and bank accounts"
            add(MoneyInsight("Cash position", title,
                "$breakdown\nCard balances including unbilled charges  ${formatInr(debt)}"))
        }
    }
    for (loan in loans) {
        val outstanding = balances.find { it.accountId == loan.accountId && it.isOwned }?.balanceMinor ?: continue
        val extra = loan.emiMinor / 10
        val regular = LoanMath.payoffInterest(outstanding, loan.rateBp, loan.emiMinor) ?: continue
        val faster = LoanMath.payoffInterest(outstanding, loan.rateBp, loan.emiMinor + extra) ?: continue
        if (regular > faster) add(MoneyInsight("${loan.lender} loan", "An extra ${formatInr(extra)} a month could save ${formatInr(regular - faster)}",
            "On ${formatInr(outstanding)} outstanding, raising the ${formatInr(loan.emiMinor)} EMI by 10% reduces estimated interest from ${formatInr(regular)} to ${formatInr(faster)}. Assumes a fixed rate and no prepayment fees."))
    }
    val priced = holdings.filter { it.valueMinor > 0 }
    val total = priced.sumOf { it.valueMinor }
    val largest = priced.maxByOrNull { it.valueMinor }
    if (largest != null && priced.size > 1) {
        val share = (100.0 * largest.valueMinor / total).roundToInt()
        add(MoneyInsight("Portfolio concentration", "${largest.name} makes up $share% of priced holdings",
            "${formatInr(largest.valueMinor)} at the ${largest.priceDate} price, out of ${formatInr(total)} in priced holdings. Each holding uses its latest available price."))
    }
    if (epfMinor > 0 && total > 0) {
        add(MoneyInsight("Retirement", "${formatInr(epfMinor + total)} across EPF and priced holdings",
            "${formatInr(epfMinor)} in EPF excluding pension contributions, plus ${formatInr(total)} in investments."))
    }
}

internal data class ForecastCheck(val month: YearMonth, val estimate: Long, val actual: Long)

/** Replay the overview's forecast at day 15 without using later rows as inputs. */
internal fun forecastChecks(rows: List<TransactionListItem>, activatedAt: Long, current: YearMonth): List<ForecastCheck> {
    val history = rows.filter { it.occurredAt >= activatedAt && it.spent() != 0L }.groupBy {
        val day = it.occurredAt.toLocalDate()
        YearMonth(day.year, day.month)
    }
    return (1..12).mapNotNull { offset ->
        val month = current.addMonths(-offset)
        if (!Activation.isFullTrackedMonth(month.addMonths(-3), activatedAt, current)) return@mapNotNull null
        val actual = history[month] ?: return@mapNotNull null
        val baseline = (1..3).map { history[month.addMonths(-it)].orEmpty() }
        if (baseline.any { it.spent() <= 0 }) return@mapNotNull null
        val first = actual.filter { it.occurredAt.toLocalDate().day <= 15 }.spent()
        val rest = baseline.flatten().filter { it.occurredAt.toLocalDate().day > 15 }.spent()
        if (first <= 0 || rest <= 0) return@mapNotNull null
        ForecastCheck(month, first + (rest / 3.0).roundToLong(), actual.spent())
    }
}
