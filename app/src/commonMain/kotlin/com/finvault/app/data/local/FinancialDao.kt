package com.finvault.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAccounts(accounts: List<AccountEntity>)

    @Query("SELECT * FROM accounts ORDER BY accountType, name")
    fun observeAccounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE id = :id LIMIT 1")
    suspend fun getAccount(id: String): AccountEntity?

    @Query(
        """
        SELECT CASE
            WHEN a.accountType IN ('ASSET', 'EXPENSE')
                THEN COALESCE(SUM(j.debitMinor - j.creditMinor), 0)
            ELSE COALESCE(SUM(j.creditMinor - j.debitMinor), 0)
        END
        FROM accounts a
        LEFT JOIN journal_lines j ON j.accountId = a.id
        WHERE a.id = :id
        GROUP BY a.id
        """
    )
    suspend fun getBalance(id: String): Long

    @Query(
        """
        SELECT
            a.id AS accountId,
            a.name AS name,
            a.accountType AS accountType,
            a.ownership AS ownership,
            CASE
                WHEN a.accountType IN ('ASSET', 'EXPENSE')
                    THEN COALESCE(SUM(j.debitMinor - j.creditMinor), 0)
                ELSE COALESCE(SUM(j.creditMinor - j.debitMinor), 0)
            END AS balanceMinor
        FROM accounts a
        LEFT JOIN journal_lines j ON j.accountId = a.id
        GROUP BY a.id, a.name, a.accountType, a.ownership
        ORDER BY a.accountType, a.name
        """
    )
    fun observeAccountBalances(): Flow<List<AccountBalance>>

    @Query("UPDATE journal_lines SET accountId = :to WHERE accountId = :from")
    suspend fun moveJournalLines(from: String, to: String): Int

    @Query("UPDATE financial_transactions SET fromAccountId = :to WHERE fromAccountId = :from")
    suspend fun moveTransactionsFrom(from: String, to: String): Int

    @Query("UPDATE financial_transactions SET toAccountId = :to WHERE toAccountId = :from")
    suspend fun moveTransactionsTo(from: String, to: String): Int

    @Query("UPDATE merchant_rules SET targetId = :to WHERE targetId = :from")
    suspend fun moveRules(from: String, to: String): Int

    @Query("SELECT id FROM financial_transactions WHERE fromAccountId IS NOT NULL AND fromAccountId = toAccountId")
    suspend fun selfLoopTransactions(): List<String>

    @Query("UPDATE accounts SET name = :name WHERE id = :id")
    suspend fun rename(id: String, name: String): Int

    @Query("DELETE FROM accounts WHERE id = :id AND isSystem = 0")
    suspend fun deleteAccount(id: String): Int

    @Query("UPDATE accounts SET ownership = :ownership WHERE id = :id AND ownership != :ownership")
    suspend fun setOwnership(id: String, ownership: String): Int

    @Query("SELECT COUNT(*) FROM journal_lines WHERE accountId = :id")
    suspend fun lineCount(id: String): Int

    @Query("SELECT DISTINCT e.transactionId FROM journal_lines l JOIN journal_entries e ON e.id = l.journalEntryId WHERE l.accountId = :id")
    suspend fun transactionIdsFor(id: String): List<String>

    @Query("DELETE FROM merchant_rules WHERE targetId = :id OR merchantKey = 'acct:' || :id")
    suspend fun deleteRulesFor(id: String): Int

    @Query("DELETE FROM cards WHERE accountId = :id")
    suspend fun deleteCard(id: String): Int

    @Query("DELETE FROM card_statements WHERE cardAccountId = :id")
    suspend fun deleteStatements(id: String): Int

    /** Per-bank and per-card accounts created from SMS ("bank_hdfc_1234", "card_icici_9876"). */
    @Query("SELECT * FROM accounts WHERE id LIKE 'bank|_%' ESCAPE '|' OR id LIKE 'card|_%' ESCAPE '|'")
    suspend fun getOwnSmsAccounts(): List<AccountEntity>
}

@Dao
interface ReconciliationDao {
    @Query("""
        SELECT SUM(j.debitMinor - j.creditMinor) FROM journal_lines j
        JOIN journal_entries e ON e.id = j.journalEntryId
        JOIN financial_transactions t ON t.id = e.transactionId
        WHERE j.accountId = :accountId AND t.occurredAt < :endExclusive
    """)
    suspend fun bankBalanceAt(accountId: String, endExclusive: Long): Long?


    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStatement(statement: CardStatementEntity)

    @Query("SELECT * FROM card_statements WHERE id = :id")
    suspend fun getStatement(id: String): CardStatementEntity?

    @Query("SELECT * FROM card_statements WHERE cardAccountId = :accountId ORDER BY statementAtMillis DESC LIMIT 1")
    suspend fun latestStatement(accountId: String): CardStatementEntity?

    /** All bills of a card, newest first. */
    @Query("SELECT * FROM card_statements WHERE cardAccountId = :accountId ORDER BY statementAtMillis DESC")
    suspend fun statementsFor(accountId: String): List<CardStatementEntity>

    /** Every non-adjustment movement on a card (charges, refunds, payments) after [afterMillis]. */
    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE (fromAccountId = :accountId OR toAccountId = :accountId)
          AND type != 'ADJUSTMENT' AND occurredAt > :afterMillis
        """
    )
    suspend fun movesOn(accountId: String, afterMillis: Long): List<FinancialTransactionEntity>

    /** Recent SMS / email transactions on an account (newest first), to find the latest reported balance. */
    @Query(
        """
        SELECT t.* FROM financial_transactions t
        JOIN sms_observations s ON s.id = t.sourceObservationId
        WHERE t.fromAccountId = :accountId OR t.toAccountId = :accountId
        ORDER BY t.occurredAt DESC
        LIMIT 40
        """
    )
    suspend fun recentSmsTransactions(accountId: String): List<FinancialTransactionEntity>

    /** Net debit − credit on an account from non-adjustment transactions after [afterMillis]. */
    @Query(
        """
        SELECT COALESCE(SUM(j.debitMinor - j.creditMinor), 0)
        FROM journal_lines j
        JOIN journal_entries e ON e.id = j.journalEntryId
        JOIN financial_transactions t ON t.id = e.transactionId
        WHERE j.accountId = :accountId AND t.type != 'ADJUSTMENT' AND t.occurredAt > :afterMillis
        """
    )
    suspend fun netDebitSince(accountId: String, afterMillis: Long): Long

    /** Money paid into a card (transfers / refunds to it) after [afterMillis]. */
    @Query(
        """
        SELECT COALESCE(SUM(amountMinor), 0) FROM financial_transactions
        WHERE toAccountId = :accountId AND type IN ('TRANSFER', 'REFUND') AND occurredAt > :afterMillis
        """
    )
    suspend fun paidInto(accountId: String, afterMillis: Long): Long

    /** New spends charged to a card (credits on the card account) after [afterMillis]. */
    @Query(
        """
        SELECT COALESCE(SUM(j.creditMinor), 0)
        FROM journal_lines j
        JOIN journal_entries e ON e.id = j.journalEntryId
        JOIN financial_transactions t ON t.id = e.transactionId
        WHERE j.accountId = :accountId AND t.type != 'ADJUSTMENT' AND t.occurredAt > :afterMillis
        """
    )
    suspend fun chargedSince(accountId: String, afterMillis: Long): Long

    /** Bill payments into an account after [afterMillis]. */
    @Query("SELECT * FROM financial_transactions WHERE toAccountId = :accountId AND type = 'TRANSFER' AND occurredAt > :afterMillis")
    suspend fun paymentsInto(accountId: String, afterMillis: Long): List<FinancialTransactionEntity>

    /** When the card bill was last paid (a transfer into the card), or null. */
    @Query("SELECT MAX(occurredAt) FROM financial_transactions WHERE toAccountId = :accountId AND type = 'TRANSFER'")
    suspend fun lastPaymentAt(accountId: String): Long?
}

@Dao
interface HoldingDao {

    @Query("SELECT * FROM holdings ORDER BY assetType, name")
    fun observeAll(): Flow<List<HoldingEntity>>

    @Query("SELECT * FROM holdings")
    suspend fun getAll(): List<HoldingEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<HoldingEntity>)

    @Query("DELETE FROM holdings WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM holdings WHERE assetType = :assetType")
    suspend fun deleteType(assetType: String)

    /** CAS re-import: drop earlier imports of this type, keep what the user added by hand. */
    @Query("DELETE FROM holdings WHERE assetType = :assetType AND source != 'Manual'")
    suspend fun deleteImported(assetType: String)

    @Query("SELECT * FROM holdings WHERE id = :id")
    suspend fun get(id: String): HoldingEntity?

    @Query("UPDATE holdings SET price = :price, priceDate = :priceDate, name = :name, updatedAt = :now WHERE id = :id")
    suspend fun updatePrice(id: String, price: Double, priceDate: String, name: String, now: Long = com.finvault.app.platform.nowMillis()): Int
}

@Dao
interface CardDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(card: CardEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfMissing(card: CardEntity)

    @Query("SELECT * FROM cards WHERE accountId = :accountId")
    suspend fun get(accountId: String): CardEntity?

    @Query("SELECT * FROM cards")
    suspend fun getAll(): List<CardEntity>

    /** Newer "available limit" from a card alert; older alerts (inbox back-scan) never overwrite it. */
    @Query(
        """
        UPDATE cards SET availableLimitMinor = :availableMinor, availableAt = :at, updatedAt = :at
        WHERE accountId = :accountId AND (availableAt IS NULL OR availableAt < :at)
        """
    )
    suspend fun updateAvailable(accountId: String, availableMinor: Long, at: Long)
}

@Dao
interface MerchantRuleDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: MerchantRuleEntity)

    @Query("SELECT * FROM merchant_rules WHERE merchantKey = :key LIMIT 1")
    suspend fun get(key: String): MerchantRuleEntity?

    @Query("SELECT * FROM merchant_rules WHERE kind = :kind")
    suspend fun getAll(kind: String): List<MerchantRuleEntity>

    @Query("DELETE FROM merchant_rules WHERE merchantKey = :key")
    suspend fun delete(key: String)
}

@Dao
interface TransactionDao {

    /** Charges paid from an account (e.g. card spends) after [afterMillis]. */
    @Query("SELECT * FROM financial_transactions WHERE fromAccountId = :accountId AND type != 'ADJUSTMENT' AND occurredAt > :afterMillis")
    suspend fun getTransactionsFrom(accountId: String, afterMillis: Long): List<FinancialTransactionEntity>

    @Insert
    suspend fun insertTransaction(transaction: FinancialTransactionEntity)

    @Query(
        """
        SELECT * FROM financial_transactions
        ORDER BY occurredAt DESC, createdAt DESC
        """
    )
    fun observeTransactions(): Flow<List<FinancialTransactionEntity>>

    @Query(
        """
        SELECT
            t.id AS id,
            t.title AS title,
            t.amountMinor AS amountMinor,
            t.type AS type,
            t.occurredAt AS occurredAt,
            t.note AS note,
            t.sourceObservationId AS sourceObservationId,
            t.categoryAccountId AS categoryId,
            t.toAccountId AS toAccountId,
            t.fromAccountId AS fromAccountId,
            c.name AS categoryName,
            f.name AS fromName,
            d.name AS toName
        FROM financial_transactions t
        LEFT JOIN accounts c ON c.id = t.categoryAccountId
        LEFT JOIN accounts f ON f.id = t.fromAccountId
        LEFT JOIN accounts d ON d.id = t.toAccountId
        WHERE t.occurredAt >= :startMillis
          AND t.occurredAt < :endMillis
          AND t.type != 'ADJUSTMENT'
        ORDER BY t.occurredAt DESC, t.createdAt DESC
        """
    )
    fun observeTransactionItems(
        startMillis: Long,
        endMillis: Long
    ): Flow<List<TransactionListItem>>

    @Query("SELECT * FROM financial_transactions WHERE id = :id LIMIT 1")
    suspend fun getTransaction(id: String): FinancialTransactionEntity?

    /** Auto-added SMS transactions that might be the other half of a self transfer. */
    @Query(
        """
        SELECT t.* FROM financial_transactions t
        JOIN sms_observations s ON s.id = t.sourceObservationId
        WHERE s.status = 'AUTO_POSTED'
          AND t.type = :type
          AND t.amountMinor = :amountMinor
          AND t.occurredAt >= :fromMillis
          AND t.occurredAt <= :toMillis
        ORDER BY t.occurredAt
        """
    )
    suspend fun findAutoPostedCandidates(
        type: String,
        amountMinor: Long,
        fromMillis: Long,
        toMillis: Long
    ): List<FinancialTransactionEntity>

    /** SMS transactions in the given SMS statuses that could be the other half of a movement. */
    @Query(
        """
        SELECT t.* FROM financial_transactions t
        JOIN sms_observations s ON s.id = t.sourceObservationId
        WHERE s.status IN (:statuses)
          AND t.type = :type
          AND t.amountMinor = :amountMinor
          AND t.occurredAt >= :fromMillis
          AND t.occurredAt <= :toMillis
        ORDER BY t.occurredAt
        """
    )
    suspend fun findSmsCandidates(
        statuses: List<String>,
        type: String,
        amountMinor: Long,
        fromMillis: Long,
        toMillis: Long
    ): List<FinancialTransactionEntity>

    /** Any transaction (manual or SMS) of these types and amount in a time window. */
    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE type IN (:types)
          AND amountMinor = :amountMinor
          AND occurredAt >= :fromMillis
          AND occurredAt <= :toMillis
        ORDER BY occurredAt
        """
    )
    suspend fun findByAmount(
        types: List<String>,
        amountMinor: Long,
        fromMillis: Long,
        toMillis: Long
    ): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT * FROM financial_transactions
        WHERE type = 'EXPENSE'
          AND occurredAt >= :fromMillis
          AND occurredAt <= :toMillis
        ORDER BY occurredAt DESC
        """
    )
    suspend fun getExpensesBetween(fromMillis: Long, toMillis: Long): List<FinancialTransactionEntity>

    @Query(
        """
        SELECT t.* FROM financial_transactions t
        JOIN sms_observations s ON s.id = t.sourceObservationId
        WHERE s.sender LIKE 'EMAIL:%'
        ORDER BY t.occurredAt
        """
    )
    suspend fun getEmailTransactions(): List<FinancialTransactionEntity>

    @Query("SELECT * FROM financial_transactions WHERE type IN ('EXPENSE', 'REFUND')")
    suspend fun getSpendingTransactions(): List<FinancialTransactionEntity>

    /** SMS-created expenses currently in a category (used to re-categorise "General"). */
    @Query(
        """
        SELECT t.* FROM financial_transactions t
        JOIN sms_observations s ON s.id = t.sourceObservationId
        WHERE t.type = 'EXPENSE' AND t.categoryAccountId = :categoryId
        """
    )
    suspend fun getSmsExpensesInCategory(categoryId: String): List<FinancialTransactionEntity>

    @Query("UPDATE financial_transactions SET fromAccountId = :fromId, toAccountId = :toId WHERE id = :id")
    suspend fun updateTransferAccounts(id: String, fromId: String, toId: String): Int

    @Query("UPDATE financial_transactions SET categoryAccountId = :categoryId WHERE id = :id")
    suspend fun updateCategory(id: String, categoryId: String): Int

    @Query("SELECT id FROM financial_transactions WHERE sourceObservationId = :smsId LIMIT 1")
    suspend fun getTransactionIdForSms(smsId: String): String?

    @Query("DELETE FROM financial_transactions WHERE id = :id")
    suspend fun deleteTransaction(id: String): Int
}

@Dao
interface LedgerDao {

    @Insert
    suspend fun insertJournalEntry(entry: JournalEntryEntity)

    @Insert
    suspend fun insertJournalLines(lines: List<JournalLineEntity>)

    @Query(
        """
        SELECT COALESCE(SUM(debitMinor), 0) =
               COALESCE(SUM(creditMinor), 0)
        FROM journal_lines
        WHERE journalEntryId = :entryId
        """
    )
    suspend fun isEntryBalanced(entryId: String): Boolean

    @Query(
        """
        DELETE FROM journal_lines
        WHERE journalEntryId IN (
            SELECT id FROM journal_entries WHERE transactionId = :transactionId
        )
        """
    )
    suspend fun deleteLinesForTransaction(transactionId: String): Int

    @Query("DELETE FROM journal_entries WHERE transactionId = :transactionId")
    suspend fun deleteEntryForTransaction(transactionId: String): Int

    /** Re-points one side of a transaction's journal entry, e.g. when its category changes. */
    @Query(
        """
        UPDATE journal_lines SET accountId = :newAccountId
        WHERE accountId = :oldAccountId
          AND journalEntryId IN (
            SELECT id FROM journal_entries WHERE transactionId = :transactionId
          )
        """
    )
    suspend fun moveLine(transactionId: String, oldAccountId: String, newAccountId: String): Int
}

@Dao
interface SmsObservationDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: SmsObservationEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(items: List<SmsObservationEntity>): List<Long>

    @Query(
        """
    SELECT * FROM sms_observations
    WHERE status = 'NEEDS_REVIEW'
    ORDER BY receivedAt DESC
    LIMIT 50
    """
    )
    fun observePending(): Flow<List<SmsObservationEntity>>

    @Query("SELECT * FROM sms_observations WHERE sender LIKE 'EMAIL:%' ORDER BY receivedAt DESC LIMIT 200")
    fun observeEmails(): Flow<List<SmsObservationEntity>>

    @Query("SELECT * FROM sms_observations WHERE sender NOT LIKE 'EMAIL:%' AND status = 'NEEDS_REVIEW' ORDER BY receivedAt DESC LIMIT 50")
    fun observePendingSmsOnly(): Flow<List<SmsObservationEntity>>

    @Query("SELECT COUNT(*) FROM sms_observations WHERE status = 'NEEDS_REVIEW'")
    fun observePendingCount(): Flow<Int>

    @Query(
        """
        SELECT * FROM sms_observations
        WHERE status = 'AUTO_POSTED'
        ORDER BY receivedAt DESC
        LIMIT 50
        """
    )
    fun observeAutoPosted(): Flow<List<SmsObservationEntity>>

    @Query("SELECT COUNT(*) FROM sms_observations WHERE status = 'AUTO_POSTED'")
    fun observeAutoPostedCount(): Flow<Int>

    @Query("UPDATE sms_observations SET status = 'POSTED' WHERE status = 'AUTO_POSTED'")
    suspend fun markAllAutoPostedReviewed(): Int

    @Query("SELECT * FROM sms_observations WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SmsObservationEntity?

    @Query("SELECT * FROM sms_observations WHERE status = 'NEEDS_REVIEW' ORDER BY receivedAt ASC")
    suspend fun getAllPendingOldestFirst(): List<SmsObservationEntity>

    // ---- One-time re-mapping of auto-added SMS (user-checked ones are left alone) ----

    @Query(
        """
        DELETE FROM journal_lines WHERE journalEntryId IN (
            SELECT je.id FROM journal_entries je
            JOIN financial_transactions t ON t.id = je.transactionId
            JOIN sms_observations s ON s.id = t.sourceObservationId
            WHERE s.status = 'AUTO_POSTED'
        )
        """
    )
    suspend fun deleteAutoPostedLines(): Int

    @Query(
        """
        DELETE FROM journal_entries WHERE transactionId IN (
            SELECT t.id FROM financial_transactions t
            JOIN sms_observations s ON s.id = t.sourceObservationId
            WHERE s.status = 'AUTO_POSTED'
        )
        """
    )
    suspend fun deleteAutoPostedEntries(): Int

    @Query(
        """
        DELETE FROM financial_transactions WHERE sourceObservationId IN (
            SELECT id FROM sms_observations WHERE status = 'AUTO_POSTED'
        )
        """
    )
    suspend fun deleteAutoPostedTransactions(): Int

    @Query("UPDATE sms_observations SET status = 'MERGED', linkedTransactionId = :transactionId WHERE id = :id")
    suspend fun markMerged(id: String, transactionId: String): Int

    /** Alerts from one channel (email = 1, SMS = 0) already matched to a transaction. */
    @Query(
        """
        SELECT COUNT(*) FROM sms_observations
        WHERE linkedTransactionId = :transactionId
          AND (CASE WHEN sender LIKE 'EMAIL:%' THEN 1 ELSE 0 END) = :isEmail
        """
    )
    suspend fun countLinked(transactionId: String, isEmail: Int): Int

    @Query("UPDATE sms_observations SET status = 'NEEDS_REVIEW', linkedTransactionId = NULL WHERE status IN ('AUTO_POSTED', 'MERGED')")
    suspend fun resetAutoPostedStatus(): Int

    @Query("SELECT * FROM sms_observations WHERE status = 'NEEDS_REVIEW'")
    suspend fun getAllPending(): List<SmsObservationEntity>

    @Query("SELECT * FROM sms_observations WHERE status = :status")
    suspend fun getByStatus(status: String): List<SmsObservationEntity>

    /**
     * Candidates for content-based de-duplication. The live receiver and the
     * inbox scan can see slightly different timestamps for the same message.
     */
    @Query(
        """
        SELECT * FROM sms_observations
        WHERE receivedAt >= :fromMillis
          AND receivedAt <= :toMillis
          AND suggestedAmountMinor = :amountMinor
        """
    )
    suspend fun findNearby(
        fromMillis: Long,
        toMillis: Long,
        amountMinor: Long
    ): List<SmsObservationEntity>

    @Query(
        """
        UPDATE sms_observations
        SET suggestedAmountMinor = :amountMinor,
            suggestedType = :type,
            suggestedTitle = :title,
            confidence = :confidence,
            reviewNote = :reviewNote,
            manualOnly = :manualOnly
        WHERE id = :id
        """
    )
    suspend fun updateSuggestion(
        id: String,
        amountMinor: Long,
        type: String,
        title: String,
        confidence: Int,
        reviewNote: String,
        manualOnly: Boolean
    ): Int

    @Query(
        """
        UPDATE sms_observations
        SET status = :status
        WHERE id = :id
        """
    )
    suspend fun updateStatus(id: String, status: String): Int

    @Query(
        """
        SELECT * FROM sms_observations
        WHERE body != ''
          AND body NOT LIKE 'FV-SMS-V1:%'
        LIMIT 100
        """
    )
    suspend fun getUnencryptedBodyBatch(): List<SmsObservationEntity>

    @Query(
        """
        UPDATE sms_observations
        SET body = :encryptedBody
        WHERE id = :id
        """
    )
    suspend fun updateStoredBody(
        id: String,
        encryptedBody: String
    ): Int
}
@Dao
interface LoanDao {
    @Query("SELECT * FROM loans ORDER BY createdAt")
    fun observeAll(): Flow<List<LoanEntity>>

    @Query("SELECT * FROM loans")
    suspend fun getAll(): List<LoanEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(loan: LoanEntity)

    @Query("DELETE FROM loans WHERE accountId = :accountId")
    suspend fun delete(accountId: String)
}

@Dao
interface EpfDao {
    @Query("SELECT * FROM epf_accounts ORDER BY label")
    fun observeAll(): Flow<List<EpfAccountEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: EpfAccountEntity)

    @Query("DELETE FROM epf_accounts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM epf_accounts WHERE id = :id")
    suspend fun get(id: String): EpfAccountEntity?

    @Query("SELECT * FROM epf_accounts")
    suspend fun getAll(): List<EpfAccountEntity>
}


@Dao
interface InvestmentDao {
    @Query("SELECT * FROM investment_snapshots WHERE kind = :kind")
    suspend fun snapshots(kind: String): List<InvestmentSnapshotEntity>

    @Query("SELECT * FROM investment_snapshots ORDER BY importedAt DESC")
    fun observeSnapshots(): Flow<List<InvestmentSnapshotEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshot(snapshot: InvestmentSnapshotEntity)

    @Query("SELECT * FROM investment_txns WHERE kind = :kind")
    suspend fun txns(kind: String): List<InvestmentTxnEntity>

    @Query("SELECT * FROM investment_txns ORDER BY postedDate DESC")
    fun observeTxns(): Flow<List<InvestmentTxnEntity>>

    @Query("SELECT * FROM investment_txns WHERE id = :id")
    suspend fun txn(id: String): InvestmentTxnEntity?

    /** Insert only if new: the id is the de-duplication key. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTxn(txn: InvestmentTxnEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTxn(txn: InvestmentTxnEntity)

    @Query("DELETE FROM investment_snapshots WHERE kind = :kind AND accountRef = :accountRef")
    suspend fun deleteSnapshots(kind: String, accountRef: String)

    @Query("DELETE FROM investment_txns WHERE kind = :kind AND accountRef = :accountRef")
    suspend fun deleteTxns(kind: String, accountRef: String)

    /** Money moved into the investments account (SIP / broker debits), at cost. */
    @Query("SELECT * FROM financial_transactions WHERE toAccountId = :investments AND type = 'TRANSFER' AND occurredAt >= :since")
    suspend fun investmentDebits(investments: String, since: Long): List<FinancialTransactionEntity>
}
