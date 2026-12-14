package com.finvault.app.data.local

import android.database.sqlite.SQLiteDatabase
import java.util.UUID

/**
 * Debug-only sample data, written into a brand-new emulator database so branch switching can be
 * checked against real rows. Inserts only the columns that exist on the current branch; any
 * other NOT NULL column without a default gets a neutral value.
 */
internal object DebugSeedData {
    private const val DAY = 24L * 60 * 60 * 1000

    fun seed(db: SQLiteDatabase) {
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            val accounts = listOf(
                Triple("account_cash", "Cash Wallet", "ASSET"),
                Triple("account_primary_bank", "Bank (a/c no. not in SMS)", "ASSET"),
                Triple("account_credit_card", "Card (card no. not in SMS)", "LIABILITY"),
                Triple("expense_general", "General Expense", "EXPENSE"),
                Triple("expense_food", "Food & Dining", "EXPENSE"),
                Triple("income_salary", "Salary", "INCOME"),
                Triple("debug_hdfc_1234", "HDFC Bank ••1234 (debug)", "ASSET")
            )
            accounts.forEach { (id, name, type) ->
                insert(db, "accounts", mapOf(
                    "id" to id, "name" to name, "accountType" to type, "currency" to "INR",
                    "isSystem" to if (id.startsWith("debug_")) 0 else 1, "createdAt" to now
                ))
            }

            val rows = listOf(
                Triple("Salary", 8_500_000L, 3) to "INCOME",
                Triple("Swiggy", 45_000L, 1) to "EXPENSE",
                Triple("Zomato", 62_000L, 4) to "EXPENSE",
                Triple("Uber", 31_000L, 6) to "EXPENSE",
                Triple("Amazon", 249_900L, 9) to "EXPENSE",
                Triple("Big Bazaar groceries", 184_000L, 13) to "EXPENSE",
                Triple("Electricity bill", 212_000L, 18) to "EXPENSE",
                Triple("Salary", 8_500_000L, 33) to "INCOME",
                Triple("Cafe Coffee Day", 38_000L, 36) to "EXPENSE",
                Triple("Rent", 2_500_000L, 40) to "EXPENSE",
                Triple("Dominos", 71_000L, 47) to "EXPENSE",
                Triple("Salary", 8_500_000L, 63) to "INCOME",
                Triple("Flipkart", 399_900L, 70) to "EXPENSE"
            )
            rows.forEachIndexed { i, (row, type) ->
                val (title, amount, daysAgo) = row
                val txnId = "debug_txn_$i"
                val at = now - daysAgo * DAY
                val income = type == "INCOME"
                val category = when {
                    income -> "income_salary"
                    title in setOf("Swiggy", "Zomato", "Cafe Coffee Day", "Dominos", "Big Bazaar groceries") -> "expense_food"
                    else -> "expense_general"
                }
                insert(db, "financial_transactions", mapOf(
                    "id" to txnId, "title" to title, "amountMinor" to amount, "type" to type,
                    "fromAccountId" to if (income) null else "account_primary_bank",
                    "toAccountId" to if (income) "account_primary_bank" else null,
                    "categoryAccountId" to category, "occurredAt" to at, "note" to "debug seed",
                    "createdAt" to at, "canonicalKey" to txnId
                ))
                val journalId = "debug_je_$i"
                insert(db, "journal_entries", mapOf("id" to journalId, "transactionId" to txnId, "description" to title, "postedAt" to at))
                val debit = if (income) "account_primary_bank" else category
                val credit = if (income) category else "account_primary_bank"
                insert(db, "journal_lines", mapOf("id" to UUID.randomUUID().toString(), "journalEntryId" to journalId, "accountId" to debit, "debitMinor" to amount, "creditMinor" to 0))
                insert(db, "journal_lines", mapOf("id" to UUID.randomUUID().toString(), "journalEntryId" to journalId, "accountId" to credit, "debitMinor" to 0, "creditMinor" to amount))
            }

            insert(db, "holdings", mapOf(
                "id" to "debug_holding_1", "isin" to "INF000000001", "name" to "Debug Index Fund", "assetType" to "MUTUAL_FUND",
                "units" to 120.5, "price" to 245.3, "priceDate" to "2026-12-01", "source" to "DEBUG", "updatedAt" to now
            ))
            insert(db, "sms_observations", mapOf(
                "id" to "debug_sms_1", "sender" to "HDFCBK", "body" to "Rs.450.00 spent on HDFC Bank Card ending 1234 at SWIGGY (debug)",
                "receivedAt" to now - DAY, "suggestedAmountMinor" to 45_000L, "suggestedType" to "EXPENSE",
                "suggestedTitle" to "Swiggy", "confidence" to 90, "reviewNote" to "", "manualOnly" to 0, "status" to "NEEDS_REVIEW"
            ))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun insert(db: SQLiteDatabase, table: String, values: Map<String, Any?>) {
        val cols = db.rawQuery("PRAGMA table_info(`$table`)", null).use { c ->
            generateSequence {
                if (c.moveToNext()) arrayOf(
                    c.getString(c.getColumnIndexOrThrow("name")), c.getString(c.getColumnIndexOrThrow("type")).orEmpty(),
                    c.getInt(c.getColumnIndexOrThrow("notnull")).toString(), c.getString(c.getColumnIndexOrThrow("dflt_value"))
                ) else null
            }.toList()
        }
        if (cols.isEmpty()) return
        val row = LinkedHashMap<String, Any?>()
        for ((n, t, notNull, dflt) in cols) {
            val name = n!!
            val type = t.orEmpty()
            if (name in values) row[name] = values[name]
            else if (notNull == "1" && dflt == null) row[name] = if (type.uppercase().let { "INT" in it || "REAL" in it || "NUM" in it || "BOOL" in it }) 0 else ""
        }
        val names = row.keys.joinToString { "`$it`" }
        db.execSQL("INSERT OR IGNORE INTO `$table` ($names) VALUES (${row.keys.joinToString { "?" }})", row.values.toTypedArray())
    }
}
