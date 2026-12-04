package com.finvault.app.backup

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.room.useWriterConnection
import com.finvault.app.data.local.FinVaultDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted copy of the whole database in the shared Documents/FinVault folder, which
 * stays after the app is uninstalled. Local only: nothing is uploaded.
 *
 * File: "FVB1" | salt(16) | iterations(4) | iv(12) | AES-256-GCM(gzip(SQLite file)), header as AAD.
 * The key comes from the user's password (PBKDF2); it is kept for automatic backups,
 * wrapped by an Android Keystore key, so the password itself is never stored.
 */
object LocalBackupStore {
    private const val FOLDER = "FinVault"
    private const val KEEP = 3
    private const val ITERATIONS = 210_000
    private const val MIN_GAP_MS = 30L * 60 * 1000
    private val MAGIC = "FVB1".toByteArray()
    private const val KEYSTORE_ALIAS = "finvault_local_backup"
    private const val PREFS = "local_backup_secret"

    fun isEnabled(context: Context): Boolean = prefs(context).contains("key")

    fun lastBackupMillis(context: Context): Long = prefs(context).getLong("last", 0L)

    fun due(context: Context): Boolean =
        isEnabled(context) && System.currentTimeMillis() - lastBackupMillis(context) >= MIN_GAP_MS

    suspend fun enable(context: Context, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            saveKey(context, salt, deriveKey(password, salt, ITERATIONS))
            backup(context)
        }.onFailure { prefs(context).edit().clear().apply() }
    }

    /** Writes a new backup file and keeps the newest [KEEP] this install made. */
    suspend fun backup(context: Context) = withContext(Dispatchers.IO) {
        val (salt, key) = loadKey(context) ?: error("Local backup is not set up")
        val snapshot = File(context.cacheDir, "backup-snapshot.db")
        snapshot.delete()
        FinVaultDatabase.getInstance().useWriterConnection { c ->
            c.usePrepared("VACUUM INTO ?") { it.bindText(1, snapshot.absolutePath); it.step() }
        }
        val plain = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(snapshot.readBytes()) } }.toByteArray()
        snapshot.delete()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val header = ByteBuffer.allocate(MAGIC.size + 16 + 4 + 12).put(MAGIC).put(salt).putInt(ITERATIONS).put(iv).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            updateAAD(header)
        }
        write(context, "FinVault-backup-" + SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date()) + ".fvb", header + cipher.doFinal(plain))
        prefs(context).edit().putLong("last", System.currentTimeMillis()).apply()
    }

    suspend fun restore(context: Context, file: ByteArray, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.size > 36 && file.copyOfRange(0, 4).contentEquals(MAGIC)) { "This isn't a FinVault backup file" }
            val buffer = ByteBuffer.wrap(file)
            buffer.position(4)
            val salt = ByteArray(16).also { buffer.get(it) }
            val iterations = buffer.int
            val iv = ByteArray(12).also { buffer.get(it) }
            val key = deriveKey(password, salt, iterations)
            val plain = try {
                Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                    updateAAD(file, 0, 36)
                    doFinal(file, 36, file.size - 36)
                }
            } catch (_: javax.crypto.AEADBadTagException) {
                throw IllegalArgumentException("Wrong backup password")
            }
            val db = GZIPInputStream(ByteArrayInputStream(plain)).use { it.readBytes() }
            require(db.size > 100 && String(db, 0, 15) == "SQLite format 3") { "The backup file is damaged" }
            val version = ByteBuffer.wrap(db, 60, 4).int
            require(version <= FinVaultDatabase.VERSION) { "This backup is from a newer FinVault. Update the app first." }

            val target = context.getDatabasePath("finvault.db")
            val temp = File(target.parentFile, "finvault.db.restore").apply { writeBytes(db) }
            FinVaultDatabase.getInstance().close()
            listOf("", "-wal", "-shm", "-journal").forEach { File(target.path + it).delete() }
            check(temp.renameTo(target)) { "Could not restore the backup" }
            saveKey(context, salt, key)
            restart(context)
        }
    }

    private fun write(context: Context, name: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val path = Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER + "/"
            val own = mutableListOf<Pair<Long, String>>()
            resolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'FinVault-backup-%'",
                arrayOf(path),
                "${MediaStore.MediaColumns.DISPLAY_NAME} DESC"
            )?.use { c -> while (c.moveToNext()) own += c.getLong(0) to c.getString(1) }
            val uri = resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            }) ?: error("Could not create the backup file")
            resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("Could not write the backup file")
            own.filter { it.second != name }.drop(KEEP - 1).forEach {
                runCatching { resolver.delete(ContentUris.withAppendedId(collection, it.first), null, null) }
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), FOLDER).apply { mkdirs() }
            File(dir, name).writeBytes(bytes)
            dir.listFiles { f -> f.name.startsWith("FinVault-backup-") && f.name != name }
                ?.sortedByDescending { it.name }?.drop(KEEP - 1)?.forEach { it.delete() }
        }
    }

    private fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKey {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(raw, "AES")
    }

    private fun saveKey(context: Context, salt: ByteArray, key: SecretKey) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, deviceKey()) }
        val wrapped = cipher.iv + cipher.doFinal(key.encoded)
        prefs(context).edit()
            .putString("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("key", Base64.encodeToString(wrapped, Base64.NO_WRAP))
            .commit()
    }

    private fun loadKey(context: Context): Pair<ByteArray, SecretKey>? {
        val p = prefs(context)
        val salt = p.getString("salt", null) ?: return null
        val wrapped = Base64.decode(p.getString("key", null) ?: return null, Base64.NO_WRAP)
        val raw = runCatching {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, deviceKey(), GCMParameterSpec(128, wrapped, 0, 12))
                doFinal(wrapped, 12, wrapped.size - 12)
            }
        }.getOrElse { p.edit().clear().apply(); return null }
        return Base64.decode(salt, Base64.NO_WRAP) to SecretKeySpec(raw, "AES")
    }

    private fun deviceKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
