package com.finvault.app.platform

import androidx.compose.runtime.Composable
import androidx.room.RoomDatabase
import com.finvault.app.data.local.FinVaultDatabase

interface KeyValueStore {
    fun getInt(key: String, default: Int): Int
    fun putInt(key: String, value: Int)
    fun getLong(key: String, default: Long): Long
    fun putLong(key: String, value: Long)
}

expect fun keyValueStore(name: String): KeyValueStore

expect fun databaseBuilder(): RoomDatabase.Builder<FinVaultDatabase>

/** Text of a (usually password protected) PDF. */
expect fun pdfText(bytes: ByteArray, password: String): String

class PdfPasswordException : IllegalArgumentException("Wrong CAS password")

/** Returns a launcher that opens the system file picker for a PDF; null bytes if cancelled. */
@Composable
expect fun rememberPdfPicker(onPicked: (ByteArray?) -> Unit): () -> Unit

@Composable
expect fun rememberReportPicker(onPicked: (ByteArray?) -> Unit): () -> Unit

/** Features only one platform has (SMS reading, Gmail). Defaults do nothing. */
interface PlatformHooks {
    fun decryptSms(body: String): String = body
    fun enqueueFullSmsImport() {}
    /** After the one-time tracking start is saved, rescan SMS and mail from that date. */
    fun onTrackingStartChosen() {}
    fun gmailConnected(): Boolean = false
    fun gmailConnect() {}
    fun gmailSyncNow() {}
    fun gmailDisconnect() {}

    /** Local backup file in the phone's shared Documents/FinVault folder (survives uninstall). */
    fun localBackupSupported(): Boolean = false
    fun localBackupEnabled(): Boolean = false
    /** Saves the password (wrapped by the device key store) and writes the first backup. */
    suspend fun enableLocalBackup(password: String): Result<Unit> = Result.failure(UnsupportedOperationException())
    /** Replaces all data with the backup and restarts the app. */
    suspend fun restoreLocalBackup(file: ByteArray, password: String): Result<Unit> = Result.failure(UnsupportedOperationException())
}

/** Opens the system picker in Documents/FinVault for a backup file; null if cancelled. */
@Composable
expect fun rememberBackupPicker(onPicked: (ByteArray?) -> Unit): () -> Unit

/** Asks for storage access where the OS needs it (Android 9 and older); calls back with the result. */
@Composable
expect fun rememberBackupPermission(): ((Boolean) -> Unit) -> Unit

object Platform {
    var hooks: PlatformHooks = object : PlatformHooks {}
}
