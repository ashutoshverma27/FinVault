package com.finvault.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RequestQuote
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finvault.app.data.local.AccountBalance
import com.finvault.app.data.local.EpfAccountEntity
import com.finvault.app.data.local.LoanEntity
import com.finvault.app.data.repository.LoanEpfRepository
import kotlinx.datetime.LocalDate
import com.finvault.app.finance.EpfMath
import com.finvault.app.finance.LoanMath
import com.finvault.app.platform.formatDecimal
import com.finvault.app.platform.monthShort
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.shortLabel
import com.finvault.app.platform.toLocalDate
import com.finvault.app.platform.today

/** Net-worth value of all EPF accounts today (employee + employer + estimated interest). */
fun epfCountedMinor(accounts: List<EpfAccountEntity>): Long {
    val now = today()
    return accounts.sumOf { EpfMath.value(it, now).countedMinor }
}

// ---------------------------------------------------------------- EPF

@Composable
fun EpfSection(
    accounts: List<EpfAccountEntity>,
    onSave: (EpfAccountEntity, (Result<Unit>) -> Unit) -> Unit,
    onDelete: (EpfAccountEntity) -> Unit,
    onImportPassbook: (ByteArray, String, () -> Unit) -> Unit,
    busy: Boolean
) {
    var editing by remember { mutableStateOf<EpfAccountEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<EpfAccountEntity?>(null) }
    var lockedPdf by remember { mutableStateOf<ByteArray?>(null) }
    val pickPdf = com.finvault.app.platform.rememberPdfPicker { bytes ->
        if (bytes != null) onImportPassbook(bytes, "") { lockedPdf = bytes }
    }
    val now = today()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("EPF · " + money(epfCountedMinor(accounts)), trailing = accounts.size.toString())
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { adding = true }, shape = RoundedCornerShape(14.dp)) { Text("Add EPF") }
            OutlinedButton(onClick = pickPdf, enabled = !busy, shape = RoundedCornerShape(14.dp)) {
                Text(if (busy) "Reading…" else "Import passbook PDF")
            }
        }
        if (accounts.isEmpty()) {
            Text("No EPF added yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        accounts.forEach { account ->
            val v = EpfMath.value(account, now)
            FvCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(account.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(money(v.countedMinor), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(10.dp))
                EpfLine("Employee share", v.employeeMinor, "counted")
                EpfLine("Employer share", v.employerMinor, "counted")
                if (v.interestMinor > 0) EpfLine("Interest (estimated)", v.interestMinor, "counted")
                EpfLine("Pension (EPS)", v.pensionMinor, "not counted", dim = true)
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                val monthly = account.monthlyEmployeeMinor + account.monthlyEmployerMinor + account.monthlyPensionMinor
                if (monthly > 0) InfoRow("Added monthly", money(monthly))
                InfoRow("Interest rate", "${formatDecimal(account.rateBp / 100.0, 2, grouping = false)}%")
                InfoRow(
                    if (account.source == "PASSBOOK") "Passbook as of" else "Balance as of",
                    "${account.asOfMillis.toLocalDate().shortLabel()} ${account.asOfMillis.toLocalDate().year}"
                )
                Row {
                    TextButton(onClick = { editing = account }) { Text("Edit") }
                    TextButton(onClick = { removing = account }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                }
            }
            EpfProjectionCard(account, now)
        }
        HintList(
            "Get the passbook PDF at passbook.epfindia.gov.in",
            "Employee + employer share count in net worth",
            "Pension (EPS) isn't counted, it's paid monthly"
        )
    }

    if (adding || editing != null) {
        EpfDialog(
            existing = editing,
            onDismiss = { adding = false; editing = null },
            onSave = { account, done -> onSave(account) { r -> if (r.isSuccess) { adding = false; editing = null }; done(r) } }
        )
    }
    removing?.let { account ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${account.label}?") },
            text = { Text("Its balances are removed from FinVault. You can add it again any time.") },
            confirmButton = { TextButton(onClick = { onDelete(account); removing = null }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }
        )
    }
    lockedPdf?.let { pdf ->
        var password by remember(pdf) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { lockedPdf = null },
            title = { Text("Passbook password") },
            text = {
                Column {
                    Text("This passbook PDF is password protected.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        label = { Text("Password") }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = password.isNotEmpty(),
                    onClick = { lockedPdf = null; onImportPassbook(pdf, password) { lockedPdf = pdf } }
                ) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { lockedPdf = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun EpfLine(label: String, minor: Long, note: String, dim: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            money(minor), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
            color = if (dim) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
        )
        Text(
            note, style = MaterialTheme.typography.labelSmall,
            color = if (dim) MaterialTheme.colorScheme.onSurfaceVariant else FvColors.Mint,
            modifier = Modifier.width(84.dp).padding(start = 8.dp), maxLines = 1
        )
    }
}

@Composable
private fun EpfDialog(
    existing: EpfAccountEntity?,
    onDismiss: () -> Unit,
    onSave: (EpfAccountEntity, (Result<Unit>) -> Unit) -> Unit
) {
    fun text(minor: Long?) = minor?.takeIf { it > 0 }?.let(::amountForInput).orEmpty()
    var label by remember { mutableStateOf(existing?.label.orEmpty()) }
    var employee by remember { mutableStateOf(text(existing?.employeeMinor)) }
    var employer by remember { mutableStateOf(text(existing?.employerMinor)) }
    var pension by remember { mutableStateOf(text(existing?.pensionMinor)) }
    var mEmployee by remember { mutableStateOf(text(existing?.monthlyEmployeeMinor)) }
    var mEmployer by remember { mutableStateOf(text(existing?.monthlyEmployerMinor)) }
    var mPension by remember { mutableStateOf(text(existing?.monthlyPensionMinor)) }
    var rate by remember { mutableStateOf(formatDecimal((existing?.rateBp ?: 825) / 100.0, 2, grouping = false)) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add EPF" else "Edit EPF") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(label, { label = it; error = null }, label = { Text("Name, e.g. your employer") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Balance today", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyField("Employee share", employee) { employee = it; error = null }
                MoneyField("Employer share", employer) { employer = it; error = null }
                MoneyField("Pension (EPS)", pension) { pension = it; error = null }
                Text("Monthly contribution (optional)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MoneyField("Employee", mEmployee) { mEmployee = it; error = null }
                MoneyField("Employer", mEmployer) { mEmployer = it; error = null }
                MoneyField("Pension (EPS)", mPension) { mPension = it; error = null }
                OutlinedTextField(
                    rate, { rate = it; error = null }, label = { Text("Interest rate (%)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val values = listOf(employee, employer, pension, mEmployee, mEmployer, mPension).map(::optionalAmount)
                val rateBp = rate.trim().toDoubleOrNull()?.let { kotlin.math.round(it * 100).toInt() }
                when {
                    label.isBlank() -> error = "Enter a name."
                    values.any { it == null } -> error = "Enter amounts like 4,60,000 or leave them empty."
                    rateBp == null || rateBp !in 0..2_000 -> error = "Enter the interest rate, like 8.25."
                    else -> {
                        val (e, r, p, me, mr, mp) = values.map { it!! }.let { Six(it[0], it[1], it[2], it[3], it[4], it[5]) }
                        val balancesChanged = existing == null || e != existing.employeeMinor || r != existing.employerMinor || p != existing.pensionMinor
                        onSave(
                            EpfAccountEntity(
                                id = existing?.id ?: ("epf_" + com.finvault.app.platform.randomId()),
                                label = label.trim(),
                                employeeMinor = e, employerMinor = r, pensionMinor = p,
                                asOfMillis = if (balancesChanged) nowMillis() else existing!!.asOfMillis,
                                monthlyEmployeeMinor = me, monthlyEmployerMinor = mr, monthlyPensionMinor = mp,
                                rateBp = rateBp,
                                source = if (balancesChanged) "MANUAL" else existing!!.source
                            )
                        ) { result -> result.onFailure { error = it.message ?: "Couldn't save" } }
                    }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private data class Six(val a: Long, val b: Long, val c: Long, val d: Long, val e: Long, val f: Long)

/** Empty = 0; otherwise a valid amount, or null if it isn't one. */
private fun optionalAmount(text: String): Long? {
    val t = text.trim()
    if (t.isEmpty() || t.replace(",", "").toDoubleOrNull() == 0.0) return 0L
    return parseAmountInput(t)
}

@Composable
private fun MoneyField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, prefix = { Text("₹ ") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth()
    )
}

// ---------------------------------------------------------------- Loans

@Composable
fun LoansSection(
    loans: List<LoanEntity>,
    balances: List<AccountBalance>,
    onAdd: (kind: String, lender: String, outstanding: Long, rateBp: Int, emi: Long, emiDay: Int, payFrom: String, (Result<Unit>) -> Unit) -> Unit,
    onUpdate: (LoanEntity, (Result<Unit>) -> Unit) -> Unit,
    onSetOutstanding: (LoanEntity, Long, (Result<Unit>) -> Unit) -> Unit,
    onDelete: (LoanEntity) -> Unit
) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<LoanEntity?>(null) }
    var updating by remember { mutableStateOf<LoanEntity?>(null) }
    var deleting by remember { mutableStateOf<LoanEntity?>(null) }
    val outstanding = balances.associate { it.accountId to it.balanceMinor }
    val names = balances.associate { it.accountId to it.name }
    val payFromOptions = visibleMoneyAccounts(balances).filter { it.accountType == "ASSET" }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("Loans · " + money(loans.sumOf { outstanding[it.accountId] ?: 0L }), trailing = loans.size.toString())
        Button(onClick = { adding = true }, shape = RoundedCornerShape(14.dp)) { Text("Add loan") }
        if (loans.isEmpty()) {
            Text("No loans added yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        loans.forEach { loan ->
            val left = outstanding[loan.accountId] ?: 0L
            val split = LoanMath.split(left, loan.rateBp, loan.emiMinor)
            val months = LoanMath.monthsLeft(left, loan.rateBp, loan.emiMinor)
            val visual = loanVisual(loan.kind)
            FvCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(visual.icon, contentDescription = null, tint = visual.color, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "${LoanEpfRepository.kindLabel(loan.kind)} · ${loan.lender}",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
                    )
                    Column(horizontalAlignment = Alignment.End) {
                        Text(money(left), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = FvColors.Amber)
                        Text(if (left > 0) "Outstanding" else "Paid off", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(10.dp))
                InfoRow("EMI", "${money(loan.emiMinor)} on the ${ordinal(loan.emiDay)}", strong = true)
                if (left > 0) {
                    InfoRow("Principal (next EMI)", money(split.principalMinor))
                    InfoRow("Interest (next EMI)", money(split.interestMinor))
                    InfoRow("Ends", if (months == null) "EMI doesn't cover interest" else endLabel(loan, months))
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                InfoRow("Interest rate", "${formatDecimal(loan.rateBp / 100.0, 2, grouping = false)}%")
                InfoRow("Paid from", names[loan.payFromAccountId] ?: "Your bank")
                Row {
                    TextButton(onClick = { updating = loan }) { Text("Update outstanding") }
                    TextButton(onClick = { editing = loan }) { Text("Edit") }
                    TextButton(onClick = { deleting = loan }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
            if (left > 0 && months != null) {
                LoanEarlyPayoffCard(loan, left, months)
            }
        }
        HintList(
            "EMIs are added automatically on their date",
            "Interest shows in spending",
            "Principal lowers what's left"
        )
    }

    if (adding || editing != null) {
        LoanDialog(
            existing = editing,
            payFromOptions = payFromOptions,
            onDismiss = { adding = false; editing = null },
            onAdd = { kind, lender, out, rate, emi, day, from, done ->
                onAdd(kind, lender, out, rate, emi, day, from) { r -> if (r.isSuccess) adding = false; done(r) }
            },
            onUpdate = { loan, done -> onUpdate(loan) { r -> if (r.isSuccess) editing = null; done(r) } }
        )
    }
    updating?.let { loan ->
        var text by remember(loan.accountId) { mutableStateOf(outstanding[loan.accountId]?.takeIf { it > 0 }?.let(::amountForInput).orEmpty()) }
        var error by remember(loan.accountId) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { updating = null },
            title = { Text("Outstanding on ${loan.lender}") },
            text = {
                OutlinedTextField(
                    text, { text = it; error = null }, label = { Text("Amount left to pay") }, prefix = { Text("₹ ") }, singleLine = true,
                    isError = error != null, supportingText = { Text(error ?: "Copy it from your loan statement or bank app.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val minor = optionalAmount(text)
                    if (minor == null) error = "Enter the amount left, or 0 if it's paid off."
                    else onSetOutstanding(loan, minor) { r -> if (r.isSuccess) updating = null else error = r.exceptionOrNull()?.message }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { updating = null }) { Text("Cancel") } }
        )
    }
    deleting?.let { loan ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${LoanEpfRepository.kindLabel(loan.kind).lowercase()} · ${loan.lender}?") },
            text = { Text("The loan and its principal payments are removed. Interest already added stays in your spending.") },
            confirmButton = { TextButton(onClick = { onDelete(loan); deleting = null }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun LoanDialog(
    existing: LoanEntity?,
    payFromOptions: List<AccountBalance>,
    onDismiss: () -> Unit,
    onAdd: (String, String, Long, Int, Long, Int, String, (Result<Unit>) -> Unit) -> Unit,
    onUpdate: (LoanEntity, (Result<Unit>) -> Unit) -> Unit
) {
    var kind by remember { mutableStateOf(existing?.kind ?: "HOME") }
    var lender by remember { mutableStateOf(existing?.lender.orEmpty()) }
    var outstanding by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf(existing?.let { formatDecimal(it.rateBp / 100.0, 2, grouping = false) }.orEmpty()) }
    var emi by remember { mutableStateOf(existing?.emiMinor?.let(::amountForInput).orEmpty()) }
    var day by remember { mutableStateOf(existing?.emiDay?.toString().orEmpty()) }
    var payFrom by remember { mutableStateOf(existing?.payFromAccountId ?: payFromOptions.firstOrNull()?.accountId.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Add loan" else "Edit loan") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (existing == null) {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LoanEpfRepository.KINDS.forEach { k ->
                            FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(LoanEpfRepository.kindLabel(k).removeSuffix(" loan")) })
                        }
                    }
                    OutlinedTextField(lender, { lender = it; error = null }, label = { Text("Lender, e.g. HDFC") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    MoneyField("Amount left to pay today", outstanding) { outstanding = it; error = null }
                }
                OutlinedTextField(
                    rate, { rate = it; error = null }, label = { Text("Interest rate (%)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth()
                )
                MoneyField("EMI", emi) { emi = it; error = null }
                OutlinedTextField(
                    day, { day = it.filter(Char::isDigit).take(2); error = null }, label = { Text("EMI date (day of month)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()
                )
                if (payFromOptions.isNotEmpty()) {
                    Text("EMI paid from", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        payFromOptions.forEach { a ->
                            FilterChip(selected = payFrom == a.accountId, onClick = { payFrom = a.accountId }, label = { Text(a.name) })
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val rateBp = rate.trim().toDoubleOrNull()?.let { kotlin.math.round(it * 100).toInt() }
                val emiMinor = parseAmountInput(emi)
                val emiDay = day.toIntOrNull()
                val out = if (existing == null) parseAmountInput(outstanding) else 0L
                error = when {
                    existing == null && lender.isBlank() -> "Enter the lender's name."
                    out == null -> "Enter the amount left to pay."
                    rateBp == null || rateBp !in 0..5_000 -> "Enter the interest rate, like 8.5."
                    emiMinor == null -> "Enter the EMI."
                    emiDay == null || emiDay !in 1..31 -> "Enter the EMI date (1–31)."
                    payFrom.isEmpty() -> "Add a bank account first."
                    else -> null
                }
                if (error == null) {
                    val done: (Result<Unit>) -> Unit = { r -> r.onFailure { error = it.message ?: "Couldn't save" } }
                    if (existing == null) onAdd(kind, lender, out!!, rateBp!!, emiMinor!!, emiDay!!, payFrom, done)
                    else onUpdate(existing.copy(rateBp = rateBp!!, emiMinor = emiMinor!!, emiDay = emiDay!!, payFromAccountId = payFrom), done)
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

private fun loanVisual(kind: String): Visual = when (kind) {
    "HOME" -> Visual(Icons.Rounded.Home, FvColors.Purple)
    "CAR" -> Visual(Icons.Rounded.DirectionsCar, FvColors.Blue)
    "EDUCATION" -> Visual(Icons.Rounded.School, FvColors.Mint)
    "PERSONAL" -> Visual(Icons.Rounded.Person, FvColors.Amber)
    else -> Visual(Icons.Rounded.RequestQuote, FvColors.Coral)
}

private fun ordinal(day: Int): String = day.toString() + when {
    day in 11..13 -> "th"
    day % 10 == 1 -> "st"
    day % 10 == 2 -> "nd"
    day % 10 == 3 -> "rd"
    else -> "th"
}

/** Month of the last EMI, counting from the next one due. */
private fun endLabel(loan: LoanEntity, monthsLeft: Int): String {
    val now = today()
    val last = loan.lastPostedMonth?.let(kotlinx.datetime.YearMonth::parse) ?: kotlinx.datetime.YearMonth(now.year, now.month)
    val total = last.year * 12 + last.month.ordinal + monthsLeft
    return monthShort(total.mod(12) + 1) + " " + total.floorDiv(12)
}

private fun durationEarlier(months: Int): String {
    val years = months / 12
    val remainingMonths = months % 12
    return buildList {
        if (years > 0) add("$years year${if (years == 1) "" else "s"}")
        if (remainingMonths > 0) add("$remainingMonths month${if (remainingMonths == 1) "" else "s"}")
    }.joinToString(" ") + " earlier"
}

@Composable
private fun InfoRow(label: String, value: String, strong: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            value, style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun HintList(vararg lines: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { line ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.layout.Box(
                    Modifier.size(4.dp).background(FvColors.Mint, androidx.compose.foundation.shape.CircleShape)
                )
                Spacer(Modifier.width(8.dp))
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun AssetsLiabilitiesCard(balances: List<AccountBalance>, holdingsValueMinor: Long, epfMinor: Long) {
    val investedAtCost = balances.firstOrNull { it.accountId == com.finvault.app.data.repository.FinVaultRepository.INVESTMENTS }?.balanceMinor ?: 0L
    val investments = if (holdingsValueMinor > 0) holdingsValueMinor else investedAtCost
    val bankAndCash = balances
        .filter { it.accountType == "ASSET" && it.accountId != com.finvault.app.data.repository.FinVaultRepository.INVESTMENTS && it.isOwned }
        .sumOf { it.balanceMinor }
    val cardDues = balances.filter { it.accountType == "LIABILITY" && it.isOwned && !it.accountId.startsWith("loan_") }.sumOf { it.balanceMinor }
    val loans = balances.filter { it.accountId.startsWith("loan_") && it.balanceMinor > 0 }
    FvCard {
        Text("ASSETS & LIABILITIES", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        SheetTotal("Assets", bankAndCash + investments + epfMinor, FvColors.Mint)
        InfoRow("Bank & cash", money(bankAndCash))
        InfoRow(if (holdingsValueMinor > 0) "Investments" else "Invested (cost)", money(investments))
        if (epfMinor > 0) InfoRow("EPF", money(epfMinor))
        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
        SheetTotal("Liabilities", cardDues + loans.sumOf { it.balanceMinor }, FvColors.Amber)
        InfoRow("Card dues", money(cardDues))
        loans.forEach { InfoRow(it.name, money(it.balanceMinor)) }
    }
}

@Composable
private fun SheetTotal(label: String, minor: Long, color: Color) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = color, modifier = Modifier.weight(1f))
        Text(money(minor), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = color)
    }
}

@Composable
private fun EpfProjectionCard(account: EpfAccountEntity, now: LocalDate) {
    val projections = listOf(2035, 2040, 2050).mapNotNull { year ->
        EpfMath.valueAtYear(account, now, year)?.let { year to it.countedMinor }
    }
    if (projections.isEmpty()) return

    FvCard(
        modifier = Modifier.padding(top = 8.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.AutoMirrored.Rounded.TrendingUp,
                contentDescription = null,
                tint = FvColors.Mint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "ESTIMATED EPF VALUE AT YEAR END",
                style = EyebrowStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            projections.forEach { (year, amount) ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .background(
                            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(vertical = 8.dp, horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        "By $year",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(2.dp))
                    FitText(
                        text = money(((amount + 50) / 100) * 100),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = FvColors.Mint,
                        minSize = 10.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Based on monthly contributions & ${formatDecimal(account.rateBp / 100.0, 2, grouping = false)}% interest rate.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LoanEarlyPayoffCard(loan: LoanEntity, left: Long, months: Int) {
    val extraMinor = (loan.emiMinor / 10).coerceAtLeast(1)
    val extraMonths = LoanMath.monthsLeft(left, loan.rateBp, loan.emiMinor + extraMinor) ?: return
    if (extraMonths >= months) return
    val earlierText = durationEarlier(months - extraMonths)
    val endText = endLabel(loan, extraMonths)

    FvCard(
        modifier = Modifier.padding(top = 8.dp),
        containerColor = FvColors.Purple.copy(alpha = 0.12f)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = FvColors.Purple,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "CLOSE THIS LOAN EARLY",
                style = EyebrowStyle,
                color = FvColors.Purple
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Pay + ${money(extraMinor)}/mo (10% extra EMI) to finish by $endText",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "You close the loan $earlierText!",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = FvColors.Mint
        )
    }
}
