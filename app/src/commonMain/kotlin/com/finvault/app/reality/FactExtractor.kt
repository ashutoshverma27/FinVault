package com.finvault.app.reality

import com.finvault.app.data.local.ObservationFactEntity
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.sms.MerchantKey
import com.finvault.app.sms.SmsParser
import com.finvault.app.sms.SmsTransactionMapper

/** Parses a stored alert once into the facts the resolver needs. Reuses the existing parser and mapper. */
object FactExtractor {

    /** Bump when [extract] or the parser changes what facts mean; stored facts are then refreshed, not re-posted. */
    const val PARSER_VERSION = 1

    private val railPatterns = listOf(
        "UPI" to Regex("""(?i)\b(upi|vpa)\b"""),
        "IMPS" to Regex("""(?i)\bimps\b"""),
        "NEFT" to Regex("""(?i)\bneft\b"""),
        "RTGS" to Regex("""(?i)\brtgs\b"""),
        "ATM" to Regex("""(?i)\b(atm|cash withdrawal)\b"""),
        "NACH" to Regex("""(?i)\b(nach|ecs|mandate|auto[- ]?debit)\b"""),
        "WALLET" to Regex("""(?i)\bwallet\b"""),
        "CARD" to Regex("""(?i)\b(card|pos)\b""")
    )
    private val interest = Regex("""(?i)\b(interest|int\.? ?(?:pd|cr|credit|paid)|dividend)\b""")
    private val emi = Regex("""(?i)\b(emi|equated monthly)\b""")
    private val fee = Regex("""(?i)(annual fee|membership fee|sms charges|service charges|processing fee|amc charges|maintenance charges|late payment fee|convenience fee|gst on|min(?:imum)? bal(?:ance)? charges)""")
    private val disbursal = Regex("""(?i)loan (?:amount )?(?:has been )?(?:disbursed|disbursal)|disbursement of""")

    fun extract(item: SmsObservationEntity, plainBody: String, ownerNames: List<String>): ObservationFactEntity {
        val posting = SmsTransactionMapper.posting(item, plainBody)
        val isEmail = item.sender.startsWith("EMAIL:")
        val bank = SmsTransactionMapper.bankFor(item.sender, plainBody)
        val bankKey = bank.lowercase().replace(Regex("[^a-z0-9]"), "")
        if (posting == null) {
            return ObservationFactEntity(
                observationId = item.id, parserVersion = PARSER_VERSION, disposition = "NOT_FINANCIAL",
                direction = "UNKNOWN", parsedType = item.suggestedType, amountMinor = item.suggestedAmountMinor,
                occurredAt = item.receivedAt, receivedAt = item.receivedAt, rail = "OTHER", sender = item.sender,
                isEmail = isEmail, bankKey = bankKey, ownAccountId = FinVaultRepository.BANK, counterAccountId = null,
                accountHint = null, accountIsDebitCard = false, otherAccountHints = "", referenceIds = null,
                balanceAfterMinor = null, counterpartyKey = null, counterpartyKind = CounterpartyKind.UNKNOWN,
                title = item.suggestedTitle, categoryId = null, natureHint = "NONE", confidence = item.confidence
            )
        }
        val command = posting.command
        val merchant = SmsParser.parse(plainBody)?.merchant
        val direction = when (command.type) {
            TransactionCommand.Type.EXPENSE -> "DEBIT"
            TransactionCommand.Type.INCOME, TransactionCommand.Type.REFUND -> "CREDIT"
            TransactionCommand.Type.TRANSFER -> if (posting.ownAccountId == command.fromAccountId) "DEBIT" else "CREDIT"
        }
        val counter = if (direction == "DEBIT") command.toAccountId else command.fromAccountId
        val credit = direction == "CREDIT"
        val nature = when {
            command.type == TransactionCommand.Type.TRANSFER -> {
                val to = command.toAccountId
                when {
                    to == FinVaultRepository.CREDIT_CARD || to?.startsWith("card_") == true -> "CARD_BILL"
                    to == FinVaultRepository.CASH -> "ATM"
                    to == FinVaultRepository.INVESTMENTS -> "INVESTMENT"
                    else -> "SELF_HINT"
                }
            }
            command.type == TransactionCommand.Type.REFUND ->
                if (command.title.startsWith("Failed payment reversed")) "REVERSAL" else "REFUND"
            command.type == TransactionCommand.Type.INCOME && command.categoryAccountId == FinVaultRepository.SALARY_INCOME -> "SALARY"
            credit && disbursal.containsMatchIn(plainBody) -> "DISBURSAL"
            credit && interest.containsMatchIn(plainBody) -> "INTEREST"
            !credit && emi.containsMatchIn(plainBody) -> "EMI"
            !credit && fee.containsMatchIn(plainBody) -> "FEE"
            else -> "NONE"
        }
        val rail = railPatterns.firstOrNull { it.second.containsMatchIn(plainBody) }?.first ?: "OTHER"
        return ObservationFactEntity(
            observationId = item.id,
            parserVersion = PARSER_VERSION,
            disposition = "EVENT",
            direction = direction,
            parsedType = command.type.name,
            amountMinor = command.amountMinor,
            occurredAt = command.occurredAt,
            receivedAt = item.receivedAt,
            rail = rail,
            sender = item.sender,
            isEmail = isEmail,
            bankKey = bankKey,
            ownAccountId = posting.ownAccountId,
            counterAccountId = counter,
            accountHint = posting.accountHint,
            accountIsDebitCard = posting.accountIsDebitCard,
            otherAccountHints = posting.otherAccountHints.joinToString(","),
            referenceIds = posting.referenceId,
            balanceAfterMinor = posting.balanceAfterMinor,
            counterpartyKey = posting.merchantKey ?: MerchantKey.fromTitle(command.title),
            counterpartyKind = CounterpartyClassifier.classify(merchant ?: command.title, ownerNames),
            title = command.title,
            categoryId = command.categoryAccountId,
            natureHint = nature,
            confidence = item.confidence
        )
    }
}
