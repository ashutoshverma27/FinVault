package com.finvault.app.data.local

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Debug-only, Liquibase-style schema sync so switching git branches never crashes Room.
 *
 * Before Room opens the database it builds a throw-away reference database from the current
 * build's own schema, then makes the on-device file match it: missing tables/columns are added,
 * columns this branch doesn't know about are parked in `_shadow_<table>` (and restored when you
 * switch back), tables from other branches are left alone, and Room's version + identity hash
 * are updated. Plain forward upgrades on a never-reconciled file still use the real migrations.
 */
object DebugSchemaReconciler {
    private const val TAG = "SchemaReconciler"
    private const val MARKER = "_fv_reconciled"

    private class Col(val name: String, val type: String, val notNull: Boolean, val dflt: String?, val pk: Int)

    fun prepare(context: Context, dbName: String, buildReference: (File) -> Unit) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val refName = "$dbName.ref"
        try {
            val target = context.getDatabasePath(dbName)
            val fresh = !target.exists()
            if (fresh && !isEmulator()) return
            context.deleteDatabase(refName)
            target.parentFile?.mkdirs()
            val refFile = context.getDatabasePath(refName)
            buildReference(refFile)
            val ref = SQLiteDatabase.openDatabase(refFile.path, null, SQLiteDatabase.OPEN_READWRITE)
            val actual = SQLiteDatabase.openOrCreateDatabase(target, null)
            try {
                val changed = reconcile(actual, ref, fresh)
                if (fresh && changed) DebugSeedData.seed(actual)
            } finally {
                actual.close()
                ref.close()
                context.deleteDatabase(refName)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Debug schema reconcile failed; Room will open the file as-is", t)
        }
    }

    private fun isEmulator(): Boolean =
        Build.FINGERPRINT.startsWith("generic") || Build.FINGERPRINT.contains("emulator") ||
            Build.MODEL.contains("Emulator") || Build.MODEL.contains("sdk_gphone") ||
            Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish")

    private fun reconcile(actual: SQLiteDatabase, ref: SQLiteDatabase, fresh: Boolean): Boolean {
        val refVersion = ref.version
        val refHash = identityHash(ref)
        val marked = tableExists(actual, MARKER)
        if (!fresh) {
            if (actual.version < refVersion && !marked) return false
            if (actual.version == refVersion && identityHash(actual) == refHash) return false
        }
        val from = actual.version
        val log = mutableListOf<String>()
        actual.setForeignKeyConstraintsEnabled(false)
        actual.beginTransaction()
        try {
            val tables = ref.rawQuery(
                "SELECT name, sql FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
                    "AND name NOT IN ('room_master_table','android_metadata')", null
            ).use { c -> generateSequence { if (c.moveToNext()) c.getString(0) to c.getString(1) else null }.toList() }
            for ((table, sql) in tables) {
                if (columns(actual, table).isEmpty()) {
                    actual.execSQL(sql)
                    createIndexes(actual, ref, table)
                    log += "created $table"
                } else if (signature(actual, table) != signature(ref, table)) {
                    rebuild(actual, ref, table, sql)
                    log += "rebuilt $table"
                }
            }
            actual.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
            actual.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES (42, ?)", arrayOf(refHash))
            actual.execSQL("CREATE TABLE IF NOT EXISTS $MARKER (id INTEGER PRIMARY KEY, at INTEGER)")
            actual.execSQL("INSERT OR REPLACE INTO $MARKER (id, at) VALUES (1, ${System.currentTimeMillis()})")
            actual.setTransactionSuccessful()
        } finally {
            actual.endTransaction()
        }
        actual.version = refVersion
        Log.i(TAG, "Reconciled DB v$from -> v$refVersion: ${log.ifEmpty { listOf("no table changes") }}")
        return true
    }

    private fun identityHash(db: SQLiteDatabase): String? =
        if (!tableExists(db, "room_master_table")) null
        else db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null)
            .use { if (it.moveToFirst()) it.getString(0) else null }

    private fun tableExists(db: SQLiteDatabase, name: String): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name = ?", arrayOf(name)).use { it.moveToFirst() }

    private fun columns(db: SQLiteDatabase, table: String): List<Col> =
        db.rawQuery("PRAGMA table_info(`$table`)", null).use { c ->
            generateSequence {
                if (c.moveToNext()) Col(
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    type = c.getString(c.getColumnIndexOrThrow("type")).orEmpty(),
                    notNull = c.getInt(c.getColumnIndexOrThrow("notnull")) != 0,
                    dflt = c.getString(c.getColumnIndexOrThrow("dflt_value")),
                    pk = c.getInt(c.getColumnIndexOrThrow("pk"))
                ) else null
            }.toList()
        }

    /** Mirrors what Room validates: columns, foreign keys and indices. */
    private fun signature(db: SQLiteDatabase, table: String): String {
        val cols = columns(db, table).map { "${it.name}|${it.type.uppercase()}|${it.notNull}|${it.dflt}|${it.pk}" }.sorted()
        val fks = db.rawQuery("PRAGMA foreign_key_list(`$table`)", null).use { c ->
            generateSequence { if (c.moveToNext()) (0 until c.columnCount).drop(2).joinToString("|") { c.getString(it).orEmpty() } else null }.toList()
        }.sorted()
        val idx = db.rawQuery("PRAGMA index_list(`$table`)", null).use { c ->
            val out = mutableListOf<Pair<String, Int>>()
            while (c.moveToNext()) {
                if (c.getString(c.getColumnIndexOrThrow("origin")) == "c") {
                    out += c.getString(c.getColumnIndexOrThrow("name")) to c.getInt(c.getColumnIndexOrThrow("unique"))
                }
            }
            out
        }.map { (name, unique) ->
            val cols2 = db.rawQuery("PRAGMA index_info(`$name`)", null).use { c ->
                generateSequence { if (c.moveToNext()) c.getString(c.getColumnIndexOrThrow("name")) else null }.toList()
            }
            "$name|$unique|${cols2.joinToString(",")}"
        }.sorted()
        return "$cols#$fks#$idx"
    }

    private fun createIndexes(actual: SQLiteDatabase, ref: SQLiteDatabase, table: String) {
        ref.rawQuery("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name = ? AND sql IS NOT NULL", arrayOf(table))
            .use { c -> while (c.moveToNext()) actual.execSQL(c.getString(0)) }
    }

    private fun fallback(c: Col): String = c.dflt ?: when {
        c.type.uppercase().let { "INT" in it || "REAL" in it || "NUM" in it || "BOOL" in it || "DOUB" in it || "FLOA" in it } -> "0"
        c.type.uppercase().contains("BLOB") -> "x''"
        else -> "''"
    }

    private fun rebuild(actual: SQLiteDatabase, ref: SQLiteDatabase, table: String, refSql: String) {
        val oldCols = columns(actual, table)
        val newCols = columns(ref, table)
        val oldNames = oldCols.map { it.name }.toSet()
        val newNames = newCols.map { it.name }.toSet()
        val extras = oldCols.filter { it.name !in newNames }
        val pk = newCols.filter { it.pk > 0 }.sortedBy { it.pk }.map { it.name }
        if (extras.isNotEmpty() && pk.isNotEmpty() && pk.all { it in oldNames }) saveShadow(actual, table, oldCols, extras, pk)
        val shadow = "_shadow_$table"
        val shadowNames = columns(actual, shadow).map { it.name }.toSet()

        val tmp = "_fv_new_$table"
        actual.execSQL("DROP TABLE IF EXISTS `$tmp`")
        actual.execSQL(refSql.replaceFirst(Regex("^CREATE TABLE\\s+[`\"']?${Regex.escape(table)}[`\"']?"), "CREATE TABLE `$tmp`"))

        val insertCols = mutableListOf<String>()
        val selects = mutableListOf<String>()
        for (c in newCols) {
            when {
                c.name in oldNames -> {
                    insertCols += "`${c.name}`"
                    selects += if (c.notNull) "COALESCE(`${c.name}`, ${fallback(c)})" else "`${c.name}`"
                }
                c.dflt != null -> Unit
                c.notNull -> { insertCols += "`${c.name}`"; selects += fallback(c) }
            }
        }
        if (insertCols.isNotEmpty()) {
            actual.execSQL("INSERT OR IGNORE INTO `$tmp` (${insertCols.joinToString()}) SELECT ${selects.joinToString()} FROM `$table`")
        }
        if (pk.isNotEmpty() && pk.all { it in shadowNames }) {
            val match = pk.joinToString(" AND ") { "s.`$it` = `$tmp`.`$it`" }
            for (c in newCols) {
                if (c.name !in oldNames && c.name in shadowNames) {
                    actual.execSQL(
                        "UPDATE `$tmp` SET `${c.name}` = COALESCE((SELECT s.`${c.name}` FROM `$shadow` s WHERE $match), `${c.name}`)"
                    )
                }
            }
        }
        actual.execSQL("DROP TABLE `$table`")
        actual.execSQL("ALTER TABLE `$tmp` RENAME TO `$table`")
        createIndexes(actual, ref, table)
    }

    private fun saveShadow(actual: SQLiteDatabase, table: String, oldCols: List<Col>, extras: List<Col>, pk: List<String>) {
        val sh = "_shadow_$table"
        val pkDefs = pk.joinToString { "`$it` ${oldCols.first { c -> c.name == it }.type}" }
        actual.execSQL("CREATE TABLE IF NOT EXISTS `$sh` ($pkDefs, PRIMARY KEY(${pk.joinToString { "`$it`" }}))")
        val have = columns(actual, sh).map { it.name }.toSet()
        for (e in extras) if (e.name !in have) actual.execSQL("ALTER TABLE `$sh` ADD COLUMN `${e.name}` ${e.type}")
        val pkList = pk.joinToString { "`$it`" }
        actual.execSQL("INSERT OR IGNORE INTO `$sh` ($pkList) SELECT $pkList FROM `$table`")
        val match = pk.joinToString(" AND ") { "o.`$it` = `$sh`.`$it`" }
        for (e in extras) {
            actual.execSQL("UPDATE `$sh` SET `${e.name}` = (SELECT o.`${e.name}` FROM `$table` o WHERE $match)")
        }
    }
}
