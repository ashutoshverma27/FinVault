package com.finvault.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * What one stored alert (SMS or email) proves, parsed once and kept. Derived fields only: the raw text
 * stays encrypted in [SmsObservationEntity]. Re-derived (not re-posted) when [parserVersion] changes.
 */
@Entity(
    tableName = "observation_facts",
    indices = [Index("ownAccountId"), Index("amountMinor")]
)
data class ObservationFactEntity(
    @PrimaryKey val observationId: String,
    val parserVersion: Int,
    /** EVENT or NOT_FINANCIAL (the current parser no longer accepts it). */
    val disposition: String,
    /** DEBIT or CREDIT, from the point of view of [ownAccountId]. */
    val direction: String,
    /** What the parser suggested: EXPENSE, INCOME, TRANSFER or REFUND. */
    val parsedType: String,
    val amountMinor: Long,
    val occurredAt: Long,
    val receivedAt: Long,
    val rail: String,
    val sender: String,
    val isEmail: Boolean,
    val bankKey: String,
    val ownAccountId: String,
    val counterAccountId: String?,
    val accountHint: String?,
    val accountIsDebitCard: Boolean,
    /** Other masked numbers in the alert, comma separated. */
    val otherAccountHints: String,
    /** Every id the alert quotes, joined by "|" (same format as `SmsParser.extractReference`). */
    val referenceIds: String?,
    val balanceAfterMinor: Long?,
    val counterpartyKey: String?,
    /** PERSON, ORGANISATION, MERCHANT, BANK, BROKER, OWNER or UNKNOWN. */
    val counterpartyKind: String,
    val title: String,
    val categoryId: String?,
    /** SALARY, CARD_BILL, ATM, INVESTMENT, SELF_HINT, REFUND, REVERSAL or NONE. */
    val natureHint: String,
    val confidence: Int
)

/** One real-world money movement, backed by one or more alerts. See docs/FINANCIAL_REALITY_ENGINE_SPEC.md. */
@Entity(
    tableName = "financial_events",
    indices = [Index("kind"), Index("occurredAt")]
)
data class FinancialEventEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val amountMinor: Long,
    val occurredAt: Long,
    val fromAccountId: String?,
    val toAccountId: String?,
    val counterpartyKey: String?,
    /** SALARY, PERSON, INTEREST, OTHER or NONE (income kinds only). */
    val nature: String,
    /** VERIFIED, PROBABLE, UNCERTAIN or ESTIMATED. */
    val trust: String,
    val confidence: Int,
    val reasonCode: String,
    /** The event this one reverses / refunds. */
    val relatedEventId: String?,
    /** The holding an investment purchase was linked to. */
    val linkedHoldingId: String?,
    /** A bank-reported balance chain confirms the account moved by exactly this amount. */
    val balanceProven: Boolean,
    val evidenceCount: Int,
    val resolverVersion: Int,
    val updatedAt: Long
)

@Entity(
    tableName = "event_evidence",
    primaryKeys = ["eventId", "observationId"],
    indices = [Index("observationId")]
)
data class EventEvidenceEntity(
    val eventId: String,
    val observationId: String,
    /** PRIMARY, CONFIRMING, DEBIT_SIDE, CREDIT_SIDE. */
    val role: String,
    /** The rule that tied this alert to the event. */
    val matchRule: String,
    val score: Int
)

/** A balance a bank / card / user reported for an account at a moment. */
@Entity(tableName = "balance_checkpoints", indices = [Index("accountId")])
data class BalanceCheckpointEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val atMillis: Long,
    val balanceMinor: Long,
    /** ALERT today; STATEMENT / USER / CAS later. */
    val source: String,
    val observationId: String?
)

/** Two consecutive balances that don't agree with the movements between them. */
@Entity(tableName = "reconciliation_findings", indices = [Index("accountId")])
data class ReconciliationFindingEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    /** EVENTS (what the alerts imply) or LEDGER (what the ledger holds). */
    val source: String,
    val fromAtMillis: Long,
    val toAtMillis: Long,
    val expectedDeltaMinor: Long,
    val actualDeltaMinor: Long,
    val gapMinor: Long,
    /** DUPLICATE, MISSING_EVENT, WRONG_DIRECTION, ESTIMATE_IN_LEDGER, ADJUSTMENT_IN_WINDOW or UNKNOWN. */
    val cause: String,
    val refId: String?,
    val createdAt: Long
)

/** What the user changed, with enough features to find similar transactions later. */
@Entity(tableName = "user_corrections", indices = [Index("observationId"), Index("counterpartyKey")])
data class UserCorrectionEntity(
    @PrimaryKey val id: String,
    /** The alert behind the corrected transaction: survives re-resolution, unlike event ids. */
    val observationId: String?,
    val transactionId: String?,
    /** CATEGORY, SELF_TRANSFER, KIND or NATURE. */
    val field: String,
    val oldValue: String,
    val newValue: String,
    val counterpartyKey: String?,
    val amountMinor: Long,
    val createdAt: Long
)

data class LedgerLink(val observationId: String, val transactionId: String)

data class EventSummary(val id: String, val kind: String, val nature: String, val trust: String)

@Dao
interface RealityDao {

    // ---- facts ----
    @Query("SELECT * FROM sms_observations WHERE id NOT IN (SELECT observationId FROM observation_facts WHERE parserVersion = :version) LIMIT :limit")
    suspend fun observationsWithoutFacts(version: Int, limit: Int): List<SmsObservationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFacts(items: List<ObservationFactEntity>)

    @Query("SELECT * FROM observation_facts WHERE observationId = :id LIMIT 1")
    suspend fun getFact(id: String): ObservationFactEntity?

    @Query("SELECT * FROM observation_facts")
    suspend fun allFacts(): List<ObservationFactEntity>

    // ---- events ----
    @Query("DELETE FROM event_evidence")
    suspend fun clearEvidence()

    @Query("DELETE FROM financial_events")
    suspend fun clearEvents()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvents(items: List<FinancialEventEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvidence(items: List<EventEvidenceEntity>)

    @Query("SELECT * FROM financial_events")
    suspend fun allEvents(): List<FinancialEventEntity>

    @Query("SELECT * FROM event_evidence")
    suspend fun allEvidence(): List<EventEvidenceEntity>

    @Query("SELECT id, kind, nature, trust FROM financial_events")
    fun observeEventSummaries(): Flow<List<EventSummary>>

    // ---- ledger link / annotation ----
    @Query(
        """
        SELECT id AS observationId, linkedTransactionId AS transactionId FROM sms_observations WHERE linkedTransactionId IS NOT NULL
        UNION
        SELECT sourceObservationId AS observationId, id AS transactionId FROM financial_transactions WHERE sourceObservationId IS NOT NULL
        """
    )
    suspend fun ledgerLinks(): List<LedgerLink>

    @Query("SELECT * FROM financial_transactions")
    suspend fun ledgerTransactions(): List<FinancialTransactionEntity>

    @Query("UPDATE financial_transactions SET canonicalKey = NULL WHERE canonicalKey LIKE 'ev|_%' ESCAPE '|'")
    suspend fun clearEventKeys(): Int

    @Query(
        """
        UPDATE financial_transactions
        SET canonicalKey = :key, matchConfidence = :confidence, matchReason = :reason,
            needsReviewFlag = :needsReview, relatedTransactionId = :related, updatedAt = :now
        WHERE id = :id
        """
    )
    suspend fun annotate(id: String, key: String, confidence: String, reason: String, needsReview: Boolean, related: String?, now: Long): Int

    @Query("SELECT COALESCE(SUM(amountMinor), 0) FROM financial_transactions WHERE type = 'ADJUSTMENT'")
    suspend fun adjustmentTotalMinor(): Long

    // ---- verification ----
    @Query("DELETE FROM balance_checkpoints")
    suspend fun clearCheckpoints()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCheckpoints(items: List<BalanceCheckpointEntity>)

    @Query("DELETE FROM reconciliation_findings")
    suspend fun clearFindings()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFindings(items: List<ReconciliationFindingEntity>)

    @Query("SELECT * FROM reconciliation_findings ORDER BY toAtMillis DESC")
    suspend fun allFindings(): List<ReconciliationFindingEntity>

    @Query("UPDATE financial_events SET linkedHoldingId = :holdingId WHERE id = :id")
    suspend fun setHolding(id: String, holdingId: String): Int

    @Query("UPDATE financial_events SET balanceProven = 1 WHERE id IN (:ids)")
    suspend fun markBalanceProven(ids: List<String>): Int

    @Query("UPDATE financial_events SET trust = 'VERIFIED', confidence = 95 WHERE id IN (:ids) AND trust IN ('PROBABLE', 'UNCERTAIN')")
    suspend fun upgradeTrust(ids: List<String>): Int

    // ---- corrections ----
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCorrection(item: UserCorrectionEntity)

    @Query("SELECT * FROM user_corrections ORDER BY createdAt")
    suspend fun allCorrections(): List<UserCorrectionEntity>

    @Query("SELECT * FROM user_corrections WHERE id = :id")
    suspend fun getCorrection(id: String): UserCorrectionEntity?
}
