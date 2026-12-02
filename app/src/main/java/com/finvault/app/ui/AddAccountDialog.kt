package com.finvault.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.finvault.app.sms.SmsTransactionMapper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountDialog(
    isCard: Boolean,
    onDismiss: () -> Unit,
    onSave: (bank: String, last4: String, amountMinor: Long, billingDay: Int?) -> Unit,
    error: String? = null
) {
    val banks = remember { SmsTransactionMapper.bankDisplayNames().sorted() }
    var bank by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var last4 by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var billingDay by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    val suggestions = banks.filter { bank.isBlank() || it.contains(bank.trim(), ignoreCase = true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isCard) "Add credit card" else "Add bank account") },
        text = {
            Column {
                ExposedDropdownMenuBox(expanded = expanded && suggestions.isNotEmpty(), onExpandedChange = { expanded = it }) {
                    OutlinedTextField(
                        value = bank,
                        onValueChange = { bank = it; expanded = true; localError = null },
                        label = { Text("Bank") },
                        singleLine = true,
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                    )
                    ExposedDropdownMenu(expanded = expanded && suggestions.isNotEmpty(), onDismissRequest = { expanded = false }) {
                        suggestions.forEach { name ->
                            DropdownMenuItem(text = { Text(name) }, onClick = { bank = name; expanded = false })
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = last4,
                    onValueChange = { v -> last4 = v.filter(Char::isDigit).take(4); localError = null },
                    label = { Text(if (isCard) "Last 4 digits of card" else "Last 4 digits of account") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it; localError = null },
                    prefix = { Text("₹ ") },
                    label = { Text(if (isCard) "Current amount due (optional)" else "Current balance (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                if (isCard) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = billingDay,
                        onValueChange = { v -> billingDay = v.filter(Char::isDigit).take(2); localError = null },
                        label = { Text("Bill day 1–31 (optional)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                (localError ?: error)?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val trimmed = amount.trim()
                val value = if (trimmed.isEmpty() || trimmed == "0") 0L else parseAmountInput(trimmed)
                val day = billingDay.toIntOrNull()
                localError = when {
                    bank.isBlank() -> "Choose or type the bank."
                    last4.length != 4 -> "Enter the last 4 digits."
                    value == null -> "Enter a valid amount."
                    billingDay.isNotEmpty() && (day == null || day !in 1..31) -> "Billing day must be 1–31."
                    else -> null
                }
                if (localError == null) onSave(bank.trim(), last4, value ?: 0L, day)
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
