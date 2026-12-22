package com.finvault.app.data.local

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.immediateTransaction
import androidx.room.migration.Migration
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.finvault.app.platform.databaseBuilder
import com.finvault.app.reports.ReportDao
import com.finvault.app.reports.StoredReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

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
        CardEntity::class,
        LoanEntity::class,
        EpfAccountEntity::class,
        InvestmentSnapshotEntity::class,
        InvestmentTxnEntity::class,
        WealthSnapshot::class,
        StoredReport::class
    ],
    version = FinVaultDatabase.VERSION,
    exportSchema = true
)
@ConstructedBy(FinVaultDatabaseConstructor::class)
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

    abstract fun loanDao(): LoanDao

    abstract fun epfDao(): EpfDao

    abstract fun investmentDao(): InvestmentDao
    abstract fun wealthSnapshotDao(): WealthSnapshotDao
    abstract fun reportDao(): ReportDao

    companion object {
        const val VERSION = 12


        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) {

                // Add SMS provenance to existing transactions.
                connection.execSQL(
                    """
                    ALTER TABLE financial_transactions
                    ADD COLUMN sourceObservationId TEXT
                    """
                )

                connection.execSQL(
                    """
                    CREATE UNIQUE INDEX IF NOT EXISTS
                    index_financial_transactions_sourceObservationId
                    ON financial_transactions(sourceObservationId)
                    """
                )

                // Create the SMS review table.
                connection.execSQL(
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

                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS
                    index_sms_observations_status
                    ON sms_observations(status)
                    """
                )

                connection.execSQL(
                    """
                    CREATE INDEX IF NOT EXISTS
                    index_sms_observations_receivedAt
                    ON sms_observations(receivedAt)
                    """
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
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
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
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
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE sms_observations ADD COLUMN linkedTransactionId TEXT")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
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
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_card_statements_cardAccountId ON card_statements(cardAccountId)")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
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
                connection.execSQL(
                    """
                    INSERT OR REPLACE INTO cards (accountId, billingDay, billingDaySource, updatedAt)
                    SELECT substr(merchantKey, 9), CAST(targetId AS INTEGER), 'MANUAL', 0
                    FROM merchant_rules WHERE kind = 'BILL_DAY' AND merchantKey LIKE 'billday:%'
                    """
                )
                connection.execSQL("DELETE FROM merchant_rules WHERE kind = 'BILL_DAY'")
                connection.execSQL(
                    """
                    INSERT OR IGNORE INTO cards (accountId, billingDaySource, updatedAt)
                    SELECT id, 'DETECTED', 0 FROM accounts WHERE accountType = 'LIABILITY' AND id LIKE 'card%'
                    """
                )
                connection.execSQL("ALTER TABLE card_statements ADD COLUMN periodStartMillis INTEGER")
                connection.execSQL("ALTER TABLE card_statements ADD COLUMN periodEndMillis INTEGER")
                connection.execSQL("ALTER TABLE card_statements ADD COLUMN creditLimitMinor INTEGER")
                connection.execSQL("ALTER TABLE card_statements ADD COLUMN isReminder INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE card_statements ADD COLUMN datePrinted INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE card_statements ADD COLUMN receivedAt INTEGER")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE accounts ADD COLUMN ownership TEXT NOT NULL DEFAULT 'CONFIRMED'")
                // Accounts made from alerts must prove they're the user's (re-checked on next start).
                connection.execSQL("UPDATE accounts SET ownership = 'POSSIBLE' WHERE id LIKE 'bank|_%' ESCAPE '|' OR id LIKE 'card|_%' ESCAPE '|'")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS loans (
                        accountId TEXT NOT NULL, kind TEXT NOT NULL, lender TEXT NOT NULL, rateBp INTEGER NOT NULL,
                        emiMinor INTEGER NOT NULL, emiDay INTEGER NOT NULL, payFromAccountId TEXT NOT NULL,
                        lastPostedMonth TEXT, createdAt INTEGER NOT NULL, PRIMARY KEY(accountId)
                    )
                    """
                )
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS epf_accounts (
                        id TEXT NOT NULL, label TEXT NOT NULL, employeeMinor INTEGER NOT NULL, employerMinor INTEGER NOT NULL,
                        pensionMinor INTEGER NOT NULL, asOfMillis INTEGER NOT NULL, monthlyEmployeeMinor INTEGER NOT NULL,
                        monthlyEmployerMinor INTEGER NOT NULL, monthlyPensionMinor INTEGER NOT NULL, rateBp INTEGER NOT NULL,
                        source TEXT NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
            }
        }

        /** Opening snapshots + incremental investment / EPF transactions. Existing EPF figures become the opening. */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE epf_accounts ADD COLUMN unsplitMinor INTEGER NOT NULL DEFAULT 0")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS investment_snapshots (
                        id TEXT NOT NULL, kind TEXT NOT NULL, accountRef TEXT NOT NULL, isin TEXT, folio TEXT, name TEXT,
                        asOfDate TEXT NOT NULL, units REAL, employeeMinor INTEGER, employerMinor INTEGER, pensionMinor INTEGER,
                        source TEXT NOT NULL, role TEXT NOT NULL, calculatedUnits REAL, calculatedMinor INTEGER,
                        status TEXT NOT NULL, note TEXT NOT NULL, importedAt INTEGER NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_investment_snapshots_kind_accountRef ON investment_snapshots (kind, accountRef)")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS investment_txns (
                        id TEXT NOT NULL, kind TEXT NOT NULL, accountRef TEXT NOT NULL, isin TEXT, folio TEXT, type TEXT NOT NULL,
                        tradeDate TEXT NOT NULL, postedDate TEXT NOT NULL, wageMonth TEXT, units REAL, nav REAL, amountMinor INTEGER,
                        employeeMinor INTEGER, employerMinor INTEGER, pensionMinor INTEGER, source TEXT NOT NULL, sourceRef TEXT,
                        status TEXT NOT NULL, estimated INTEGER NOT NULL, replacedBy TEXT, ledgerTransactionId TEXT,
                        note TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_investment_txns_kind_accountRef ON investment_txns (kind, accountRef)")
                connection.execSQL(
                    """
                    INSERT OR IGNORE INTO investment_snapshots
                        (id, kind, accountRef, name, asOfDate, employeeMinor, employerMinor, pensionMinor, source, role, status, note, importedAt)
                    SELECT 'EPF|' || id || '|opening', 'EPF', id, label, date(asOfMillis / 1000, 'unixepoch', 'localtime'),
                        employeeMinor, employerMinor, pensionMinor, CASE source WHEN 'PASSBOOK' THEN 'PASSBOOK' ELSE 'MANUAL' END,
                        'OPENING', 'OPENING', 'Balance on the device before incremental tracking', CAST(strftime('%s','now') AS INTEGER) * 1000
                    FROM epf_accounts
                    """
                )
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """CREATE TABLE IF NOT EXISTS wealth_snapshots (
                        day TEXT NOT NULL PRIMARY KEY, cash INTEGER NOT NULL,
                        investments INTEGER NOT NULL, marketValued INTEGER NOT NULL,
                        epf INTEGER NOT NULL, cards INTEGER NOT NULL, loans INTEGER NOT NULL
                    )"""
                )
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """CREATE TABLE IF NOT EXISTS personal_reports (
                        id TEXT NOT NULL PRIMARY KEY, data TEXT NOT NULL, importedAt INTEGER NOT NULL
                    )"""
                )
            }
        }

        private val database: FinVaultDatabase by lazy {
            databaseBuilder()
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
        }

        fun getInstance(): FinVaultDatabase = database
    }
}

@Suppress("KotlinNoActualForExpect")
expect object FinVaultDatabaseConstructor : RoomDatabaseConstructor<FinVaultDatabase> {
    override fun initialize(): FinVaultDatabase
}

/** Runs [block] in one write transaction (DAO calls inside join it). */
suspend fun <R> FinVaultDatabase.withTransaction(block: suspend () -> R): R =
    useWriterConnection { it.immediateTransaction { block() } }
