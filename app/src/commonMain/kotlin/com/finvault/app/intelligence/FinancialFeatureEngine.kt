package com.finvault.app.intelligence

import com.finvault.app.data.local.FinancialTransactionEntity
import com.finvault.app.reality.EventKind
import com.finvault.app.reality.Trust

/** What the reality layer knows about one ledger transaction. */
data class FlowTag(val kind: String, val nature: String, val trust: String)

data class FeatureQuality(
    /** Money received from a person that the user hasn't confirmed as income. */
    val unconfirmedPersonMinor: Long = 0,
    val estimatedMinor: Long = 0,
    /** Money back from investments or a loan: not income. */
    val notIncomeMinor: Long = 0
)

/**
 * The facts the intelligence engines may rely on. Reads ledger transactions together with what the
 * reality layer concluded about them, and leaves out money that isn't income or is only an estimate.
 */
object FinancialFeatureEngine {

    const val ESTIMATED_NOTE_PREFIX = "Estimated salary gap:"

    fun isEstimated(t: FinancialTransactionEntity) = t.note.startsWith(ESTIMATED_NOTE_PREFIX)

    /** Why a transaction is left out of income, or null when it counts. */
    private fun excludedReason(t: FinancialTransactionEntity, tag: FlowTag?): String? {
        if (t.type != "INCOME") return null
        if (isEstimated(t) || tag?.trust == Trust.ESTIMATED) return "ESTIMATED"
        return when (tag?.kind) {
            EventKind.RECEIPT_FROM_PERSON -> "PERSON"
            EventKind.INVESTMENT_REDEMPTION, EventKind.LOAN_DISBURSEMENT -> "NOT_INCOME"
            else -> null
        }
    }

    fun verifiedTransactions(transactions: List<FinancialTransactionEntity>, tags: Map<String, FlowTag>): List<FinancialTransactionEntity> =
        transactions.filter { excludedReason(it, tags[it.id]) == null }

    fun quality(transactions: List<FinancialTransactionEntity>, tags: Map<String, FlowTag>): FeatureQuality {
        var person = 0L; var estimated = 0L; var notIncome = 0L
        transactions.forEach { t ->
            when (excludedReason(t, tags[t.id])) {
                "PERSON" -> person += t.amountMinor
                "ESTIMATED" -> estimated += t.amountMinor
                "NOT_INCOME" -> notIncome += t.amountMinor
            }
        }
        return FeatureQuality(person, estimated, notIncome)
    }

    /** History is only as established as it is proven: poor balance coverage caps the maturity label. */
    fun cappedMaturity(byMonths: DataMaturity, coverage: Double?): DataMaturity {
        val cap = when {
            coverage == null -> DataMaturity.ESTABLISHED
            coverage < 0.25 -> DataMaturity.EARLY
            coverage < 0.5 -> DataMaturity.EMERGING
            else -> DataMaturity.ESTABLISHED
        }
        return if (byMonths.ordinal <= cap.ordinal) byMonths else cap
    }
}
