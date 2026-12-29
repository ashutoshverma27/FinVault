package com.finvault.app.data.repository

import com.finvault.app.data.repository.FinVaultRepository.Companion.BANK
import com.finvault.app.data.repository.FinVaultRepository.Companion.CREDIT_CARD

/**
 * Decides whether an SMS and an email describe the same payment, so it is
 * counted once. Type is not compared because the two are often worded
 * differently (or one was already turned into a transfer); what must agree is
 * the amount, the direction and the account, close in time.
 */
object SameMovement {

    data class Movement(
        val type: String,
        val amountMinor: Long,
        val occurredAt: Long,
        /** Account money left (bank / card), if any. */
        val from: String?,
        /** Account money arrived in, if any. */
        val to: String?,
        val reference: String?,
        val isEmail: Boolean
    )

    /** Bank emails can lag the SMS for the same payment by a few hours. */
    const val WINDOW = 3 * 60 * 60_000L
    /** Same reference: can be days apart (delayed statement-style alerts). */
    const val REFERENCE_WINDOW = 3 * 24 * 60 * 60_000L
    /** Exact full reference on SMS and email: still one payment if the mail is several days late. */
    const val EXACT_REFERENCE_WINDOW = 14 * 24 * 60 * 60_000L
    /** Emails often quote a different id than the SMS; then they must be this close. */
    const val CONFLICTING_REFERENCE_WINDOW = 15 * 60_000L
    private const val CLOSE = 30 * 60_000L

    fun matches(a: Movement, b: Movement): Boolean {
        if (a.amountMinor != b.amountMinor) return false
        val gap = kotlin.math.abs(a.occurredAt - b.occurredAt)
        val sameReference = referencesMatch(a.reference, b.reference)
        if (sameReference == false && fullNetworkRef(a.reference) && fullNetworkRef(b.reference)) return false
        val exact = a.reference != null && b.reference != null && a.reference.equals(b.reference, ignoreCase = true)
        val maxGap = when {
            exact -> EXACT_REFERENCE_WINDOW
            sameReference == true -> REFERENCE_WINDOW
            sameReference == false -> CONFLICTING_REFERENCE_WINDOW
            else -> WINDOW
        }
        if (gap > maxGap) return false
        // A matching reference proves it's one payment, however late the second alert came.
        val close = gap <= CLOSE || sameReference == true
        val aOut = a.type == "EXPENSE" || a.type == "TRANSFER"
        val bOut = b.type == "EXPENSE" || b.type == "TRANSFER"
        val outgoing = aOut && bOut && sameAccount(a.from, b.from, close)
        val incoming = a.type != "EXPENSE" && b.type != "EXPENSE" && sameAccount(a.to, b.to, close)
        return outgoing || incoming
    }

    fun referencesMatch(a: String?, b: String?): Boolean? {
        if (a == null || b == null) return null
        if (a.equals(b, ignoreCase = true)) return true
        // Two full network IDs must match exactly; a shared last-10 suffix is not enough.
        if (fullNetworkRef(a) && fullNetworkRef(b)) return false
        return a.length >= 10 && b.length >= 10 && a.takeLast(10) == b.takeLast(10)
    }

    /**
     * A bank alert and a payment-app / gold-merchant alert for the same rupee amount,
     * close in time, are one payment even when they quote different IDs.
     * Two bank alerts with different full references stay two payments.
     */
    fun companionAlerts(
        aBankSender: Boolean,
        bBankSender: Boolean,
        amountSame: Boolean,
        gapMillis: Long,
        investment: Boolean,
        sameDay: Boolean = false
    ): Boolean {
        if (!amountSame || aBankSender == bBankSender) return false
        if (investment && sameDay) return true
        val window = if (investment) WINDOW else CLOSE
        return gapMillis <= window
    }

    /**
     * PhonePe / gold-app copies of one daily gold debit. Same amount on the same
     * day (or within a few hours across midnight) is one investment. Different
     * days stay two, even when the rupee amount is identical.
     */
    fun investmentCopies(
        aInvestment: Boolean,
        bInvestment: Boolean,
        amountSame: Boolean,
        gapMillis: Long,
        sameDay: Boolean,
        aBankSender: Boolean = false,
        bBankSender: Boolean = false
    ): Boolean {
        if (!aInvestment || !bInvestment || !amountSame) return false
        // Two bank debits of the same gold amount stay two unless a shared reference already matched.
        if (aBankSender && bBankSender) return false
        return sameDay || gapMillis <= WINDOW
    }

    /** SMS and email from the same wallet / app, same amount, close in time. */
    fun sameIssuerCopies(
        aIssuer: String?,
        bIssuer: String?,
        amountSame: Boolean,
        gapMillis: Long,
        crossChannel: Boolean,
        sameDay: Boolean = false,
        investment: Boolean = false
    ): Boolean {
        if (!amountSame || !crossChannel || aIssuer == null || aIssuer != bIssuer) return false
        if (investment && sameDay) return true
        return gapMillis <= WINDOW
    }

    private fun fullNetworkRef(ref: String?) =
        ref != null && ref.length >= 12 && ref.all { it.isDigit() }

    private fun specific(id: String) = id.startsWith("bank_") || id.startsWith("card_")

    private fun kind(id: String) = when {
        id == BANK || id.startsWith("bank_") -> "bank"
        id == CREDIT_CARD || id.startsWith("card_") -> "card"
        else -> null
    }

    private fun sameAccount(a: String?, b: String?, close: Boolean): Boolean {
        if (a == null || b == null) return false
        if (a == b) return specific(a) || ((a == BANK || a == CREDIT_CARD) && close)
        // One alert named the account, the other didn't: same kind of account, close in time.
        val generic = a == BANK || a == CREDIT_CARD || b == BANK || b == CREDIT_CARD
        return generic && close && kind(a) != null && kind(a) == kind(b)
    }
}
