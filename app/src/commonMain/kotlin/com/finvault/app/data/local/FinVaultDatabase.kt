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
        GoalEntity::class,
        InsightFeedbackEntity::class,
        IntelligenceSettingsEntity::class,
        ForecastLogEntity::class,
        MailSeenEntity::class,
        ObservationFactEntity::class,
        FinancialEventEntity::class,
        EventEvidenceEntity::class,
        BalanceCheckpointEntity::class,
        ReconciliationFindingEntity::class,
        UserCorrectionEntity::class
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

    abstract fun intelligenceDao(): IntelligenceDao

    abstract fun mailSeenDao(): MailSeenDao

    abstract fun realityDao(): RealityDao

    companion object {
        const val VERSION = 16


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

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS goals (
                        id TEXT NOT NULL, name TEXT NOT NULL, kind TEXT NOT NULL, targetMinor INTEGER NOT NULL,
                        targetDateMillis INTEGER, savedMinor INTEGER NOT NULL, monthlyContributionMinor INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS insight_feedback (
                        insightKey TEXT NOT NULL, status TEXT NOT NULL, label TEXT, updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(insightKey)
                    )
                    """
                )
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS intelligence_settings (
                        id INTEGER NOT NULL, expectedReturnBp INTEGER NOT NULL, inflationBp INTEGER NOT NULL,
                        withdrawalRateBp INTEGER NOT NULL, monthlyExpenseOverrideMinor INTEGER NOT NULL,
                        monthlyInvestMinor INTEGER NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS forecast_log (
                        monthKey TEXT NOT NULL, predictedMinor INTEGER NOT NULL, lowMinor INTEGER NOT NULL,
                        highMinor INTEGER NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(monthKey)
                    )
                    """
                )
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS mail_seen (
                        id TEXT NOT NULL, version INTEGER NOT NULL, seenAt INTEGER NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("DROP TABLE IF EXISTS mail_seen")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS mail_seen (
                        id TEXT NOT NULL, version INTEGER NOT NULL, seenAt INTEGER NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("DROP TABLE IF EXISTS mail_seen")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS mail_seen (
                        id TEXT NOT NULL, version INTEGER NOT NULL, seenAt INTEGER NOT NULL, PRIMARY KEY(id)
                    )
                    """
                )
                connection.execSQL("DROP TABLE IF EXISTS insight_feedback")
                connection.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS insight_feedback (
                        insightKey TEXT NOT NULL, status TEXT NOT NULL, label TEXT, updatedAt INTEGER NOT NULL,
                        PRIMARY KEY(insightKey)
                    )
                    """
                )
            }
        }

        /** Adds the transaction evidence fields present in databases from the newer v14 app. */
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN currency TEXT NOT NULL DEFAULT 'INR'")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN lifecycleStatus TEXT NOT NULL DEFAULT 'SUCCESSFUL'")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN balanceAfterMinor INTEGER")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN matchConfidence TEXT NOT NULL DEFAULT 'HIGH'")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN matchReason TEXT NOT NULL DEFAULT ''")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN needsReviewFlag INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN relatedTransactionId TEXT")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN canonicalKey TEXT")
                connection.execSQL("ALTER TABLE financial_transactions ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_financial_transactions_canonicalKey ON financial_transactions(canonicalKey)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_financial_transactions_lifecycleStatus ON financial_transactions(lifecycleStatus)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_financial_transactions_relatedTransactionId ON financial_transactions(relatedTransactionId)")
                connection.execSQL("ALTER TABLE sms_observations ADD COLUMN sourceType TEXT NOT NULL DEFAULT 'SMS'")
                connection.execSQL("ALTER TABLE sms_observations ADD COLUMN externalMessageId TEXT")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_sms_observations_linkedTransactionId ON sms_observations(linkedTransactionId)")
                connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sms_observations_sourceType_externalMessageId ON sms_observations(sourceType, externalMessageId)")
            }
        }

        // Version 14 databases may also contain auxiliary evidence tables. They are retained;
        // the current app validates and uses its shared ledger tables without discarding them.
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(connection: SQLiteConnection) = Unit
        }

        /** Financial Reality layer: new tables only (docs/FINANCIAL_REALITY_ENGINE_SPEC.md). Existing data is untouched. */
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS observation_facts (observationId TEXT NOT NULL, parserVersion INTEGER NOT NULL, " +
                        "disposition TEXT NOT NULL, direction TEXT NOT NULL, parsedType TEXT NOT NULL, amountMinor INTEGER NOT NULL, " +
                        "occurredAt INTEGER NOT NULL, receivedAt INTEGER NOT NULL, rail TEXT NOT NULL, sender TEXT NOT NULL, " +
                        "isEmail INTEGER NOT NULL, bankKey TEXT NOT NULL, ownAccountId TEXT NOT NULL, counterAccountId TEXT, " +
                        "accountHint TEXT, accountIsDebitCard INTEGER NOT NULL, otherAccountHints TEXT NOT NULL, referenceIds TEXT, " +
                        "balanceAfterMinor INTEGER, counterpartyKey TEXT, counterpartyKind TEXT NOT NULL, title TEXT NOT NULL, " +
                        "categoryId TEXT, natureHint TEXT NOT NULL, confidence INTEGER NOT NULL, PRIMARY KEY(observationId))"
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_observation_facts_ownAccountId ON observation_facts(ownAccountId)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_observation_facts_amountMinor ON observation_facts(amountMinor)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS financial_events (id TEXT NOT NULL, kind TEXT NOT NULL, amountMinor INTEGER NOT NULL, " +
                        "occurredAt INTEGER NOT NULL, fromAccountId TEXT, toAccountId TEXT, counterpartyKey TEXT, nature TEXT NOT NULL, " +
                        "trust TEXT NOT NULL, confidence INTEGER NOT NULL, reasonCode TEXT NOT NULL, relatedEventId TEXT, " +
                        "linkedHoldingId TEXT, balanceProven INTEGER NOT NULL, evidenceCount INTEGER NOT NULL, " +
                        "resolverVersion INTEGER NOT NULL, updatedAt INTEGER NOT NULL, PRIMARY KEY(id))"
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_financial_events_kind ON financial_events(kind)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_financial_events_occurredAt ON financial_events(occurredAt)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS event_evidence (eventId TEXT NOT NULL, observationId TEXT NOT NULL, role TEXT NOT NULL, " +
                        "matchRule TEXT NOT NULL, score INTEGER NOT NULL, PRIMARY KEY(eventId, observationId))"
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_event_evidence_observationId ON event_evidence(observationId)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS balance_checkpoints (id TEXT NOT NULL, accountId TEXT NOT NULL, atMillis INTEGER NOT NULL, " +
                        "balanceMinor INTEGER NOT NULL, source TEXT NOT NULL, observationId TEXT, PRIMARY KEY(id))"
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_balance_checkpoints_accountId ON balance_checkpoints(accountId)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS reconciliation_findings (id TEXT NOT NULL, accountId TEXT NOT NULL, source TEXT NOT NULL, " +
                        "fromAtMillis INTEGER NOT NULL, toAtMillis INTEGER NOT NULL, expectedDeltaMinor INTEGER NOT NULL, " +
                        "actualDeltaMinor INTEGER NOT NULL, gapMinor INTEGER NOT NULL, cause TEXT NOT NULL, refId TEXT, " +
                        "createdAt INTEGER NOT NULL, PRIMARY KEY(id))"
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_reconciliation_findings_accountId ON reconciliation_findings(accountId)")
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS user_corrections (id TEXT NOT NULL, observationId TEXT, transactionId TEXT, field TEXT NOT NULL, " +
                        "oldValue TEXT NOT NULL, newValue TEXT NOT NULL, counterpartyKey TEXT, amountMinor INTEGER NOT NULL, " +
                        "createdAt INTEGER NOT NULL, PRIMARY KEY(id))"
                )
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_user_corrections_observationId ON user_corrections(observationId)")
                connection.execSQL("CREATE INDEX IF NOT EXISTS index_user_corrections_counterpartyKey ON user_corrections(counterpartyKey)")
            }
        }

        private val database: FinVaultDatabase by lazy {
            databaseBuilder()
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16)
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
