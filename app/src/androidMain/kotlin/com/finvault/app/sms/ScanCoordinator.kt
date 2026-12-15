package com.finvault.app.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.finvault.app.email.GmailSync
import com.finvault.app.email.GmailSyncWorker

/**
 * SMS and email are one history. Whenever either is scanned again (the user taps Sync, or a parser change
 * means old messages must be read with new rules) both are scanned, so neither source lags the other.
 */
object ScanCoordinator {

    private const val PREFS = "finvault_scan_epoch"
    private const val KEY_EPOCH = "epoch"

    private fun canReadSms(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    /** Scans SMS (if allowed) and email (if connected). */
    fun syncAll(context: Context) {
        val app = context.applicationContext
        if (canReadSms(app)) SmsImportScheduler.startOrResume(app)
        if (GmailSync.isConnected(app)) GmailSyncWorker.syncNow(app)
    }

    /**
     * When the SMS scan version or the email sync / parser version moved on since this was last checked
     * (or one of them is already behind), restarts the history scan of both. Runs once per change.
     */
    fun alignVersions(context: Context) {
        val app = context.applicationContext
        val epoch = "sms${SmsImportWorker.SCAN_VERSION}-mail${GmailSync.SYNC_VERSION_CODE}-${GmailSync.PARSER_VERSION_CODE}"
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_EPOCH, null)
        val behind = SmsImportWorker.isBehind(app) || GmailSync.isBehind(app)
        if (stored == epoch) return // already handled for this version; the workers are catching up
        if (stored != null || behind) {
            if (canReadSms(app)) SmsImportWorker.requestRescan(app)
            if (GmailSync.isConnected(app)) GmailSync.requestRescan(app)
        }
        prefs.edit().putString(KEY_EPOCH, epoch).apply()
    }
}
