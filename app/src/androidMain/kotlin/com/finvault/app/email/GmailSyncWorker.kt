package com.finvault.app.email

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * Two modes:
 *  - RECENT: one quick look at the newest mail (triggered by a Gmail notification,
 *    a bank SMS, app open, or the 15-minute periodic job) — near-instant detection.
 *  - FULL: recent check, then the history backlog in the foreground until it's done.
 */
class GmailSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext)

    override suspend fun doWork(): Result =
        try {
            GmailSync.syncRecent(applicationContext)
            if (inputData.getString(KEY_MODE) != MODE_RECENT) {
                // Foreground keeps Android from deferring / killing the long history scan.
                runCatching { setForeground(foregroundInfo(applicationContext)) }
                val result = GmailSync.sync(applicationContext, budgetMillis = 45 * 60_000L)
                if (result.more) enqueueContinuation(applicationContext)
            }
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Stopped by the system. Progress is saved; pick up again soon.
            enqueueContinuation(applicationContext)
            throw e
        } catch (e: Exception) {
            GmailSync.recordError(applicationContext, e)
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }

    companion object {
        private const val PERIODIC = "finvault_gmail_sync"
        private const val NOW = "finvault_gmail_sync_now"
        private const val RECENT = "finvault_gmail_sync_recent"
        private const val CONTINUE = "finvault_gmail_sync_continue"
        private const val KEY_MODE = "mode"
        private const val MODE_RECENT = "recent"
        private const val MODE_FULL = "full"
        private const val CHANNEL = "gmail_sync"
        private const val NOTIFICATION_ID = 4107

        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(context: Context) {
            if (!GmailSync.isConnected(context)) return
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<GmailSyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(network)
                    .setInputData(workDataOf(KEY_MODE to MODE_FULL))
                    .build()
            )
            // Resume an unfinished history scan (e.g. after a reboot or app update).
            if (GmailSync.status(context).inProgress) enqueueContinuation(context)
        }

        /** Full sync, user-initiated. */
        fun syncNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NOW, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<GmailSyncWorker>()
                    .setConstraints(network)
                    .setInputData(workDataOf(KEY_MODE to MODE_FULL))
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()
            )
        }

        /** Quick check for just-arrived mail. Cheap; safe to call often. */
        fun syncRecent(context: Context) {
            if (!GmailSync.isConnected(context)) return
            WorkManager.getInstance(context).enqueueUniqueWork(
                RECENT, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<GmailSyncWorker>()
                    .setConstraints(network)
                    .setInputData(workDataOf(KEY_MODE to MODE_RECENT))
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()
            )
        }

        fun enqueueContinuation(context: Context) {
            // APPEND_OR_REPLACE: chain after the running continuation instead of cancelling it.
            WorkManager.getInstance(context).enqueueUniqueWork(
                CONTINUE, ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<GmailSyncWorker>()
                    .setConstraints(network)
                    .setInputData(workDataOf(KEY_MODE to MODE_FULL))
                    .setInitialDelay(5, TimeUnit.SECONDS)
                    .build()
            )
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context)
            listOf(CONTINUE, PERIODIC, NOW, RECENT).forEach { wm.cancelUniqueWork(it) }
        }

        @android.annotation.SuppressLint("SpecifyForegroundServiceType")
        private fun foregroundInfo(context: Context): ForegroundInfo {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Email sync", NotificationManager.IMPORTANCE_MIN)
                )
            }
            val scanned = GmailSync.status(context).lastScanned
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Scanning email for transactions")
                .setContentText(if (scanned > 0) "$scanned emails checked" else "Starting…")
                .setOngoing(true)
                .setSilent(true)
                .build()
            return if (Build.VERSION.SDK_INT >= 29) {
                ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }
}
