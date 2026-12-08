package com.finvault.app.ui

import com.finvault.app.data.repository.FinVaultRepository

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
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AccountBalance as BankIcon
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MarkEmailUnread
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.finvault.app.data.local.AccountBalance
import com.finvault.app.data.local.MonthlySummary
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.platform.toLocalDateTime

@Composable
fun HomeScreen(
    balances: List<AccountBalance>,
    recent: List<TransactionListItem>,
    monthSummary: MonthlySummary,
    pendingSmsCount: Int,
    contentPadding: PaddingValues,
    onAddTransaction: () -> Unit,
    onOpenInsights: () -> Unit,
    onOpenActivity: () -> Unit,
    onOpenSms: () -> Unit,
    onAddAccount: () -> Unit = {},
    onTransactionClick: (TransactionListItem) -> Unit,
    onAccountClick: (AccountBalance) -> Unit,
    /** Market value of CAS holdings (MF + stocks); 0 if none imported. */
    holdingsValueMinor: Long = 0L,
    /** Answer for a possible account: true = mine, false = not mine. */
    onAccountMine: (accountId: String, mine: Boolean) -> Unit = { _, _ -> },
    /** Card dues, the same figures the Cards tab shows. */
    health: Map<String, com.finvault.app.data.local.AccountHealth> = emptyMap(),
    /** Category breakdown for the current month. */
    categories: List<com.finvault.app.data.local.MonthlyCategoryTotal> = emptyList(),
    /** EPF counted in net worth (employee + employer + estimated interest; pension excluded). */
    epfValueMinor: Long = 0L,
    /** One-time card (local backup restore / setup), shown under the greeting. */
    topCard: (@Composable () -> Unit)? = null
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 2.dp,
            bottom = contentPadding.calculateBottomPadding() + 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Greeting() }
        if (topCard != null) item { topCard() }
        item { NetWorthCard(balances, holdingsValueMinor, epfValueMinor) }

        if (pendingSmsCount > 0) {
            item { SmsReviewBanner(pendingSmsCount, onOpenSms) }
        }

        item { ThisMonthCard(monthSummary, categories, onOpenInsights) }

        item {
            SectionHeader(
                "Accounts",
                trailing = "+ Add",
                onTrailingClick = onAddAccount
            )
        }
        item { AccountsRow(balances, health, onAccountClick, onAddAccount) }

        val possible = possibleAccounts(balances)
        if (possible.isNotEmpty()) {
            item { PossibleAccountsCard(possible, onAccountMine) }
        }

        item {
            SectionHeader(
                "Recent activity",
                trailing = if (recent.isNotEmpty()) "See all" else null,
                onTrailingClick = onOpenActivity
            )
        }

        if (recent.isEmpty()) {
            item {
                FvCard {
                    EmptyState(
                        visual = Visual(Icons.Rounded.Lock, FvColors.Mint),
                        title = "Your ledger starts here",
                        body = if (com.finvault.app.Features.AUTO_IMPORT) "Add an expense, income or transfer — or let FinVault find transactions in your bank SMS. Everything stays on this device."
                        else "Add your bank accounts and cards, then record expenses, income and transfers. Everything stays on this device.",
                        action = {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FilledTonalButton(onClick = onAddTransaction) {
                                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add")
                                }
                                if (com.finvault.app.Features.AUTO_IMPORT) FilledTonalButton(onClick = onOpenSms) {
                                    Icon(Icons.Rounded.Sms, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Import SMS")
                                } else FilledTonalButton(onClick = onAddAccount) {
                                    Icon(Icons.Rounded.BankIcon, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add account")
                                }
                            }
                        }
                    )
                }
            }
        } else {
            item {
                val items = recent.take(6)
                FvCard(contentPadding = 6.dp) {
                    items.forEachIndexed { index, item ->
                        if (index > 0) FvInsetDivider(Modifier.padding(horizontal = 8.dp))
                        TransactionRow(item, onClick = { onTransactionClick(item) })
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "Stored only on this device · No cloud account",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun Greeting() {
    val hour = com.finvault.app.platform.nowMillis().toLocalDateTime().hour
    val greeting = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }
    Text(
        greeting,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
private fun NetWorthCard(balances: List<AccountBalance>, holdingsValueMinor: Long, epfMinor: Long) {
    // SIPs / broker payments are posted to the ledger's Investments account at cost.
    // Once a CAS is imported, its market value replaces that cost so investments aren't counted twice.
    val investedAtCost = balances.firstOrNull { it.accountId == FinVaultRepository.INVESTMENTS }?.balanceMinor ?: 0L
    val investments = if (holdingsValueMinor > 0) holdingsValueMinor else investedAtCost
    val bankAndCash = balances
        .filter { it.accountType == "ASSET" && it.accountId != FinVaultRepository.INVESTMENTS && it.isOwned }
        .sumOf { it.balanceMinor }
    val assets = bankAndCash + investments
    val cardDues = balances.filter { it.accountType == "LIABILITY" && it.isOwned && !it.accountId.startsWith("loan_") }.sumOf { it.balanceMinor }
    val netWorth = assets + epfMinor - cardDues
    val needsBalances = balances.any {
        (it.accountType == "ASSET" && it.balanceMinor < 0) || (it.accountType == "LIABILITY" && it.balanceMinor < 0)
    }
    val barParts = listOf(
        bankAndCash.coerceAtLeast(0L) to FvColors.Blue,
        investments.coerceAtLeast(0L) to FvColors.Purple,
        epfMinor.coerceAtLeast(0L) to FvColors.Mint,
        cardDues.coerceAtLeast(0L) to FvColors.Coral
    ).filter { it.first > 0L }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(FvRadius.Hero),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, FvColors.Mint.copy(alpha = 0.22f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.radialGradient(
                        colors = listOf(FvColors.Mint.copy(alpha = 0.14f), Color.Transparent),
                        center = Offset(80f, 60f),
                        radius = 700f
                    )
                )
                .padding(20.dp)
        ) {
            Column {
                Text("NET WORTH", style = EyebrowStyle, color = FvColors.Mint)
                Spacer(Modifier.height(6.dp))
                FitText(
                    money(netWorth),
                    style = MaterialTheme.typography.displaySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (barParts.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    val barTotal = barParts.sumOf { it.first }.toFloat().coerceAtLeast(1f)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        barParts.forEach { (amount, color) ->
                            Box(
                                Modifier
                                    .weight((amount / barTotal).coerceAtLeast(0.03f))
                                    .fillMaxHeight()
                                    .background(color)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                NetWorthLine("Bank & cash", money(bankAndCash), FvColors.Blue)
                NetWorthLine(if (holdingsValueMinor > 0) "Investments" else "Invested (cost)", money(investments), FvColors.Purple)
                if (epfMinor > 0) NetWorthLine("EPF", money(epfMinor), FvColors.Mint)
                NetWorthLine("Card dues", money(cardDues), FvColors.Coral)
                if (needsBalances) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        (if (com.finvault.app.Features.AUTO_IMPORT) "Balances start at ₹0, so SMS history alone can't know what's in your accounts. " else "Balances start at ₹0. ") +
                                "Tap an account below to enter its current balance.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FvColors.Amber
                    )
                }
            }
        }
    }
}

@Composable
internal fun NetWorthLine(label: String, value: String, dot: Color) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall.tabular(), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun MiniStat(modifier: Modifier, label: String, value: String, dot: androidx.compose.ui.graphics.Color) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.35f))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(dot)
            )
            Spacer(Modifier.width(6.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SmsReviewBanner(count: Int, onClick: () -> Unit) {
    FvCard(onClick = onClick, containerColor = FvColors.AmberContainer, contentPadding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Visual(Icons.Rounded.MarkEmailUnread, FvColors.Amber))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (count == 1) "1 transaction to check" else "$count transactions to check",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    "From your SMS and email alerts — tap to confirm or fix.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = FvColors.Amber)
        }
    }
}

@Composable
private fun ThisMonthCard(
    summary: MonthlySummary,
    categories: List<com.finvault.app.data.local.MonthlyCategoryTotal>,
    onClick: () -> Unit
) {
    FvCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("THIS MONTH", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text("Insights", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Icon(
                Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(16.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        if (summary.incomeMinor == 0L && summary.expenseMinor <= 0L && summary.investmentMinor <= 0L) {
            Text(
                "Nothing recorded yet this month.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            MonthBreakdown(
                incomeMinor = summary.incomeMinor,
                expenseMinor = summary.expenseMinor,
                investmentMinor = summary.investmentMinor,
                categories = categories
            )
        }

    }
}

/**
 * Accounts seen in alerts but not proven to be the user's (no balance / bill / enough bank
 * alerts yet, e.g. a number from a payment app). Not counted anywhere until answered.
 */
@Composable
private fun PossibleAccountsCard(accounts: List<AccountBalance>, onAnswer: (String, Boolean) -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    FvCard(onClick = { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Possible accounts · ${accounts.size}", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Found in alerts but not confirmed as yours, so they aren't counted yet. Tap to review.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (open) {
            accounts.forEach { account ->
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(accountVisual(account.accountId), size = 34.dp, iconSize = 18.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        account.name, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    androidx.compose.material3.TextButton(onClick = { onAnswer(account.accountId, false) }) {
                        Text("Not mine", maxLines = 1, softWrap = false)
                    }
                    FilledTonalButton(
                        onClick = { onAnswer(account.accountId, true) },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp)
                    ) { Text("Mine", maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}

@Composable
private fun AccountsRow(
    balances: List<AccountBalance>,
    health: Map<String, com.finvault.app.data.local.AccountHealth>,
    onAccountClick: (AccountBalance) -> Unit,
    onAddAccount: () -> Unit
) {
    val visible = visibleMoneyAccounts(balances)
    if (visible.isEmpty()) {
        FvCard(onClick = onAddAccount, contentPadding = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Visual(Icons.Rounded.BankIcon, FvColors.Blue))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Add a bank account", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Tap to add your bank or cash balance.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    FvCard(contentPadding = 6.dp) {
        visible.forEachIndexed { index, account ->
            if (index > 0) FvInsetDivider(Modifier.padding(horizontal = 8.dp))
            val visual = accountVisual(account.accountId)
            val card = health[account.accountId]?.takeIf { account.accountType == "LIABILITY" }
            // Cards: exactly the Cards tab's figures, bill due first and new spends below it.
            val shown = card?.billDueMinor ?: account.balanceMinor
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(FvRadius.Inner))
                    .clickable { onAccountClick(account) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconBadge(visual)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        account.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        when {
                            card != null -> "Bill due · ${money(card.unbilledMinor)} after bill"
                            account.accountType == "LIABILITY" -> "Amount due · tap to update"
                            else -> "Tap to set balance"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    money(shown),
                    style = MaterialTheme.typography.titleSmall.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    color = when {
                        account.accountType == "LIABILITY" && shown > 0 -> FvColors.Coral
                        shown < 0 -> FvColors.Amber
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}


@Composable
fun SetBalanceDialog(
    account: AccountBalance,
    onDismiss: () -> Unit,
    onSave: (Long) -> Unit,
    /** Other accounts of the same type this one can be merged into. */
    mergeTargets: List<AccountBalance> = emptyList(),
    onMerge: (AccountBalance) -> Unit = {},
    onDelete: (() -> Unit)? = null
) {
    var merging by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var text by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(
            if (account.balanceMinor > 0) amountForInput(account.balanceMinor) else ""
        )
    }
    var error by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val isCard = account.accountType == "LIABILITY"

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(account.name) },
        text = {
            Column {
                Text(
                    if (isCard) "Enter what you owe on this card today. Enter 0 if fully paid."
                    else "Enter the balance shown in your bank app. It won't count as income or spending.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                androidx.compose.material3.OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = null },
                    prefix = { Text("₹ ") },
                    label = { Text(if (isCard) "Amount due" else "Current balance") },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal
                    )
                )
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (onDelete != null) {
                    Spacer(Modifier.height(8.dp))
                    androidx.compose.material3.TextButton(onClick = onDelete) {
                        Text(if (isCard) "Delete card" else "Delete account", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (mergeTargets.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.material3.TextButton(onClick = { merging = !merging }) {
                        Text("Same as another account? Merge into…")
                    }
                    if (merging) {
                        mergeTargets.forEach { target ->
                            androidx.compose.material3.TextButton(onClick = { onMerge(target) }) {
                                Text("→ ${target.name}")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                val trimmed = text.trim()
                val value = if (trimmed == "0" || trimmed.isEmpty()) 0L else parseAmountInput(trimmed)
                if (value == null) error = "Enter a valid amount." else onSave(value)
            }) { Text("Save") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
