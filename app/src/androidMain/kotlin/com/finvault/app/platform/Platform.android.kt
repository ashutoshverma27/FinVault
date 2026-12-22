package com.finvault.app.platform

import android.annotation.SuppressLint
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.finvault.app.data.local.DebugSchemaReconciler
import com.finvault.app.data.local.FinVaultDatabase
import kotlinx.coroutines.runBlocking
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
    DebugSchemaReconciler.prepare(context, "finvault.db") { ref ->
        val db = Room.databaseBuilder<FinVaultDatabase>(context, ref.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .build()
        runBlocking { db.useWriterConnection { } }
        db.close()
    }
    return Room.databaseBuilder<FinVaultDatabase>(context, context.getDatabasePath("finvault.db").absolutePath)
}

actual fun pdfText(bytes: ByteArray, password: String): String {
    PDFBoxResourceLoader.init(AndroidPlatform.context)
    val document = try {
        PDDocument.load(bytes, password)
    } catch (_: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
        throw PdfPasswordException()
    }
    return document.use { PDFTextStripper().getText(it) }
}

@Composable
actual fun rememberPdfPicker(onPicked: (ByteArray?) -> Unit): () -> Unit {
    return rememberFilePicker(arrayOf("application/pdf"), onPicked)
}

@Composable
actual fun rememberReportPicker(onPicked: (ByteArray?) -> Unit): () -> Unit =
    rememberFilePicker(arrayOf("application/pdf", "text/*", "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/csv"), onPicked, limited = true)

@Composable
private fun rememberFilePicker(types: Array<String>, onPicked: (ByteArray?) -> Unit, limited: Boolean = false): () -> Unit {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                uri?.let {
                    runCatching {
                        context.contentResolver.openInputStream(it)?.use { input ->
                            if (!limited) return@use input.readBytes()
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > 20_000_000) return@use ByteArray(0)
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    }.getOrNull()
                }
            }
            onPicked(bytes)
        }
    }
    return { launcher.launch(types) }
}

@Composable
actual fun rememberBackupPicker(onPicked: (ByteArray?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(OpenInBackupFolder()) { uri ->
        onPicked(uri?.let { runCatching { context.contentResolver.openInputStream(it)?.use { s -> s.readBytes() } }.getOrNull() })
    }
    return { launcher.launch(arrayOf("*/*")) }
}

/** System file picker that opens in Documents/FinVault where the backups are. */
private class OpenInBackupFolder : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): android.content.Intent =
        super.createIntent(context, input).putExtra(
            android.provider.DocumentsContract.EXTRA_INITIAL_URI,
            android.provider.DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:" + android.os.Environment.DIRECTORY_DOCUMENTS + "/FinVault"
            )
        )
}

@Composable
actual fun rememberBackupPermission(): ((Boolean) -> Unit) -> Unit {
    val context = LocalContext.current
    val pending = androidx.compose.runtime.remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pending[0]?.invoke(granted)
        pending[0] = null
    }
    return { callback ->
        val permission = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q ||
            androidx.core.content.ContextCompat.checkSelfPermission(context, permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) callback(true)
        else { pending[0] = callback; launcher.launch(permission) }
    }
}
