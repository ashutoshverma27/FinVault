package com.finvault.app.backup

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/** Writes the local backup in the background after the user leaves the app. */
class LocalBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result =
        runCatching { LocalBackupStore.backup(applicationContext) }
            .fold({ Result.success() }, { if (runAttemptCount < 2) Result.retry() else Result.failure() })

    companion object {
        fun runIfDue(context: Context) {
            if (!LocalBackupStore.due(context)) return
            WorkManager.getInstance(context).enqueueUniqueWork(
                "finvault_local_backup",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LocalBackupWorker>().build()
            )
        }
    }
}
