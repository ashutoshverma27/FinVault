package com.finvault.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.finvault.app.data.local.AccountBalance
import com.finvault.app.data.local.AccountHealth
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.sms.MerchantKey

/**
 * Credit cards: what is really due on each card and exactly which charges and
 * payments make up that number. Wrong ones can be excluded (remembered), and the
 * real due can be set from the bank app, after which only new spends are added.
 */
@Composable
fun CardsScreen(
    balances: List<AccountBalance>,
    health: Map<String, AccountHealth>,
    transactions: List<TransactionListItem>,
    contentPadding: PaddingValues,
    onSetChargeDue: (cardId: String, transactionId: String, due: Boolean, allFromMerchant: Boolean) -> Unit,
    onSetCardDue: (cardId: String, dueMinor: Long) -> Unit,
    onSetBillingDay: (cardId: String, day: Int?) -> Unit,
    onTransactionClick: (TransactionListItem) -> Unit,
    onAddCard: () -> Unit = {},
    onDeleteCard: ((AccountBalance) -> Unit)? = null
) {
    val cards = remember(balances) { visibleMoneyAccounts(balances).filter { it.accountType == "LIABILITY" } }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var settingDue by remember { mutableStateOf<AccountBalance?>(null) }
    var settingBillDay by remember { mutableStateOf<AccountBalance?>(null) }
    var excluding by remember { mutableStateOf<Pair<String, TransactionListItem>?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            FvCard {
                Row {
                    Column(Modifier.weight(1f)) {
                        Text("BILL DUE", style = EyebrowStyle, color = FvColors.Coral)
                        Spacer(Modifier.height(4.dp))
                        FitText(
                            money(cards.sumOf { health[it.accountId]?.billDueMinor ?: 0 }),
                            style = MaterialTheme.typography.headlineMedium.tabular(), fontWeight = FontWeight.SemiBold,
                            color = FvColors.Coral
                        )
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                        Text("SPENT AFTER BILL", style = EyebrowStyle, color = FvColors.Amber)
                        Spacer(Modifier.height(4.dp))
                        FitText(
                            money(cards.sumOf { health[it.accountId]?.unbilledMinor ?: 0 }),
                            style = MaterialTheme.typography.headlineMedium.tabular(), fontWeight = FontWeight.SemiBold,
                            color = FvColors.Amber
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                FvInsetDivider()
                Spacer(Modifier.height(10.dp))
                Text(
                    "Bill due: pay this now. Spent after bill: goes on your next bill. Tap a card for details.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item { SectionHeader("Your cards", trailing = "+ Add card", onTrailingClick = onAddCard) }

        if (cards.isEmpty()) {
            item {
                FvCard {
                    EmptyState(
                        visual = Visual(Icons.Rounded.CreditCard, FvColors.Blue),
                        title = "No credit cards yet",
                        body = "Add a card to track its bill, due date and spends after the bill."
                    )
                }
            }
        }

        items(cards, key = { it.accountId }) { card ->
            val h = health[card.accountId]
            val since = h?.newSinceMillis ?: 0L
            val charges = remember(transactions, card.accountId, since) {
                transactions.filter { it.fromAccountId == card.accountId && it.occurredAt > since && it.type != "ADJUSTMENT" }
                    .sortedByDescending { it.occurredAt }
            }
            val billCharges = remember(transactions, card.accountId, h?.billFromMillis, h?.billToMillis) {
                val from = h?.billFromMillis
                val to = h?.billToMillis
                if (from == null || to == null) emptyList()
                else transactions.filter { it.fromAccountId == card.accountId && it.occurredAt > from && it.occurredAt <= to && it.type != "ADJUSTMENT" }
                    .sortedByDescending { it.occurredAt }
            }
            val payments = remember(transactions, h) {
                transactions.filter { it.id in (h?.countedPaymentIds ?: emptySet()) }.sortedByDescending { it.occurredAt }
            }
            val open = expanded == card.accountId

            FvCard(
                modifier = Modifier.animateContentSize(),
                onClick = { expanded = if (open) null else card.accountId }
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(accountVisual(card.accountId))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(card.name.replace(" Card ••", " ••"), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            billLine(h),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        val statusColor = when (h?.billStatus) {
                            "PAID" -> FvColors.Income
                            "OVERDUE" -> MaterialTheme.colorScheme.error
                            "UNPAID" -> FvColors.Amber
                            else -> FvColors.Slate
                        }
                        Pill(text = statusLabel(h), color = statusColor)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            money(h?.billDueMinor ?: 0),
                            style = MaterialTheme.typography.titleMedium.tabular(), fontWeight = FontWeight.SemiBold,
                            color = if ((h?.billDueMinor ?: 0) > 0) FvColors.Coral else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1, softWrap = false
                        )
                        h?.minDueRemainingMinor?.takeIf { it > 0 && it < h.billDueMinor }?.let {
                            Text("Min ${money(it)}", style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                        }
                    }
                }
                h?.creditLimitMinor?.takeIf { it > 0L }?.let { limit ->
                    val used = (limit - (h.availableLimitMinor ?: (limit - h.billDueMinor - h.unbilledMinor))).coerceAtLeast(0L)
                    val util = (used.toFloat() / limit).coerceIn(0f, 1f)
                    Spacer(Modifier.height(10.dp))
                    ProgressTrack(
                        fraction = util,
                        color = if (util > 0.7f) FvColors.Coral else if (util > 0.35f) FvColors.Amber else FvColors.Blue,
                        height = 5.dp,
                        modifier = Modifier.padding(start = 52.dp)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${money(used)} used of ${money(limit)}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 52.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    androidx.compose.ui.text.buildAnnotatedString {
                        withStyle(androidx.compose.ui.text.SpanStyle(color = FvColors.Amber, fontWeight = FontWeight.SemiBold)) {
                            append(money(h?.unbilledMinor ?: card.balanceMinor))
                        }
                        append(" spent after bill")
                        append(
                            h?.nextBillMillis?.let { " · next bill ${shortDate(it)}" }
                                ?: h?.newSinceMillis?.takeIf { it > 0 }?.let { " since ${shortDate(it).let { d -> if (d == "Today" || d == "Yesterday") d.lowercase() else d }}" } ?: ""
                        )
                    },
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 52.dp)
                )

                if (open) {
                    Spacer(Modifier.height(14.dp))
                    FvInsetDivider()
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { settingDue = card }, modifier = Modifier.weight(1f)) {
                            Text("Set actual due", maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(onClick = { settingBillDay = card }, modifier = Modifier.weight(1f)) {
                            Text(h?.billingDay?.let { "Bill day: ${ordinal(it)}" } ?: "Set bill day", maxLines = 1, softWrap = false)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Tap “Set actual due” to enter the amount shown in your card app.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (billCharges.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        SectionHeader("On this bill", trailing = billCharges.size.toString())
                        billCharges.forEachIndexed { i, t ->
                            if (i > 0) FvInsetDivider()
                            val counted = t.id !in (h?.excludedIds ?: emptySet())
                            DueRow(
                                item = t,
                                counted = counted,
                                onToggle = {
                                    if (counted) excluding = card.accountId to t
                                    else onSetChargeDue(card.accountId, t.id, true, false)
                                },
                                onOpen = { onTransactionClick(t) }
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    SectionHeader("Spent after bill", trailing = charges.size.toString())
                    if (charges.isEmpty()) {
                        Text("No new spends.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    charges.forEachIndexed { i, t ->
                        if (i > 0) FvInsetDivider()
                        val counted = t.id !in (h?.excludedIds ?: emptySet())
                        DueRow(
                            item = t,
                            counted = counted,
                            onToggle = {
                                if (counted) excluding = card.accountId to t
                                else onSetChargeDue(card.accountId, t.id, true, false)
                            },
                            onOpen = { onTransactionClick(t) }
                        )
                    }

                    if (payments.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        SectionHeader("Payments counted", trailing = payments.size.toString())
                        payments.forEachIndexed { i, t ->
                            if (i > 0) FvInsetDivider()
                            Row(
                                Modifier.fillMaxWidth().clickable { onTransactionClick(t) }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(t.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(shortDate(t.occurredAt), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("−${money(t.amountMinor)}", style = MaterialTheme.typography.bodyMedium.tabular(), color = FvColors.Income)
                            }
                        }
                    }

                    if (onDeleteCard != null) {
                        Spacer(Modifier.height(12.dp))
                        FvInsetDivider()
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            onClick = { onDeleteCard(card) },
                            contentPadding = PaddingValues(horizontal = 4.dp)
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Delete card", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    excluding?.let { (cardId, t) ->
        val merchant = remember(t.title) { MerchantKey.fromTitle(t.title) }
        AlertDialog(
            onDismissRequest = { excluding = null },
            title = { Text("Don't count “${t.title}”?") },
            text = {
                Text(
                    "It stays in your transactions but won't count in this card's due. Use this for EMIs or spends already paid.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { onSetChargeDue(cardId, t.id, false, false); excluding = null }) { Text("Just this one") }
                    if (merchant != null) {
                        TextButton(onClick = { onSetChargeDue(cardId, t.id, false, true); excluding = null }) {
                            Text("Always for ${t.title.take(24)}")
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { excluding = null }) { Text("Cancel") } }
        )
    }

    settingDue?.let { card ->
        var text by remember(card.accountId) {
            mutableStateOf(health[card.accountId]?.dueNowMinor?.takeIf { it > 0 }?.let(::amountForInput).orEmpty())
        }
        var error by remember(card.accountId) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { settingDue = null },
            title = { Text("Actual due on ${card.name}") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it; error = null }, singleLine = true,
                    label = { Text("Outstanding (₹)") },
                    supportingText = { Text(error ?: "Enter 0 if fully paid.") },
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = text.trim()
                    val minor = if (trimmed.isNotEmpty() && trimmed.replace(",", "").toDoubleOrNull() == 0.0) 0L else parseAmountInput(trimmed)
                    if (minor == null) error = "Enter the amount you owe, or 0 if it's paid."
                    else {
                        onSetCardDue(card.accountId, minor)
                        settingDue = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { settingDue = null }) { Text("Cancel") } }
        )
    }

    settingBillDay?.let { card ->
        var text by remember(card.accountId) { mutableStateOf(health[card.accountId]?.billingDay?.toString().orEmpty()) }
        AlertDialog(
            onDismissRequest = { settingBillDay = null },
            title = { Text("Billing date for ${card.name}") },
            text = {
                Column {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it.filter(Char::isDigit).take(2) }, singleLine = true,
                        label = { Text("Day of month (1–31)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Text(
                        "The day of the month your card statement is generated.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val day = text.toIntOrNull()
                    if (day != null && day in 1..31) {
                        onSetBillingDay(card.accountId, day)
                        settingBillDay = null
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = {
                    if (health[card.accountId]?.billingDay != null) onSetBillingDay(card.accountId, null)
                    settingBillDay = null
                }) { Text(if (health[card.accountId]?.billingDay != null) "Clear" else "Cancel") }
            }
        )
    }
}

/** "Bill ₹12,000 of 15 Nov · due 5 Dec · SMS+Email". */
@Composable
@androidx.compose.runtime.ReadOnlyComposable
private fun billLine(h: AccountHealth?): String {
    val st = h?.statement ?: return "No bill added yet"
    val label = when (st.source) {
        "Manual" -> "Set by you ${money(st.totalDueMinor)}"
        "Estimated" -> "Est. bill ${money(st.totalDueMinor)}"
        else -> "Bill ${money(st.totalDueMinor)}"
    }
    val billDate = h.billToMillis?.let { " of ${shortDate(it)}" } ?: ""
    val due = h.dueDateMillis?.let { " · due ${shortDate(it)}" } ?: ""
    val source = st.source.takeUnless { it == "Manual" || it == "Estimated" }?.let { " · $it" } ?: ""
    return label + billDate + due + source
}

private fun statusLabel(h: AccountHealth?): String {
    val due = h?.dueDateMillis
    return when (h?.billStatus) {
        "PAID" -> "Paid"
        "OVERDUE" -> "Overdue"
        "MIN_PAID" -> "Min paid"
        "UNPAID" -> due?.let {
            val days = ((it - com.finvault.app.platform.nowMillis()) / (24L * 60 * 60 * 1000)).toInt()
            if (days <= 0) "Due today" else "Due in $days d"
        } ?: "Bill due"
        else -> "Bill due"
    }
}

private fun ordinal(day: Int): String =
    day.toString() + if (day in 11..13) "th" else when (day % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }

@Composable
private fun DueRow(item: TransactionListItem, counted: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
            Icon(
                if (counted) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = if (counted) "Counted in due" else "Excluded from due",
                tint = if (counted) FvColors.Mint else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (counted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                shortDate(item.occurredAt) + if (counted) "" else " · not counted",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            money(item.amountMinor),
            style = MaterialTheme.typography.bodyMedium.tabular(),
            fontWeight = FontWeight.SemiBold,
            color = if (counted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
