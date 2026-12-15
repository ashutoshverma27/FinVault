package com.finvault.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.finvault.app.sms.SmsImportScheduler
import com.finvault.app.ui.SmsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val viewModel: FinanceViewModel by viewModels()
    private val emailViewModel: com.finvault.app.email.EmailViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        com.finvault.app.invest.PriceUpdateWorker.schedule(this)
        if (Features.AUTO_IMPORT) com.finvault.app.email.GmailSyncWorker.schedule(this)
        setContent {
            App(inbox = { args -> Inbox(viewModel, emailViewModel, args) })
        }
        lifecycleScope.launch {
            delay(1_200)
            withContext(Dispatchers.IO) {
                com.finvault.app.debug.EmulatorDemoData.seedIfEmpty(this@MainActivity)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        com.finvault.app.backup.LocalBackupWorker.runIfDue(this)
    }

    override fun onStart() {
        super.onStart()
        if (!Features.AUTO_IMPORT) return
        // One history: a rescan of either source rescans both.
        com.finvault.app.sms.ScanCoordinator.alignVersions(this)
        // Catch up on any SMS that arrived while the live receiver couldn't run.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            SmsImportScheduler.startOrResume(this)
        }
        com.finvault.app.email.GmailSyncWorker.syncRecent(this)
        if (com.finvault.app.email.GmailSync.needsFullSync(this)) com.finvault.app.email.GmailSyncWorker.syncNow(this)
    }
}

/** Android-only Inbox tab: SMS and email alerts to review. */
@androidx.compose.runtime.Composable
private fun Inbox(
    viewModel: FinanceViewModel,
    emailViewModel: com.finvault.app.email.EmailViewModel,
    args: InboxArgs
) {
    val emailStatus by emailViewModel.status.collectAsStateWithLifecycle()
    val emails by emailViewModel.emails.collectAsStateWithLifecycle()
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val pendingSms by viewModel.pendingSms.collectAsStateWithLifecycle()
    val pendingSmsCount by viewModel.pendingSmsCount.collectAsStateWithLifecycle()
    val autoPostedSms by viewModel.autoPostedSms.collectAsStateWithLifecycle()
    val autoPostedSmsCount by viewModel.autoPostedSmsCount.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    fun notify(message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) =
        args.notify(message, actionLabel, onAction)

    SmsScreen(
        pending = pendingSms,
        pendingCount = pendingSmsCount,
        autoPosted = autoPostedSms,
        autoPostedCount = autoPostedSmsCount,
        accounts = accounts,
        contentPadding = args.contentPadding,
        onReview = args.onReview,
        onQuickAdd = { item, command ->
            viewModel.approveSms(item.id, command) { result ->
                result.onSuccess { notify("Added “${command.title}” to your ledger") }
                    .onFailure { notify(it.message ?: "Could not add transaction") }
            }
        },
        onIgnore = args.onIgnore,
        onConfirm = { viewModel.confirmSms(it.id) },
        onConfirmAll = {
            viewModel.confirmAllAutoPosted()
            notify("Marked $autoPostedSmsCount transactions as checked")
        },
        onEditAutoPosted = args.onEditAutoPosted,
        onRemoveAutoPosted = { item ->
            viewModel.removeSmsTransaction(item.id) { result ->
                result.onSuccess {
                    notify("Transaction removed", "Undo") { viewModel.restoreRemovedSms(item.id) }
                }.onFailure { notify(it.message ?: "Could not remove transaction") }
            }
        },
        emailStatus = emailStatus,
        emailTransactions = emails.size,
        onEmailAuthorized = {
            emailViewModel.onAuthorized()
            notify("Gmail connected. Looking for transaction emails…")
        },
        onSyncEmail = {
            com.finvault.app.sms.ScanCoordinator.syncAll(appContext)
            notify("Syncing Gmail…")
        },
        onDisconnectEmail = emailViewModel::disconnect,
        notify = { notify(it) }
    )
}
