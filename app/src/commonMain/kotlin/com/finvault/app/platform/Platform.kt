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

/** Returns a launcher that opens the system file picker for a PDF; null bytes if cancelled. */
@Composable
expect fun rememberPdfPicker(onPicked: (ByteArray?) -> Unit): () -> Unit

/** Features only one platform has (SMS reading, Gmail). Defaults do nothing. */
interface PlatformHooks {
    fun decryptSms(body: String): String = body
    fun enqueueFullSmsImport() {}
    fun gmailConnected(): Boolean = false
    fun gmailConnect() {}
    fun gmailSyncNow() {}
    fun gmailDisconnect() {}
}

object Platform {
    var hooks: PlatformHooks = object : PlatformHooks {}
}
