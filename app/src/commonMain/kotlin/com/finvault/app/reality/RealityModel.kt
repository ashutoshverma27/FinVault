package com.finvault.app.reality

import com.finvault.app.sms.MerchantKey
import com.finvault.app.sms.SalaryDetector
import com.finvault.app.sms.SmsParser

/** What a financial event is, in money-flow terms. Spend category is separate context. */
object EventKind {
    const val EXPENSE = "EXPENSE"
    const val CARD_PURCHASE = "CARD_PURCHASE"
    const val INCOME_SALARY = "INCOME_SALARY"
    const val INCOME_OTHER = "INCOME_OTHER"
    const val RECEIPT_FROM_PERSON = "RECEIPT_FROM_PERSON"
    const val SELF_TRANSFER = "SELF_TRANSFER"
    const val CARD_BILL_PAYMENT = "CARD_BILL_PAYMENT"
    const val INVESTMENT_PURCHASE = "INVESTMENT_PURCHASE"
    const val INVESTMENT_REDEMPTION = "INVESTMENT_REDEMPTION"
    const val REFUND = "REFUND"
    const val REVERSAL = "REVERSAL"
    const val ATM_WITHDRAWAL = "ATM_WITHDRAWAL"
    const val EMI = "EMI"
    const val LOAN_DISBURSEMENT = "LOAN_DISBURSEMENT"
    const val INTEREST = "INTEREST"
    const val FEE = "FEE"

    val incomeKinds = setOf(INCOME_SALARY, INCOME_OTHER, RECEIPT_FROM_PERSON, INTEREST)
    val spendKinds = setOf(EXPENSE, CARD_PURCHASE, EMI, FEE)
    val transferKinds = setOf(SELF_TRANSFER, CARD_BILL_PAYMENT, ATM_WITHDRAWAL, INVESTMENT_PURCHASE)

    /** The ledger transaction type an event of this kind normally becomes. */
    fun ledgerType(kind: String): String? = when (kind) {
        in spendKinds -> "EXPENSE"
        in incomeKinds, LOAN_DISBURSEMENT, INVESTMENT_REDEMPTION -> "INCOME"
        in transferKinds -> "TRANSFER"
        REFUND, REVERSAL -> "REFUND"
        else -> null
    }
}

object Trust {
    const val VERIFIED = "VERIFIED"
    const val PROBABLE = "PROBABLE"
    const val UNCERTAIN = "UNCERTAIN"
    const val ESTIMATED = "ESTIMATED"
}

object Nature {
    const val SALARY = "SALARY"
    const val PERSON = "PERSON"
    const val INTEREST = "INTEREST"
    const val OTHER = "OTHER"
    const val NONE = "NONE"
}

object CounterpartyKind {
    const val PERSON = "PERSON"
    const val ORGANISATION = "ORGANISATION"
    const val MERCHANT = "MERCHANT"
    const val BANK = "BANK"
    const val BROKER = "BROKER"
    const val OWNER = "OWNER"
    const val UNKNOWN = "UNKNOWN"
}

/** All matching windows and versions in one place (they used to be spread over three files). */
object ResolverConfig {
    const val VERSION = 1
    const val SAME_REFERENCE_WINDOW = 3 * 24 * 60 * 60_000L
    const val CROSS_CHANNEL_WINDOW = 3 * 60 * 60_000L
    const val CONFLICTING_REFERENCE_WINDOW = 15 * 60_000L
    const val SAME_CHANNEL_BALANCE_WINDOW = 30 * 60_000L
    const val SELF_TRANSFER_WINDOW = 30 * 60_000L
    const val CARD_PAYMENT_WINDOW = 3 * 24 * 60 * 60_000L
    const val REVERSAL_LOOKBACK = 60L * 24 * 60 * 60_000L
    const val REVERSAL_SAME_ACCOUNT_WINDOW = 7L * 24 * 60 * 60_000L
}

/** Who sent or received the money. Only a hint: a person is never assumed to be an employer. */
object CounterpartyClassifier {

    private val broker = Regex(
        """(?i)\b(zerodha|groww|upstox|kuvera|coin|indmoney|paytm money|etmoney|angel ?one|smallcase|vested|dhan|fyers|5 ?paisa|motilal|icici ?direct|hdfc ?sec|kotak ?sec|sharekhan|nse clearing|iccl|cams|kfin|mutual fund|amc|safegold|augmont|mmtc|digital gold|jar|wazirx|coindcx|coinswitch|mudrex|zebpay|binance)\b"""
    )
    private val bank = Regex("""(?i)\b(bank|bnk|cards?|finance|nbfc)\b""")
    private val nameLike = Regex("""^[A-Za-z][A-Za-z.' ]{1,38}$""")

    fun classify(raw: String?, ownerNames: List<String>): String {
        val name = raw?.replace(Regex("(?i)^from\\s+"), "")?.trim().orEmpty()
        if (name.isBlank()) return CounterpartyKind.UNKNOWN
        if (ownerNames.any { MerchantKey.isOwnerName(name, it) }) return CounterpartyKind.OWNER
        if (broker.containsMatchIn(name)) return CounterpartyKind.BROKER
        if (SalaryDetector.looksLikeOrganisation(name)) return CounterpartyKind.ORGANISATION
        if (bank.containsMatchIn(name)) return CounterpartyKind.BANK
        if (SmsParser.categoryFor(name) != null) return CounterpartyKind.MERCHANT
        if (name.contains('@')) {
            val local = name.substringBefore('@')
            if (local.filter { it.isDigit() }.length >= 10 && local.all { it.isDigit() }) return CounterpartyKind.PERSON
            val tokens = local.split('.', '-', '_').filter { it.isNotBlank() }
            return if (tokens.isNotEmpty() && tokens.size <= 3 && tokens.all { t -> t.all { it.isLetter() } && t.length >= 3 })
                CounterpartyKind.PERSON else CounterpartyKind.UNKNOWN
        }
        val tokens = name.split(' ').filter { it.isNotBlank() }
        if (nameLike.matches(name) && tokens.size in 1..4 && tokens.all { it.trim('.').length >= 2 } && tokens.size >= 2) {
            return CounterpartyKind.PERSON
        }
        return CounterpartyKind.UNKNOWN
    }
}

/** Small stable hash for ids (no platform crypto in common code). */
fun stableHash(text: String): String {
    var h = -0x340d631b7bdddcdbL
    for (c in text) {
        h = h xor c.code.toLong()
        h *= 0x100000001b3L
    }
    return h.toULong().toString(16).padStart(16, '0')
}
