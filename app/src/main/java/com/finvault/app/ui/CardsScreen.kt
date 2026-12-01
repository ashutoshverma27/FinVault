package com.finvault.app.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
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
    onTransactionClick: (TransactionListItem) -> Unit
) {
    val cards = remember(balances) { visibleMoneyAccounts(balances).filter { it.accountType == "LIABILITY" } }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var settingDue by remember { mutableStateOf<AccountBalance?>(null) }
    var settingBillDay by remember { mutableStateOf<AccountBalance?>(null) }
    var excluding by remember { mutableStateOf<Pair<String, TransactionListItem>?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            FvCard {
                Row {
                    Column(Modifier.weight(1f)) {
                        Text("BILL DUE", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            money(cards.sumOf { health[it.accountId]?.billDueMinor ?: 0 }),
                            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold
                        )
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                        Text("SPENT AFTER BILL", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            money(cards.sumOf { health[it.accountId]?.unbilledMinor ?: 0 }),
                            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Text(
                    "Bill due: unpaid part of the latest bill. Spent after bill: goes on the next bill. " +
                            "Tap a card to see and fix what's counted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (cards.isEmpty()) {
            item {
                FvCard {
                    EmptyState(
                        visual = Visual(Icons.Rounded.CreditCard, FvColors.Blue),
                        title = "No credit cards yet",
                        body = "Cards appear here once a card alert arrives by SMS or email."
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
            val payments = remember(transactions, h) {
                transactions.filter { it.id in (h?.countedPaymentIds ?: emptySet()) }.sortedByDescending { it.occurredAt }
            }
            val open = expanded == card.accountId

            FvCard(onClick = { expanded = if (open) null else card.accountId }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(accountVisual(card.accountId))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(card.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            h?.statement?.let { st ->
                                val left = (st.totalDueMinor - h.paidSinceStatementMinor).coerceAtLeast(0)
                                (when (st.source) {
                                    "Manual" -> "Set by you ${money(st.totalDueMinor)}"
                                    "Estimated" -> "Est. bill ${money(st.totalDueMinor)}"
                                    else -> "Bill ${money(st.totalDueMinor)}"
                                }) + (h.billingDay?.let { " · bills on ${ordinal(it)}" } ?: "") +
                                        (if (left == 0L) " · paid" else st.dueDateMillis?.let { " · due ${shortDate(it)}" } ?: "")
                            } ?: "No bill seen yet",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Bill due", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            money(h?.billDueMinor ?: 0),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "${money(h?.unbilledMinor ?: card.balanceMinor)} after bill" +
                                    (h?.newSinceMillis?.takeIf { it > 0 }?.let { " (since ${shortDate(it)})" } ?: ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (open) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { settingDue = card }) { Text("Set actual due") }
                        FilledTonalButton(onClick = { settingBillDay = card }) {
                            Text(h?.billingDay?.let { "Billing date: ${ordinal(it)}" } ?: "Set billing date")
                        }
                    }
                    Text(
                        "Enter the outstanding shown in your bank / card app. Only spends after that are added.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(Modifier.height(12.dp))
                    SectionHeader("Spent after bill", trailing = charges.size.toString())
                    if (charges.isEmpty()) {
                        Text("No new spends.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    charges.forEach { t ->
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
                        Spacer(Modifier.height(8.dp))
                        SectionHeader("Payments counted", trailing = payments.size.toString())
                        payments.forEach { t ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onTransactionClick(t) }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(t.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(shortDate(t.occurredAt), style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("−${money(t.amountMinor)}", style = MaterialTheme.typography.bodyMedium, color = FvColors.Income)
                            }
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
                    "It stays in your transactions; it just won't be added to this card's due " +
                            "(e.g. already paid, EMI, or not a card spend). To fix the category or delete it, tap the row instead.",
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
        var text by remember(card.accountId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { settingDue = null },
            title = { Text("Actual due on ${card.name}") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    label = { Text("Outstanding (₹)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val minor = parseAmountInput(text)
                    if (minor != null && minor >= 0) {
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
                        "Spends up to this date go into the bill; spends after it count as new (next bill).",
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

private fun ordinal(day: Int): String =
    day.toString() + if (day in 11..13) "th" else when (day % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }

@Composable
private fun DueRow(item: TransactionListItem, counted: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = counted, onCheckedChange = { onToggle() })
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
            Text(
                money(item.amountMinor),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (counted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
