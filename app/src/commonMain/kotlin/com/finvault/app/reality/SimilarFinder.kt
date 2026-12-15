package com.finvault.app.reality

import com.finvault.app.data.local.FinancialTransactionEntity
import com.finvault.app.data.local.UserCorrectionEntity
import com.finvault.app.sms.MerchantKey

/** Finds past transactions a user's correction probably applies to. Only proposes; the user confirms. */
object SimilarFinder {

    const val CATEGORY = "CATEGORY"
    const val SELF_TRANSFER = "SELF_TRANSFER"

    fun find(correction: UserCorrectionEntity, transactions: List<FinancialTransactionEntity>, limit: Int = 50): List<FinancialTransactionEntity> {
        val key = correction.counterpartyKey ?: return emptyList()
        return transactions.asSequence()
            .filter { it.id != correction.transactionId && it.type != "ADJUSTMENT" }
            .filter { MerchantKey.fromTitle(it.title) == key }
            .filter { t ->
                when (correction.field) {
                    CATEGORY -> (t.type == "EXPENSE" || t.type == "REFUND") && t.categoryAccountId != correction.newValue
                    SELF_TRANSFER -> t.type == "EXPENSE" || t.type == "INCOME"
                    else -> false
                }
            }
            .sortedByDescending { it.occurredAt }
            .take(limit)
            .toList()
    }
}
