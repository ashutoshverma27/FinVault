package com.finvault.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.finvault.app.backup.LocalBackup
import com.finvault.app.platform.rememberBackupPermission
import com.finvault.app.platform.rememberBackupPicker
import kotlinx.coroutines.launch

private const val MIN_PASSWORD = 6

/** Shown once on an empty install: bring back data from the local backup file. */
@Composable
fun RestoreBackupCard(notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<ByteArray?>(null) }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val pick = rememberBackupPicker { bytes ->
        if (bytes != null) { file = bytes; error = null }
    }

    FvCard {
        Text("Restore local backup?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            if (file == null) "Used FinVault before? Restore your data from the backup in Documents/FinVault on this phone."
            else "Enter the backup password you set in FinVault.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (file != null) {
            Spacer(Modifier.height(10.dp))
            PasswordField("Backup password", password, error) { password = it; error = null }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (file == null) LocalBackup.startFresh() else { file = null; password = "" } }) {
                Text(if (file == null) "Start fresh" else "Back")
            }
            Button(
                enabled = !busy && (file == null || password.isNotEmpty()),
                onClick = {
                    val bytes = file
                    if (bytes == null) pick() else scope.launch {
                        busy = true
                        LocalBackup.restore(bytes, password).onFailure { error = it.message ?: "Couldn't restore" }
                        busy = false
                    }
                }
            ) { Text(if (busy) "Restoring…" else if (file == null) "Restore backup" else "Restore") }
        }
    }
}

/** Shown once there is data and local backup isn't on yet. */
@Composable
fun BackupSetupCard(notify: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val askPermission = rememberBackupPermission()

    FvCard {
        Text("Keep a local backup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            "A local backup only, saved in Documents/FinVault on this phone. It stays even if you uninstall the app, and nothing goes online.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        PasswordField("Backup password", password, null) { password = it; error = null }
        Spacer(Modifier.height(8.dp))
        PasswordField("Confirm password", confirm, error) { confirm = it; error = null }
        Spacer(Modifier.height(8.dp))
        Text(
            "If you forget this password, the backup can't be opened. There is no reset.",
            style = MaterialTheme.typography.bodySmall,
            color = FvColors.Amber
        )
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = LocalBackup::later) { Text("Later") }
            Button(
                enabled = !busy && password.isNotEmpty() && confirm.isNotEmpty(),
                onClick = {
                    error = when {
                        password.length < MIN_PASSWORD -> "Use at least $MIN_PASSWORD characters"
                        password != confirm -> "Passwords don't match"
                        else -> null
                    }
                    if (error == null) askPermission { granted ->
                        if (!granted) error = "Allow storage access so the backup can be saved"
                        else scope.launch {
                            busy = true
                            LocalBackup.enable(password)
                                .onSuccess { notify("Backup saved to Documents/FinVault") }
                                .onFailure { error = it.message ?: "Couldn't save the backup" }
                            busy = false
                        }
                    }
                }
            ) { Text(if (busy) "Saving…" else "Turn on") }
        }
    }
}

@Composable
private fun PasswordField(label: String, value: String, error: String?, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth()
    )
}
