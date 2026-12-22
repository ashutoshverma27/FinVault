package com.finvault.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.finvault.app.FinanceViewModel
import com.finvault.app.data.local.AccountBalance
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.platform.PdfPasswordException
import com.finvault.app.platform.currentYearMonth
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.rememberReportPicker
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.today
import com.finvault.app.reports.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlin.math.abs

@Composable
internal fun ReportsScreen(
    viewModel: FinanceViewModel, reports: List<Report>, transactions: List<TransactionListItem>, balances: List<AccountBalance>,
    holdings: List<HoldingEntity>, activatedAt: Long, contentPadding: PaddingValues,
    onDraft: (TransactionDraft) -> Unit, onTransaction: (TransactionListItem) -> Unit, topSlot: @Composable () -> Unit
) {
    val hidden = LocalHideAmounts.current
    Column(Modifier.imePadding().padding(contentPadding).padding(horizontal = 16.dp)) {
        topSlot()
        if (hidden) {
            Text("Reveal amounts to view reports", Modifier.padding(vertical = 24.dp))
        } else {
            var importing by remember { mutableStateOf(false) }
            var selected by remember { mutableStateOf<Report?>(null) }
            val report = selected
            val accounts = visibleMoneyAccounts(balances).filterNot {
                it.accountId in setOf(FinVaultRepository.OTHER_OWN, FinVaultRepository.CASH)
            }
            when {
                report != null -> ReportDetail(report, importing, reports, viewModel, transactions, accounts,
                    holdings, activatedAt, onDraft, onTransaction, onClose = { selected = null },
                    onSaved = { importing = false; selected = null })
                importing -> ImportForm(accounts, holdings, onBack = { importing = false }, onPreview = { selected = it })
                else -> ReportList(reports, transactions, activatedAt, { importing = true }, { selected = it })
            }
        }
    }
}

@Composable
private fun ReportList(reports: List<Report>, transactions: List<TransactionListItem>, activatedAt: Long,
                       onAdd: () -> Unit, onOpen: (Report) -> Unit) {
    var query by remember { mutableStateOf("") }
    val month = currentYearMonth()
    val checks = remember(transactions, activatedAt, month) { forecastChecks(transactions, activatedAt, month) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 16.dp)) {
        item { Button(onAdd, Modifier.fillMaxWidth()) { Text("Import report") } }
        item {
            FvCard(Modifier.fillMaxWidth()) {
                Text("Ask about spending", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Merchant or category") }, placeholder = { Text("How much did I spend on food?") })
                Text(remember(query, transactions, activatedAt, month) { spendingAnswer(query, transactions, activatedAt, nowMillis()) },
                    Modifier.padding(top = 12.dp))
            }
        }
        if (reports.isEmpty()) item { Text("Compare a bank or card statement, look through fund holdings, or review credit, income and bills. Only the figures and rows you approve are saved on this device.") }
        items(reports, key = { it.id }) { report ->
            FvCard(Modifier.fillMaxWidth(), onClick = { onOpen(report) }) {
                Text(report.name, style = MaterialTheme.typography.titleMedium)
                Text("${report.kind.label} · ${report.day}", style = MaterialTheme.typography.bodySmall)
                report.values["Score"]?.let { Text("Score $it") }
                report.initialMatches?.let { Text("$it of ${report.initialEligible ?: report.entries.size} matched at import") }
                report.values.filterKeys { it in listOf("Due", "Renewal", "Expiry", "Warranty") }.forEach { (k, v) -> Text("$k $v") }
            }
        }
        item {
            FvCard(Modifier.fillMaxWidth()) {
                Text("Forecast accuracy", style = MaterialTheme.typography.titleMedium)
                if (checks.isEmpty()) Text("Needs four full tracked months with spending to replay day 15 estimates.")
                else {
                    Text("Average error ${formatInr(checks.sumOf { abs(it.estimate - it.actual) } / checks.size)} · ${checks.size} months")
                    checks.forEach { Text("${it.month} · day 15 estimate ${formatInr(it.estimate)} · actual ${formatInr(it.actual)}") }
                }
            }
        }
    }
}

@Composable
private fun Choice(label: String, choices: List<String>, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = choices.isNotEmpty()) { Text(label) }
        DropdownMenu(open, { open = false }) {
            choices.forEachIndexed { index, option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { open = false; onPick(index) })
            }
        }
    }
}

@Composable
private fun ImportForm(accounts: List<AccountBalance>, holdings: List<HoldingEntity>, onBack: () -> Unit, onPreview: (Report) -> Unit) {
    var kind by remember { mutableStateOf(ReportKind.BANK) }
    var subject by remember { mutableStateOf("") }
    var day by remember { mutableStateOf(today().toString()) }
    var password by remember { mutableStateOf("") }
    var sheet by remember { mutableStateOf("1") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val options = when (kind) {
        ReportKind.FUND -> holdings.filter { it.assetType == "MF" }.map { it.id to it.name }
        ReportKind.BANK, ReportKind.CARD -> accounts.filter { it.accountType == if (kind == ReportKind.BANK) "ASSET" else "LIABILITY" }.map { it.accountId to it.name }
        else -> null
    }
    val name = options?.find { it.first == subject }?.second ?: if (options == null) subject.trim() else ""
    val valid = runCatching { LocalDate.parse(day) }.isSuccess && name.isNotBlank() &&
        (kind != ReportKind.FUND || (sheet.toIntOrNull() ?: 0) > 0)
    val scope = rememberCoroutineScope()
    val picker = rememberReportPicker { bytes ->
        if (bytes != null) {
            val base = Report(kind, subject.trim(), day, name)
            val worksheet = sheet.toIntOrNull() ?: 1
            val secret = password
            password = ""
            busy = true
            scope.launch {
                val result = withContext(Dispatchers.Default) { runCatching { base.parse(bytes, secret, worksheet) } }
                busy = false
                result.onSuccess(onPreview).onFailure {
                    error = when {
                        it is PdfPasswordException -> "Check the PDF password."
                        bytes.isEmpty() || bytes.size > 20_000_000 -> "Choose a file under 20 MB."
                        else -> "No readable rows. Check the date, document type and column labels. Try a text PDF or CSV."
                    }
                }
            }
        }
    }
    val uri = LocalUriHandler.current
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item { TextButton(onBack) { Text("Back to reports") } }
        item { Choice(kind.label, ReportKind.entries.map { it.label }) { kind = ReportKind.entries[it]; subject = ""; error = "" } }
        item { Text(kind.hint) }
        item {
            if (options == null) OutlinedTextField(subject, { subject = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Source or product name") })
            else Choice(name.ifEmpty { if (options.isEmpty()) "Add a matching account or holding first" else "Select account or fund" },
                options.map { it.second }) { subject = options[it].first }
        }
        item { OutlinedTextField(day, { day = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Report end date · YYYY-MM-DD") }) }
        if (kind == ReportKind.FUND) item {
            OutlinedTextField(sheet, { sheet = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("XLSX worksheet number") })
            TextButton({ uri.openUri("https://www.amfiindia.com/online-center/portfolio-disclosure") }) { Text("Open AMFI disclosures") }
        } else item {
            OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("PDF password if required") }, visualTransformation = PasswordVisualTransformation())
        }
        if (error.isNotEmpty()) item { Text(error, color = MaterialTheme.colorScheme.error) }
        item { Button(picker, Modifier.fillMaxWidth(), enabled = valid && !busy) { Text(if (busy) "Reading…" else "Choose file to review") } }
    }
}

@Composable
private fun ReportDetail(
    report: Report, preview: Boolean, reports: List<Report>, viewModel: FinanceViewModel,
    transactions: List<TransactionListItem>, accounts: List<AccountBalance>, holdings: List<HoldingEntity>,
    activatedAt: Long, onDraft: (TransactionDraft) -> Unit, onTransaction: (TransactionListItem) -> Unit,
    onClose: () -> Unit, onSaved: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    val account = accounts.find { it.accountId == report.subject }
    val statement = report.entries.isNotEmpty()
    val firstDay = activatedAt.toLocalDate().toString()
    val currentDay = today().toString()
    val comparison by produceState<Comparison?>(null, report, transactions, account, firstDay, currentDay) {
        value = null
        if (statement && account != null) {
            val references = viewModel.reportReferences(transactions.filter {
                (it.fromAccountId == report.subject || it.toAccountId == report.subject) &&
                    it.occurredAt.toLocalDate().toString() in firstDay..report.day
            })
            val closing = if (report.day in firstDay..currentDay) viewModel.reportBalance(report) else null
            value = withContext(Dispatchers.Default) { report.compare(transactions, references, firstDay, closing) }
        }
    }
    val result = comparison
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this report?") },
        text = { Text("Saved transactions will stay in your ledger.") },
        confirmButton = { TextButton({
            deleting = false
            scope.launch { runCatching { viewModel.deleteReport(report.id) }.onSuccess { onClose() }.onFailure { error = "Could not delete report" } }
        }) { Text("Delete") } }, dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } })
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            TextButton(onClose) { Text(if (preview) "Back to import" else "Back to reports") }
            Text(report.name, style = MaterialTheme.typography.titleLarge)
            Text("${report.kind.label} · ${report.day}")
            if (report.skipped > 0) Text("${report.skipped} rows or fields skipped. Check the source for gaps.", color = MaterialTheme.colorScheme.error)
        }
        if (statement) item {
            if (result == null) Text(if (account == null) "Account unavailable" else "Comparing…")
            else FvCard(Modifier.fillMaxWidth()) {
                Text("${result.matched} of ${result.eligible} tracked rows matched", style = MaterialTheme.typography.titleMedium)
                if (result.eligible > 0) Text("${percent(result.matched * 100.0 / result.eligible)} coverage of parsed rows")
                report.initialMatches?.let { Text("At import · $it of ${report.initialEligible ?: report.entries.size} matched") }
                report.initialBalanceGap?.let { Text("Balance difference at import ${formatInr(it)}") }
                result.gap?.let { Text("Recorded at close minus statement ${formatInr(it)}") }
                Text("${result.unmatched.size} ledger entries to check since the first tracked row")
                if (preview) Text("Saving this comparison adds no transactions. Review missing rows individually after saving.")
            }
        }
        if (report.amounts.isNotEmpty() || report.values.isNotEmpty()) item {
            FvCard(Modifier.fillMaxWidth()) {
                report.values.forEach { (label, value) -> Text("$label · $value") }
                report.amounts.forEach { (label, amount) -> Text("$label · ${money(amount)}") }
                report.findings(reports, transactions).forEach { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary) }
            }
        }
        if (report.allocations.isNotEmpty()) item { FundSummary(report, reports, holdings) }
        if (error.isNotEmpty()) item { Text(error, color = MaterialTheme.colorScheme.error) }
        if (preview) item {
            Button({
                busy = true
                scope.launch {
                    val saved = report.copy(initialMatches = result?.matched, initialEligible = result?.eligible, initialBalanceGap = result?.gap)
                    runCatching { viewModel.saveReport(saved) }.onSuccess {
                        if (it) onSaved() else error = "Already saved for this date. Delete the original report before replacing it."
                    }.onFailure { error = "Could not save. Try a smaller report." }
                    busy = false
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && (!statement || result != null)) { Text("Save reviewed report") }
        } else item { TextButton({ deleting = true }) { Text("Delete report") } }
        items(report.allocations) { row -> Text("${row.name} · ${percent(row.weight)}\n${row.isin}  ${row.sector}") }
        itemsIndexed(report.entries) { index, line ->
            val status = result?.status?.get(index)
            FvCard(Modifier.fillMaxWidth()) {
                Text("${line.day} · ${money(line.delta)}", style = MaterialTheme.typography.titleMedium)
                Text(line.description)
                line.reference?.let { Text("Ref $it") }
                line.balance?.let { Text("Balance ${money(it)}") }
                if (status != null) Text(status.label, color = MaterialTheme.colorScheme.primary)
                if (!preview && status == Match.MISSING && line.day <= currentDay) {
                    TextButton({ onDraft(line.draft(report, activatedAt)) }) { Text("Review transaction") }
                }
            }
        }
        if (result != null && result.unmatched.isNotEmpty()) {
            item { Text("Unmatched ledger entries", style = MaterialTheme.typography.titleMedium) }
            items(result.unmatched) { tx ->
                FvCard(Modifier.fillMaxWidth(), onClick = { onTransaction(tx) }) {
                    Text("${tx.occurredAt.toLocalDate()} · ${money(tx.amountMinor)}")
                    Text(tx.title)
                }
            }
        }
    }
}

private fun StatementLine.draft(report: Report, activatedAt: Long): TransactionDraft {
    val type = when {
        report.kind == ReportKind.CARD && delta > 0 && !description.contains("refund", true) -> TransactionCommand.Type.TRANSFER
        description.contains("self transfer", true) || description.contains("card payment", true) -> TransactionCommand.Type.TRANSFER
        delta < 0 -> TransactionCommand.Type.EXPENSE
        description.contains("refund", true) -> TransactionCommand.Type.REFUND
        else -> TransactionCommand.Type.INCOME
    }
    return TransactionDraft(type, description, abs(delta), maxOf(activatedAt, LocalDate.parse(day).startMillis()),
        fromAccountId = if (delta < 0) report.subject else FinVaultRepository.BANK,
        toAccountId = if (delta > 0) report.subject else FinVaultRepository.CASH,
        note = reference?.let { "Statement reference $it" }.orEmpty())
}

@Composable
private fun FundSummary(report: Report, reports: List<Report>, holdings: List<HoldingEntity>) {
    val others = reports.filter { it.kind == ReportKind.FUND && it.day == report.day && it.subject != report.subject }
    val disclosures = others + report
    val exposure = remember(disclosures, holdings) { exposures(holdings, disclosures) }
    val missing = holdings.count { holding -> holding.assetType == "MF" && holding.units > 0 && disclosures.none { it.subject == holding.id } }
    FvCard(Modifier.fillMaxWidth()) {
        Text("${report.allocations.size} securities · ${percent(report.allocations.sumOf { it.weight })} of NAV")
        if (others.isEmpty()) Text("Import another fund for the same date to compare overlap.")
        others.forEach { other -> report.overlap(other)?.let { Text("${percent(it)} weighted overlap with ${other.name}") } }
        Text("Estimated exposure", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        Text("Latest holding values with ${report.day} weights · $missing funds missing", style = MaterialTheme.typography.bodySmall)
        exposure.groupBy { it.isin }.values.sortedByDescending { group -> group.sumOf { it.amount } }.take(10).forEach { group ->
            Text("${group.first().name} · ${money(group.sumOf { it.amount })}", Modifier.padding(top = 8.dp))
            Text(group.joinToString { it.via }, style = MaterialTheme.typography.bodySmall)
        }
        exposure.groupBy { it.sector.ifBlank { "Unclassified" } }.mapValues { group -> group.value.sumOf { it.amount } }
            .entries.sortedByDescending { it.value }.forEach { (sector, total) -> Text("$sector · ${money(total)}", Modifier.padding(top = 6.dp)) }
    }
}
