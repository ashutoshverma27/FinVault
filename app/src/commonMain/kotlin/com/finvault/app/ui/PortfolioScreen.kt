package com.finvault.app.ui

import com.finvault.app.platform.formatDecimal
import com.finvault.app.platform.rememberPdfPicker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.CurrencyBitcoin
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.platform.shortLabel
import com.finvault.app.platform.toLocalDate

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun PortfolioScreen(
    holdings: List<HoldingEntity>,
    busy: Boolean,
    contentPadding: PaddingValues,
    mfTracking: com.finvault.app.invest.InvestmentTrackingRepository.MfOverview = com.finvault.app.invest.InvestmentTrackingRepository.MfOverview(),
    onImportCas: (ByteArray, String) -> Unit,
    onRefreshPrices: () -> Unit,
    notify: (String) -> Unit,
    onOpened: () -> Unit = {},
    onAddMetal: (metal: String, grams: Double, purity: Double, label: String) -> Unit = { _, _, _, _ -> },
    onDeleteHolding: (HoldingEntity) -> Unit = {},
    onSearchFunds: suspend (String) -> Result<List<com.finvault.app.invest.InstrumentMatch>> = { Result.success(emptyList()) },
    onSearchStocks: suspend (String) -> Result<List<com.finvault.app.invest.InstrumentMatch>> = { Result.success(emptyList()) },
    onAddManualHolding: (assetType: String, match: com.finvault.app.invest.InstrumentMatch, units: Double) -> Unit = { _, _, _ -> },
    onLiveMetalRefresh: () -> Unit = {},
    onAddCrypto: (coinId: String, quantity: Double, label: String) -> Unit = { _, _, _ -> },
    onLiveCryptoRefresh: () -> Unit = {},
    onAddUsStock: (ticker: String, shares: Double) -> Unit = { _, _ -> },
    onLiveUsRefresh: () -> Unit = {},
    balances: List<com.finvault.app.data.local.AccountBalance> = emptyList(),
    onAccountClick: (com.finvault.app.data.local.AccountBalance) -> Unit = {},
    health: Map<String, com.finvault.app.data.local.AccountHealth> = emptyMap(),
    onMatchReported: (com.finvault.app.data.local.AccountBalance) -> Unit = {},
    onAddBank: () -> Unit = {},
    refreshing: Boolean = false,
    epfMinor: Long = 0L,
    epfContent: @Composable () -> Unit = {},
    loansContent: @Composable () -> Unit = {},
    summaryContent: @Composable () -> Unit = {}
) {
    var topSection by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    var investSection by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    var addingMetal by remember { mutableStateOf(false) }
    var addingCrypto by remember { mutableStateOf(false) }
    var addingUs by remember { mutableStateOf(false) }
    var addingManual by remember { mutableStateOf<String?>(null) }
    var inspecting by remember { mutableStateOf<HoldingEntity?>(null) }
    var deleting by remember { mutableStateOf<HoldingEntity?>(null) }
    // Gold, crypto & US stocks: refresh live while that sub-section is open.
    androidx.compose.runtime.LaunchedEffect(topSection, investSection) {
        while (topSection == 0 && investSection == 2) {
            onLiveMetalRefresh()
            kotlinx.coroutines.delay(60_000)
        }
        while (topSection == 0 && investSection == 3) {
            onLiveCryptoRefresh()
            kotlinx.coroutines.delay(60_000)
        }
        while (topSection == 0 && investSection == 4) {
            onLiveUsRefresh()
            kotlinx.coroutines.delay(5 * 60_000)
        }
    }
    androidx.compose.runtime.LaunchedEffect(holdings.isNotEmpty()) { onOpened() }
    var pickedPdf by remember { mutableStateOf<ByteArray?>(null) }

    val pickPdf = rememberPdfPicker { bytes ->
        if (bytes != null) pickedPdf = bytes
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp, end = 16.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            WealthOverviewCard(
                balances = balances,
                holdings = holdings,
                epfMinor = epfMinor,
                busy = busy,
                refreshing = refreshing,
                onImportCas = { pickPdf() },
                onRefreshPrices = onRefreshPrices
            )
        }

        item {
            val pillShape = RoundedCornerShape(FvRadius.Inner)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(pillShape)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), pillShape)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf("Invest", "EPF", "Loans", "Banks").forEachIndexed { i, label ->
                    val active = topSection == i
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (active) MaterialTheme.colorScheme.primary
                                else androidx.compose.ui.graphics.Color.Transparent
                            )
                            .clickable { topSection = i }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label,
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

        if (topSection == 1) {
            item { epfContent() }
            return@LazyColumn
        }
        if (topSection == 2) {
            item { loansContent() }
            return@LazyColumn
        }
        if (topSection == 3) {
            val accounts = visibleMoneyAccounts(balances).filter { it.accountType != "LIABILITY" }
            item {
                SectionHeader(
                    "Bank accounts",
                    trailing = "+ Add account",
                    onTrailingClick = onAddBank
                )
            }
            if (accounts.isEmpty()) {
                item {
                    FvCard {
                        Text(
                            "No bank accounts added yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                return@LazyColumn
            }
            item {
                FvCard(contentPadding = 6.dp) {
                    accounts.forEachIndexed { index, account ->
                        if (index > 0) FvInsetDivider(Modifier.padding(horizontal = 8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(FvRadius.Inner))
                                .clickable { onAccountClick(account) }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconBadge(accountVisual(account.accountId))
                            Spacer(Modifier.width(12.dp))
                            val h = health[account.accountId]
                            Column(Modifier.weight(1f)) {
                                Text(account.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    "Tap to set balance",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                h?.differenceMinor?.takeIf { com.finvault.app.Features.AUTO_IMPORT }?.let { diff ->
                                    Text(
                                        if (diff == 0L) "Matches bank ✓"
                                        else "${money(kotlin.math.abs(diff))} ${if (diff > 0) "more" else "less"} than bank" +
                                                (h.reportedAt?.let { " (${shortDate(it)})" } ?: "") + " — a transaction may be missing",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (diff == 0L) FvColors.Income else FvColors.Coral
                                    )
                                }
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    money(account.balanceMinor),
                                    style = MaterialTheme.typography.bodyMedium.tabular(),
                                    fontWeight = FontWeight.SemiBold,
                                    softWrap = false
                                )
                                if (com.finvault.app.Features.AUTO_IMPORT && (h?.differenceMinor ?: 0L) != 0L) {
                                    TextButton(onClick = { onMatchReported(account) }) { Text("Match") }
                                }
                            }
                        }
                    }
                }
            }
            return@LazyColumn
        }

        val counts = listOf(
            holdings.count { it.assetType == "MF" },
            holdings.count { it.assetType == "STOCK" },
            holdings.count { it.assetType == "GOLD" || it.assetType == "SILVER" },
            holdings.count { it.assetType == "CRYPTO" },
            holdings.count { it.assetType == "US_STOCK" }
        )
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val labels = listOf("MF", "Stocks", "Gold", "Crypto", "US Stocks")
                items(labels.size) { i ->
                    val count = counts[i]
                    FilterChip(
                        selected = investSection == i,
                        onClick = { investSection = i },
                        label = { Text(if (count > 0) "${labels[i]} · $count" else labels[i]) },
                        shape = RoundedCornerShape(FvRadius.Control)
                    )
                }
            }
        }

        val shown = when (investSection) {
            0 -> holdings.filter { it.assetType == "MF" }
            1 -> holdings.filter { it.assetType == "STOCK" }
            3 -> holdings.filter { it.assetType == "CRYPTO" }
            4 -> holdings.filter { it.assetType == "US_STOCK" }
            else -> holdings.filter { it.assetType == "GOLD" || it.assetType == "SILVER" }
        }.sortedByDescending { it.valueMinor }

        item {
            SectionHeader(
                when (investSection) { 0 -> "MF"; 1 -> "Stocks"; 3 -> "Crypto"; 4 -> "US stocks"; else -> "Gold & Silver" } + " · " + money(shown.sumOf { it.valueMinor }),
                trailing = shown.size.toString()
            )
        }
        if (investSection == 2) {
            item {
                Column {
                    Button(onClick = { addingMetal = true }, shape = RoundedCornerShape(FvRadius.Control)) { Text("Add gold / silver") }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Live Indian price incl. 3% GST, updated every minute.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (investSection == 3) {
            item {
                Column {
                    Button(onClick = { addingCrypto = true }, shape = RoundedCornerShape(FvRadius.Control)) { Text("Add crypto") }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Live price, updated every minute. Tap a coin for details.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (investSection == 0 && (mfTracking.needsReview > 0 || mfTracking.awaiting.isNotEmpty())) {
            item {
                Column {
                    if (mfTracking.needsReview > 0) Text(
                        "Needs review · ${mfTracking.needsReview}",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error
                    )
                    mfTracking.awaiting.forEach { (amount, at) ->
                        val d = at.toLocalDate()
                        Text(
                            "Awaiting allotment ${money(amount)} · ${d.shortLabel()} · no units added yet",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        if (investSection == 0 || investSection == 1) {
            item {
                Column {
                    Button(onClick = { addingManual = if (investSection == 0) "MF" else "STOCK" }, shape = RoundedCornerShape(FvRadius.Control)) {
                        Text(if (investSection == 0) "Add fund" else "Add stock")
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (investSection == 0) "Search by fund name and enter your units. Valued at the latest NAV."
                        else "Search by NSE symbol or company name and enter your shares. Valued at the latest close.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (investSection == 4) {
            item {
                Column {
                    Button(onClick = { addingUs = true }, shape = RoundedCornerShape(FvRadius.Control)) { Text("Add US stock / ETF") }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Shown in ₹ at today's dollar rate. Tap a stock for details.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (shown.isNotEmpty()) {
            item {
                FvCard(contentPadding = 6.dp) {
                    shown.forEachIndexed { index, h ->
                        if (index > 0) FvInsetDivider(Modifier.padding(horizontal = 8.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(FvRadius.Inner))
                                .clickable { inspecting = h }
                        ) { HoldingRow(h) }
                    }
                }
            }
        } else {
            item {
                FvCard {
                    Text(
                        when (investSection) {
                            2 -> "No gold or silver added yet."
                            3 -> "No crypto added yet."
                            4 -> "No US stocks added yet."
                            0 -> "No funds yet. Add one or import a CAS PDF."
                            1 -> "No stocks yet. Add one or import a CAS PDF."
                            else -> "Nothing here yet. Import a CAS PDF."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (addingMetal) {
        var metal by remember { mutableStateOf("GOLD") }
        var purity by remember { mutableStateOf(0.999) }
        var grams by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addingMetal = false },
            title = { Text("Add gold / silver") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("GOLD" to "Gold", "SILVER" to "Silver").forEach { (id, text) ->
                            androidx.compose.material3.FilterChip(
                                selected = metal == id,
                                onClick = { metal = id; purity = 0.999 },
                                label = { Text(text) }
                            )
                        }
                    }
                    if (metal == "GOLD") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0.999 to "24K", 0.916 to "22K", 0.75 to "18K").forEach { (p, text) ->
                                androidx.compose.material3.FilterChip(selected = purity == p, onClick = { purity = p }, label = { Text(text) })
                            }
                        }
                    }
                    OutlinedTextField(
                        value = grams, onValueChange = { grams = it }, singleLine = true,
                        label = { Text("Weight (grams)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    OutlinedTextField(
                        value = label, onValueChange = { label = it }, singleLine = true,
                        label = { Text("Name (optional), e.g. PhonePe gold, Coins") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val g = grams.replace(",", "").toDoubleOrNull()
                    if (g == null || g <= 0) notify("Enter the weight in grams") else {
                        onAddMetal(metal, g, purity, label)
                        addingMetal = false
                    }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { addingMetal = false }) { Text("Cancel") } }
        )
    }

    if (addingCrypto) {
        var coin by remember { mutableStateOf(com.finvault.app.invest.CryptoPrices.COINS.first().first) }
        var quantity by remember { mutableStateOf("") }
        var label by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addingCrypto = false },
            title = { Text("Add crypto") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        com.finvault.app.invest.CryptoPrices.COINS.forEach { (id, symbol) ->
                            androidx.compose.material3.FilterChip(
                                selected = coin == id,
                                onClick = { coin = id },
                                label = { Text(symbol) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = quantity, onValueChange = { quantity = it }, singleLine = true,
                        label = { Text("Quantity (${com.finvault.app.invest.CryptoPrices.symbol(coin)})") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    OutlinedTextField(
                        value = label, onValueChange = { label = it }, singleLine = true,
                        label = { Text("Name (optional), e.g. CoinDCX, WazirX") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val q = quantity.replace(",", "").toDoubleOrNull()
                    if (q == null || q <= 0) notify("Enter the quantity") else {
                        onAddCrypto(coin, q, label)
                        addingCrypto = false
                    }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { addingCrypto = false }) { Text("Cancel") } }
        )
    }

    if (addingUs) {
        var ticker by remember { mutableStateOf("") }
        var shares by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addingUs = false },
            title = { Text("Add US stock / ETF") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = ticker, onValueChange = { ticker = it.uppercase() }, singleLine = true,
                        label = { Text("Ticker, e.g. AAPL, MSFT, VOO") }
                    )
                    OutlinedTextField(
                        value = shares, onValueChange = { shares = it }, singleLine = true,
                        label = { Text("Shares (fractions allowed)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val q = shares.replace(",", "").toDoubleOrNull()
                    if (ticker.isBlank()) notify("Enter a ticker")
                    else if (q == null || q <= 0) notify("Enter the number of shares")
                    else {
                        onAddUsStock(ticker.trim(), q)
                        addingUs = false
                    }
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { addingUs = false }) { Text("Cancel") } }
        )
    }

    addingManual?.let { type ->
        ManualHoldingDialog(
            isFund = type == "MF",
            search = if (type == "MF") onSearchFunds else onSearchStocks,
            notify = notify,
            onDismiss = { addingManual = null },
            onAdd = { match, units -> onAddManualHolding(type, match, units); addingManual = null }
        )
    }

    inspecting?.let { h ->
        HoldingDetailSheet(
            holding = h,
            tracking = if (h.assetType == "MF") mfTracking.byIsin[h.isin] else null,
            canRemove = h.assetType == "GOLD" || h.assetType == "SILVER" || h.assetType == "CRYPTO" || h.assetType == "US_STOCK" || h.source == "Manual",
            onDismiss = { inspecting = null },
            onRemove = {
                inspecting = null
                deleting = h
            }
        )
    }

    deleting?.let { h ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Remove ${h.name}?") },
            confirmButton = { TextButton(onClick = { onDeleteHolding(h); deleting = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }

    pickedPdf?.let { uri ->
        var password by remember(uri) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pickedPdf = null },
            title = { Text("CAS password") },
            text = {
                Column {
                    Text(
                        "The password is usually your PAN in capital letters.",
                        style = MaterialTheme.typography.bodySmall
                    )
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
                TextButton(onClick = { onImportCas(uri, password); pickedPdf = null }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { pickedPdf = null }) { Text("Cancel") } }
        )
    }
}

private fun holdingVisual(assetType: String): Visual = when (assetType) {
    "MF" -> Visual(Icons.AutoMirrored.Outlined.TrendingUp, FvColors.Purple)
    "GOLD" -> Visual(Icons.AutoMirrored.Outlined.ShowChart, FvColors.Amber)
    "SILVER" -> Visual(Icons.AutoMirrored.Outlined.ShowChart, FvColors.Slate)
    "CRYPTO" -> Visual(Icons.Outlined.CurrencyBitcoin, FvColors.Orange)
    "US_STOCK" -> Visual(Icons.AutoMirrored.Outlined.ShowChart, FvColors.Blue)
    else -> Visual(Icons.AutoMirrored.Outlined.ShowChart, FvColors.Sky)
}

@Composable
private fun HoldingRow(holding: HoldingEntity) {
    val visual = holdingVisual(holding.assetType)
    val isMetal = holding.assetType == "GOLD" || holding.assetType == "SILVER"
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(visual)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(holding.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                if (isMetal) "₹${formatDecimal(holding.price, 2)}/g (999) · ${holding.priceDate.ifBlank { "price pending" }}"
                else if (holding.assetType == "US_STOCK") "${formatDecimal(holding.units, 4).trimEnd('0').trimEnd('.')} × ${holding.priceDate}"
                else if (holding.assetType == "CRYPTO") "₹${formatDecimal(holding.price, 2)} per coin · ${holding.priceDate.ifBlank { "price pending" }}"
                else "${formatDecimal(holding.units, 3)} × ₹${formatDecimal(holding.price, 2)} · ${holding.priceDate}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(money(holding.valueMinor), style = MaterialTheme.typography.bodyMedium.tabular(), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HoldingDetailSheet(
    holding: HoldingEntity,
    tracking: com.finvault.app.invest.InvestmentTrackingRepository.MfStatus?,
    canRemove: Boolean,
    onDismiss: () -> Unit,
    onRemove: () -> Unit
) {
    val visual = holdingVisual(holding.assetType)
    val typeLabel = when (holding.assetType) {
        "MF" -> "Mutual fund"
        "GOLD" -> "Gold"
        "SILVER" -> "Silver"
        "CRYPTO" -> "Crypto"
        "US_STOCK" -> "US stock / ETF"
        else -> "Stock"
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            IconBadge(visual, size = 56.dp, iconSize = 28.dp)
            Spacer(Modifier.height(12.dp))
            Pill(text = typeLabel, color = visual.color)
            Spacer(Modifier.height(8.dp))
            Text(
                holding.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                money(holding.valueMinor),
                style = MaterialTheme.typography.headlineMedium.tabular(),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(16.dp))
            FvCard(contentPadding = 14.dp) {
                HoldingDetailRow("Quantity", formatDecimal(holding.units, if (holding.assetType == "US_STOCK") 4 else 3))
                HoldingDetailRow("Price", "₹${formatDecimal(holding.price, 2)}")
                if (holding.priceDate.isNotBlank()) HoldingDetailRow("Updated", holding.priceDate)
                HoldingDetailRow("Source", holding.source.ifBlank { "CAS" })
                tracking?.let { t ->
                    val opened = runCatching { kotlinx.datetime.LocalDate.parse(t.openingDate).shortLabel() }.getOrDefault(t.openingDate)
                    HoldingDetailRow(
                        "Opening",
                        formatDecimal(t.openingUnits, 3) + " (CAS, $opened)" + if (t.sinceUnits != 0.0) " ${if (t.sinceUnits > 0) "+" else "−"} ${formatDecimal(kotlin.math.abs(t.sinceUnits), 3)} since" else ""
                    )
                    t.mismatch?.let { m ->
                        Text(
                            "⚠ CAS ${runCatching { kotlinx.datetime.LocalDate.parse(m.asOfDate).shortLabel() }.getOrDefault(m.asOfDate)} shows ${formatDecimal(m.units ?: 0.0, 3)}, app has ${formatDecimal(m.calculatedUnits ?: 0.0, 3)} · Review",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            if (canRemove) {
                OutlinedButton(
                    onClick = onRemove,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(FvRadius.Inner),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Remove holding")
                }
            } else {
                Text(
                    "Imported from CAS. Re-import a newer CAS PDF to update or remove.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun HoldingDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium.tabular(), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ManualHoldingDialog(
    isFund: Boolean,
    search: suspend (String) -> Result<List<com.finvault.app.invest.InstrumentMatch>>,
    notify: (String) -> Unit,
    onDismiss: () -> Unit,
    onAdd: (com.finvault.app.invest.InstrumentMatch, Double) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<com.finvault.app.invest.InstrumentMatch?>(null) }
    var results by remember { mutableStateOf<List<com.finvault.app.invest.InstrumentMatch>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var units by remember { mutableStateOf("") }
    val unitsFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(picked) { if (picked != null) runCatching { unitsFocus.requestFocus() } }

    androidx.compose.runtime.LaunchedEffect(query, picked) {
        if (picked != null || query.trim().length < 2) { results = emptyList(); error = null; return@LaunchedEffect }
        kotlinx.coroutines.delay(300)
        searching = true
        search(query).onSuccess { results = it; error = if (it.isEmpty()) "No match. Try another word." else null }
            .onFailure { error = "Couldn't load the list. Check your internet connection." }
        searching = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isFund) "Add mutual fund" else "Add stock") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val chosen = picked
                if (chosen == null) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        label = { Text(if (isFund) "Fund name, e.g. hdfc small cap" else "Symbol or name, e.g. TCS, Infosys") }
                    )
                    if (searching) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (isFund) "Searching AMFI funds…" else "Searching NSE stocks…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    error?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (isFund && results.isNotEmpty()) {
                        Text(
                            "Pick the plan on your statement: Direct or Regular, Growth or IDCW. Direct plans have the higher NAV.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(
                        Modifier.heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isFund) {
                            results.groupBy { it.name.substringBefore(" - ").trim() }.forEach { (fund, plans) ->
                                SearchGroup(fund) {
                                    plans.forEachIndexed { i, m ->
                                        if (i > 0) androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        SearchRow(planTags(m), "₹" + formatDecimal(m.price, 2), m.date) { picked = m }
                                    }
                                }
                            }
                        } else {
                            results.forEach { m ->
                                val symbol = Regex("\\(([^)]+)\\)$").find(m.name)?.groupValues?.get(1)
                                SearchGroup(m.name.substringBeforeLast(" (").ifBlank { m.name }) {
                                    SearchRow(listOfNotNull(symbol?.let { it to FvColors.Blue }), "₹" + formatDecimal(m.price, 2), m.date) { picked = m }
                                }
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            chosen.name + (chosen.detail?.let { "\n$it · NAV ₹" + formatDecimal(chosen.price, 2) } ?: ""),
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { picked = null; units = "" }) { Text("Change") }
                    }
                    OutlinedTextField(
                        value = units, onValueChange = { units = it }, singleLine = true,
                        label = { Text(if (isFund) "Units (fractions allowed)" else "Number of shares") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.focusRequester(unitsFocus)
                    )
                    units.replace(",", "").toDoubleOrNull()?.takeIf { it > 0 }?.let { u ->
                        Text(
                            "Worth about ₹" + formatDecimal(u * chosen.price, 0, indian = true),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val chosen = picked
                val u = units.replace(",", "").toDoubleOrNull()
                when {
                    chosen == null -> notify(if (isFund) "Pick a fund from the list" else "Pick a stock from the list")
                    u == null || u <= 0 -> notify(if (isFund) "Enter the units you hold" else "Enter the number of shares")
                    else -> onAdd(chosen, u)
                }
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Coloured tags for a fund plan: Direct / Regular and Growth / IDCW ("?" when inferred). */
private fun planTags(m: com.finvault.app.invest.InstrumentMatch): List<Pair<String, androidx.compose.ui.graphics.Color>> {
    val text = (m.name.substringAfter(" - ", "") + " " + (m.detail ?: "")).lowercase()
    val likely = "likely" in text
    val plan = when {
        "direct" in text -> "Direct" + if (likely && "likely direct" in text) "?" else ""
        "regular" in text -> "Regular" + if (likely && "likely regular" in text) "?" else ""
        else -> null
    }
    val option = when {
        Regex("idcw|dividend|payout|reinvest|income distribution").containsMatchIn(text) -> "IDCW"
        "bonus" in text -> "Bonus"
        "growth" in text -> "Growth"
        else -> null
    }
    return listOfNotNull(
        plan?.let { it to if (it.startsWith("Direct")) FvColors.Mint else FvColors.Slate },
        option?.let { it to if (it == "Growth") FvColors.Blue else FvColors.Amber }
    ).ifEmpty { listOf("Plan not listed" to FvColors.Slate) }
}

@Composable
private fun SearchGroup(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

@Composable
private fun SearchRow(
    tags: List<Pair<String, androidx.compose.ui.graphics.Color>>,
    price: String,
    date: String,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tags.forEach { (label, color) ->
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = color,
                    maxLines = 1,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.14f))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(price, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun WealthOverviewCard(
    balances: List<com.finvault.app.data.local.AccountBalance>,
    holdings: List<HoldingEntity>,
    epfMinor: Long,
    busy: Boolean,
    refreshing: Boolean,
    onImportCas: () -> Unit,
    onRefreshPrices: () -> Unit
) {
    val totalHoldings = holdings.sumOf { it.valueMinor }
    val investedAtCost = balances.firstOrNull { it.accountId == com.finvault.app.data.repository.FinVaultRepository.INVESTMENTS }?.balanceMinor ?: 0L
    val investmentsVal = if (totalHoldings > 0) totalHoldings else investedAtCost

    val bankAndCash = balances
        .filter { it.accountType == "ASSET" && it.accountId != com.finvault.app.data.repository.FinVaultRepository.INVESTMENTS && it.isOwned }
        .sumOf { it.balanceMinor }
    val cardDues = balances.filter { it.accountType == "LIABILITY" && it.isOwned && !it.accountId.startsWith("loan_") }
        .sumOf { it.balanceMinor }
    val loans = balances.filter { it.accountId.startsWith("loan_") && it.balanceMinor > 0 }
        .sumOf { it.balanceMinor }

    val totalAssets = bankAndCash + investmentsVal + epfMinor
    val totalLiabilities = cardDues + loans

    val asOf = holdings.map { it.priceDate }.filter { it.isNotBlank() }.distinct().take(2).joinToString(" / ")

    val assetParts = listOf(
        bankAndCash.coerceAtLeast(0L) to FvColors.Blue,
        investmentsVal.coerceAtLeast(0L) to FvColors.Purple,
        epfMinor.coerceAtLeast(0L) to FvColors.Mint
    ).filter { it.first > 0L }

    FvCard(contentPadding = 16.dp) {
        Text("ASSETS & LIABILITIES", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("ASSETS", style = MaterialTheme.typography.labelSmall, color = FvColors.Mint, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                FitText(
                    money(totalAssets),
                    style = MaterialTheme.typography.titleLarge.tabular(),
                    fontWeight = FontWeight.Bold,
                    color = FvColors.Mint
                )
            }
            Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text("LIABILITIES", style = MaterialTheme.typography.labelSmall, color = FvColors.Coral, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(2.dp))
                FitText(
                    money(totalLiabilities),
                    style = MaterialTheme.typography.titleLarge.tabular(),
                    fontWeight = FontWeight.Bold,
                    color = FvColors.Coral
                )
            }
        }
        if (assetParts.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            val assetBarTotal = assetParts.sumOf { it.first }.toFloat().coerceAtLeast(1f)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                assetParts.forEach { (amount, color) ->
                    Box(
                        Modifier
                            .weight((amount / assetBarTotal).coerceAtLeast(0.03f))
                            .fillMaxHeight()
                            .background(color)
                    )
                }
            }
        }
        FvInsetDivider(Modifier.padding(vertical = 10.dp))

        NetWorthLine("Bank & cash", money(bankAndCash), FvColors.Blue)
        NetWorthLine(if (totalHoldings > 0) "Investments" else "Invested (cost)", money(investmentsVal), FvColors.Purple)
        if (epfMinor > 0) NetWorthLine("EPF", money(epfMinor), FvColors.Mint)
        if (cardDues > 0) NetWorthLine("Card dues", money(cardDues), FvColors.Coral)
        if (loans > 0) NetWorthLine("Loans", money(loans), FvColors.Amber)

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onImportCas,
                enabled = !busy,
                shape = RoundedCornerShape(FvRadius.Control),
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.weight(1f).height(40.dp)
            ) {
                if (busy && !refreshing) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    FitText("Importing…", style = MaterialTheme.typography.labelMedium, minSize = 9.sp)
                } else FitText("Import CAS PDF", style = MaterialTheme.typography.labelMedium, minSize = 9.sp)
            }
            OutlinedButton(
                onClick = onRefreshPrices,
                enabled = !busy && holdings.isNotEmpty(),
                shape = RoundedCornerShape(FvRadius.Control),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.weight(1f).height(40.dp)
            ) {
                if (refreshing) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    FitText("Updating…", style = MaterialTheme.typography.labelMedium, minSize = 9.sp)
                } else FitText("Update prices", style = MaterialTheme.typography.labelMedium, minSize = 9.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (asOf.isNotEmpty()) "Prices last updated: ${asOf.replace("live ", "")}" else "Prices update daily.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
