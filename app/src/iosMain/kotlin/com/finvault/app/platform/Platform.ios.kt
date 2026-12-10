package com.finvault.app.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.room.Room
import androidx.room.RoomDatabase
import com.finvault.app.data.local.FinVaultDatabase
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.PDFKit.PDFDocument
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypePDF
import platform.darwin.NSObject
import platform.posix.memcpy

actual fun keyValueStore(name: String): KeyValueStore {
    val defaults = NSUserDefaults(suiteName = name)
    return object : KeyValueStore {
        override fun getInt(key: String, default: Int) =
            if (defaults.objectForKey(key) == null) default else defaults.integerForKey(key).toInt()
        override fun putInt(key: String, value: Int) = defaults.setInteger(value.toLong(), forKey = key)
        override fun getLong(key: String, default: Long) =
            if (defaults.objectForKey(key) == null) default else defaults.integerForKey(key)
        override fun putLong(key: String, value: Long) = defaults.setInteger(value, forKey = key)
        override fun getString(key: String): String? = defaults.stringForKey(key)
        override fun putString(key: String, value: String) = defaults.setObject(value, forKey = key)
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun databaseBuilder(): RoomDatabase.Builder<FinVaultDatabase> {
    val dir = NSFileManager.defaultManager.URLForDirectory(
        directory = NSDocumentDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null
    )
    return Room.databaseBuilder<FinVaultDatabase>(name = requireNotNull(dir?.path) + "/finvault.db")
}

@OptIn(ExperimentalForeignApi::class)
actual fun pdfText(bytes: ByteArray, password: String): String {
    require(bytes.isNotEmpty()) { "Could not open the file." }
    val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    val document = PDFDocument(data = data)
    if (document.isLocked && (password.isEmpty() || !document.unlockWithPassword(password))) throw PdfPasswordException()
    return document.string ?: error("Could not read text from this PDF.")
}

@Composable
actual fun rememberPdfPicker(onPicked: (ByteArray?) -> Unit): () -> Unit = rememberDocumentPicker(listOf(UTTypePDF), onPicked)

@Composable
actual fun rememberBackupPicker(onPicked: (ByteArray?) -> Unit): () -> Unit = rememberDocumentPicker(listOf(UTTypeData), onPicked)

/** iOS needs no storage permission (local backup isn't offered there yet). */
@Composable
actual fun rememberBackupPermission(): ((Boolean) -> Unit) -> Unit = { it(true) }

@Composable
private fun rememberDocumentPicker(types: List<*>, onPicked: (ByteArray?) -> Unit): () -> Unit {
    val delegate = remember { PdfPickerDelegate() }
    delegate.onPicked = onPicked
    return {
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = types, asCopy = true)
        picker.delegate = delegate
        UIApplication.sharedApplication.keyWindow?.rootViewController
            ?.presentViewController(picker, animated = true, completion = null)
    }
}

private class PdfPickerDelegate : NSObject(), UIDocumentPickerDelegateProtocol {
    var onPicked: (ByteArray?) -> Unit = {}

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        onPicked((didPickDocumentsAtURLs.firstOrNull() as? NSURL)?.let(::readBytes))
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = onPicked(null)
}

@OptIn(ExperimentalForeignApi::class)
private fun readBytes(url: NSURL): ByteArray? {
    val access = url.startAccessingSecurityScopedResource()
    try {
        val data = NSData.dataWithContentsOfURL(url) ?: return null
        val size = data.length.toInt()
        if (size == 0) return ByteArray(0)
        return ByteArray(size).apply { usePinned { memcpy(it.addressOf(0), data.bytes, data.length) } }
    } finally {
        if (access) url.stopAccessingSecurityScopedResource()
    }
}
