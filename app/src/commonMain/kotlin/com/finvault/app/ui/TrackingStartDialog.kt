@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.finvault.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.finvault.app.finance.Activation
import com.finvault.app.platform.dayMonthLabel
import com.finvault.app.platform.startMillis
import com.finvault.app.platform.today
import com.finvault.app.platform.toLocalDate
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus

/** One-time install prompt: pick the day tracking begins. */
@Composable
fun TrackingStartDialog(onConfirm: (Long) -> Unit) {
    var start by remember { mutableStateOf(Activation.suggestedStartMillis().toLocalDate().startMillis()) }
    var picking by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("When should tracking start?", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Text(
                    "FinVault reads bank SMS and email from this date. You can set this only once.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(start.toLocalDate().dayMonthLabel(withYear = true))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(start) }) { Text("Start tracking") }
        }
    )

    if (picking) {
        val todayUtcEnd = today().plus(DatePeriod(days = 1)).startMillis(TimeZone.UTC)
        val state = rememberDatePickerState(
            initialSelectedDateMillis = start.toLocalDate().startMillis(TimeZone.UTC),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis < todayUtcEnd
                override fun isSelectableYear(year: Int) = year <= today().year
            }
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        start = millis.toLocalDate(TimeZone.UTC).startMillis()
                    }
                    picking = false
                }) { Text("Done") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } }
        ) {
            DatePicker(state = state)
        }
    }
}
