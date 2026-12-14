package com.finvault.app.platform

import android.annotation.SuppressLint
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.useWriterConnection
import com.finvault.app.data.local.FinVaultDatabase
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper

@SuppressLint("StaticFieldLeak")
object AndroidPlatform {
    lateinit var context: Context
}

actual fun keyValueStore(name: String): KeyValueStore {
    val prefs = AndroidPlatform.context.getSharedPreferences(name, Context.MODE_PRIVATE)
    return object : KeyValueStore {
        override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
        override fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()
        override fun getLong(key: String, default: Long) = prefs.getLong(key, default)
        override fun putLong(key: String, value: Long) = prefs.edit().putLong(key, value).apply()
    }
}

actual fun databaseBuilder(): RoomDatabase.Builder<FinVaultDatabase> {
    val context = AndroidPlatform.context
    com.finvault.app.data.local.DebugSchemaReconciler.prepare(context, "finvault.db") { ref ->
        val refDb = Room.databaseBuilder<FinVaultDatabase>(context, ref.absolutePath)
            .setDriver(androidx.sqlite.driver.bundled.BundledSQLiteDriver())
            .build()
        try {
            kotlinx.coroutines.runBlocking { refDb.useWriterConnection { } }
        } finally {
            refDb.close()
        }
    }
    return Room.databaseBuilder<FinVaultDatabase>(context, context.getDatabasePath("finvault.db").absolutePath)
}

actual fun pdfText(bytes: ByteArray, password: String): String {
    PDFBoxResourceLoader.init(AndroidPlatform.context)
    val document = try {
        PDDocument.load(bytes, password)
    } catch (_: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
        throw IllegalArgumentException("Wrong CAS password")
    }
    return document.use { PDFTextStripper().getText(it) }
}

@Composable
actual fun rememberPdfPicker(onPicked: (ByteArray?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        onPicked(uri?.let { runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull() })
    }
    return { launcher.launch(arrayOf("application/pdf")) }
}
