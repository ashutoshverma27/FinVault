package com.finvault.app

import android.app.Application
import com.finvault.app.email.GmailSync
import com.finvault.app.email.GmailSyncWorker
import com.finvault.app.platform.AndroidPlatform
import com.finvault.app.platform.Platform
import com.finvault.app.platform.PlatformHooks
import com.finvault.app.sms.SmsBodyCrypto
import com.finvault.app.sms.SmsInboxImporter

class FinVaultApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AndroidPlatform.context = this
        val app = this
        Platform.hooks = object : PlatformHooks {
            override fun decryptSms(body: String) = SmsBodyCrypto.decrypt(body)
            override fun enqueueFullSmsImport() = SmsInboxImporter.enqueueFullImport(app)
            override fun onTrackingStartChosen() {
                com.finvault.app.sms.SmsImportWorker.resetForTrackingStart(app)
                com.finvault.app.sms.SmsImportScheduler.restart(app)
                GmailSync.resetForTrackingStart(app)
                if (GmailSync.isConnected(app)) GmailSyncWorker.syncNow(app)
            }
            override fun gmailConnected() = GmailSync.isConnected(app)
            override fun gmailConnect() {
                GmailSync.markConnected(app)
                GmailSyncWorker.schedule(app)
                GmailSyncWorker.syncNow(app)
            }
            override fun gmailSyncNow() = GmailSyncWorker.syncNow(app)
            override fun gmailDisconnect() {
                GmailSyncWorker.cancel(app)
                GmailSync.disconnect(app)
            }
            override fun localBackupSupported() = true
            override fun localBackupEnabled() = com.finvault.app.backup.LocalBackupStore.isEnabled(app)
            override suspend fun enableLocalBackup(password: String) =
                com.finvault.app.backup.LocalBackupStore.enable(app, password)
            override suspend fun restoreLocalBackup(file: ByteArray, password: String) =
                com.finvault.app.backup.LocalBackupStore.restore(app, file, password)
        }
    }
}
