package com.finvault.app.sms

import com.finvault.app.data.local.AccountEntity
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.platform.atTimeMillis
import com.finvault.app.platform.isAfter
import com.finvault.app.platform.isBefore
import com.finvault.app.platform.minusDays
import com.finvault.app.platform.systemZone
import com.finvault.app.platform.toLocalDate
import kotlinx.datetime.yearMonth

/** A ledger command for an SMS plus any per-bank accounts it needs. */
data class SmsPosting(
    val command: TransactionCommand,
    val accounts: List<AccountEntity>,
    /** The user's own account this SMS is about (the masked a/c or card). */
    val ownAccountId: String,
    /** Normalised merchant / payee name, used for learned rules. */
    val merchantKey: String? = null,
    /** UPI / IMPS / NEFT reference. Both sides of a transfer quote the same one. */
    val referenceId: String? = null,
    /** Other masked account numbers in the SMS (e.g. the account the money went to). */
    val otherAccountHints: List<String> = emptyList(),
    /** Balance after this transaction as printed by the bank. */
    val balanceAfterMinor: Long? = null,
    /** Last digits of the account the alert is about (to compare alerts about the same account). */
    val accountHint: String? = null,
    /** [accountHint] is a debit card's number, not the bank account's. */
    val accountIsDebitCard: Boolean = false
)

/** Turns a detected SMS into a ledger command using the parser's suggestions. */
object SmsTransactionMapper {

    private val bankNames = linkedMapOf(
        "HDFC" to "HDFC", "ICICI" to "ICICI", "SBI" to "SBI", "AXIS" to "Axis", "KOTAK" to "Kotak",
        "KMB" to "Kotak", "YES" to "Yes Bank", "IDFC" to "IDFC First", "INDUS" to "IndusInd",
        "PNB" to "PNB", "BOB" to "Bank of Baroda", "BARODA" to "Bank of Baroda", "CANARA" to "Canara",
        "CANBNK" to "Canara", "UNION" to "Union Bank", "UBI" to "Union Bank", "FEDERAL" to "Federal",
        "FEDBNK" to "Federal", "RBL" to "RBL", "AUBANK" to "AU Bank", "IDBI" to "IDBI", "CITI" to "Citi",
        "SCB" to "Standard Chartered", "HSBC" to "HSBC", "PYTMBK" to "Paytm Bank", "PAYTMB" to "Paytm Bank", "AIRBNK" to "Airtel Bank", "AIRTPB" to "Airtel Bank",
        "AMEX" to "Amex", "AMERICANEXPRESS" to "Amex", "AEXP" to "Amex", "SBICARD" to "SBI", "SBICRD" to "SBI", "ONECARD" to "OneCard", "SLICE" to "Slice", "JUPITER" to "Jupiter", "FI" to "Fi",
        "PLUXEE" to "Pluxee", "SODEXO" to "Pluxee"
    )

    /**
     * When the alert arrives in a different month than the transaction (a payment on
     * the 31st whose SMS / email comes on the 1st), use the date written in the message.
     */
    fun occurredAt(parsed: ParsedSms, receivedAt: Long): Long {
        val date = parsed.transactionDate ?: return receivedAt
        val zone = systemZone
        val received = receivedAt.toLocalDate(zone)
        if (date.isAfter(received) || date.isBefore(received.minusDays(5))) return receivedAt
        if (date.yearMonth == received.yearMonth) return receivedAt
        return date.atTimeMillis(23, 59, zone)
    }

    fun bankDisplayNames(): List<String> = bankNames.values.distinct()

    /** Normalised bank keys used in account ids ("hdfc", "bankofbaroda"…). */
    fun knownBankKeys(): Set<String> =
        bankNames.values.map { it.lowercase().replace(Regex("[^a-z0-9]"), "") }.toSet()

    fun command(item: SmsObservationEntity, plainBody: String): TransactionCommand? =
        posting(item, plainBody)?.command

    fun posting(item: SmsObservationEntity, plainBody: String): SmsPosting? {
        if (item.manualOnly) return null
        val parsed = SmsParser.parse(plainBody) ?: return null

        val type = runCatching { TransactionCommand.Type.valueOf(item.suggestedType) }
            .getOrDefault(TransactionCommand.Type.EXPENSE)
        val title = item.suggestedTitle.takeUnless { it == "SMS transaction" } ?: parsed.title
        val bank = bankFor(item.sender, plainBody)
        val note = if (item.sender.startsWith("EMAIL:")) "From email · $bank" else "From SMS · $bank"
        val category = parsed.suggestedCategoryId
        val newAccounts = mutableListOf<AccountEntity>()
        val at = occurredAt(parsed, item.receivedAt)

        /** Replace a generic bank / card account with the specific masked one, if known. */
        fun own(genericId: String): String {
            val hint = parsed.accountHint?.takeLast(4) ?: return genericId
            val key = bank.lowercase().replace(Regex("[^a-z0-9]"), "")
            return when (genericId) {
                FinVaultRepository.BANK -> {
                    val id = "bank_${key}_$hint"
                    newAccounts += AccountEntity(id, "$bank ••$hint", "ASSET", ownership = AccountEntity.POSSIBLE)
                    id
                }
                FinVaultRepository.CREDIT_CARD -> {
                    val id = "card_${key}_$hint"
                    newAccounts += AccountEntity(id, "$bank Card ••$hint", "LIABILITY", ownership = AccountEntity.POSSIBLE)
                    id
                }
                else -> genericId
            }
        }

        val command: TransactionCommand
        val ownAccount: String

        when (type) {
            TransactionCommand.Type.EXPENSE -> {
                ownAccount = own(parsed.suggestedAccountId)
                command = TransactionCommand(
                    title = title,
                    amountMinor = item.suggestedAmountMinor,
                    type = type,
                    fromAccountId = ownAccount,
                    categoryAccountId = category?.takeIf { it.startsWith("expense_") }
                        ?: FinVaultRepository.GENERAL_EXPENSE,
                    note = note,
                    occurredAt = at
                )
            }

            TransactionCommand.Type.INCOME -> {
                // Income can only land in an asset account.
                val generic = parsed.suggestedAccountId.takeUnless { it == FinVaultRepository.CREDIT_CARD }
                    ?: FinVaultRepository.BANK
                ownAccount = own(generic)
                command = TransactionCommand(
                    title = title,
                    amountMinor = item.suggestedAmountMinor,
                    type = type,
                    toAccountId = ownAccount,
                    categoryAccountId = category?.takeIf { it.startsWith("income_") }
                        ?: FinVaultRepository.OTHER_INCOME,
                    note = note,
                    occurredAt = at
                )
            }

            TransactionCommand.Type.REFUND -> {
                ownAccount = own(parsed.suggestedAccountId)
                command = TransactionCommand(
                    title = title,
                    amountMinor = item.suggestedAmountMinor,
                    type = type,
                    toAccountId = ownAccount,
                    categoryAccountId = category?.takeIf { it.startsWith("expense_") }
                        ?: FinVaultRepository.GENERAL_EXPENSE,
                    note = note,
                    occurredAt = at
                )
            }

            TransactionCommand.Type.TRANSFER -> {
                val destination = parsed.suggestedDestinationId
                // A card "payment received" SMS carries the card's number; a bank debit carries the bank's.
                val isCardSide = destination == FinVaultRepository.CREDIT_CARD &&
                        Regex("""(?i)(received|credited|thank you)""").containsMatchIn(plainBody) &&
                        !Regex("""(?i)\b(debited|deducted)\b""").containsMatchIn(plainBody)
                val from: String
                val to: String
                if (isCardSide) {
                    from = FinVaultRepository.BANK
                    to = own(FinVaultRepository.CREDIT_CARD)
                    ownAccount = to
                } else {
                    from = own(parsed.suggestedAccountId)
                    to = destination?.takeUnless { it == from }
                        ?: if (from == FinVaultRepository.CASH) FinVaultRepository.BANK else FinVaultRepository.CASH
                    ownAccount = from
                }
                command = TransactionCommand(
                    title = title,
                    amountMinor = item.suggestedAmountMinor,
                    type = type,
                    fromAccountId = from,
                    toAccountId = if (to == from) FinVaultRepository.CASH else to,
                    note = note,
                    occurredAt = at
                )
            }
        }

        return SmsPosting(
            command = command,
            accounts = newAccounts,
            ownAccountId = ownAccount,
            merchantKey = MerchantKey.fromMerchant(parsed.merchant),
            referenceId = parsed.referenceId,
            otherAccountHints = parsed.otherAccountHints,
            balanceAfterMinor = parsed.balanceAfterMinor,
            accountHint = parsed.accountHint?.takeLast(4),
            accountIsDebitCard = parsed.accountIsDebitCard
        )
    }

    /** "VM-HDFCBK-S" -> "HDFC"; unknown senders fall back to the header itself. */
    /** Bank or card issuer for this sender, or null if the sender isn't one (payment app, merchant, unknown). */
    fun knownBank(sender: String): String? {
        if (sender.startsWith("EMAIL:")) {
            // "cards.axisbank.com", "alerts.hdfcbank.bank.in": check every label of the domain.
            val labels = sender.removePrefix("EMAIL:").uppercase().split('.')
            return labels.firstNotNullOfOrNull { label ->
                bankNames.entries.firstOrNull { label.startsWith(it.key) || (it.key.length >= 4 && label.contains(it.key)) }?.value
            }
        }
        val parts = sender.trim().uppercase().split('-')
        val header = if (parts.size >= 2 && parts[0].length == 2) parts[1] else parts.first()
        return bankNames.entries.firstOrNull { header.startsWith(it.key) || (it.key.length >= 4 && header.contains(it.key)) }?.value
    }

    private val bodyBankPattern = Regex(
        """(?i)\b(HDFC|ICICI|SBI|State Bank|Axis|Kotak|Yes Bank|IDFC|IndusInd|PNB|Bank of Baroda|BOB|Canara|Union Bank|Federal|RBL|AU Small|AU Bank|IDBI|Citi|Standard Chartered|HSBC|Amex|American Express|OneCard|Slice)\b"""
    )

    private val bodyBankNames = mapOf(
        "STATE BANK" to "SBI", "BOB" to "Bank of Baroda", "AU SMALL" to "AU Bank", "AMERICAN EXPRESS" to "Amex"
    )

    /**
     * The bank whose account this alert is about. A bank's own SMS / email names it
     * in the sender; payment apps (PhonePe, Paytm, Amazon…) name it in the text,
     * e.g. "Paid Rs 100 from HDFC Bank a/c XX2397".
     */
    fun bankFor(sender: String, body: String): String {
        knownBank(sender)?.let { return it }
        bodyBankPattern.find(body)?.value?.uppercase()?.let { found ->
            bodyBankNames[found]?.let { return it }
            bankNames[found]?.let { return it }
            bankNames.entries.firstOrNull { found.startsWith(it.key) }?.let { return it.value }
            return found.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase() } }
        }
        return bankName(sender)
    }

    /** [name] is a bank / card issuer we know (not a fallback built from an unknown sender). */
    fun isBankName(name: String): Boolean = name in bankNames.values || name in bodyBankNames.values

    /** PhonePe / GPay / Paytm and similar wallets. Their alerts often repeat the bank debit. */
    fun isPaymentApp(sender: String): Boolean {
        val raw = sender.removePrefix("EMAIL:").uppercase()
        return listOf(
            "PHONPE", "PHONEPE", "PAYTM", "GPAY", "GOOGLEPAY", "BHIM",
            "MOBIKWIK", "FREECHARGE", "JIOPAY",
            "SAFEGOLD", "MMTC", "AUGMONT", "GULLAK", "MYJAR"
        ).any { raw.contains(it) }
    }

    /** Same issuer on SMS and email, e.g. AD-PLUXEE and EMAIL:pluxee.in. */
    fun issuerKey(sender: String): String? {
        knownBank(sender)?.let { return it.lowercase().replace(Regex("[^a-z0-9]"), "") }
        val raw = sender.removePrefix("EMAIL:").uppercase()
        return when {
            raw.contains("PLUXEE") || raw.contains("SODEXO") -> "pluxee"
            raw.contains("PHONPE") || raw.contains("PHONEPE") -> "phonepe"
            raw.contains("PAYTM") -> "paytm"
            raw.contains("GPAY") || raw.contains("GOOGLEPAY") -> "gpay"
            raw.contains("SAFEGOLD") || raw.contains("SAFE GOLD") -> "safegold"
            raw.contains("MMTC") -> "mmtc"
            raw.contains("AUGMONT") -> "augmont"
            raw.contains("GULLAK") -> "gullak"
            raw.contains("MYJAR") || raw.contains("JARAPP") -> "jar"
            else -> null
        }
    }

    fun bankName(sender: String): String {
        knownBank(sender)?.let { return it }
        if (sender.startsWith("EMAIL:")) {
            val domain = sender.removePrefix("EMAIL:").substringBefore('.')
            return domain.replaceFirstChar { it.titlecase() }.ifBlank { "Bank" }
        }
        val parts = sender.trim().uppercase().split('-')
        val header = if (parts.size >= 2 && parts[0].length == 2) parts[1] else parts.first()
        bankNames.entries.firstOrNull { header.startsWith(it.key) || (it.key.length >= 4 && header.contains(it.key)) }?.let { return it.value }
        val letters = header.filter { it.isLetter() }
        return if (letters.length >= 3) letters.take(6).lowercase().replaceFirstChar { it.titlecase() }
        else "Bank"
    }
}
