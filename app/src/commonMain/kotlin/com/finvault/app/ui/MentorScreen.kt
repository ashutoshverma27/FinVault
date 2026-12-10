package com.finvault.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.finvault.app.data.local.GoalEntity
import com.finvault.app.data.local.IntelligenceSettingsEntity
import com.finvault.app.intelligence.DriftInsight
import com.finvault.app.intelligence.FirePlan
import com.finvault.app.intelligence.GoalKind
import com.finvault.app.intelligence.GoalProgress
import com.finvault.app.intelligence.GoalStatus
import com.finvault.app.intelligence.IntelligenceReport
import com.finvault.app.intelligence.MentorInsightEngine
import com.finvault.app.intelligence.Verdict
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.shortLabel
import com.finvault.app.platform.toLocalDate

private const val MONTH_MS = 2_629_800_000L

private fun yearsText(y: Double?): String = when {
    y == null -> "60+ years"
    y < 0.1 -> "now"
    else -> {
        val tenths = kotlin.math.round(y * 10).toLong()
        "${tenths / 10}.${tenths % 10} yrs"
    }
}

@Composable
fun MentorScreen(
    report: IntelligenceReport?,
    settings: IntelligenceSettingsEntity,
    contentPadding: PaddingValues,
    onConfirm: (key: String, label: String?) -> Unit,
    onDismiss: (key: String) -> Unit,
    onSaveGoal: (GoalEntity) -> Unit,
    onDeleteGoal: (String) -> Unit,
    newGoalId: () -> String,
    onSaveSettings: (IntelligenceSettingsEntity) -> Unit
) {
    var editingGoal by remember { mutableStateOf<GoalEntity?>(null) }
    var showSettings by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (report == null) {
            item { Text("Reading your history…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@LazyColumn
        }

        item { AskCard(report) }

        item {
            FvCard {
                Text(MentorInsightEngine.overview(report), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${report.monthsOfHistory} ${if (report.monthsOfHistory == 1) "month" else "months"} of history",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item { SectionHeader("Habit changes") }
        if (report.insights.isEmpty()) {
            item {
                Text(
                    "No habit changes found. One-off purchases are never flagged.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(report.insights, key = { it.key }) { insight ->
            InsightCard(insight, report, onConfirm, onDismiss)
        }

        if (report.forecast.ready) {
            item { SectionHeader("Forecast") }
            item { ForecastCard(report) }
        }

        item { SectionHeader("Goals", trailing = "Add") { editingGoal = newGoal(newGoalId()) } }
        if (report.goals.isEmpty()) {
            item {
                Text(
                    "Add a goal, such as a home or an emergency fund.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(report.goals, key = { it.id }) { g ->
            GoalCard(g, report.avgMonthlySurplusMinor) {
                editingGoal = GoalEntity(g.id, g.name, g.kind, g.targetMinor, g.targetDateMillis, g.savedMinor, g.monthlyContributionMinor)
            }
        }

        item { SectionHeader("Financial independence", trailing = "Settings") { showSettings = true } }
        item {
            if (report.fire.ready) FireCard(report.fire, report.projectedInvestable.firstOrNull { it.years == 10 }?.nominalMinor)
            else Text(report.fire.notReadyReason.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        item {
            Text(
                "Illustrations from your data, not advice.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    editingGoal?.let { goal ->
        GoalDialog(
            goal = goal,
            isNew = report?.goals?.none { it.id == goal.id } != false,
            onSave = { onSaveGoal(it); editingGoal = null },
            onDelete = { onDeleteGoal(goal.id); editingGoal = null },
            onClose = { editingGoal = null }
        )
    }
    if (showSettings) {
        SettingsDialog(settings, { onSaveSettings(it); showSettings = false }, { showSettings = false })
    }
}

private fun newGoal(id: String) = GoalEntity(id, "", GoalKind.GENERAL.name, 0, null, 0, 0)

@Composable
private fun verdictColor(v: Verdict): Color = when (v) {
    Verdict.AFFORDABLE -> MaterialTheme.colorScheme.primary
    Verdict.NOTED -> MaterialTheme.colorScheme.secondary
    Verdict.WORTH_A_LOOK -> MaterialTheme.colorScheme.tertiary
    Verdict.CONCERNING -> MaterialTheme.colorScheme.error
}

@Composable
private fun InsightCard(
    insight: DriftInsight,
    report: IntelligenceReport,
    onConfirm: (String, String?) -> Unit,
    onDismiss: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    val msg = remember(insight, report.fire) { MentorInsightEngine.message(insight, report.fire, report.assumptions) }

    FvCard(onClick = { expanded = !expanded }) {
        Pill(insight.verdict.label, verdictColor(insight.verdict))
        Spacer(Modifier.height(8.dp))
        Text("+${money(insight.incrementalMonthlyMinor)} / month", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(2.dp))
        Text(msg.headline, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (expanded) {
            Spacer(Modifier.height(12.dp))
            MessagePart("What changed", listOf(msg.observed, msg.versusBefore).filter { it.isNotBlank() }.joinToString(" "))
            MessagePart("Why it matters", msg.whyItMatters)
            MessagePart("Long term", msg.longTerm)
            Text("Options", style = MaterialTheme.typography.labelLarge)
            msg.choices.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp)) }
            Spacer(Modifier.height(10.dp))
            Text("Recent payments", style = MaterialTheme.typography.labelLarge)
            insight.evidence.forEach {
                Text(
                    "${it.occurredAt.toLocalDate().shortLabel()}  ${it.title}  ${money(it.amountMinor)}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(msg.uncertain, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { onDismiss(insight.key) }) { Text("Worth it") }
                OutlinedButton(onClick = { naming = true }) { Text(if (insight.confirmed) "Rename" else "Name it") }
            }
        }
    }
    if (naming) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("What is this?") },
            text = {
                OutlinedTextField(text, { text = it }, label = { Text("e.g. Office commute") }, singleLine = true)
            },
            confirmButton = { TextButton(onClick = { onConfirm(insight.key, text.trim().ifBlank { null }); naming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun MessagePart(title: String, body: String) {
    if (body.isBlank()) return
    Text(title, style = MaterialTheme.typography.labelLarge)
    Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
}

@Composable
private fun ForecastCard(report: IntelligenceReport) {
    val f = report.forecast
    FvCard {
        if (!f.ready) {
            Text("Needs 3 months of spending (have ${f.monthsOfHistory}).", style = MaterialTheme.typography.bodyMedium)
            return@FvCard
        }
        Text("Expected spend", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(money(f.expectedMinor), style = MaterialTheme.typography.headlineSmall)
        Text(
            "Range ${money(f.lowMinor, compact = true)}–${money(f.highMinor, compact = true)}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        Text("Spent so far ${money(f.spentSoFarMinor)}", style = MaterialTheme.typography.bodyMedium)
        f.projectedMonthEndLiquidMinor?.let {
            Text("Cash at month end ${money(it)}", style = MaterialTheme.typography.bodyMedium)
        }
        if (report.forecastChecks.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            report.forecastChecks.forEach {
                val err = kotlin.math.round(it.errorPct).toInt()
                Text(
                    "Past forecast ${money(it.predictedMinor, compact = true)} vs actual ${money(it.actualMinor, compact = true)} (${if (err >= 0) "+" else ""}$err%)",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun GoalCard(g: GoalProgress, avgSurplusMinor: Long, onClick: () -> Unit) {
    val color = when (g.status) {
        GoalStatus.DONE, GoalStatus.ON_TRACK -> MaterialTheme.colorScheme.primary
        GoalStatus.CLOSE -> MaterialTheme.colorScheme.tertiary
        GoalStatus.BEHIND -> MaterialTheme.colorScheme.error
        GoalStatus.NO_DATE -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    FvCard(onClick = onClick) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(g.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
            Pill(g.status.label, color)
        }
        Spacer(Modifier.height(8.dp))
        ProgressTrack((g.savedMinor.toDouble() / g.targetMinor.coerceAtLeast(1)).toFloat(), color)
        Spacer(Modifier.height(6.dp))
        Text("${money(g.savedMinor, true)} of ${money(g.targetMinor, true)}", style = MaterialTheme.typography.bodyMedium)
        g.requiredMonthlyMinor?.let { req ->
            Text(
                "Needs ${money(req)}/month · you set aside ${money(g.monthlyContributionMinor)} · you save ~${money(avgSurplusMinor.coerceAtLeast(0))}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun FireCard(plan: FirePlan, tenYearMinor: Long?) {
    var details by remember { mutableStateOf(false) }
    FvCard(onClick = { details = !details }) {
        if (!plan.ready) {
            Text(plan.notReadyReason.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            return@FvCard
        }
        Text("Target", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(money(plan.fireNumberMinor), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        ProgressTrack(plan.progress.toFloat(), MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(6.dp))
        Text("${money(plan.investableMinor, true)} invested (${(plan.progress * 100).toInt()}%)", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        Text(
            "${yearsText(plan.yearsToFire)} at ${money(plan.monthlyInvestMinor)}/month",
            style = MaterialTheme.typography.titleSmall
        )
        if (plan.monthlyInvestIsAuto) {
            FireNote("From your recent surplus")
        }
        if (details) {
            Spacer(Modifier.height(8.dp))
            FireNote("Best/worst: ${yearsText(plan.yearsOptimistic)} – ${yearsText(plan.yearsPessimistic)}")
            plan.probabilityWithinHorizon?.let { FireNote("${(it * 100).toInt()}% chance within ${plan.horizonYears} years") }
            tenYearMinor?.let { FireNote("About ${money(it, true)} invested in 10 years (before inflation)") }
            FireNote("Target = yearly spending ${money(plan.annualExpenseMinor, true)} ÷ ${plan.assumptions.withdrawalRatePct}%, in today's money")
        } else {
            FireNote("Tap for details")
        }
    }
}

@Composable
private fun FireNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

private fun rupeesToMinor(text: String): Long = ((text.replace(",", "").toDoubleOrNull() ?: 0.0) * 100).toLong()
private fun minorToText(minor: Long): String = if (minor == 0L) "" else (minor / 100).toString()

@Composable
private fun GoalDialog(goal: GoalEntity, isNew: Boolean, onSave: (GoalEntity) -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    var name by remember { mutableStateOf(goal.name) }
    var kind by remember { mutableStateOf(goal.kind) }
    var target by remember { mutableStateOf(minorToText(goal.targetMinor)) }
    var saved by remember { mutableStateOf(minorToText(goal.savedMinor)) }
    var monthly by remember { mutableStateOf(minorToText(goal.monthlyContributionMinor)) }
    var months by remember {
        mutableStateOf(goal.targetDateMillis?.let { ((it - nowMillis()) / MONTH_MS).coerceAtLeast(0).toString() } ?: "")
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (isNew) "New goal" else "Edit goal") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(GoalKind.HOME, GoalKind.VEHICLE, GoalKind.EMERGENCY, GoalKind.EDUCATION, GoalKind.DEBT).forEach { k ->
                        androidx.compose.material3.FilterChip(
                            selected = kind == k.name,
                            onClick = { kind = k.name; if (name.isBlank()) name = k.label },
                            label = { Text(k.label, maxLines = 1, softWrap = false) }
                        )
                    }
                }
                OutlinedTextField(target, { target = it }, label = { Text("Target ₹") }, singleLine = true)
                OutlinedTextField(saved, { saved = it }, label = { Text("Saved ₹") }, singleLine = true)
                OutlinedTextField(monthly, { monthly = it }, label = { Text("Monthly ₹") }, singleLine = true)
                OutlinedTextField(months, { months = it }, label = { Text("Months to go (optional)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && rupeesToMinor(target) > 0,
                onClick = {
                    onSave(
                        goal.copy(
                            name = name.trim(), kind = kind,
                            targetMinor = rupeesToMinor(target), savedMinor = rupeesToMinor(saved),
                            monthlyContributionMinor = rupeesToMinor(monthly),
                            targetDateMillis = months.toIntOrNull()?.takeIf { it > 0 }?.let { nowMillis() + it * MONTH_MS }
                        )
                    )
                }
            ) { Text("Save") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!isNew) TextButton(onClick = onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onClose) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun SettingsDialog(s: IntelligenceSettingsEntity, onSave: (IntelligenceSettingsEntity) -> Unit, onClose: () -> Unit) {
    var ret by remember { mutableStateOf((s.expectedReturnBp / 100.0).toString()) }
    var inflation by remember { mutableStateOf((s.inflationBp / 100.0).toString()) }
    var wr by remember { mutableStateOf((s.withdrawalRateBp / 100.0).toString()) }
    var expense by remember { mutableStateOf(minorToText(s.monthlyExpenseOverrideMinor)) }
    var invest by remember { mutableStateOf(minorToText(s.monthlyInvestMinor)) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Assumptions") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(ret, { ret = it }, label = { Text("Return %") }, singleLine = true)
                OutlinedTextField(inflation, { inflation = it }, label = { Text("Inflation %") }, singleLine = true)
                OutlinedTextField(wr, { wr = it }, label = { Text("Withdrawal %") }, singleLine = true)
                OutlinedTextField(expense, { expense = it }, label = { Text("Monthly spend ₹ (blank = auto)") }, singleLine = true)
                OutlinedTextField(invest, { invest = it }, label = { Text("Monthly invest ₹ (blank = auto)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    s.copy(
                        expectedReturnBp = ((ret.toDoubleOrNull() ?: 11.0) * 100).toInt(),
                        inflationBp = ((inflation.toDoubleOrNull() ?: 6.0) * 100).toInt(),
                        withdrawalRateBp = (((wr.toDoubleOrNull() ?: 4.0).coerceAtLeast(0.5)) * 100).toInt(),
                        monthlyExpenseOverrideMinor = rupeesToMinor(expense),
                        monthlyInvestMinor = rupeesToMinor(invest)
                    )
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } }
    )
}


@Composable
private fun AskCard(report: IntelligenceReport) {
    var text by remember { mutableStateOf("") }
    var override by remember { mutableStateOf<Boolean?>(null) }
    var result by remember { mutableStateOf<com.finvault.app.intelligence.AffordResult?>(null) }
    var asked by remember { mutableStateOf<com.finvault.app.intelligence.PurchaseQuestion?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(false) }
    val parsed = remember(text) { com.finvault.app.intelligence.AffordabilityEngine.parse(text) }
    val single = parsed != null && (parsed.upfrontMinor > 0) != (parsed.monthlyMinor > 0)
    val isMonthly = override ?: ((parsed?.monthlyMinor ?: 0L) > 0)

    fun check() {
        val q = parsed
        if (q == null) {
            error = "No amount found. Try 20k or 20,000."
            result = null
        } else {
            val question = if (single) fixSingle(q, isMonthly) else q
            asked = question
            more = false
            result = com.finvault.app.intelligence.AffordabilityEngine.assess(question, report)
        }
    }

    FvCard {
        Text("Can I afford it?", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it; error = null; override = null },
            placeholder = { Text("20k phone, or 2L down + 10k EMI", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            singleLine = true,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { check() }),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        androidx.compose.material3.Button(onClick = { check() }, modifier = Modifier.fillMaxWidth()) { Text("Check") }
        if (parsed != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                (if (single) fixSingle(parsed, isMonthly) else parsed).summary(),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (single) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.FilterChip(selected = !isMonthly, onClick = { override = false }, label = { Text("One-time") })
                androidx.compose.material3.FilterChip(selected = isMonthly, onClick = { override = true }, label = { Text("Monthly") })
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }

        result?.let { r ->
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))
            val color = when (r.verdict) {
                com.finvault.app.intelligence.AffordVerdict.COMFORTABLE -> MaterialTheme.colorScheme.primary
                com.finvault.app.intelligence.AffordVerdict.MANAGEABLE -> MaterialTheme.colorScheme.secondary
                com.finvault.app.intelligence.AffordVerdict.STRETCH -> MaterialTheme.colorScheme.tertiary
                com.finvault.app.intelligence.AffordVerdict.NOT_NOW -> MaterialTheme.colorScheme.error
                com.finvault.app.intelligence.AffordVerdict.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Pill(r.verdict.label, color)
            Spacer(Modifier.height(8.dp))
            Text(r.headline, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            val shown = if (more) r.points else r.points.take(3)
            shown.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 4.dp)) }
            if (more && r.options.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("Options", style = MaterialTheme.typography.labelLarge)
                r.options.forEach {
                    Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (r.points.size > 3 || r.options.isNotEmpty()) {
                TextButton(onClick = { more = !more }) { Text(if (more) "Less" else "More") }
            }
        }
    }
}

private fun fixSingle(q: com.finvault.app.intelligence.PurchaseQuestion, monthly: Boolean): com.finvault.app.intelligence.PurchaseQuestion {
    val amount = maxOf(q.upfrontMinor, q.monthlyMinor)
    return if (monthly) q.copy(upfrontMinor = 0, monthlyMinor = amount) else q.copy(upfrontMinor = amount, monthlyMinor = 0)
}
