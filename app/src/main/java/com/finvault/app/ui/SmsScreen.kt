@file:OptIn(ExperimentalLayoutApi::class)

package com.finvault.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import android.app.Activity
import androidx.activity.result.IntentSenderRequest
import com.finvault.app.email.GmailSync
import com.finvault.app.email.MailNotificationListener
import com.google.android.gms.auth.api.identity.Identity
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.finvault.app.data.local.AccountEntity
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.sms.ParsedSms
import com.finvault.app.sms.SmsBodyCrypto
import com.finvault.app.sms.SmsImportScheduler
import com.finvault.app.sms.SmsImportWorker
import com.finvault.app.sms.SmsParser

enum class InboxSource(val label: String) {
    ALL("All"), SMS("SMS"), EMAIL("Email");

    fun matches(item: SmsObservationEntity): Boolean = when (this) {
        ALL -> true
        SMS -> !item.sender.startsWith("EMAIL:")
        EMAIL -> item.sender.startsWith("EMAIL:")
    }
}

/** Decrypted body plus a fresh parse, used for suggestions in the UI. */
data class SmsDetails(val body: String, val parsed: ParsedSms?)

fun smsDetails(item: SmsObservationEntity): SmsDetails {
    val body = SmsBodyCrypto.decrypt(item.body)
    return SmsDetails(body, SmsParser.parse(body))
}

fun smsDraft(item: SmsObservationEntity, details: SmsDetails): TransactionDraft {
    val parsed = details.parsed
    val type = runCatching { TransactionCommand.Type.valueOf(item.suggestedType) }
        .getOrDefault(TransactionCommand.Type.EXPENSE)
    val category = parsed?.suggestedCategoryId
    return TransactionDraft(
        type = type,
        title = item.suggestedTitle.takeUnless { it == "SMS transaction" } ?: (parsed?.title ?: "Payment"),
        amountMinor = item.suggestedAmountMinor,
        occurredAt = item.receivedAt,
        fromAccountId = parsed?.suggestedAccountId ?: FinVaultRepository.BANK,
        toAccountId = parsed?.suggestedDestinationId ?: FinVaultRepository.CASH,
        expenseCategoryId = category?.takeIf { it.startsWith("expense_") } ?: FinVaultRepository.GENERAL_EXPENSE,
        incomeCategoryId = category?.takeIf { it.startsWith("income_") } ?: FinVaultRepository.OTHER_INCOME,
        note = (if (item.sender.startsWith("EMAIL:")) "From email · " else "From SMS · ") + prettySender(item.sender)
    )
}

fun draftToCommand(draft: TransactionDraft): TransactionCommand? {
    val amount = draft.amountMinor ?: return null
    return when (draft.type) {
        TransactionCommand.Type.EXPENSE -> TransactionCommand(
            draft.title, amount, draft.type,
            fromAccountId = draft.fromAccountId, categoryAccountId = draft.expenseCategoryId,
            note = draft.note, occurredAt = draft.occurredAt
        )
        TransactionCommand.Type.INCOME -> TransactionCommand(
            draft.title, amount, draft.type,
            toAccountId = draft.fromAccountId, categoryAccountId = draft.incomeCategoryId,
            note = draft.note, occurredAt = draft.occurredAt
        )
        TransactionCommand.Type.TRANSFER -> TransactionCommand(
            draft.title, amount, draft.type,
            fromAccountId = draft.fromAccountId, toAccountId = draft.toAccountId,
            note = draft.note, occurredAt = draft.occurredAt
        )
        TransactionCommand.Type.REFUND -> TransactionCommand(
            draft.title, amount, draft.type,
            toAccountId = draft.fromAccountId, categoryAccountId = draft.expenseCategoryId,
            note = draft.note, occurredAt = draft.occurredAt
        )
    }
}

@Composable
fun SmsScreen(
    pending: List<SmsObservationEntity>,
    pendingCount: Int,
    autoPosted: List<SmsObservationEntity>,
    autoPostedCount: Int,
    accounts: List<AccountEntity>,
    contentPadding: PaddingValues,
    onReview: (SmsObservationEntity) -> Unit,
    onQuickAdd: (SmsObservationEntity, TransactionCommand) -> Unit,
    onIgnore: (SmsObservationEntity) -> Unit,
    onConfirm: (SmsObservationEntity) -> Unit,
    onConfirmAll: () -> Unit,
    onEditAutoPosted: (SmsObservationEntity) -> Unit,
    onRemoveAutoPosted: (SmsObservationEntity) -> Unit,
    emailStatus: GmailSync.Status,
    emailTransactions: Int,
    onEmailAuthorized: () -> Unit,
    onSyncEmail: () -> Unit,
    onDisconnectEmail: () -> Unit,
    notify: (String) -> Unit
) {
    val accountNames = remember(accounts) { accounts.associate { it.id to it.name } }
    var source by rememberSaveable { mutableStateOf(InboxSource.ALL) }
    val allPending = pending
    val allAuto = autoPosted
    @Suppress("NAME_SHADOWING") val pending = remember(allPending, source) { allPending.filter(source::matches) }
    @Suppress("NAME_SHADOWING") val autoPosted = remember(allAuto, source) { allAuto.filter(source::matches) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SourcesCard(emailStatus, emailTransactions, onEmailAuthorized, onSyncEmail, onDisconnectEmail, notify)
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                InboxSource.entries.forEach { option ->
                    val n = (allPending + allAuto).count(option::matches)
                    FilterChip(
                        selected = source == option,
                        onClick = { source = option },
                        label = { Text("${option.label} · $n") },
                        shape = RoundedCornerShape(12.dp)
                    )
                }
            }
        }

        if (pending.isEmpty() && autoPosted.isEmpty()) {
            item {
                FvCard {
                    EmptyState(
                        visual = Visual(Icons.Rounded.DoneAll, FvColors.Mint),
                        title = "All caught up",
                        body = "Bank and card alerts from SMS and email are added to your ledger automatically. New ones show up here so you can check them."
                    )
                }
            }
        }

        if (autoPosted.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "AUTO-ADDED · $autoPostedCount",
                            style = EyebrowStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "Already in your ledger and monthly totals. Check them when you like.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onConfirmAll) { Text("Mark all checked", maxLines = 1, softWrap = false) }
                }
            }
            items(autoPosted, key = { "auto-" + it.id }) { item ->
                SmsReviewCard(
                    item = item,
                    accountNames = accountNames,
                    autoAdded = true,
                    onReview = { onEditAutoPosted(item) },
                    onQuickAdd = { onConfirm(item) },
                    onIgnore = { onRemoveAutoPosted(item) }
                )
            }
            if (autoPostedCount > autoPosted.size) {
                item {
                    Text(
                        "Showing the latest ${autoPosted.size} of $autoPostedCount (all sources).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
        }

        if (pending.isNotEmpty()) {
            item {
                SectionHeader(
                    "Needs your input",
                    trailing = pendingCount.toString()
                )
            }
            items(pending, key = { it.id }) { item ->
                SmsReviewCard(
                    item = item,
                    accountNames = accountNames,
                    onReview = { onReview(item) },
                    onQuickAdd = { command -> onQuickAdd(item, command) },
                    onIgnore = { onIgnore(item) }
                )
            }
            if (pendingCount > pending.size) {
                item {
                    Text(
                        "Showing the latest ${pending.size} of $pendingCount (all sources). Review these to see more.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SourcesCard(
    email: GmailSync.Status,
    emailTransactions: Int,
    onEmailAuthorized: () -> Unit,
    onSyncEmail: () -> Unit,
    onDisconnectEmail: () -> Unit,
    notify: (String) -> Unit
) {
    val context = LocalContext.current
    var permissionTick by remember { mutableIntStateOf(0) }
    var deniedOnce by rememberSaveable { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permissionTick++ }

    val (hasRead, hasReceive) = remember(permissionTick) {
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        granted(Manifest.permission.READ_SMS) to granted(Manifest.permission.RECEIVE_SMS)
    }
    val mailListener = remember(permissionTick) { MailNotificationListener.isEnabled(context) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permissionTick++
        val readGranted = result[Manifest.permission.READ_SMS] == true ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        if (readGranted) SmsImportScheduler.startOrResume(context)
        if (result.values.any { !it }) deniedOnce = true
    }
    val requestSms = {
        val perms = mutableListOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
        if (android.os.Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        launcher.launch(perms.toTypedArray())
    }
    val openSettings = {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
    val openListenerSettings = {
        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) onEmailAuthorized() else notify("Gmail access was not granted")
    }
    val connectGmail = {
        Identity.getAuthorizationClient(context).authorize(GmailSync.request)
            .addOnSuccessListener { result ->
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    consent.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                } else onEmailAuthorized()
            }
            .addOnFailureListener { notify("Gmail sign-in failed: ${it.message}") }
        Unit
    }

    val workManager = remember { WorkManager.getInstance(context) }
    val workFlow = remember { workManager.getWorkInfosForUniqueWorkFlow(SmsImportWorker.UNIQUE_WORK_NAME) }
    val workInfos by workFlow.collectAsState(initial = emptyList())
    val active = workInfos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        ?: workInfos.firstOrNull { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
    val latest = active ?: workInfos.lastOrNull()
    val scanned = latest?.let {
        maxOf(it.progress.getLong(SmsImportWorker.KEY_SCANNED, 0L), it.outputData.getLong(SmsImportWorker.KEY_SCANNED, 0L))
    } ?: 0L
    val found = latest?.let {
        maxOf(it.progress.getLong(SmsImportWorker.KEY_INSERTED, 0L), it.outputData.getLong(SmsImportWorker.KEY_INSERTED, 0L))
    } ?: 0L
    val smsFailed = latest?.state == WorkInfo.State.FAILED
    val smsError = latest?.outputData?.getString(SmsImportWorker.KEY_ERROR)
    val smsRunning = active != null && hasRead

    FvCard {
        Text("SOURCES", style = EyebrowStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))

        SourceRow(
            icon = Icons.Rounded.Sms,
            title = "SMS",
            subtitle = when {
                !hasRead -> "Read bank, card and UPI alerts on this device"
                smsRunning -> "Scanning… $scanned checked · $found found"
                smsFailed -> smsError ?: "Scan stopped"
                scanned > 0 -> "$scanned checked · $found found"
                else -> "Inbox scanned"
            },
            connected = hasRead,
            live = hasReceive,
            running = smsRunning,
            error = smsFailed,
            action = when {
                !hasRead -> "Allow" to (if (deniedOnce) openSettings else requestSms)
                !hasReceive -> "Go live" to (if (deniedOnce) openSettings else requestSms)
                else -> "Sync" to { SmsImportScheduler.startOrResume(context) }
            },
            actionEnabled = !smsRunning
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 4.dp))

        SourceRow(
            icon = Icons.Rounded.Email,
            title = "Email",
            subtitle = when {
                !email.connected -> "Read-only Gmail bank and card alerts"
                email.needsReconnect -> "Permission expired — reconnect"
                email.inProgress -> "Scanning… ${email.lastScanned} checked · ${email.lastDetected} found"
                email.lastError != null -> email.lastError
                email.lastRunMillis == 0L -> "First sync pending"
                else -> "${email.totalScanned} checked · $emailTransactions found · ${dateTimeLabel(email.lastRunMillis)}"
            },
            connected = email.connected && !email.needsReconnect,
            live = mailListener,
            running = email.inProgress,
            error = email.lastError != null && !email.inProgress,
            action = when {
                !email.connected || email.needsReconnect -> "Connect" to connectGmail
                !mailListener -> "Go live" to openListenerSettings
                else -> "Sync" to onSyncEmail
            },
            onDisconnect = if (email.connected) onDisconnectEmail else null
        )

        Spacer(Modifier.height(6.dp))
        Text(
            "Processed on device · OTPs and chats are never saved · alerts that arrive by both SMS and email count once",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SourceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    connected: Boolean,
    live: Boolean,
    running: Boolean,
    error: Boolean,
    action: Pair<String, () -> Unit>,
    actionEnabled: Boolean = true,
    onDisconnect: (() -> Unit)? = null
) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            IconBadge(Visual(if (error) Icons.Rounded.Warning else icon, if (error) FvColors.Coral else FvColors.Mint))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Spacer(Modifier.width(8.dp))
                    when {
                        !connected -> Pill("Off", FvColors.Slate)
                        live -> Pill("Live", FvColors.Mint, icon = Icons.Rounded.Check)
                        else -> Pill("Periodic", FvColors.Amber)
                    }
                    Spacer(Modifier.weight(1f))
                    FilledTonalButton(
                        onClick = action.second,
                        enabled = actionEnabled,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        modifier = Modifier.height(34.dp)
                    ) { Text(action.first, maxLines = 1, softWrap = false) }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error) FvColors.Coral else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onDisconnect != null) {
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.MoreVert, contentDescription = "More", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Disconnect") }, onClick = { menu = false; onDisconnect() })
                    }
                }
            }
        }
        if (running) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
        }
    }
}

@Composable
private fun PrivacyPoint(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = FvColors.Mint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SmsReviewCard(
    item: SmsObservationEntity,
    accountNames: Map<String, String>,
    autoAdded: Boolean = false,
    onReview: () -> Unit,
    onQuickAdd: (TransactionCommand) -> Unit,
    onIgnore: () -> Unit
) {
    val details = remember(item.id, item.body) { smsDetails(item) }
    val draft = remember(item, details) { smsDraft(item, details) }
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }

    val typeLabel = when (draft.type) {
        TransactionCommand.Type.EXPENSE -> "Expense"
        TransactionCommand.Type.INCOME -> "Income"
        TransactionCommand.Type.TRANSFER -> "Transfer"
        TransactionCommand.Type.REFUND -> "Refund"
    }
    val typeColor = typeColor(draft.type.name)
    val sign = when (draft.type) {
        TransactionCommand.Type.EXPENSE -> "−"
        TransactionCommand.Type.INCOME, TransactionCommand.Type.REFUND -> "+"
        TransactionCommand.Type.TRANSFER -> ""
    }
    val visual = when (draft.type) {
        TransactionCommand.Type.EXPENSE, TransactionCommand.Type.REFUND -> categoryVisual(draft.expenseCategoryId)
        TransactionCommand.Type.INCOME -> categoryVisual(draft.incomeCategoryId)
        TransactionCommand.Type.TRANSFER -> accountVisual(draft.toAccountId)
    }
    val suggestion = when (draft.type) {
        TransactionCommand.Type.EXPENSE, TransactionCommand.Type.REFUND -> listOfNotNull(
            accountNames[draft.expenseCategoryId], accountNames[draft.fromAccountId]
        )
        TransactionCommand.Type.INCOME -> listOfNotNull(
            accountNames[draft.incomeCategoryId], accountNames[draft.fromAccountId]
        )
        TransactionCommand.Type.TRANSFER -> listOfNotNull(
            "${accountNames[draft.fromAccountId] ?: "?"} → ${accountNames[draft.toAccountId] ?: "?"}"
        )
    }

    FvCard(contentPadding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(visual)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    draft.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${prettySender(item.sender)} · ${dateTimeLabel(item.receivedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "$sign${money(item.suggestedAmountMinor)}",
                style = MaterialTheme.typography.titleMedium,
                color = typeColor
            )
        }

        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (autoAdded) Pill("In ledger", FvColors.Mint, icon = Icons.Rounded.Check)
            Pill(typeLabel, typeColor)
            suggestion.forEach { Pill(it, MaterialTheme.colorScheme.onSurfaceVariant) }
            if (item.confidence < 70) Pill("Check details", FvColors.Amber, icon = Icons.Rounded.Info)
        }

        Spacer(Modifier.height(10.dp))
        Text(
            details.body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable { expanded = !expanded }
                .padding(12.dp)
                .animateContentSize()
        )

        if (item.manualOnly) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.Warning, null, tint = FvColors.Amber, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(item.reviewNote, style = MaterialTheme.typography.bodySmall, color = FvColors.Amber)
            }
        }

        Spacer(Modifier.height(12.dp))
        // Buttons share the row width so they fit narrow screens / large font sizes (e.g. Galaxy S21 FE).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val compact = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
            if (autoAdded) {
                TextButton(onClick = onIgnore, contentPadding = compact) {
                    ButtonLabel("Remove", color = MaterialTheme.colorScheme.error)
                }
                OutlinedButton(onClick = onReview, modifier = Modifier.weight(1f), contentPadding = compact) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    ButtonLabel("Edit")
                }
                Button(
                    onClick = { onQuickAdd(TransactionCommand("", 0, TransactionCommand.Type.EXPENSE)) },
                    modifier = Modifier.weight(1.4f),
                    contentPadding = compact
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    ButtonLabel("Looks good")
                }
                return@Row
            }
            TextButton(onClick = onIgnore, contentPadding = compact) { ButtonLabel("Ignore") }
            if (!item.manualOnly) {
                OutlinedButton(onClick = onReview, modifier = Modifier.weight(1f), contentPadding = compact) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    ButtonLabel("Edit")
                }
                Button(
                    onClick = { draftToCommand(draft)?.let(onQuickAdd) },
                    modifier = Modifier.weight(1f),
                    contentPadding = compact
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    ButtonLabel("Add")
                }
            }
        }
    }
}

@Composable
private fun ButtonLabel(text: String, color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified) {
    Text(text, color = color, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
}

/** Header shown above the form when reviewing an SMS in the bottom sheet. */
@Composable
fun SmsReviewHeader(item: SmsObservationEntity, details: SmsDetails) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (item.sender.startsWith("EMAIL:")) Icons.Rounded.Email else Icons.Rounded.Sms, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${prettySender(item.sender)} · ${dateTimeLabel(item.receivedAt)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(details.body, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(item.reviewNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}
