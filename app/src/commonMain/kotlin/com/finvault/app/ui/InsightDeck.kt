@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.finvault.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.finvault.app.data.local.TransactionListItem
import com.finvault.app.platform.nowMillis
import com.finvault.app.platform.today
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.YearMonth

@Composable
internal fun InsightDeck(
    sources: InsightSources,
    month: YearMonth,
    activatedAt: Long,
    onTransactionClick: (TransactionListItem) -> Unit
) = key(month, activatedAt, today()) {
    val findings by produceState(emptyList<MoneyInsight>(), sources) {
        value = withContext(Dispatchers.Default) { sources.insights(month, activatedAt, nowMillis()) }
    }
    if (findings.isNotEmpty()) InsightPages(findings, onTransactionClick)
}

@Composable
private fun InsightPages(findings: List<MoneyInsight>, onTransactionClick: (TransactionListItem) -> Unit) {
    var selected by remember(findings) { mutableStateOf<MoneyInsight?>(null) }
    val pager = rememberPagerState { findings.size }
    HorizontalPager(state = pager, pageSpacing = 12.dp) { index ->
        val finding = findings[index]
        val accent = if (finding.urgent) FvColors.Amber else MaterialTheme.colorScheme.onSurface
        FvCard(onClick = { selected = finding }, contentPadding = 0.dp,
            border = BorderStroke(1.dp, if (finding.urgent) accent else FvColors.OutlineVariant)) {
            Column(
                Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Insights, null, Modifier.size(18.dp), tint = accent)
                    Text(finding.topic.uppercase(), Modifier.weight(1f), style = EyebrowStyle, color = accent)
                    if (findings.size > 1) Text("${index + 1} / ${findings.size}", style = MaterialTheme.typography.labelMedium)
                }
                Text(finding.headline, style = MaterialTheme.typography.titleLarge.tabular())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("See the numbers", style = MaterialTheme.typography.labelLarge, color = accent)
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = accent)
                }
            }
        }
    }
    selected?.let { finding ->
        ModalBottomSheet(onDismissRequest = { selected = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            LazyColumn(Modifier.navigationBarsPadding(), contentPadding = PaddingValues(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text(finding.headline, style = MaterialTheme.typography.titleLarge.tabular()) }
                item { Text(finding.details, style = MaterialTheme.typography.bodyLarge.tabular()) }
                items(finding.evidence, key = { it.id }) { row ->
                    TransactionRow(row, onClick = {
                        selected = null
                        onTransactionClick(row)
                    })
                }
            }
        }
    }
}
