package com.finvault.app.data.local

import androidx.room.Entity
import kotlin.math.roundToLong
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    // ASSET, LIABILITY, EQUITY, INCOME, EXPENSE
    val accountType: String,
    val currency: String = "INR",
    val isSystem: Boolean = false,
    val createdAt: Long = com.finvault.app.platform.nowMillis(),
    /**
     * Is this really the user's account? CONFIRMED (proven by a bill / balance / limit or enough bank
     * alerts), POSSIBLE (seen, not proven: kept out of account lists and counts), MINE / NOT_MINE (user said).
     */
    @androidx.room.ColumnInfo(defaultValue = "CONFIRMED") val ownership: String = CONFIRMED
) {
    companion object {
        const val CONFIRMED = "CONFIRMED"
        const val POSSIBLE = "POSSIBLE"
        const val MINE = "MINE"
        const val NOT_MINE = "NOT_MINE"
    }

    val isOwned: Boolean get() = ownership == CONFIRMED || ownership == MINE
}

@Entity(
    tableName = "financial_transactions",
    indices = [
        Index("occurredAt"),
        Index("type"),
        Index(value = ["sourceObservationId"], unique = true)
    ]
)
data class FinancialTransactionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val amountMinor: Long,
    // EXPENSE, INCOME, TRANSFER, REFUND (reduces an expense category),
    // ADJUSTMENT (balance correction against opening equity)
    val type: String,
    val fromAccountId: String?,
    val toAccountId: String?,
    val categoryAccountId: String?,
    val occurredAt: Long,
    val note: String = "",
    val createdAt: Long = com.finvault.app.platform.nowMillis(),

    // Links an approved SMS observation to exactly one ledger transaction.
    val sourceObservationId: String? = null
)

@Entity(
    tableName = "journal_entries",
    foreignKeys = [
        ForeignKey(
            entity = FinancialTransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["transactionId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [Index(value = ["transactionId"], unique = true)]
)
data class JournalEntryEntity(
    @PrimaryKey val id: String,
    val transactionId: String,
    val description: String,
    val postedAt: Long = com.finvault.app.platform.nowMillis()
)

@Entity(
    tableName = "journal_lines",
    foreignKeys = [
        ForeignKey(
            entity = JournalEntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["journalEntryId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index("journalEntryId"),
        Index("accountId")
    ]
)
data class JournalLineEntity(
    @PrimaryKey val id: String,
    val journalEntryId: String,
    val accountId: String,
    val debitMinor: Long,
    val creditMinor: Long
)

/**
 * Something the app learned from the user's corrections, keyed by a
 * normalised merchant / payee name (see MerchantKey).
 *
 *  - CATEGORY: expenses and refunds from this merchant go to [targetId] (an expense category).
 *  - SELF: this payee / payer is the user's own account [targetId], so money
 *    sent to or received from them is a transfer, not spending or income.
 */
@Entity(tableName = "merchant_rules")
data class MerchantRuleEntity(
    @PrimaryKey val merchantKey: String,
    val kind: String,
    val targetId: String,
    val updatedAt: Long = com.finvault.app.platform.nowMillis()
) {
    companion object {
        const val CATEGORY = "CATEGORY"
        const val SELF = "SELF"
        /** [merchantKey] is the user's own name: money to / from it is always a transfer. */
        const val OWNER = "OWNER"
        /** [merchantKey] = "acct:<account id>" that was merged into account [targetId]. */
        const val ACCOUNT_ALIAS = "ACCOUNT_ALIAS"
        /** [merchantKey] = "due:<transaction id>": user said this card charge is not owed; [targetId] = card. */
        const val NOT_DUE = "NOT_DUE"
        /** [merchantKey] = "duemerchant:<card>:<merchant key>": never count this merchant in that card's due. */
        const val NOT_DUE_MERCHANT = "NOT_DUE_MERCHANT"
        /** Legacy (DB ≤ 6): billing day; moved to [CardEntity.billingDay] by MIGRATION_6_7. */
        const val BILL_DAY = "BILL_DAY"
    }
}

data class AccountBalance(
    val accountId: String,
    val name: String,
    val accountType: String,
    val balanceMinor: Long,
    /** See [AccountEntity.ownership]. */
    val ownership: String = AccountEntity.CONFIRMED
) {
    val isOwned: Boolean get() = ownership == AccountEntity.CONFIRMED || ownership == AccountEntity.MINE
}

/**
 * Stores only SMS messages that look like financial transactions.
 * Non-financial messages and OTP messages are not stored.
 */
@Entity(
    tableName = "sms_observations",
    indices = [
        Index("status"),
        Index("receivedAt")
    ]
)
data class SmsObservationEntity(
    @PrimaryKey
    val id: String,

    val sender: String,
    val body: String,
    val receivedAt: Long,

    val suggestedAmountMinor: Long,
    val suggestedType: String,
    val suggestedTitle: String,

    val confidence: Int,
    val reviewNote: String,
    val manualOnly: Boolean,

    // NEEDS_REVIEW, AUTO_POSTED (in ledger, not yet checked), POSTED, IGNORED,
    // MERGED (already recorded by another SMS: the other half of a self transfer,
    // or a second alert for the same payment)
    val status: String = "NEEDS_REVIEW",

    /** For MERGED: the ledger transaction this alert was matched to (evidence link). */
    val linkedTransactionId: String? = null
)

/**
 * One mutual fund scheme or stock from a CAS statement. Units come from the
 * latest imported CAS; [price] is refreshed daily (AMFI NAV / NSE close).
 */
@Entity(tableName = "holdings")
data class HoldingEntity(
    /** "MF_<ISIN>" or "STOCK_<ISIN>" */
    @PrimaryKey val id: String,
    val isin: String,
    val name: String,
    /** MF or STOCK */
    val assetType: String,
    val units: Double,
    val price: Double,
    /** Date of [price] as printed by the source, e.g. "25-Nov-2026". */
    val priceDate: String,
    /** Where the units came from, e.g. "CAMS CAS", "CDSL CAS". */
    val source: String,
    val updatedAt: Long = com.finvault.app.platform.nowMillis()
) {
    val valueMinor: Long get() = (units * price * 100).roundToLong()
}

/** A credit card statement ("total due ₹X, due by DATE") captured from SMS / email. */
@Entity(tableName = "card_statements", indices = [Index("cardAccountId")])
data class CardStatementEntity(
    /** cardAccountId + due date (or statement month), so SMS + email of one statement are stored once. */
    @PrimaryKey val id: String,
    val cardAccountId: String,
    val totalDueMinor: Long,
    val minDueMinor: Long?,
    val dueDateMillis: Long?,
    val statementAtMillis: Long,
    val source: String,
    /** Billing period printed on the bill ("01 Nov – 30 Nov"), end of day. */
    val periodStartMillis: Long? = null,
    val periodEndMillis: Long? = null,
    val creditLimitMinor: Long? = null,
    /** Only a "bill of ₹X is due on …" reminder has been seen for this bill so far. */
    @androidx.room.ColumnInfo(defaultValue = "0") val isReminder: Boolean = false,
    /** [statementAtMillis] was printed in the message (not derived from when it arrived). */
    @androidx.room.ColumnInfo(defaultValue = "0") val datePrinted: Boolean = false,
    val receivedAt: Long? = null
)

/** Per-card settings and facts learned from SMS / email. One row per `card_` account. */
@Entity(tableName = "cards")
data class CardEntity(
    @PrimaryKey val accountId: String,
    /** Day of month (1–31) the bill is generated. */
    val billingDay: Int? = null,
    /** DETECTED from bills, or MANUAL (set by the user; never overwritten by detection). */
    val billingDaySource: String = DETECTED,
    /** Usual days from bill date to due date, learned from bills. */
    val dueGapDays: Int? = null,
    val creditLimitMinor: Long? = null,
    val availableLimitMinor: Long? = null,
    val availableAt: Long? = null,
    val updatedAt: Long = com.finvault.app.platform.nowMillis()
) {
    companion object {
        const val DETECTED = "DETECTED"
        const val MANUAL = "MANUAL"
    }
}

/** How well an account's ledger balance agrees with what the bank / card issuer reported. */
data class AccountHealth(
    val accountId: String,
    /** Latest balance printed in an SMS / email, and when. */
    val reportedMinor: Long? = null,
    val reportedAt: Long? = null,
    /** App balance minus what the bank's figure implies today (0 = reconciled). */
    val differenceMinor: Long? = null,
    val statement: CardStatementEntity? = null,
    /** Paid towards [statement] since it was generated. */
    val paidSinceStatementMinor: Long = 0,
    /**
     * Cards only: what is really owed now = unpaid statement + new spends since it
     * (or spends since the last bill payment when no statement was captured).
     */
    val dueNowMinor: Long? = null,
    /** Cards only: spends since the statement / last payment. */
    val newChargesMinor: Long = 0,
    /** Cards only: start of the "new spends" window. */
    val newSinceMillis: Long? = null,
    /** Cards only: charges the user marked as not owed. */
    val excludedIds: Set<String> = emptySet(),
    /** Cards only: bill payments counted against the due (incl. ones that didn't name the card). */
    val countedPaymentIds: Set<String> = emptySet(),
    /** Cards only: day of month the statement is generated, if the user set it. */
    val billingDay: Int? = null,
    /** Cards only: unpaid part of the current bill (what's due by the due date). */
    val billDueMinor: Long = 0,
    /** Cards only: spends after the billing date, net of any overpayment; goes on the next bill. */
    val unbilledMinor: Long = 0,
    /** Cards only: minimum due still to pay on the current bill. */
    val minDueRemainingMinor: Long? = null,
    /** Cards only: PAID, UNPAID, MIN_PAID, OVERDUE or NO_BILL_YET. */
    val billStatus: String? = null,
    val dueDateMillis: Long? = null,
    /** Cards only: charges on the current bill are those in (billFromMillis, billToMillis]. */
    val billFromMillis: Long? = null,
    val billToMillis: Long? = null,
    val nextBillMillis: Long? = null,
    val creditLimitMinor: Long? = null,
    val availableLimitMinor: Long? = null
)

/** A transaction joined with the display names of its accounts. */
data class TransactionListItem(
    val id: String,
    val title: String,
    val amountMinor: Long,
    val type: String,
    val occurredAt: Long,
    val note: String,
    val sourceObservationId: String?,
    val categoryId: String?,
    val toAccountId: String?,
    val fromAccountId: String? = null,
    val categoryName: String?,
    val fromName: String?,
    val toName: String?
)

/** A loan (home, car, …). Its outstanding amount is the balance of its `loan_` LIABILITY account. */
@Entity(tableName = "loans")
data class LoanEntity(
    @PrimaryKey val accountId: String,
    /** HOME, CAR, PERSONAL, EDUCATION or OTHER. */
    val kind: String,
    val lender: String,
    /** Yearly interest rate in basis points (8.5% = 850). */
    val rateBp: Int,
    val emiMinor: Long,
    /** Day of month (1–31) the EMI is paid. */
    val emiDay: Int,
    /** Bank / cash account the EMI is paid from. */
    val payFromAccountId: String,
    /** Last month ("2026-12") whose EMI was added to the ledger. */
    val lastPostedMonth: String?,
    val createdAt: Long = com.finvault.app.platform.nowMillis()
)

/** One EPF member account (one per employer). Balances are as on [asOfMillis]. */
@Entity(tableName = "epf_accounts")
data class EpfAccountEntity(
    @PrimaryKey val id: String,
    val label: String,
    val employeeMinor: Long,
    val employerMinor: Long,
    /** EPS: paid out as a pension, so not counted in net worth. */
    val pensionMinor: Long,
    val asOfMillis: Long,
    val monthlyEmployeeMinor: Long = 0,
    val monthlyEmployerMinor: Long = 0,
    val monthlyPensionMinor: Long = 0,
    /** Yearly EPF interest rate in basis points (8.25% = 825). */
    val rateBp: Int = 825,
    /** MANUAL or PASSBOOK. */
    val source: String = "MANUAL",
    /** Confirmed EPF contributions whose employee / employer split wasn't stated (EPFO SMS). Counted. */
    @androidx.room.ColumnInfo(defaultValue = "0") val unsplitMinor: Long = 0
)

/**
 * A verified position of one investment account: the opening snapshot (first CAS / passbook / manual
 * entry) or a later statement used to reconcile. The latest OPENING is the base; nothing overwrites it.
 * MF account = one scheme in one folio ("<folio>|<isin>"); EPF account = the epf_accounts id.
 */
@Entity(tableName = "investment_snapshots", indices = [Index("kind", "accountRef")])
data class InvestmentSnapshotEntity(
    @PrimaryKey val id: String,
    /** MF or EPF */
    val kind: String,
    val accountRef: String,
    val isin: String? = null,
    val folio: String? = null,
    val name: String? = null,
    /** ISO date the statement's balances are as of. */
    val asOfDate: String,
    val units: Double? = null,
    val employeeMinor: Long? = null,
    val employerMinor: Long? = null,
    val pensionMinor: Long? = null,
    /** CAS, PASSBOOK, EPFO_SMS, MANUAL */
    val source: String,
    /** OPENING or VERIFIED */
    val role: String,
    /** For VERIFIED: what the app had calculated for the same date. */
    val calculatedUnits: Double? = null,
    val calculatedMinor: Long? = null,
    /** OPENING, OK or MISMATCH */
    val status: String,
    val note: String = "",
    val importedAt: Long = com.finvault.app.platform.nowMillis()
)

/**
 * One posted (or pending / failed) movement in an investment account after its opening snapshot.
 * [id] is the de-duplication key, so processing the same statement or message twice changes nothing.
 */
@Entity(tableName = "investment_txns", indices = [Index("kind", "accountRef")])
data class InvestmentTxnEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val accountRef: String,
    val isin: String? = null,
    val folio: String? = null,
    /** PURCHASE, SIP, REDEMPTION, SWITCH_IN, SWITCH_OUT, DIV_REINVEST, CONTRIBUTION, INTEREST, TRANSFER_IN, TRANSFER_OUT, WITHDRAWAL, ADJUSTMENT */
    val type: String,
    /** ISO date of the transaction (debit / request). */
    val tradeDate: String,
    /** ISO date units were allotted / the entry was posted. Positions count this date. */
    val postedDate: String,
    /** EPF wage ("due") month, "2026-11". */
    val wageMonth: String? = null,
    /** Always positive; [type] gives the direction (ADJUSTMENT may be negative). */
    val units: Double? = null,
    val nav: Double? = null,
    val amountMinor: Long? = null,
    val employeeMinor: Long? = null,
    val employerMinor: Long? = null,
    val pensionMinor: Long? = null,
    /** CAS, PASSBOOK, SMS, EMAIL, MANUAL */
    val source: String,
    val sourceRef: String? = null,
    /** POSTED, PENDING_REVIEW, FAILED or SUPERSEDED (replaced by a statement entry; kept for audit). */
    val status: String,
    val estimated: Boolean = false,
    /** For SUPERSEDED: the statement entry that replaced it. */
    val replacedBy: String? = null,
    /** Bank debit (ledger transaction) this allotment paid for. */
    val ledgerTransactionId: String? = null,
    val note: String = "",
    val createdAt: Long = com.finvault.app.platform.nowMillis()
)
