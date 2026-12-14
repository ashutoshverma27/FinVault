package com.finvault.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AccountEntity::class,
        FinancialTransactionEntity::class,
        JournalEntryEntity::class,
        JournalLineEntity::class,
        SmsObservationEntity::class,
        MerchantRuleEntity::class,
        HoldingEntity::class,
        CardStatementEntity::class,
        CardEntity::class
    ],
    version = 8,
    exportSchema = true
)
abstract class FinVaultDatabase : RoomDatabase() {

    abstract fun accountDao(): AccountDao
    abstract fun transactionDao(): TransactionDao
    abstract fun ledgerDao(): LedgerDao
    abstract fun smsObservationDao(): SmsObservationDao

    abstract fun monthlyOverviewDao(): MonthlyOverviewDao

    abstract fun merchantRuleDao(): MerchantRuleDao

    abstract fun holdingDao(): HoldingDao

    abstract fun reconciliationDao(): ReconciliationDao

    abstract fun cardDao(): CardDao

    companion object {

        @Volatile
        private var instance: FinVaultDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {

                // Add SMS provenance to existing transactions.
                db.execSQL(
                    """
                    ALTER TABLE financial_transactions
                    ADD COLUMN sourceObservationId TEXT
                    """
                )

                db.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS
                    index_financial_transactions_sourceObservationId
                    ON financial_transactions(sourceObservationId)
                    """
                )

                // Create the SMS review table.
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS sms_observations (
                        id TEXT NOT NULL,
                        sender TEXT NOT NULL,
                        body TEXT NOT NULL,
                        receivedAt INTEGER NOT NULL,
                        suggestedAmountMinor INTEGER NOT NULL,
                        suggestedType TEXT NOT NULL,
                        suggestedTitle TEXT NOT NULL,
                        confidence INTEGER NOT NULL,
                        reviewNote TEXT NOT NULL,
                        manualOnly INTEGER NOT NULL,
                        status TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """
                )

                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS
                    index_sms_observations_status
                    ON sms_observations(status)
                    """
                )

                db.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS
                    index_sms_observations_receivedAt
                    ON sms_observations(receivedAt)
                    """
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS merchant_rules (
                        merchantKey TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        targetId TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(merchantKey)
                    )
                    """
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS holdings (
                        id TEXT NOT NULL,
                        isin TEXT NOT NULL,
                        name TEXT NOT NULL,
                        assetType TEXT NOT NULL,
                        units REAL NOT NULL,
                        price REAL NOT NULL,
                        priceDate TEXT NOT NULL,
                        source TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """
                )
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_observations ADD COLUMN linkedTransactionId TEXT")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS card_statements (
                        id TEXT NOT NULL,
                        cardAccountId TEXT NOT NULL,
                        totalDueMinor INTEGER NOT NULL,
                        minDueMinor INTEGER,
                        dueDateMillis INTEGER,
                        statementAtMillis INTEGER NOT NULL,
                        source TEXT NOT NULL,
                        PRIMARY KEY(id)
                    )
                    """
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_card_statements_cardAccountId ON card_statements(cardAccountId)")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS cards (
                        accountId TEXT NOT NULL,
                        billingDay INTEGER,
                        billingDaySource TEXT NOT NULL,
                        dueGapDays INTEGER,
                        creditLimitMinor INTEGER,
                        availableLimitMinor INTEGER,
                        availableAt INTEGER,
                        updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(accountId)
                    )
                    """
                )
                // Billing days the user set (stored as merchant rules before v7) stay manual.
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO cards (accountId, billingDay, billingDaySource, updatedAt)
                    SELECT substr(merchantKey, 9), CAST(targetId AS INTEGER), 'MANUAL', 0
                    FROM merchant_rules WHERE kind = 'BILL_DAY' AND merchantKey LIKE 'billday:%'
                    """
                )
                db.execSQL("DELETE FROM merchant_rules WHERE kind = 'BILL_DAY'")
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO cards (accountId, billingDaySource, updatedAt)
                    SELECT id, 'DETECTED', 0 FROM accounts WHERE accountType = 'LIABILITY' AND id LIKE 'card%'
                    """
                )
                db.execSQL("ALTER TABLE card_statements ADD COLUMN periodStartMillis INTEGER")
                db.execSQL("ALTER TABLE card_statements ADD COLUMN periodEndMillis INTEGER")
                db.execSQL("ALTER TABLE card_statements ADD COLUMN creditLimitMinor INTEGER")
                db.execSQL("ALTER TABLE card_statements ADD COLUMN isReminder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE card_statements ADD COLUMN datePrinted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE card_statements ADD COLUMN receivedAt INTEGER")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE accounts ADD COLUMN ownership TEXT NOT NULL DEFAULT 'CONFIRMED'")
                // Accounts made from alerts must prove they're the user's (re-checked on next start).
                db.execSQL("UPDATE accounts SET ownership = 'POSSIBLE' WHERE id LIKE 'bank|_%' ESCAPE '|' OR id LIKE 'card|_%' ESCAPE '|'")
            }
        }

        fun getInstance(context: Context): FinVaultDatabase =
            instance ?: synchronized(this) {
                instance ?: run {
                    DebugSchemaReconciler.prepare(context.applicationContext, "finvault.db") { ref ->
                        Room.databaseBuilder(context.applicationContext, FinVaultDatabase::class.java, ref.name).build()
                            .apply { openHelper.writableDatabase; close() }
                    }
                    Room.databaseBuilder(
                        context.applicationContext,
                        FinVaultDatabase::class.java,
                        "finvault.db"
                    )
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                        .build()
                }.also { instance = it }
            }
    }
}