package com.finvault.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.TrendingUp
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LocalHospital
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Receipt
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.platform.currentYearMonth
import com.finvault.app.platform.label
import kotlinx.datetime.YearMonth

data class Visual(val icon: ImageVector, val color: Color)

fun categoryVisual(categoryId: String?): Visual = when (categoryId) {
    FinVaultRepository.FOOD_EXPENSE -> Visual(Icons.Outlined.Restaurant, FvColors.Orange)
    FinVaultRepository.TRANSPORT_EXPENSE -> Visual(Icons.Outlined.DirectionsCar, FvColors.Sky)
    FinVaultRepository.SHOPPING_EXPENSE -> Visual(Icons.Outlined.ShoppingBag, FvColors.Pink)
    FinVaultRepository.HOUSING_EXPENSE -> Visual(Icons.Outlined.Home, FvColors.Purple)
    FinVaultRepository.BILLS_EXPENSE -> Visual(Icons.Outlined.Bolt, FvColors.Amber)
    FinVaultRepository.HEALTH_EXPENSE -> Visual(Icons.Outlined.LocalHospital, FvColors.Coral)
    FinVaultRepository.ENTERTAINMENT_EXPENSE -> Visual(Icons.Outlined.Movie, FvColors.Blue)
    FinVaultRepository.SALARY_INCOME -> Visual(Icons.Outlined.Work, FvColors.Mint)
    FinVaultRepository.OTHER_INCOME -> Visual(Icons.Outlined.Savings, FvColors.Mint)
    else -> Visual(Icons.Outlined.Receipt, FvColors.Slate)
}

/**
 * Bank, cash and card accounts worth showing. The generic "no account number"
 * accounts and the unmatched self-transfer holding account only appear when
 * they actually hold money; Investments is shown in net worth instead.
 */
fun visibleMoneyAccounts(balances: List<com.finvault.app.data.local.AccountBalance>) = balances
    .filter { it.accountType == "ASSET" || it.accountType == "LIABILITY" }
    .filter { it.isOwned }
    .filterNot { it.accountId == FinVaultRepository.INVESTMENTS }
    .filterNot { it.accountId.startsWith("loan_") }
    .filterNot {
        it.balanceMinor == 0L && it.accountId in setOf(
            FinVaultRepository.BANK, FinVaultRepository.CREDIT_CARD, FinVaultRepository.OTHER_OWN
        )
    }
    .sortedWith(compareBy({ it.accountType != "ASSET" }, { -kotlin.math.abs(it.balanceMinor) }))

/** Accounts seen in alerts but not yet proven to be the user's ("is this yours?"). */
fun possibleAccounts(balances: List<com.finvault.app.data.local.AccountBalance>) = balances
    .filter { it.ownership == com.finvault.app.data.local.AccountEntity.POSSIBLE }
    .sortedWith(compareBy({ it.accountType != "ASSET" }, { it.name }))

fun accountVisual(accountId: String?): Visual = when {
    accountId?.startsWith("bank_") == true -> Visual(Icons.Outlined.AccountBalance, FvColors.Blue)
    accountId?.startsWith("card_") == true -> Visual(Icons.Outlined.CreditCard, FvColors.Coral)
    else -> genericAccountVisual(accountId)
}

private fun genericAccountVisual(accountId: String?): Visual = when (accountId) {
    FinVaultRepository.CASH -> Visual(Icons.Outlined.Payments, FvColors.Amber)
    FinVaultRepository.BANK -> Visual(Icons.Outlined.AccountBalance, FvColors.Blue)
    FinVaultRepository.CREDIT_CARD -> Visual(Icons.Outlined.CreditCard, FvColors.Coral)
    FinVaultRepository.INVESTMENTS -> Visual(Icons.AutoMirrored.Outlined.TrendingUp, FvColors.Purple)
    else -> Visual(Icons.Outlined.AccountBalanceWallet, FvColors.Slate)
}

fun transactionVisual(item: TransactionListItem): Visual = when (item.type) {
    "TRANSFER" ->
        if (item.toAccountId == FinVaultRepository.INVESTMENTS) {
            Visual(Icons.AutoMirrored.Outlined.TrendingUp, FvColors.Invest)
        } else {
            Visual(Icons.Outlined.SwapHoriz, FvColors.Transfer)
        }
    else -> categoryVisual(item.categoryId)
}

fun typeColor(type: String): Color = when (type) {
    "INCOME", "REFUND" -> FvColors.Income
    "EXPENSE" -> FvColors.Expense
    else -> FvColors.Transfer
}

@Composable
fun FvCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    border: BorderStroke? = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    contentPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(FvRadius.Card)
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = shape, colors = colors, border = border) {
            Column(Modifier.padding(contentPadding), content = content)
        }
    } else {
        Card(modifier = modifier.fillMaxWidth(), shape = shape, colors = colors, border = border) {
            Column(Modifier.padding(contentPadding), content = content)
        }
    }
}

@Composable
fun FvInsetDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    )
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
    onTrailingClick: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            title.uppercase(),
            style = EyebrowStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (trailing != null) {
            if (onTrailingClick != null) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .clickable(onClick = onTrailingClick)
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        trailing,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            } else {
                Text(
                    trailing,
                    style = MaterialTheme.typography.labelLarge.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun IconBadge(
    visual: Visual,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp
) {
    val shape = RoundedCornerShape(size * 0.3f)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            visual.icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun TransactionRow(
    item: TransactionListItem,
    onClick: () -> Unit,
    showDate: Boolean = true
) {
    val (sign, color) = when (item.type) {
        "INCOME", "REFUND" -> "+" to FvColors.Income
        "EXPENSE" -> "−" to MaterialTheme.colorScheme.onSurface
        else -> "" to FvColors.Transfer
    }
    val subtitle = buildList {
        when (item.type) {
            "TRANSFER" -> add("${item.fromName ?: "?"} → ${item.toName ?: "?"}")
            "INCOME" -> {
                item.categoryName?.let(::add)
                item.toName?.let(::add)
            }
            "REFUND" -> {
                add("Refund")
                item.categoryName?.let(::add)
                item.toName?.let(::add)
            }
            else -> {
                item.categoryName?.let(::add)
                item.fromName?.let(::add)
            }
        }
        if (showDate) add(shortDate(item.occurredAt))
    }.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(FvRadius.Inner))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(transactionVisual(item))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (item.sourceObservationId != null) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Rounded.Sms,
                        contentDescription = "From SMS",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
            Spacer(Modifier.height(1.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            "$sign${money(item.amountMinor)}",
            style = MaterialTheme.typography.bodyMedium.tabular(),
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun EmptyState(
    visual: Visual,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        IconBadge(visual, size = 64.dp, iconSize = 30.dp)
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            action()
        }
    }
}

@Composable
fun MonthSwitcher(
    month: YearMonth,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val canGoNext = month < currentYearMonth()
    val label = month.label()
    val buttonColors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        FilledTonalIconButton(onClick = onPrevious, colors = buttonColors, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous month", modifier = Modifier.size(20.dp))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (month == currentYearMonth()) {
                Text(
                    "This month",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        FilledTonalIconButton(onClick = onNext, enabled = canGoNext, colors = buttonColors, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Rounded.ChevronRight, contentDescription = "Next month", modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun Pill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.26f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, softWrap = false)
    }
}

@Composable
fun ProgressTrack(
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(height)
                .clip(CircleShape)
                .background(color)
        )
    }
}

private data class RingPart(val amountMinor: Long, val color: Color)

private fun percentOf(part: Long, whole: Long): String =
    if (whole <= 0L) "" else "${kotlin.math.round(part.toDouble() / whole * 100).toInt()}%"

/**
 * This month in one ring: Spent, Invested and Left as shares of income (or of what went out
 * when there's no income / more went out than came in), a side legend, and a stacked bar of
 * where the spending went.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MonthBreakdown(
    incomeMinor: Long,
    expenseMinor: Long,
    investmentMinor: Long,
    categories: List<com.finvault.app.data.local.MonthlyCategoryTotal>,
    ringSize: Dp = 118.dp,
    strokeWidth: Dp = 12.dp
) {
    val spent = expenseMinor.coerceAtLeast(0L)
    val invested = investmentMinor.coerceAtLeast(0L)
    val out = spent + invested
    val left = incomeMinor - out
    val base = if (incomeMinor > 0L) incomeMinor else out
    val parts = listOf(
        RingPart(spent, FvColors.Expense),
        RingPart(invested, FvColors.Invest),
        RingPart(left.coerceAtLeast(0L), FvColors.Income)
    ).filter { it.amountMinor > 0L }
    val trackColor = MaterialTheme.colorScheme.surfaceVariant

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(ringSize), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val w = strokeWidth.toPx()
                val arcSize = Size(size.width - w, size.height - w)
                val topLeft = Offset(w / 2f, w / 2f)
                drawArc(trackColor, 0f, 360f, false, topLeft, arcSize, style = Stroke(w))
                val total = parts.sumOf { it.amountMinor }.toFloat()
                val gap = if (parts.size > 1) 3f else 0f
                var start = -90f
                parts.forEach { part ->
                    val sweep = part.amountMinor / total * 360f
                    drawArc(
                        part.color, start + gap / 2f, (sweep - gap).coerceAtLeast(1.5f), false,
                        topLeft, arcSize, style = Stroke(w, cap = StrokeCap.Butt)
                    )
                    start += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val (value, label, color) = when {
                    incomeMinor <= 0L -> Triple(money(out, compact = true), "out", MaterialTheme.colorScheme.onSurface)
                    left < 0L -> Triple("−" + money(-left, compact = true), "over", FvColors.Expense)
                    else -> Triple(money(left, compact = true), "left", MaterialTheme.colorScheme.onSurface)
                }
                Text(value, style = MaterialTheme.typography.titleMedium.tabular(), fontWeight = FontWeight.Bold, color = color, maxLines = 1)
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            LegendLine(FvColors.Expense, "Spent", money(spent), percentOf(spent, base))
            LegendLine(FvColors.Invest, "Invested", money(invested), percentOf(invested, base))
            when {
                incomeMinor > 0L && left >= 0L -> LegendLine(FvColors.Income, "Left", money(left), percentOf(left, base))
                incomeMinor > 0L -> LegendLine(null, "Over by", money(-left), "", FvColors.Expense)
            }
            FvInsetDivider(Modifier.padding(top = 8.dp))
            Text(
                if (incomeMinor > 0L) "of ${money(incomeMinor)} earned" else "No income recorded yet",
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }

    val spentOn = categories.filter { it.amountMinor > 0L }.sortedByDescending { it.amountMinor }
    if (spentOn.isNotEmpty()) {
        FvInsetDivider(Modifier.padding(top = 14.dp))
        Text(
            "SPENT ON", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 14.dp, bottom = 8.dp)
        )
        val total = spentOn.sumOf { it.amountMinor }.toFloat()
        Row(
            Modifier.fillMaxWidth().height(10.dp).clip(CircleShape),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            spentOn.forEach { cat ->
                Box(
                    Modifier
                        .weight(maxOf(cat.amountMinor / total, 0.015f))
                        .fillMaxHeight()
                        .background(categoryVisual(cat.categoryId).color)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            spentOn.forEach { cat ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(categoryVisual(cat.categoryId).color))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${cat.categoryName} ${money(cat.amountMinor, compact = true)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendLine(dot: Color?, label: String, amount: String, percent: String, textColor: Color? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(dot ?: Color.Transparent))
        Spacer(Modifier.width(8.dp))
        Text(
            label, style = MaterialTheme.typography.bodyMedium,
            color = textColor ?: MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false
        )
        Spacer(Modifier.width(6.dp))
        FitText(
            amount,
            style = MaterialTheme.typography.bodyMedium.tabular().copy(textAlign = androidx.compose.ui.text.style.TextAlign.End),
            fontWeight = FontWeight.SemiBold,
            color = textColor ?: MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            minSize = 10.sp
        )
        Text(
            percent, style = MaterialTheme.typography.labelSmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(38.dp), maxLines = 1
        )
    }
}

@Composable
fun FitText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontWeight: androidx.compose.ui.text.font.FontWeight? = null,
    minSize: androidx.compose.ui.unit.TextUnit = 11.sp
) {
    val textColor = if (color != Color.Unspecified) color
    else if (style.color != Color.Unspecified) style.color
    else androidx.compose.material3.LocalContentColor.current
    androidx.compose.foundation.text.BasicText(
        text = text,
        modifier = modifier,
        style = style.merge(color = textColor, fontWeight = fontWeight),
        maxLines = 1,
        softWrap = false,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
            minFontSize = minSize, maxFontSize = style.fontSize, stepSize = 0.5.sp
        )
    )
}
