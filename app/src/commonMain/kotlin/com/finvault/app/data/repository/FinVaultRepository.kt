package com.finvault.app.data.repository

import com.finvault.app.data.local.withTransaction
import com.finvault.app.platform.minusDays
import com.finvault.app.platform.startOfDayMillis
import com.finvault.app.platform.toLocalDate
import com.finvault.app.data.local.*
import com.finvault.app.domain.ledger.TransactionCommand
import com.finvault.app.sms.MerchantKey
import com.finvault.app.sms.SmsRules
import com.finvault.app.sms.SmsParser
import com.finvault.app.sms.SmsPosting
import com.finvault.app.sms.SmsTransactionMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class FinVaultRepository(private val database: FinVaultDatabase) {

    companion object {
        const val CASH = "account_cash"
        const val BANK = "account_primary_bank"
        /** Ownership score that proves an alert-made account is the user's (see refreshAccountOwnership). */
        const val OWNERSHIP_PROOF = 60
        const val CREDIT_CARD = "account_credit_card"

        const val GENERAL_EXPENSE = "expense_general"
        const val FOOD_EXPENSE = "expense_food"
        const val HOUSING_EXPENSE = "expense_housing"
        const val TRANSPORT_EXPENSE = "expense_transport"
        const val SHOPPING_EXPENSE = "expense_shopping"
        const val BILLS_EXPENSE = "expense_bills"
        const val HEALTH_EXPENSE = "expense_health"
        const val ENTERTAINMENT_EXPENSE = "expense_entertainment"

        const val SALARY_INCOME = "income_salary"
        const val OTHER_INCOME = "income_other"

        const val OPENING_EQUITY = "equity_opening"

        const val INVESTMENTS = "account_investments"

        /**
         * Holding account for money sent to / received from the user's own name
         * when the other bank's SMS hasn't been matched yet. Its balance shows
         * transfers still waiting for their other half.
         */
        const val OTHER_OWN = "account_other_own"

        /** Account-holder names on UPI / IMPS SMS. Payments to / from these are self transfers. */
        val OWNER_NAMES = listOf("Ashutosh Verma")

        private const val SELF_TRANSFER_WINDOW = 30 * 60_000L
        private const val CARD_PAYMENT_WINDOW = 3 * 24 * 60 * 60_000L
        /** Two SMS quoting the same reference can arrive days apart (NEFT batches, delayed alerts). */
        private const val REFERENCE_WINDOW = 3 * 24 * 60 * 60_000L
        private const val EXACT_REFERENCE_WINDOW = SameMovement.EXACT_REFERENCE_WINDOW
        private const val CROSS_CHANNEL_WINDOW = SameMovement.WINDOW
        /** Daily gold copies can arrive any time that calendar day; next day's SIP stays separate. */
        private const val GOLD_COPY_WINDOW = 24 * 60 * 60_000L
        /** Parser confidence needed to add an alert without review (amount + account / direction evidence). */
        private const val AUTO_POST_MIN_CONFIDENCE = 70
        private const val SAME_PAYMENT_WINDOW = 7 * 24 * 60 * 60_000L
        private const val REFUND_LOOKBACK = 60L * 24 * 60 * 60_000L
    }

    fun observeBalances(): Flow<List<AccountBalance>> =
        database.accountDao().observeAccountBalances()

    fun observeTransactions(): Flow<List<FinancialTransactionEntity>> =
        database.transactionDao().observeTransactions()

    fun observeAccounts(): Flow<List<AccountEntity>> =
        database.accountDao().observeAccounts()

    fun observePendingSms(): Flow<List<SmsObservationEntity>> =
        database.smsObservationDao().observePending()

    fun observeAutoPostedSms(): Flow<List<SmsObservationEntity>> =
        database.smsObservationDao().observeAutoPosted()

    fun observeAutoPostedSmsCount(): Flow<Int> =
        database.smsObservationDao().observeAutoPostedCount()

    /**
     * Adds a detected SMS straight to the ledger using the parser's suggestions.
     * It stays in the "auto-added" list until the user confirms, edits or removes it.
     *
     * Before posting, the SMS is checked against what is already in the ledger:
     *  - a second alert for the same payment (same reference) is dropped;
     *  - the other half of a transfer between the user's own accounts is merged
     *    with its partner into one TRANSFER, so it is neither spending nor income;
     *  - learned rules (merchant -> category, payee -> own account) are applied.
     */
    suspend fun autoPostSms(item: SmsObservationEntity): Boolean {
        if (item.status != "NEEDS_REVIEW") return false
        val plain = com.finvault.app.platform.Platform.hooks.decryptSms(item.body)
        val mapped = SmsTransactionMapper.posting(item, plain) ?: return false

        // Uncertain alerts wait for the user: weak parse, or a sender that isn't a bank /
        // card issuer (payment apps and merchants usually repeat the bank's own alert).
        // One that quotes the reference of a payment already in the ledger is that payment.
        // A payment-app / gold alert of the same amount as a nearby bank debit is that debit.
        if (item.confidence < AUTO_POST_MIN_CONFIDENCE || SmsTransactionMapper.knownBank(item.sender) == null) {
            val aliased = applyAccountAliases(mapped)
            val recordedAs = runCatching { sameReferenceAs(aliased, item.id) }.getOrNull()
                ?: runCatching { companionPaymentAs(aliased, item) }.getOrNull()
            if (recordedAs != null) {
                database.smsObservationDao().markMerged(item.id, recordedAs)
                promoteToInvestmentIfNeeded(recordedAs, plain, aliased)
                return true
            }
            val paymentApp = SmsTransactionMapper.knownBank(item.sender) == null &&
                    (SmsTransactionMapper.isPaymentApp(item.sender) ||
                            SmsTransactionMapper.isBankName(SmsTransactionMapper.bankFor(item.sender, plain)) ||
                            SmsParser.isGoldInvestment(plain))
            if (item.confidence < AUTO_POST_MIN_CONFIDENCE || !paymentApp) return false
        }

        return runCatching {
            database.withTransaction {
                val base = resolveAccountIdentity(applyAccountAliases(mapped), item.sender)
                database.accountDao().insertAccounts(base.accounts)

                val posting = applyLearnedRules(resolveOwnCounterparty(base))

                val recordedAs = alreadyRecordedAs(posting, item.id)
                if (recordedAs != null) {
                    // Keep the link: this alert is evidence for that transaction.
                    database.smsObservationDao().markMerged(item.id, recordedAs)
                    promoteToInvestmentIfNeeded(recordedAs, plain, posting)
                    return@withTransaction
                }

                val partner = findPartner(posting)
                val ownerTransfer = if (partner == null) ownerTransfer(posting) else null
                when {
                    partner != null -> mergeWithPartner(posting, partner, item.id)
                    ownerTransfer != null ->
                        if (completeWaitingTransfer(ownerTransfer, posting)) {
                            database.smsObservationDao().updateStatus(item.id, "MERGED")
                        } else {
                            recordInternal(ownerTransfer, item.id, "AUTO_POSTED")
                        }
                    // The other bank may print only the first name ("From Ashutosh").
                    // If that debit already opened a waiting self transfer, this credit completes it.
                    transferShape(posting)?.let { completeWaitingTransfer(it, posting) } == true ->
                        database.smsObservationDao().updateStatus(item.id, "MERGED")
                    else -> recordInternal(posting.command, item.id, "AUTO_POSTED")
                }
            }
            val postedId = database.smsObservationDao().getById(item.id)?.linkedTransactionId
                ?: database.transactionDao().getTransactionIdForSms(item.id)
            if (postedId != null) {
                mergePendingSamePayment(postedId, mapped, item)
                promoteToInvestmentIfNeeded(postedId, plain, mapped)
            }
            true
        }.getOrDefault(false)
    }

    /** A later bank alert absorbs earlier payment-app / email copies of the same payment. */
    private suspend fun mergePendingSamePayment(
        transactionId: String,
        posting: SmsPosting,
        posted: SmsObservationEntity
    ) {
        val ref = posting.referenceId
        val amount = posting.command.amountMinor
        val postedBank = SmsTransactionMapper.knownBank(posted.sender) != null
        val postedGold = SmsParser.isGoldInvestment(
            com.finvault.app.platform.Platform.hooks.decryptSms(posted.body)
        )
        database.smsObservationDao().getAllPendingOldestFirst().forEach { pending ->
            val body = com.finvault.app.platform.Platform.hooks.decryptSms(pending.body)
            val parsed = runCatching { SmsParser.parse(body) }.getOrNull() ?: return@forEach
            val sameRef = ref != null && SameMovement.referencesMatch(ref, parsed.referenceId) == true
            val gap = kotlin.math.abs(pending.receivedAt - posted.receivedAt)
            val pendingGold = SmsParser.isGoldInvestment(body)
            val investment = postedGold || pendingGold || posting.command.toAccountId == INVESTMENTS
            val sameDay = sameLocalDay(pending.receivedAt, posted.receivedAt)
            val pendingBank = SmsTransactionMapper.knownBank(pending.sender) != null
            val companion = SameMovement.companionAlerts(
                aBankSender = postedBank,
                bBankSender = pendingBank,
                amountSame = parsed.amountMinor == amount,
                gapMillis = gap,
                investment = investment,
                sameDay = sameDay
            )
            val goldCopy = SameMovement.investmentCopies(
                postedGold || posting.command.toAccountId == INVESTMENTS,
                pendingGold,
                parsed.amountMinor == amount,
                gap,
                sameDay,
                postedBank,
                pendingBank
            )
            val sameIssuer = SameMovement.sameIssuerCopies(
                aIssuer = SmsTransactionMapper.issuerKey(posted.sender),
                bIssuer = SmsTransactionMapper.issuerKey(pending.sender),
                amountSame = parsed.amountMinor == amount,
                gapMillis = gap,
                crossChannel = posted.sender.startsWith("EMAIL:") != pending.sender.startsWith("EMAIL:"),
                sameDay = sameDay,
                investment = investment
            )
            if (parsed.amountMinor == amount && (sameRef || companion || goldCopy || sameIssuer)) {
                database.smsObservationDao().markMerged(pending.id, transactionId)
                if (SmsParser.isGoldInvestment(body)) {
                    promoteToInvestmentIfNeeded(transactionId, body, posting)
                }
            }
        }
    }

    /**
     * Payment-app or gold-merchant copy of a bank debit already in the ledger.
     * Different reference IDs are normal: PhonePe quotes its txn id, the bank quotes the UPI RRN.
     */
    private suspend fun companionPaymentAs(posting: SmsPosting, item: SmsObservationEntity): String? {
        val command = posting.command
        val outgoing = command.type == TransactionCommand.Type.EXPENSE ||
                (command.type == TransactionCommand.Type.TRANSFER && command.fromAccountId == posting.ownAccountId)
        if (!outgoing) return null
        val thisBank = SmsTransactionMapper.knownBank(item.sender) != null
        val gold = SmsParser.isGoldInvestment(
            com.finvault.app.platform.Platform.hooks.decryptSms(item.body)
        ) || command.toAccountId == INVESTMENTS
        val searchWindow = if (gold) GOLD_COPY_WINDOW else SameMovement.WINDOW
        return database.transactionDao().findByAmount(
            listOf("EXPENSE", "TRANSFER"), command.amountMinor,
            command.occurredAt - searchWindow, command.occurredAt + searchWindow
        ).firstOrNull { candidate ->
            if (candidate.sourceObservationId == item.id) return@firstOrNull false
            val otherSender = candidate.sourceObservationId
                ?.let { database.smsObservationDao().getById(it)?.sender } ?: return@firstOrNull false
            val otherBank = SmsTransactionMapper.knownBank(otherSender) != null
            val gap = kotlin.math.abs(candidate.occurredAt - command.occurredAt)
            val sameDay = sameLocalDay(candidate.occurredAt, command.occurredAt)
            val otherGold = candidate.toAccountId == INVESTMENTS ||
                    candidate.sourceObservationId?.let { id ->
                        database.smsObservationDao().getById(id)?.let { obs ->
                            SmsParser.isGoldInvestment(com.finvault.app.platform.Platform.hooks.decryptSms(obs.body))
                        }
                    } == true
            val companion = SameMovement.companionAlerts(
                thisBank, otherBank, true, gap, gold || otherGold, sameDay
            )
            val goldCopy = SameMovement.investmentCopies(
                gold, otherGold, true, gap, sameDay, thisBank, otherBank
            )
            val sameIssuer = SameMovement.sameIssuerCopies(
                SmsTransactionMapper.issuerKey(item.sender),
                SmsTransactionMapper.issuerKey(otherSender),
                true,
                gap,
                item.sender.startsWith("EMAIL:") != otherSender.startsWith("EMAIL:"),
                sameDay,
                gold || otherGold
            )
            if (!companion && !goldCopy && !sameIssuer) return@firstOrNull false
            val outgoingSide = candidate.fromAccountId
            outgoingSide != null && sameOwnAccount(outgoingSide, posting.ownAccountId)
        }?.id
    }

    /** Pluxee / PhonePe SMS and the matching email for that same spend or load. */
    private suspend fun sameIssuerCopyAs(posting: SmsPosting, item: SmsObservationEntity): String? {
        val command = posting.command
        val thisEmail = item.sender.startsWith("EMAIL:")
        val gold = SmsParser.isGoldInvestment(
            com.finvault.app.platform.Platform.hooks.decryptSms(item.body)
        ) || command.toAccountId == INVESTMENTS
        val searchWindow = if (gold) GOLD_COPY_WINDOW else SameMovement.WINDOW
        return database.transactionDao().findByAmount(
            listOf("EXPENSE", "INCOME", "TRANSFER", "REFUND"), command.amountMinor,
            command.occurredAt - searchWindow, command.occurredAt + searchWindow
        ).firstOrNull { candidate ->
            if (candidate.sourceObservationId == item.id) return@firstOrNull false
            if (candidate.type != command.type.name) return@firstOrNull false
            val otherSender = candidate.sourceObservationId
                ?.let { database.smsObservationDao().getById(it)?.sender } ?: return@firstOrNull false
            val gap = kotlin.math.abs(candidate.occurredAt - command.occurredAt)
            if (!SameMovement.sameIssuerCopies(
                    SmsTransactionMapper.issuerKey(item.sender),
                    SmsTransactionMapper.issuerKey(otherSender),
                    true,
                    gap,
                    thisEmail != otherSender.startsWith("EMAIL:"),
                    sameLocalDay(candidate.occurredAt, command.occurredAt),
                    gold
                )
            ) return@firstOrNull false
            database.smsObservationDao().countLinked(candidate.id, if (thisEmail) 1 else 0) == 0
        }?.id
    }

    /** Bank debit posted as spending; a later gold alert turns that row into an investment. */
    private suspend fun promoteToInvestmentIfNeeded(transactionId: String, body: String, posting: SmsPosting) {
        if (!SmsParser.isGoldInvestment(body) && posting.command.toAccountId != INVESTMENTS) return
        val tx = database.transactionDao().getTransaction(transactionId) ?: return
        if (tx.type == "TRANSFER" && tx.toAccountId == INVESTMENTS) return
        if (tx.type != "EXPENSE" && tx.type != "TRANSFER") return
        val from = tx.fromAccountId ?: posting.ownAccountId
        val smsId = tx.sourceObservationId
        val status = smsId?.let { database.smsObservationDao().getById(it)?.status } ?: "AUTO_POSTED"
        val linked = database.smsObservationDao().getByStatus("MERGED")
            .filter { it.linkedTransactionId == transactionId }
        database.accountDao().insertAccounts(
            listOf(com.finvault.app.data.local.AccountEntity(INVESTMENTS, "Investments", "ASSET", isSystem = true))
        )
        deleteTransaction(transactionId)
        recordInternal(
            TransactionCommand(
                title = if (tx.title.startsWith("Investment")) tx.title else "Investment · Gold",
                amountMinor = tx.amountMinor,
                type = TransactionCommand.Type.TRANSFER,
                fromAccountId = from,
                toAccountId = INVESTMENTS,
                note = tx.note,
                occurredAt = tx.occurredAt
            ),
            smsId,
            if (status == "MERGED") "AUTO_POSTED" else status
        )
        val newId = smsId?.let { database.transactionDao().getTransactionIdForSms(it) } ?: return
        linked.forEach { database.smsObservationDao().markMerged(it.id, newId) }
    }

    /** Accounts the user (or the automatic clean-up) merged: post to the surviving account. */
    private suspend fun applyAccountAliases(posting: SmsPosting): SmsPosting {
        val rules = database.merchantRuleDao()
        suspend fun resolve(id: String?): String? =
            id?.let { rules.get("acct:$it")?.takeIf { r -> r.kind == MerchantRuleEntity.ACCOUNT_ALIAS }?.targetId ?: it }
        val command = posting.command
        return posting.copy(
            command = command.copy(fromAccountId = resolve(command.fromAccountId), toAccountId = resolve(command.toAccountId)),
            accounts = posting.accounts.filter { rules.get("acct:${it.id}") == null },
            ownAccountId = resolve(posting.ownAccountId)!!
        )
    }

    /**
     * Moves everything from account [fromId] into [intoId] and removes [fromId].
     * Future SMS / email for [fromId] go to [intoId]. Transfers between the two
     * (which were really the same account) are removed.
     */
    suspend fun mergeAccounts(fromId: String, intoId: String) {
        require(fromId != intoId) { "Choose a different account." }
        database.withTransaction {
            val dao = database.accountDao()
            val from = dao.getAccount(fromId) ?: error("Account not found.")
            val into = dao.getAccount(intoId) ?: error("Account not found.")
            require(from.accountType == into.accountType) { "Merge a bank into a bank, or a card into a card." }

            dao.moveJournalLines(fromId, intoId)
            dao.moveTransactionsFrom(fromId, intoId)
            dao.moveTransactionsTo(fromId, intoId)
            dao.moveRules(fromId, intoId)
            dao.selfLoopTransactions().forEach { id ->
                val sms = database.transactionDao().getTransaction(id)?.sourceObservationId
                deleteTransaction(id)
                sms?.let { database.smsObservationDao().updateStatus(it, "MERGED") }
            }
            // Generic built-in accounts just hand over their transactions; they stay for future alerts.
            if (!from.isSystem) {
                database.merchantRuleDao().upsert(MerchantRuleEntity("acct:$fromId", MerchantRuleEntity.ACCOUNT_ALIAS, intoId))
                dao.deleteAccount(fromId)
            }
        }
    }

    /**
     * Merges accounts that are clearly the same one: same kind (bank / card) and
     * same last digits, where one name came from a payment app or an unrecognised
     * sender, or where one has 3 digits and the other 4 ("XX123" vs "XX0123").
     * Returns how many accounts were merged away.
     */
    suspend fun mergeDuplicateAccounts(): Int = withContext(Dispatchers.IO) {
        val known = SmsTransactionMapper.knownBankKeys()
        var merged = 0
        val accounts = database.accountDao().getOwnSmsAccounts().toMutableList()
        fun prefix(id: String) = id.substringBefore('_')
        fun bankKey(id: String) = id.substringAfter('_').substringBeforeLast('_')
        fun suffix(id: String) = id.substringAfterLast('_')
        val usage = accounts.associate { it.id to database.accountDao().lineCount(it.id) }

        for (a in accounts.toList()) {
            if (accounts.none { it.id == a.id }) continue
            val target = accounts.filter { b ->
                b.id != a.id && prefix(b.id) == prefix(a.id) &&
                        (suffix(b.id).endsWith(suffix(a.id)) || suffix(a.id).endsWith(suffix(b.id))) &&
                        (bankKey(a.id) == bankKey(b.id) || (bankKey(a.id) !in known && bankKey(b.id) in known))
            }.maxWithOrNull(compareBy({ bankKey(it.id) in known }, { suffix(it.id).length }, { usage[it.id] ?: 0 }))
                ?: continue
            // Keep the better-named / longer-numbered one.
            val keepA = (bankKey(a.id) in known && bankKey(target.id) !in known) ||
                    (bankKey(a.id) == bankKey(target.id) && suffix(a.id).length > suffix(target.id).length)
            val (from, into) = if (keepA) target to a else a to target
            runCatching { mergeAccounts(from.id, into.id) }.onSuccess {
                accounts.removeAll { it.id == from.id }
                merged++
            }
        }
        merged
    }

    /**
     * Never invent an account from weak evidence. An account number that is new to the app is
     * only created from the bank's own alert. A payment app / unknown sender, or a debit card
     * number, goes to the bank's one known account (else the generic Bank / Card account).
     */
    private suspend fun resolveAccountIdentity(posting: SmsPosting, sender: String): SmsPosting {
        val dao = database.accountDao()
        val existing = dao.getOwnSmsAccounts()
        val fromBank = SmsTransactionMapper.knownBank(sender) != null
        val replace = HashMap<String, String>()
        posting.accounts.filter { a -> existing.none { it.id == a.id } }.forEach { a ->
            val isCard = a.id.startsWith("card_")
            if (fromBank && !(posting.accountIsDebitCard && !isCard)) return@forEach
            val prefix = a.id.substringBeforeLast('_') + "_"
            val target = existing.filter { it.id.startsWith(prefix) && it.isOwned }.singleOrNull()?.id
                // The bank's own alert about a debit card we can't place yet: keep it as a possible account.
                ?: if (fromBank) return@forEach else if (isCard) CREDIT_CARD else BANK
            replace[a.id] = target
            // A debit card always belongs to that bank account: remember it for its next alerts.
            if (posting.accountIsDebitCard && target != BANK && target != CREDIT_CARD) {
                database.merchantRuleDao().upsert(MerchantRuleEntity("acct:${a.id}", MerchantRuleEntity.ACCOUNT_ALIAS, target))
            }
        }
        if (replace.isEmpty()) return posting
        fun map(id: String?) = id?.let { replace[it] ?: it }
        return posting.copy(
            command = posting.command.copy(
                fromAccountId = map(posting.command.fromAccountId),
                toAccountId = map(posting.command.toAccountId)
            ),
            accounts = posting.accounts.filter { it.id !in replace },
            ownAccountId = map(posting.ownAccountId) ?: posting.ownAccountId
        )
    }

    /**
     * Decides which alert-made accounts are really the user's. Proof (any one): a card bill,
     * a balance ("Avl Bal") or available limit printed for that account, or 3+ alerts from the
     * bank's own sender. Payment-app mentions alone never prove it. Unproven accounts stay
     * POSSIBLE (out of lists and counts) until proven or the user answers. Returns how many changed.
     */
    suspend fun refreshAccountOwnership(): Int = withContext(Dispatchers.IO) {
        val dao = database.accountDao()
        val recon = database.reconciliationDao()
        val cards = database.cardDao().getAll().associateBy { it.accountId }
        var changed = 0
        dao.getOwnSmsAccounts().forEach { account ->
            if (account.ownership == AccountEntity.MINE || account.ownership == AccountEntity.NOT_MINE) return@forEach
            val suffix = account.id.substringAfterLast('_')
            var score = 0
            if (account.id.startsWith("card_")) {
                if (recon.latestStatement(account.id)?.takeIf { it.source != "Manual" } != null) score += 100
                if (cards[account.id]?.availableLimitMinor != null) score += 60
            }
            recon.recentSmsTransactions(account.id).forEach { t ->
                val e = evidenceOf(t)
                val bankAlert = e.sender?.let { SmsTransactionMapper.knownBank(it) } != null
                score += when {
                    bankAlert && e.balanceAfter != null && e.accountHint == suffix -> 60
                    bankAlert -> 20
                    else -> 5
                }
            }
            val ownership = if (score >= OWNERSHIP_PROOF) AccountEntity.CONFIRMED else AccountEntity.POSSIBLE
            changed += dao.setOwnership(account.id, ownership)
        }
        changed
    }

    /**
     * Deletes alert-made accounts nothing points to any more (no transactions, no bill), e.g.
     * ones created from someone else's account number before the parser knew better.
     */
    suspend fun removeEmptyAccounts(): Int = withContext(Dispatchers.IO) {
        val dao = database.accountDao()
        val recon = database.reconciliationDao()
        var removed = 0
        dao.getOwnSmsAccounts().forEach { account ->
            if (account.ownership == AccountEntity.MINE) return@forEach
            if (dao.lineCount(account.id) > 0 || recon.latestStatement(account.id) != null) return@forEach
            removed += dao.deleteAccount(account.id)
        }
        removed
    }

    /**
     * The user's answer for a possible account. Mine: it counts from now on. Not mine: its
     * transactions move to that bank's one account (or the generic Bank / Card account) and
     * future alerts with that number go there too.
     */
    suspend fun setAccountMine(accountId: String, mine: Boolean) = withContext(Dispatchers.IO) {
        val dao = database.accountDao()
        val account = dao.getAccount(accountId) ?: return@withContext
        if (mine) {
            dao.setOwnership(accountId, AccountEntity.MINE)
            return@withContext
        }
        val prefix = accountId.substringBeforeLast('_') + "_"
        val target = dao.getOwnSmsAccounts().filter { it.id != accountId && it.id.startsWith(prefix) && it.isOwned }
            .singleOrNull()?.id ?: if (account.accountType == "LIABILITY") CREDIT_CARD else BANK
        mergeAccounts(accountId, target)
    }

    private data class Partner(val transaction: FinancialTransactionEntity, val referenceMatched: Boolean)

    /** What the alert behind a transaction proves: its reference, balance after and account digits. */
    private data class Evidence(
        val reference: String?, val balanceAfter: Long?, val accountHint: String?, val sender: String? = null
    )

    private val evidenceCache = HashMap<String, Evidence>()

    internal suspend fun statementReference(smsId: String): String? = evidenceOf(smsId).reference

    private suspend fun evidenceOf(transaction: FinancialTransactionEntity): Evidence =
        transaction.sourceObservationId?.let { evidenceOf(it) } ?: Evidence(null, null, null)

    private suspend fun evidenceOf(smsId: String): Evidence {
        evidenceCache[smsId]?.let { return it }
        val sms = database.smsObservationDao().getById(smsId) ?: return Evidence(null, null, null)
        val parsed = runCatching { SmsParser.parse(com.finvault.app.platform.Platform.hooks.decryptSms(sms.body)) }.getOrNull()
        return Evidence(parsed?.referenceId, parsed?.balanceAfterMinor, parsed?.accountHint?.takeLast(4), sms.sender)
            .also { evidenceCache[smsId] = it }
    }

    /** Reference number quoted in the SMS a transaction was created from, if any. */
    private suspend fun referenceOf(transaction: FinancialTransactionEntity): String? = evidenceOf(transaction).reference

    /**
     * Same reference, allowing for banks that print only the last digits.
     * Returns null when either side has no reference (unknown).
     */
    private fun referencesMatch(a: String?, b: String?): Boolean? = SameMovement.referencesMatch(a, b)

    private fun isOwnAsset(accountId: String?) = accountId == BANK || accountId?.startsWith("bank_") == true

    private fun isOwnSpecific(accountId: String?) =
        accountId?.startsWith("bank_") == true || accountId?.startsWith("card_") == true

    /**
     * If the SMS names a second masked account that the user already has
     * (e.g. "IMPS from A/c XX1234 to A/c XX5678"), it is a transfer between
     * the user's own accounts even when the other bank sends no SMS.
     */
    private suspend fun resolveOwnCounterparty(posting: SmsPosting): SmsPosting {
        if (posting.otherAccountHints.isEmpty()) return posting
        val command = posting.command
        val own = posting.ownAccountId
        val ownSuffix = own.substringAfterLast('_')
        val ownAccounts = database.accountDao().getOwnSmsAccounts()

        val other = posting.otherAccountHints
            .map { it.takeLast(4) }
            .filter { it != ownSuffix }
            .firstNotNullOfOrNull { hint ->
                ownAccounts.firstOrNull { it.id != own && it.id.substringAfterLast('_') == hint }
            } ?: return posting

        val transfer = when (command.type) {
            TransactionCommand.Type.EXPENSE -> if (isOwnAsset(own)) command.copy(
                type = TransactionCommand.Type.TRANSFER,
                title = if (other.id.startsWith("card_")) "Credit card bill payment" else "Self transfer",
                fromAccountId = own, toAccountId = other.id, categoryAccountId = null
            ) else null

            TransactionCommand.Type.INCOME -> if (other.id.startsWith("bank_")) command.copy(
                type = TransactionCommand.Type.TRANSFER, title = "Self transfer",
                fromAccountId = other.id, toAccountId = own, categoryAccountId = null
            ) else null

            // Bank-side SMS of a card bill payment: pin the specific card.
            TransactionCommand.Type.TRANSFER ->
                if (command.toAccountId == CREDIT_CARD && other.id.startsWith("card_")) {
                    command.copy(toAccountId = other.id)
                } else null

            TransactionCommand.Type.REFUND -> null
        } ?: return posting

        return posting.copy(command = transfer)
    }

    /** Applies what the user taught the app about this merchant / payee. */
    private suspend fun applyLearnedRules(posting: SmsPosting): SmsPosting {
        val command = posting.command
        val key = posting.merchantKey ?: MerchantKey.fromTitle(command.title)
        val rule = key?.let { database.merchantRuleDao().get(it) }

        if (rule?.kind == MerchantRuleEntity.SELF) {
            val target = database.accountDao().getAccount(rule.targetId)
            if (target != null && target.accountType in listOf("ASSET", "LIABILITY")) {
                val transfer = when (command.type) {
                    TransactionCommand.Type.EXPENSE ->
                        if (isOwnAsset(command.fromAccountId) || command.fromAccountId == CASH) {
                            command.copy(
                                type = TransactionCommand.Type.TRANSFER, title = "Self transfer",
                                toAccountId = target.id, categoryAccountId = null
                            )
                        } else null

                    TransactionCommand.Type.INCOME -> command.copy(
                        type = TransactionCommand.Type.TRANSFER, title = "Self transfer",
                        fromAccountId = target.id, categoryAccountId = null
                    )

                    else -> null
                }
                if (transfer != null && transfer.fromAccountId != transfer.toAccountId) {
                    return posting.copy(command = transfer)
                }
            }
        }

        val category = when {
            command.type != TransactionCommand.Type.EXPENSE && command.type != TransactionCommand.Type.REFUND -> null
            rule?.kind == MerchantRuleEntity.CATEGORY -> rule.targetId
            command.type == TransactionCommand.Type.REFUND -> refundCategory(posting)
            else -> null
        }
        if (category != null && database.accountDao().getAccount(category)?.accountType == "EXPENSE") {
            return posting.copy(command = command.copy(categoryAccountId = category))
        }
        return posting
    }

    /** A refund belongs to the same category as the purchase it reverses. */
    private suspend fun refundCategory(posting: SmsPosting): String? {
        val command = posting.command
        val recent = database.transactionDao().getExpensesBetween(command.occurredAt - REFUND_LOOKBACK, command.occurredAt)

        posting.referenceId?.let { ref ->
            recent.filter { it.amountMinor == command.amountMinor }
                .firstOrNull { referencesMatch(ref, referenceOf(it)) == true }
                ?.let { return it.categoryAccountId }
        }
        posting.merchantKey?.let { key ->
            recent.firstOrNull { MerchantKey.fromTitle(it.title) == key }?.let { return it.categoryAccountId }
        }
        return recent.firstOrNull {
            it.amountMinor == command.amountMinor &&
                    it.fromAccountId == command.toAccountId &&
                    it.occurredAt >= command.occurredAt - SAME_PAYMENT_WINDOW
        }?.categoryAccountId
    }

    /**
     * True when the movement in this SMS is already in the ledger:
     *  - another alert for the same payment (same type, amount and reference), or
     *  - a transfer between the user's own accounts that already covers this
     *    side (e.g. recorded from the other bank's SMS, by a learned rule, or by hand).
     */
    /** The transaction this alert duplicates, or null if it's a new payment. */
    private suspend fun alreadyRecordedAs(posting: SmsPosting, smsId: String): String? {
        sameReferenceAs(posting, smsId)?.let { return it }
        database.smsObservationDao().getById(smsId)?.let { item ->
            companionPaymentAs(posting, item)?.let { return it }
            sameIssuerCopyAs(posting, item)?.let { return it }
        }
        val command = posting.command
        val ref = posting.referenceId
        val gold = command.toAccountId == INVESTMENTS
        val window = when {
            ref != null -> EXACT_REFERENCE_WINDOW
            gold -> GOLD_COPY_WINDOW
            else -> CROSS_CHANNEL_WINDOW
        }
        val candidates = database.transactionDao().findByAmount(
            listOf("EXPENSE", "INCOME", "TRANSFER", "REFUND"), command.amountMinor,
            command.occurredAt - window, command.occurredAt + window
        ).filter { it.sourceObservationId != smsId }
        if (candidates.isEmpty()) return null

        val thisIsEmail = database.smsObservationDao().getById(smsId)?.sender?.startsWith("EMAIL:") == true
        val self = SameMovement.Movement(
            type = command.type.name, amountMinor = command.amountMinor, occurredAt = command.occurredAt,
            from = command.fromAccountId ?: posting.ownAccountId.takeIf { command.type == TransactionCommand.Type.EXPENSE },
            to = command.toAccountId, reference = ref, isEmail = thisIsEmail
        )

        val outgoing = command.type == TransactionCommand.Type.EXPENSE ||
                (command.type == TransactionCommand.Type.TRANSFER && command.fromAccountId == posting.ownAccountId)

        for (candidate in candidates) {
            val evidence = evidenceOf(candidate)
            val candidateRef = evidence.reference
            val sameRef = referencesMatch(ref, candidateRef)
            val other = movementOf(candidate, candidateRef) ?: continue

            // Balance after the transaction, from alerts about the same account: the strongest
            // proof there is. Same balance = the same payment reported twice; a different
            // balance = two separate payments (e.g. two ₹3,500 SIPs), never merged.
            val candidateOutgoing = candidate.type == "EXPENSE" ||
                    (candidate.type == "TRANSFER" && candidate.fromAccountId == posting.ownAccountId)
            val candidateSide = if (candidateOutgoing) candidate.fromAccountId else candidate.toAccountId
            if (posting.balanceAfterMinor != null && evidence.balanceAfter != null &&
                outgoing == candidateOutgoing && candidateSide == posting.ownAccountId &&
                posting.accountHint != null && posting.accountHint == evidence.accountHint
            ) {
                if (evidence.balanceAfter != posting.balanceAfterMinor) continue
                val gap = kotlin.math.abs(candidate.occurredAt - command.occurredAt)
                val crossChannel = other.isEmail != self.isEmail
                val oneToOneOk = !crossChannel ||
                        database.smsObservationDao().countLinked(candidate.id, if (self.isEmail) 1 else 0) == 0
                if (oneToOneOk && gap <= (if (crossChannel) CROSS_CHANNEL_WINDOW else SELF_TRANSFER_WINDOW)) return candidate.id
            }

            // The same payment reported by SMS and by email. One-to-one: a payment that already
            // absorbed an alert from this channel can't take another (two ₹3,500 SIPs on the
            // same day stay two payments, each paired with its own email).
            if (other.isEmail != self.isEmail && SameMovement.matches(self, other) &&
                database.smsObservationDao().countLinked(candidate.id, if (self.isEmail) 1 else 0) == 0
            ) return candidate.id

            // Daily gold: bank SMS and a same-day email / app copy are one investment even
            // when the email lags past the usual close window and quotes a different id.
            val goldCopy = command.toAccountId == INVESTMENTS || candidate.toAccountId == INVESTMENTS
            if (goldCopy && other.isEmail != self.isEmail &&
                sameLocalDay(candidate.occurredAt, command.occurredAt) &&
                database.smsObservationDao().countLinked(candidate.id, if (self.isEmail) 1 else 0) == 0
            ) {
                val side = if (outgoing) candidate.fromAccountId else candidate.toAccountId
                if (side != null && sameOwnAccount(side, posting.ownAccountId)) return candidate.id
            }

            // Same channel: only a matching reference proves a duplicate. Same amount and time
            // alone is not enough (two identical SIPs / payments are common).

            if (sameRef == false) continue

            // A second alert for the same payment on the same channel (same reference).
            // Card bill payments have a bank-side and a card-side SMS; findPartner merges those.
            if (candidate.type == command.type.name && sameRef == true &&
                command.type != TransactionCommand.Type.TRANSFER
            ) {
                val side = if (outgoing) candidate.fromAccountId else candidate.toAccountId
                val exact = candidateRef != null && ref != null && candidateRef.equals(ref, ignoreCase = true)
                val gap = kotlin.math.abs(candidate.occurredAt - command.occurredAt)
                if (side != null && sameOwnAccount(side, posting.ownAccountId) &&
                    (exact || gap <= REFERENCE_WINDOW)
                ) return candidate.id
            }

            if (candidate.type == "TRANSFER" && command.type != TransactionCommand.Type.TRANSFER) {
                val between = isOwnSpecific(candidate.fromAccountId) && isOwnSpecific(candidate.toAccountId)
                val closeInTime = kotlin.math.abs(candidate.occurredAt - command.occurredAt) <= SELF_TRANSFER_WINDOW
                if (!(sameRef == true || (between && closeInTime))) continue

                val covers = when (command.type) {
                    TransactionCommand.Type.EXPENSE -> candidate.fromAccountId == posting.ownAccountId
                    TransactionCommand.Type.INCOME, TransactionCommand.Type.REFUND ->
                        candidate.toAccountId == posting.ownAccountId
                    TransactionCommand.Type.TRANSFER -> false
                }
                if (covers && isOwnSpecific(posting.ownAccountId)) return candidate.id
            }
        }
        return null
    }

    /**
     * A transaction for the same amount whose alert (SMS or email) quotes the same
     * UPI / IMPS / NEFT reference and moved money on the same side of the same account.
     * However the two alerts were classified, they are one payment. The other half of a
     * transfer between own accounts (opposite side) is left to [findPartner], as are the
     * bank-side and card-side alerts of a card bill payment.
     */
    private suspend fun sameReferenceAs(posting: SmsPosting, smsId: String): String? {
        val ref = posting.referenceId ?: return null
        val command = posting.command
        val cardBill = command.type == TransactionCommand.Type.TRANSFER && isCard(command.toAccountId)
        val outgoing = command.type == TransactionCommand.Type.EXPENSE ||
                (command.type == TransactionCommand.Type.TRANSFER && command.fromAccountId == posting.ownAccountId)
        return database.transactionDao().findByAmount(
            listOf("EXPENSE", "INCOME", "TRANSFER", "REFUND"), command.amountMinor,
            command.occurredAt - EXACT_REFERENCE_WINDOW, command.occurredAt + EXACT_REFERENCE_WINDOW
        ).firstOrNull { candidate ->
            if (candidate.sourceObservationId == smsId) return@firstOrNull false
            if (cardBill && candidate.type == "TRANSFER" && isCard(candidate.toAccountId) &&
                candidate.sourceObservationId?.let { database.smsObservationDao().getById(it)?.status } == "AUTO_POSTED"
            ) return@firstOrNull false
            val candidateRef = referenceOf(candidate)
            if (referencesMatch(ref, candidateRef) != true) return@firstOrNull false
            val exact = candidateRef != null && ref.equals(candidateRef, ignoreCase = true)
            val gap = kotlin.math.abs(candidate.occurredAt - command.occurredAt)
            if (!exact && gap > REFERENCE_WINDOW) return@firstOrNull false
            val side = if (outgoing) candidate.fromAccountId else candidate.toAccountId
            side != null && sameOwnAccount(side, posting.ownAccountId)
        }?.id
    }

    private fun sameLocalDay(a: Long, b: Long): Boolean {
        val zone = com.finvault.app.platform.systemZone
        return a.toLocalDate(zone) == b.toLocalDate(zone)
    }

    /** Same own account, allowing one alert to name it generically or under another bank name. */
    private fun sameOwnAccount(a: String, b: String): Boolean {
        if (a == b) return true
        fun kind(id: String) = when {
            isOwnAsset(id) -> "bank"
            isCard(id) -> "card"
            else -> null
        }
        val kind = kind(a) ?: return false
        if (kind != kind(b)) return false
        if (a == BANK || a == CREDIT_CARD || b == BANK || b == CREDIT_CARD) return true
        return a.substringAfterLast('_') == b.substringAfterLast('_')
    }

    private suspend fun linkedEmailCount(transactionId: String) =
        database.smsObservationDao().countLinked(transactionId, 1)

    private suspend fun movementOf(transaction: FinancialTransactionEntity, reference: String?): SameMovement.Movement? {
        val smsId = transaction.sourceObservationId ?: return null
        val sender = database.smsObservationDao().getById(smsId)?.sender ?: return null
        return SameMovement.Movement(
            type = transaction.type, amountMinor = transaction.amountMinor, occurredAt = transaction.occurredAt,
            from = transaction.fromAccountId, to = transaction.toAccountId,
            reference = reference, isEmail = sender.startsWith("EMAIL:")
        )
    }

    /**
     * Removes email transactions that duplicate an SMS transaction already in the
     * ledger (from before SMS / email matching was this thorough). The SMS one is
     * kept; if the user had re-categorised the email one, the SMS one gets that category.
     * Returns how many duplicates were removed.
     */
    suspend fun removeEmailDuplicates(): Int = withContext(Dispatchers.IO) {
        val dao = database.transactionDao()
        val smsDao = database.smsObservationDao()
        var removed = 0
        database.withTransaction {
            dao.getEmailTransactions().forEach { email ->
                val emailMovement = movementOf(email, referenceOf(email)) ?: return@forEach
                val window = when {
                    emailMovement.reference != null -> EXACT_REFERENCE_WINDOW
                    email.toAccountId == INVESTMENTS -> GOLD_COPY_WINDOW
                    else -> CROSS_CHANNEL_WINDOW
                }
                val match = dao.findByAmount(
                    listOf("EXPENSE", "INCOME", "TRANSFER", "REFUND"), email.amountMinor,
                    email.occurredAt - window, email.occurredAt + window
                ).firstOrNull { candidate ->
                    candidate.id != email.id && candidate.sourceObservationId != null &&
                            linkedEmailCount(candidate.id) == 0 &&
                            movementOf(candidate, referenceOf(candidate))?.let { smsMov ->
                                !smsMov.isEmail && (
                                    SameMovement.matches(emailMovement, smsMov) ||
                                        (email.toAccountId == INVESTMENTS && candidate.toAccountId == INVESTMENTS &&
                                            sameLocalDay(email.occurredAt, candidate.occurredAt) &&
                                            email.fromAccountId != null && candidate.fromAccountId != null &&
                                            sameOwnAccount(email.fromAccountId, candidate.fromAccountId))
                                    )
                            } == true
                } ?: return@forEach

                val emailSms = email.sourceObservationId?.let { smsDao.getById(it) }
                if (emailSms?.status == "POSTED" && email.categoryAccountId != null &&
                    email.categoryAccountId != match.categoryAccountId && match.type == email.type
                ) {
                    moveCategory(match, email.categoryAccountId)
                }
                deleteTransaction(email.id)
                email.sourceObservationId?.let { smsDao.markMerged(it, match.id) }
                removed++
            }
        }
        removed
    }

    /**
     * Finds the other half of a movement between the user's own accounts:
     *  - a debit from one own bank account + a credit of the same amount into
     *    another own bank account. With a matching UPI / IMPS / NEFT reference
     *    the two can be up to 3 days apart (NEFT batches, late SMS); without a
     *    reference they must be within 30 minutes and both on known accounts.
     *  - the bank-side and card-side SMS of one credit card bill payment.
     */
    private suspend fun findPartner(posting: SmsPosting): Partner? {
        val command = posting.command
        val own = posting.ownAccountId
        val ref = posting.referenceId
        val dao = database.transactionDao()

        return when (command.type) {
            TransactionCommand.Type.EXPENSE, TransactionCommand.Type.INCOME -> {
                if (!isOwnAsset(own)) return null
                val opposite = if (command.type == TransactionCommand.Type.EXPENSE) "INCOME" else "EXPENSE"
                val window = if (ref != null) REFERENCE_WINDOW else SELF_TRANSFER_WINDOW
                // Already-confirmed SMS are only paired on a matching reference.
                val statuses = if (ref != null) listOf("AUTO_POSTED", "POSTED") else listOf("AUTO_POSTED")

                dao.findSmsCandidates(
                    statuses, opposite, command.amountMinor,
                    command.occurredAt - window, command.occurredAt + window
                ).firstNotNullOfOrNull { candidate ->
                    val candidateOwn = if (opposite == "INCOME") candidate.toAccountId else candidate.fromAccountId
                    if (!isOwnAsset(candidateOwn)) return@firstNotNullOfOrNull null
                    val refMatch = referencesMatch(ref, referenceOf(candidate))
                    // Both alerts can land on the generic Bank account when neither names the a/c.
                    // The same UPI / IMPS reference still means one self transfer, not a debit and a credit.
                    if (candidateOwn == own && !(own == BANK && candidateOwn == BANK && refMatch == true)) {
                        return@firstNotNullOfOrNull null
                    }

                    when (refMatch) {
                        true -> Partner(candidate, referenceMatched = true)
                        false -> null
                        null -> {
                            val status = candidate.sourceObservationId
                                ?.let { database.smsObservationDao().getById(it)?.status }
                            val close = kotlin.math.abs(candidate.occurredAt - command.occurredAt) <= SELF_TRANSFER_WINDOW
                            // One side may come from a payment app (GPay / PhonePe email) that doesn't
                            // name the bank account; pair it as long as the other side is a specific bank.
                            val specific = listOf(own, candidateOwn!!).count { it.startsWith("bank_") }
                            if (status == "AUTO_POSTED" && close && specific >= 1 &&
                                (own.startsWith("bank_") || own == BANK) &&
                                (candidateOwn.startsWith("bank_") || candidateOwn == BANK)
                            ) Partner(candidate, referenceMatched = false) else null
                        }
                    }
                }
            }

            TransactionCommand.Type.TRANSFER -> {
                if (!isCard(command.toAccountId)) return null
                dao.findAutoPostedCandidates(
                    "TRANSFER", command.amountMinor,
                    command.occurredAt - CARD_PAYMENT_WINDOW, command.occurredAt + CARD_PAYMENT_WINDOW
                ).firstOrNull { isCard(it.toAccountId) }?.let { Partner(it, referenceMatched = false) }
            }

            TransactionCommand.Type.REFUND -> null
        }
    }

    private suspend fun mergeWithPartner(
        posting: SmsPosting,
        found: Partner,
        smsId: String,
        smsStatus: String = "AUTO_POSTED"
    ) {
        val partner = found.transaction
        val command = posting.command
        val (from, to, title) = when (command.type) {
            TransactionCommand.Type.EXPENSE -> Triple(posting.ownAccountId, partner.toAccountId!!, "Self transfer")
            TransactionCommand.Type.INCOME -> Triple(partner.fromAccountId!!, posting.ownAccountId, "Self transfer")
            TransactionCommand.Type.TRANSFER -> Triple(
                // Prefer the specific bank (bank-side SMS) and specific card (card-side SMS).
                listOfNotNull(command.fromAccountId, partner.fromAccountId).firstOrNull { it.startsWith("bank_") }
                    ?: command.fromAccountId!!,
                listOfNotNull(command.toAccountId, partner.toAccountId).firstOrNull { it.startsWith("card_") }
                    ?: command.toAccountId!!,
                "Credit card bill payment"
            )
            TransactionCommand.Type.REFUND -> error("Refunds are not paired.")
        }

        // A reference-matched pair proves the payee / payer name is the user's own
        // account, so future payments to that name are transfers even without the
        // other bank's SMS.
        if (found.referenceMatched && command.type != TransactionCommand.Type.TRANSFER) {
            val (debitTitle, creditTitle) =
                if (command.type == TransactionCommand.Type.EXPENSE) command.title to partner.title
                else partner.title to command.title
            val debitKey = if (command.type == TransactionCommand.Type.EXPENSE) posting.merchantKey else null
            (debitKey ?: MerchantKey.fromTitle(debitTitle))?.let { learnSelf(it, to) }
            MerchantKey.fromTitle(creditTitle)?.let { learnSelf(it, from) }
        }

        val partnerSmsId = partner.sourceObservationId
        deleteTransaction(partner.id)
        partnerSmsId?.let { database.smsObservationDao().updateStatus(it, "MERGED") }

        recordInternal(
            TransactionCommand(
                title = title,
                amountMinor = command.amountMinor,
                type = TransactionCommand.Type.TRANSFER,
                fromAccountId = from,
                toAccountId = if (to == from) CASH else to,
                note = "Between your own accounts · from 2 SMS",
                occurredAt = minOf(command.occurredAt, partner.occurredAt)
            ),
            smsId,
            smsStatus
        )
    }

    /** Money sent to / received from the user's own name is a transfer, not spending or income. */
    private suspend fun ownerTransfer(posting: SmsPosting): TransactionCommand? {
        val command = posting.command
        val payee = command.title.removePrefix("From ").trim()
        val isOwner = OWNER_NAMES.any { MerchantKey.isOwnerName(payee, it) } ||
                (posting.merchantKey ?: MerchantKey.fromTitle(command.title))
                    ?.let { database.merchantRuleDao().get(it)?.kind == MerchantRuleEntity.OWNER } == true
        if (!isOwner) return null
        return when (command.type) {
            TransactionCommand.Type.EXPENSE -> if (isOwnAsset(command.fromAccountId)) command.copy(
                type = TransactionCommand.Type.TRANSFER, title = "Self transfer",
                toAccountId = OTHER_OWN, categoryAccountId = null
            ) else null
            TransactionCommand.Type.INCOME -> command.copy(
                type = TransactionCommand.Type.TRANSFER, title = "Self transfer",
                fromAccountId = OTHER_OWN, categoryAccountId = null
            )
            else -> null
        }
    }

    /** Shape a debit or credit as the missing half of a waiting self transfer. */
    private fun transferShape(posting: SmsPosting): TransactionCommand? {
        val command = posting.command
        val own = posting.ownAccountId
        if (!isOwnAsset(own)) return null
        return when (command.type) {
            TransactionCommand.Type.EXPENSE -> command.copy(
                type = TransactionCommand.Type.TRANSFER, title = "Self transfer",
                fromAccountId = own, toAccountId = OTHER_OWN, categoryAccountId = null
            )
            TransactionCommand.Type.INCOME -> command.copy(
                type = TransactionCommand.Type.TRANSFER, title = "Self transfer",
                fromAccountId = OTHER_OWN, toAccountId = own, categoryAccountId = null
            )
            else -> null
        }
    }

    /**
     * If the other half of this self transfer was already recorded against
     * "My other accounts", fill in the real account instead of adding a second
     * transfer. Matched on reference, or same amount within 30 minutes.
     */
    private suspend fun completeWaitingTransfer(transfer: TransactionCommand, posting: SmsPosting): Boolean {
        val sending = transfer.toAccountId == OTHER_OWN
        val own = if (sending) transfer.fromAccountId!! else transfer.toAccountId!!
        val window = if (posting.referenceId != null) REFERENCE_WINDOW else SELF_TRANSFER_WINDOW
        val waiting = database.transactionDao().findByAmount(
            listOf("TRANSFER"), transfer.amountMinor, transfer.occurredAt - window, transfer.occurredAt + window
        ).firstOrNull { candidate ->
            val waitingSide = if (sending) candidate.fromAccountId else candidate.toAccountId
            val otherSide = if (sending) candidate.toAccountId else candidate.fromAccountId
            if (waitingSide != OTHER_OWN) return@firstOrNull false
            val refMatch = referencesMatch(posting.referenceId, referenceOf(candidate))
            if (otherSide == own && !(own == BANK && otherSide == BANK && refMatch == true)) return@firstOrNull false
            when (refMatch) {
                true -> true
                false -> false
                null -> kotlin.math.abs(candidate.occurredAt - transfer.occurredAt) <= SELF_TRANSFER_WINDOW
            }
        } ?: return false

        database.ledgerDao().moveLine(waiting.id, OTHER_OWN, own)
        if (sending) {
            database.transactionDao().updateTransferAccounts(waiting.id, own, waiting.toAccountId!!)
        } else {
            database.transactionDao().updateTransferAccounts(waiting.id, waiting.fromAccountId!!, own)
        }
        return true
    }

    private suspend fun learnSelf(key: String, accountId: String) {
        // Never let a learned rule override a category the user picked for a real merchant.
        val existing = database.merchantRuleDao().get(key)
        if (existing != null && existing.kind != MerchantRuleEntity.SELF) return
        database.merchantRuleDao().upsert(MerchantRuleEntity(key, MerchantRuleEntity.SELF, accountId))
    }

    private fun isCard(accountId: String?) =
        accountId == CREDIT_CARD || accountId?.startsWith("card_") == true

    /** Auto-adds every SMS still waiting in the review queue, oldest first so transfer pairs match. */
    suspend fun autoPostPendingSms(): Int = withContext(Dispatchers.IO) {
        database.smsObservationDao().getAllPendingOldestFirst().count { autoPostSms(it) }
    }

    /**
     * Re-posts every auto-added (not yet user-checked) SMS with the current
     * mapping: per-bank accounts, self-transfer pairing and card bill merging.
     */
    suspend fun remapAutoPostedSms(): Int = withContext(Dispatchers.IO) {
        val dao = database.smsObservationDao()
        database.withTransaction {
            dao.deleteAutoPostedLines()
            dao.deleteAutoPostedEntries()
            dao.deleteAutoPostedTransactions()
            dao.resetAutoPostedStatus()
        }
        // Refresh suggestions with the current parser (e.g. refunds that used to be manual-only).
        SmsRules.reclassifyPending(database)
        autoPostPendingSms()
    }

    /**
     * Stores the card facts in an alert: the bill (total / min due, due date, period, limit)
     * and the available limit printed in card spend alerts. Returns true if it was a bill.
     * [isTransaction]: the alert is also a payment / spend; then only an explicit
     * "statement generated" or a due date makes it a bill (not every "outstanding ₹X").
     */
    suspend fun captureStatement(sender: String, body: String, receivedAt: Long, isTransaction: Boolean = false): Boolean {
        val tracking = com.finvault.app.invest.InvestmentTrackingRepository(database)
        runCatching { tracking.captureEpfo(sender, body, receivedAt) || tracking.captureAllotment(sender, body, receivedAt, isEmail = sender.contains('@')) }
        val bank = SmsTransactionMapper.knownBank(sender)
            ?: SmsTransactionMapper.bankFor(sender, body)
                .takeIf { SmsTransactionMapper.isBankName(it) && !SmsRules.isPersonalNumber(sender) }
            ?: return false
        val zone = com.finvault.app.platform.systemZone
        val receivedOn = (receivedAt.toLocalDate(zone))
        SmsParser.parseAvailableLimit(body)?.let { (hint, available) ->
            cardAccountFor(bank, hint)?.let { id ->
                database.cardDao().insertIfMissing(CardEntity(id))
                database.cardDao().updateAvailable(id, available, receivedAt)
            }
        }
        val parsed = SmsParser.parseStatement(body, receivedOn) ?: return false
        if (isTransaction && !parsed.isStatementAlert && parsed.dueDate == null) return false
        val accountId = cardAccountFor(bank, parsed.cardHint) ?: CREDIT_CARD
        if (parsed.cardHint != null && accountId.startsWith("card_")) {
            database.accountDao().insertAccounts(listOf(AccountEntity(accountId, "$bank Card ••${parsed.cardHint}", "LIABILITY")))
        }
        val dao = database.cardDao()
        if (accountId.startsWith("card_")) dao.insertIfMissing(CardEntity(accountId))
        val card = dao.get(accountId)
        fun endOf(d: kotlinx.datetime.LocalDate) = CardDueCalculator.endOf(d, zone)
        val due = parsed.dueDate?.let(::endOf)
        val gap = (card?.dueGapDays ?: CardDueCalculator.DEFAULT_DUE_GAP_DAYS).toLong()
        // Bill date: printed (period end / statement date), else from the due date, else arrival.
        val printed = (parsed.periodEnd ?: parsed.statementDate)?.let(::endOf)
        val billedAt = printed
            ?: if (parsed.isReminder && parsed.dueDate != null) endOf((parsed.dueDate.minusDays(gap))) else receivedAt
        val recon = database.reconciliationDao()
        // One row per card per billing cycle: the SMS and the email of one bill, and its
        // reminders, merge into the same row whatever each of them happened to print.
        val day = 24L * 60 * 60 * 1000
        val existing = recon.statementsFor(accountId).filter { it.source != "Manual" }.firstOrNull { st ->
            (due != null && st.dueDateMillis != null && kotlin.math.abs(st.dueDateMillis - due) < 2 * day) ||
                    kotlin.math.abs(st.statementAtMillis - billedAt) <= 10 * day
        }
        val channel = if (sender.startsWith("EMAIL:")) "Email" else "SMS"
        val statementWins = existing == null || (existing.isReminder && !parsed.isReminder) ||
                (existing.isReminder == parsed.isReminder && receivedAt >= (existing.receivedAt ?: 0L))
        val merged = CardStatementEntity(
            id = existing?.id ?: "$accountId|${(billedAt.toLocalDate(zone)).let { kotlinx.datetime.YearMonth(it.year, it.month) }}",
            cardAccountId = accountId,
            totalDueMinor = if (statementWins) parsed.totalDueMinor else existing!!.totalDueMinor,
            minDueMinor = (if (statementWins) parsed.minDueMinor else null) ?: existing?.minDueMinor ?: parsed.minDueMinor,
            dueDateMillis = existing?.dueDateMillis ?: due,
            statementAtMillis = when {
                printed != null -> printed
                existing != null -> existing.statementAtMillis
                else -> billedAt
            },
            source = listOfNotNull(existing?.source, channel).flatMap { it.split('+') }.distinct().sorted()
                .joinToString("+").ifEmpty { channel },
            periodStartMillis = existing?.periodStartMillis ?: parsed.periodStart?.let { (it.startOfDayMillis(zone)) },
            periodEndMillis = existing?.periodEndMillis ?: parsed.periodEnd?.let(::endOf),
            creditLimitMinor = parsed.creditLimitMinor ?: existing?.creditLimitMinor,
            isReminder = (existing?.isReminder ?: true) && parsed.isReminder,
            datePrinted = printed != null || existing?.datePrinted == true,
            receivedAt = maxOf(receivedAt, existing?.receivedAt ?: 0L)
        )
        recon.upsertStatement(merged)
        if (card != null) learnCardFacts(card, merged, parsed.availableLimitMinor, receivedAt)
        return true
    }

    /** The card account for [bank] + masked [hint]; no hint → that bank's only card. */
    private suspend fun cardAccountFor(bank: String, hint: String?): String? {
        val key = bank.lowercase().replace(Regex("[^a-z0-9]"), "")
        val id = hint?.let { "card_${key}_$it" }
            ?: database.accountDao().getOwnSmsAccounts().filter { it.id.startsWith("card_${key}_") }.singleOrNull()?.id
            ?: return null
        return database.merchantRuleDao().get("acct:$id")?.takeIf { it.kind == MerchantRuleEntity.ACCOUNT_ALIAS }?.targetId ?: id
    }

    /** Billing day (unless the user set it), bill → due gap and credit limit, learned from bills. */
    private suspend fun learnCardFacts(card: CardEntity, bill: CardStatementEntity, available: Long?, receivedAt: Long) {
        val zone = com.finvault.app.platform.systemZone
        val day = 24L * 60 * 60 * 1000
        val recent = database.reconciliationDao().statementsFor(card.accountId)
            .filter { it.source != "Manual" && !it.isReminder }.take(6)
        val gaps = recent.mapNotNull { st -> st.dueDateMillis?.let { ((it - st.statementAtMillis) / day).toInt() }?.takeIf { it in 10..30 } }
            .sorted()
        val billDay = (bill.periodEndMillis ?: bill.statementAtMillis.takeIf { !bill.isReminder })
            ?.let { (it.toLocalDate(zone)).day }
        val newest = bill.receivedAt == null || recent.all { (it.receivedAt ?: 0L) <= bill.receivedAt }
        database.cardDao().upsert(
            card.copy(
                billingDay = if (card.billingDaySource == CardEntity.MANUAL || billDay == null || !newest) card.billingDay else billDay,
                dueGapDays = gaps.getOrNull(gaps.size / 2) ?: card.dueGapDays,
                creditLimitMinor = bill.creditLimitMinor ?: card.creditLimitMinor,
                availableLimitMinor = if (available != null && (card.availableAt ?: 0L) < receivedAt) available else card.availableLimitMinor,
                availableAt = if (available != null && (card.availableAt ?: 0L) < receivedAt) receivedAt else card.availableAt,
                updatedAt = com.finvault.app.platform.nowMillis()
            )
        )
    }

    /**
     * For every bank account: the latest balance the bank printed, and whether the
     * app agrees (after applying everything recorded since). For every card: the
     * latest statement, how much has been paid since, and whether the app's card
     * balance agrees with the statement.
     */
    suspend fun accountHealth(): Map<String, AccountHealth> = withContext(Dispatchers.IO) {
        val recon = database.reconciliationDao()
        val result = HashMap<String, AccountHealth>()
        // Proven accounts only, plus the generic card (alerts that didn't name a card), so Home and the
        // Cards tab show the same due for every card they list.
        val ownAccounts = database.accountDao().getOwnSmsAccounts().filter { it.isOwned } +
                listOfNotNull(database.accountDao().getAccount(CREDIT_CARD))
        val cardCount = ownAccounts.count { it.accountType == "LIABILITY" && it.id.startsWith("card_") }
        // Bank-side bill payments often don't name the card and land on the generic card account.
        // Count them for this card when it's the only card, or when the amount matches its bill.
        suspend fun unnamedPayments(after: Long, bill: Long?): List<FinancialTransactionEntity> =
            recon.paymentsInto(CREDIT_CARD, after).filter { p ->
                cardCount <= 1 || (bill != null && kotlin.math.abs(p.amountMinor - bill) <= maxOf(100L, bill / 100))
            }
        val rules = database.merchantRuleDao()
        val notDue = rules.getAll(MerchantRuleEntity.NOT_DUE)
        val notDueMerchants = rules.getAll(MerchantRuleEntity.NOT_DUE_MERCHANT)
        val cards = database.cardDao().getAll().associateBy { it.accountId }
        suspend fun excludedCharges(cardId: String, since: Long): List<FinancialTransactionEntity> {
            val merchants = notDueMerchants.filter { it.targetId == cardId }
                .map { it.merchantKey.removePrefix("duemerchant:$cardId:") }.toSet()
            val byId = notDue.filter { it.targetId == cardId }.map { it.merchantKey.removePrefix("due:") }.toSet()
            return database.transactionDao().getTransactionsFrom(cardId, since).filter { t ->
                t.id in byId || (merchants.isNotEmpty() && MerchantKey.fromTitle(t.title) in merchants)
            }
        }
        ownAccounts.forEach { account ->
            val ledgerNow = database.accountDao().getBalance(account.id)
            if (account.accountType == "LIABILITY") {
                val zone = com.finvault.app.platform.systemZone
                val now = com.finvault.app.platform.nowMillis()
                val generic = account.id == CREDIT_CARD
                val card = cards[account.id]
                    ?: if (generic) null else CardEntity(account.id).also { database.cardDao().insertIfMissing(it) }
                // Two cycles back is enough: the current bill's charges and what came after.
                val from = now - 75L * 24 * 60 * 60 * 1000
                val moves = recon.movesOn(account.id, from)
                val statements = recon.statementsFor(account.id)
                val latestBill = statements.firstOrNull { it.source != "Manual" }?.totalDueMinor
                // Payments into the generic card are its own when there's no specific card to give them to.
                val unnamed = if (generic) emptyList() else unnamedPayments(from, latestBill)
                val ownPayments = moves.filter { it.toAccountId == account.id && it.type == "TRANSFER" }
                    .takeUnless { generic && cardCount > 0 } ?: emptyList()
                val excluded = excludedCharges(account.id, from)
                fun List<FinancialTransactionEntity>.moves() = map { CardMove(it.id, it.amountMinor, it.occurredAt) }
                val due = CardDueCalculator.compute(
                    CardDueInput(
                        card = card,
                        statements = statements,
                        charges = moves.filter { it.fromAccountId == account.id }.moves(),
                        credits = moves.filter { it.toAccountId == account.id && it.type == "REFUND" }.moves(),
                        payments = (ownPayments + unnamed).moves(),
                        excludedIds = excluded.map { it.id }.toSet(),
                        lastPaymentAt = listOfNotNull(
                            recon.lastPaymentAt(account.id),
                            unnamed.takeIf { cardCount <= 1 }?.maxOfOrNull { it.occurredAt }
                        ).maxOrNull(),
                        now = now,
                        zone = zone
                    )
                )
                val statement = due.statement
                result[account.id] = AccountHealth(
                    accountId = account.id,
                    reportedMinor = statement?.totalDueMinor,
                    reportedAt = statement?.statementAtMillis,
                    // Card balance (amount owed) is credit − debit; netDebitSince is debit − credit.
                    differenceMinor = statement?.let { ledgerNow - (it.totalDueMinor - recon.netDebitSince(account.id, due.sinceMillis)) },
                    statement = statement,
                    paidSinceStatementMinor = due.paidMinor,
                    dueNowMinor = due.billDueMinor + due.unbilledMinor,
                    billDueMinor = due.billDueMinor,
                    unbilledMinor = due.unbilledMinor,
                    newChargesMinor = due.unbilledChargesMinor,
                    newSinceMillis = due.sinceMillis,
                    excludedIds = excluded.map { it.id }.toSet(),
                    countedPaymentIds = due.countedPaymentIds,
                    billingDay = due.billingDay,
                    minDueRemainingMinor = due.minDueRemainingMinor,
                    billStatus = due.status,
                    dueDateMillis = due.dueDateMillis,
                    billFromMillis = due.billFromMillis,
                    billToMillis = due.billToMillis,
                    nextBillMillis = due.nextBillMillis,
                    creditLimitMinor = card?.creditLimitMinor,
                    availableLimitMinor = due.availableLimitMinor
                )
            } else {
                val suffix = account.id.substringAfterLast('_')
                val latest = recon.recentSmsTransactions(account.id).firstNotNullOfOrNull { t ->
                    val e = evidenceOf(t)
                    if (e.balanceAfter != null && e.accountHint == suffix) t to e.balanceAfter else null
                } ?: return@forEach
                val (transaction, reported) = latest
                val expectedNow = reported + recon.netDebitSince(account.id, transaction.occurredAt)
                result[account.id] = AccountHealth(
                    accountId = account.id,
                    reportedMinor = reported,
                    reportedAt = transaction.occurredAt,
                    differenceMinor = ledgerNow - expectedNow
                )
            }
        }
        result
    }

    /** Card due: count / stop counting one charge. With [allFromMerchant], applies to future charges too. */
    suspend fun setChargeDue(cardId: String, transactionId: String, due: Boolean, allFromMerchant: Boolean) =
        withContext(Dispatchers.IO) {
            val rules = database.merchantRuleDao()
            val merchant = database.transactionDao().getTransaction(transactionId)?.title?.let(MerchantKey::fromTitle)
            if (due) {
                rules.delete("due:$transactionId")
                merchant?.let { rules.delete("duemerchant:$cardId:$it") }
            } else {
                rules.upsert(MerchantRuleEntity("due:$transactionId", MerchantRuleEntity.NOT_DUE, cardId))
                if (allFromMerchant && merchant != null) {
                    rules.upsert(MerchantRuleEntity("duemerchant:$cardId:$merchant", MerchantRuleEntity.NOT_DUE_MERCHANT, cardId))
                }
            }
        }

    /**
     * "Set actual due": the user's figure becomes the card's bill as of now, so only
     * spends after this moment are added on top (older history no longer counts).
     */
    suspend fun setCardDue(cardId: String, dueMinor: Long) = withContext(Dispatchers.IO) {
        val now = com.finvault.app.platform.nowMillis()
        database.reconciliationDao().upsertStatement(
            CardStatementEntity(
                id = "${cardId}_manual_$now", cardAccountId = cardId, totalDueMinor = dueMinor,
                minDueMinor = null, dueDateMillis = null, statementAtMillis = now, source = "Manual"
            )
        )
        if (database.accountDao().getAccount(cardId)?.accountType == "LIABILITY") setAccountBalance(cardId, dueMinor)
    }

    suspend fun addManualAccount(isCard: Boolean, bank: String, last4: String, amountMinor: Long, billingDay: Int?): String =
        withContext(Dispatchers.IO) {
            val typed = bank.trim()
            val name = SmsTransactionMapper.bankDisplayNames().firstOrNull { it.equals(typed, ignoreCase = true) } ?: typed
            val key = name.lowercase().replace(Regex("[^a-z0-9]"), "")
            require(key.isNotEmpty()) { "Enter the bank name." }
            require(Regex("\\d{4}").matches(last4)) { "Enter the last 4 digits." }
            val id = (if (isCard) "card_" else "bank_") + key + "_" + last4
            val dao = database.accountDao()
            val existing = dao.getAccount(id)
            if (existing != null) {
                require(!existing.isOwned) { "${existing.name} is already added." }
                dao.setOwnership(id, AccountEntity.MINE)
            } else {
                dao.insertAccounts(
                    listOf(
                        AccountEntity(
                            id, if (isCard) "$name Card ••$last4" else "$name ••$last4",
                            if (isCard) "LIABILITY" else "ASSET", ownership = AccountEntity.MINE
                        )
                    )
                )
            }
            if (isCard) {
                database.cardDao().insertIfMissing(CardEntity(id))
                if (billingDay != null) setBillingDay(id, billingDay)
                if (amountMinor > 0) setCardDue(id, amountMinor)
            } else if (amountMinor != 0L) {
                setAccountBalance(id, amountMinor)
            }
            id
        }

    suspend fun deleteUserAccount(accountId: String): Int = withContext(Dispatchers.IO) {
        database.withTransaction {
            val dao = database.accountDao()
            val account = dao.getAccount(accountId) ?: error("Account not found.")
            val builtIn = account.isSystem
            require(!builtIn || accountId == BANK || accountId == CREDIT_CARD) { "Built-in accounts can't be deleted." }
            val ids = dao.transactionIdsFor(accountId)
            ids.forEach { deleteTransaction(it) }
            dao.deleteStatements(accountId)
            dao.deleteCard(accountId)
            if (!builtIn) {
                dao.deleteRulesFor(accountId)
                check(dao.deleteAccount(accountId) == 1) { "Could not delete the account." }
            }
            ids.size
        }
    }

    /** Day of month (1–31) the card's bill is generated, set by the user; null goes back to detecting it. */
    suspend fun setBillingDay(cardId: String, day: Int?) = withContext(Dispatchers.IO) {
        val dao = database.cardDao()
        val card = dao.get(cardId) ?: CardEntity(cardId)
        dao.upsert(
            if (day == null) card.copy(billingDay = null, billingDaySource = CardEntity.DETECTED, updatedAt = com.finvault.app.platform.nowMillis())
            else card.copy(billingDay = day.coerceIn(1, 31), billingDaySource = CardEntity.MANUAL, updatedAt = com.finvault.app.platform.nowMillis())
        )
    }

    /** "Match bank": correct the app balance by the unexplained difference (an adjustment, not income/spending). */
    suspend fun matchReported(accountId: String) {
        val health = accountHealth()[accountId] ?: return
        val diff = health.differenceMinor ?: return
        if (diff == 0L) return
        setAccountBalance(accountId, database.accountDao().getBalance(accountId) - diff)
    }

    /**
     * Removes already-confirmed SMS / email transactions that the current parser
     * rejects (e.g. merchant "we have received your payment" receipts that were
     * recorded as income). Returns how many were removed.
     */
    suspend fun removeRejectedPostedSms(): Int = withContext(Dispatchers.IO) {
        var removed = 0
        database.smsObservationDao().getByStatus("POSTED").forEach { sms ->
            val plain = runCatching { com.finvault.app.platform.Platform.hooks.decryptSms(sms.body) }.getOrNull() ?: return@forEach
            if (SmsParser.parse(plain) == null) {
                removeSmsTransaction(sms.id)
                removed++
            }
        }
        removed
    }

    /**
     * Re-checks SMS expenses sitting in "General" against learned rules and
     * the current merchant keywords, and moves them to a better category.
     * Expenses the user put in another category are left alone.
     */
    suspend fun recategorizeGeneralSmsExpenses(): Int = withContext(Dispatchers.IO) {
        database.withTransaction {
            var moved = 0
            database.transactionDao().getSmsExpensesInCategory(GENERAL_EXPENSE).forEach { transaction ->
                val sms = transaction.sourceObservationId?.let { database.smsObservationDao().getById(it) }
                val parsed = sms?.let { runCatching { SmsParser.parse(com.finvault.app.platform.Platform.hooks.decryptSms(it.body)) }.getOrNull() }

                val key = MerchantKey.fromMerchant(parsed?.merchant) ?: MerchantKey.fromTitle(transaction.title)
                val rule = key?.let { database.merchantRuleDao().get(it) }
                val category = when {
                    rule?.kind == MerchantRuleEntity.CATEGORY -> rule.targetId
                    parsed != null -> parsed.suggestedCategoryId
                    else -> SmsParser.categoryFor(transaction.title)
                }
                if (category != null && category != GENERAL_EXPENSE &&
                    database.accountDao().getAccount(category)?.accountType == "EXPENSE"
                ) {
                    moveCategory(transaction, category)
                    moved++
                }
            }
            moved
        }
    }

    /**
     * Changes the category of an expense or refund. With [applyToMerchant],
     * every other transaction from the same merchant moves too and future
     * SMS from that merchant use this category.
     * Returns how many transactions changed.
     */
    suspend fun changeCategory(transactionId: String, categoryId: String, applyToMerchant: Boolean): Int =
        database.withTransaction {
            val transaction = database.transactionDao().getTransaction(transactionId) ?: error("Transaction not found.")
            require(transaction.type == "EXPENSE" || transaction.type == "REFUND") {
                "Only expenses and refunds have a spending category."
            }
            require(database.accountDao().getAccount(categoryId)?.accountType == "EXPENSE") {
                "Choose an expense category."
            }

            var changed = if (moveCategory(transaction, categoryId)) 1 else 0
            transaction.sourceObservationId?.let { markChecked(it) }

            val key = MerchantKey.fromTitle(transaction.title)
            if (applyToMerchant && key != null) {
                database.merchantRuleDao().upsert(MerchantRuleEntity(key, MerchantRuleEntity.CATEGORY, categoryId))
                database.transactionDao().getSpendingTransactions()
                    .filter { it.id != transaction.id && MerchantKey.fromTitle(it.title) == key }
                    .forEach { if (moveCategory(it, categoryId)) changed++ }
            }
            changed
        }

    /**
     * Re-records an expense as money sent to one of the user's own accounts,
     * or an income as money received from one. If the other bank's SMS was
     * already recorded as income / expense, it is absorbed into this transfer.
     * With [remember], future SMS to / from this payee become transfers too.
     */
    suspend fun convertToOwnTransfer(transactionId: String, otherAccountId: String, remember: Boolean) {
        database.withTransaction {
            val transaction = database.transactionDao().getTransaction(transactionId) ?: error("Transaction not found.")
            val other = database.accountDao().getAccount(otherAccountId) ?: error("Account not found.")
            require(other.accountType == "ASSET" || other.accountType == "LIABILITY") {
                "Choose one of your accounts."
            }

            val (from, to, oppositeType) = when (transaction.type) {
                "EXPENSE" -> Triple(transaction.fromAccountId!!, other.id, "INCOME")
                "INCOME" -> Triple(other.id, transaction.toAccountId!!, "EXPENSE")
                else -> error("Only expenses and income can be turned into a transfer.")
            }
            require(from != to) { "Choose a different account." }

            // The other half, if its SMS was recorded separately.
            val otherHalf = database.transactionDao().findByAmount(
                listOf(oppositeType), transaction.amountMinor,
                transaction.occurredAt - REFERENCE_WINDOW, transaction.occurredAt + REFERENCE_WINDOW
            ).firstOrNull { candidate ->
                candidate.id != transaction.id && candidate.sourceObservationId != null &&
                        (if (oppositeType == "INCOME") candidate.toAccountId == to else candidate.fromAccountId == from)
            }

            val key = MerchantKey.fromTitle(transaction.title)
            val smsId = transaction.sourceObservationId

            otherHalf?.let { half ->
                deleteTransaction(half.id)
                half.sourceObservationId?.let { database.smsObservationDao().updateStatus(it, "MERGED") }
            }
            deleteTransaction(transaction.id)

            recordInternal(
                TransactionCommand(
                    title = "Self transfer",
                    amountMinor = transaction.amountMinor,
                    type = TransactionCommand.Type.TRANSFER,
                    fromAccountId = from,
                    toAccountId = to,
                    note = listOf(transaction.note, "Between your own accounts").filter { it.isNotBlank() }.joinToString(" · "),
                    occurredAt = minOf(transaction.occurredAt, otherHalf?.occurredAt ?: transaction.occurredAt)
                ),
                smsId,
                "POSTED"
            )

            if (remember && key != null) {
                database.merchantRuleDao().upsert(MerchantRuleEntity(key, MerchantRuleEntity.SELF, other.id))
            }
        }
    }

    /**
     * Deletes a transaction the user removed. SMS-created ones are ignored so
     * the next import doesn't add them back.
     */
    suspend fun deleteTransactionByUser(transactionId: String) {
        val smsId = database.transactionDao().getTransaction(transactionId)?.sourceObservationId
        if (smsId != null) removeSmsTransaction(smsId) else deleteTransaction(transactionId)
    }

    private suspend fun moveCategory(transaction: FinancialTransactionEntity, categoryId: String): Boolean {
        val old = transaction.categoryAccountId ?: return false
        if (old == categoryId) return false
        database.ledgerDao().moveLine(transaction.id, old, categoryId)
        database.transactionDao().updateCategory(transaction.id, categoryId)
        return true
    }

    /** The user acted on this SMS transaction, so a future re-map must not overwrite it. */
    private suspend fun markChecked(smsId: String) {
        val sms = database.smsObservationDao().getById(smsId) ?: return
        if (sms.status == "AUTO_POSTED") database.smsObservationDao().updateStatus(smsId, "POSTED")
    }

    /**
     * Sets an account's balance to what the user sees in their bank app by
     * posting an adjustment against Opening Balance Equity. Adjustments are
     * not income or spending, so monthly totals are unaffected.
     */
    suspend fun setAccountBalance(accountId: String, targetMinor: Long) {
        database.withTransaction {
            val account = database.accountDao().getAccount(accountId) ?: error("Account not found.")
            val current = database.accountDao().getBalance(accountId)
            val diff = targetMinor - current
            if (diff == 0L) return@withTransaction

            val amount = kotlin.math.abs(diff)
            // ASSET balance = debits - credits; LIABILITY balance = credits - debits.
            val debitAccount = when {
                account.accountType == "ASSET" && diff > 0 -> accountId
                account.accountType == "LIABILITY" && diff < 0 -> accountId
                else -> OPENING_EQUITY
            }
            val creditAccount = if (debitAccount == accountId) OPENING_EQUITY else accountId

            val transactionId = com.finvault.app.platform.randomId()
            val journalId = com.finvault.app.platform.randomId()
            database.transactionDao().insertTransaction(
                FinancialTransactionEntity(
                    id = transactionId,
                    title = "Balance adjustment · ${account.name}",
                    amountMinor = amount,
                    type = "ADJUSTMENT",
                    fromAccountId = OPENING_EQUITY,
                    toAccountId = accountId,
                    categoryAccountId = null,
                    occurredAt = com.finvault.app.platform.nowMillis(),
                    note = "Balance set manually"
                )
            )
            database.ledgerDao().insertJournalEntry(
                JournalEntryEntity(journalId, transactionId, "Balance adjustment")
            )
            database.ledgerDao().insertJournalLines(
                listOf(
                    line(journalId, debitAccount, debit = amount),
                    line(journalId, creditAccount, credit = amount)
                )
            )
        }
    }

    suspend fun autoPostSmsById(id: String): Boolean {
        val item = database.smsObservationDao().getById(id) ?: return false
        return autoPostSms(item)
    }

    /** User checked an auto-added SMS and it's correct. */
    suspend fun confirmSms(id: String) {
        database.smsObservationDao().updateStatus(id, "POSTED")
    }

    suspend fun confirmAllAutoPosted() {
        database.smsObservationDao().markAllAutoPostedReviewed()
    }

    /** Removes the ledger entry created from an SMS and ignores the SMS. */
    suspend fun removeSmsTransaction(smsId: String) {
        database.withTransaction {
            database.transactionDao().getTransactionIdForSms(smsId)?.let { deleteTransaction(it) }
            database.smsObservationDao().updateStatus(smsId, "IGNORED")
        }
    }

    /** Replaces the ledger entry created from an SMS with an edited one. */
    suspend fun replaceSmsTransaction(smsId: String, command: TransactionCommand) {
        database.withTransaction {
            val old = database.transactionDao().getTransactionIdForSms(smsId)
                ?.let { database.transactionDao().getTransaction(it) }
            old?.let { deleteTransaction(it.id) }
            recordInternal(command, smsId, "POSTED")
            old?.let { learnFromEdit(it, command) }
        }
    }

    /** Remembers a correction so the same merchant / payee is handled right next time. */
    private suspend fun learnFromEdit(old: FinancialTransactionEntity, new: TransactionCommand) {
        val key = MerchantKey.fromTitle(old.title) ?: MerchantKey.fromTitle(new.title) ?: return
        val rules = database.merchantRuleDao()
        when {
            (new.type == TransactionCommand.Type.EXPENSE || new.type == TransactionCommand.Type.REFUND) &&
                    new.categoryAccountId != null && new.categoryAccountId != old.categoryAccountId ->
                rules.upsert(MerchantRuleEntity(key, MerchantRuleEntity.CATEGORY, new.categoryAccountId))

            new.type == TransactionCommand.Type.TRANSFER && old.type == "EXPENSE" &&
                    new.fromAccountId == old.fromAccountId && new.toAccountId != null ->
                rules.upsert(MerchantRuleEntity(key, MerchantRuleEntity.SELF, new.toAccountId))

            new.type == TransactionCommand.Type.TRANSFER && old.type == "INCOME" &&
                    new.toAccountId == old.toAccountId && new.fromAccountId != null ->
                rules.upsert(MerchantRuleEntity(key, MerchantRuleEntity.SELF, new.fromAccountId))
        }
    }

    fun observePendingSmsCount(): Flow<Int> =
        database.smsObservationDao().observePendingCount()

    fun observeTransactionItems(): Flow<List<TransactionListItem>> =
        database.transactionDao().observeTransactionItems(0L, Long.MAX_VALUE)

    fun observeTransactionItems(startMillis: Long, endMillis: Long): Flow<List<TransactionListItem>> =
        database.transactionDao().observeTransactionItems(startMillis, endMillis)

    /**
     * Removes a transaction and its journal entry. If it was created from an
     * SMS, that SMS goes back to the review queue.
     */
    suspend fun deleteTransaction(transactionId: String) {
        database.withTransaction {
            val transactionDao = database.transactionDao()
            val ledgerDao = database.ledgerDao()

            val transaction = transactionDao.getTransaction(transactionId)
                ?: error("Transaction not found.")

            ledgerDao.deleteLinesForTransaction(transactionId)
            ledgerDao.deleteEntryForTransaction(transactionId)

            check(transactionDao.deleteTransaction(transactionId) == 1) {
                "Could not delete the transaction."
            }

            transaction.sourceObservationId?.let { smsId ->
                database.smsObservationDao().updateStatus(smsId, "NEEDS_REVIEW")
            }
        }
    }

    /** Undo for [markSmsIgnored]. */
    suspend fun restoreSms(id: String) {
        database.smsObservationDao().updateStatus(id, "NEEDS_REVIEW")
    }

    suspend fun seedDefaults() {
        database.accountDao().insertAccounts(
            listOf(
                AccountEntity(CASH, "Cash Wallet", "ASSET", isSystem = true),
                AccountEntity(BANK, "Primary Bank", "ASSET", isSystem = true),
                AccountEntity(CREDIT_CARD, "Credit Card", "LIABILITY", isSystem = true),

                AccountEntity(GENERAL_EXPENSE, "General Expense", "EXPENSE", isSystem = true),
                AccountEntity(FOOD_EXPENSE, "Food & Dining", "EXPENSE", isSystem = true),
                AccountEntity(HOUSING_EXPENSE, "Housing", "EXPENSE", isSystem = true),
                AccountEntity(TRANSPORT_EXPENSE, "Transport", "EXPENSE", isSystem = true),
                AccountEntity(SHOPPING_EXPENSE, "Shopping", "EXPENSE", isSystem = true),
                AccountEntity(BILLS_EXPENSE, "Bills & Utilities", "EXPENSE", isSystem = true),
                AccountEntity(HEALTH_EXPENSE, "Health & Fitness", "EXPENSE", isSystem = true),
                AccountEntity(ENTERTAINMENT_EXPENSE, "Entertainment & Subscriptions", "EXPENSE", isSystem = true),

                AccountEntity(SALARY_INCOME, "Salary", "INCOME", isSystem = true),
                AccountEntity(OTHER_INCOME, "Other Income", "INCOME", isSystem = true),

                AccountEntity(OPENING_EQUITY, "Opening Balance Equity", "EQUITY", isSystem = true),
                AccountEntity(INVESTMENTS, "Investments", "ASSET", isSystem = true),
                AccountEntity(OTHER_OWN, "My other accounts", "ASSET", isSystem = true)
            )
        )
        // Plain names for the generic accounts (older installs had "Primary Bank" etc.).
        database.accountDao().rename(BANK, if (com.finvault.app.Features.AUTO_IMPORT) "Bank (a/c no. not in SMS)" else "Bank account")
        database.accountDao().rename(CREDIT_CARD, if (com.finvault.app.Features.AUTO_IMPORT) "Card (card no. not in SMS)" else "Credit card")
        database.accountDao().rename(OTHER_OWN, "Self transfers awaiting other bank")
        OWNER_NAMES.mapNotNull { MerchantKey.fromMerchant(it) }.forEach { key ->
            database.merchantRuleDao().upsert(MerchantRuleEntity(key, MerchantRuleEntity.OWNER, ""))
        }
    }

    suspend fun record(command: TransactionCommand) {
        recordInternal(command, null, "POSTED")
    }

    /**
     * Posts the ledger transaction and marks the SMS as POSTED
     * in the same database transaction.
     */
    suspend fun recordFromSms(
        command: TransactionCommand,
        smsObservationId: String
    ) {
        val item = database.smsObservationDao().getById(smsObservationId)
        if (item == null) {
            recordInternal(command, smsObservationId, "POSTED")
            return
        }
        val plain = com.finvault.app.platform.Platform.hooks.decryptSms(item.body)
        val mapped = SmsTransactionMapper.posting(item, plain)
        val ownAccount = when (command.type) {
            TransactionCommand.Type.INCOME -> command.toAccountId
            else -> command.fromAccountId
        } ?: mapped?.ownAccountId ?: BANK
        val posting = (mapped ?: SmsPosting(
            command = command,
            accounts = emptyList(),
            ownAccountId = ownAccount
        )).copy(
            command = command,
            ownAccountId = ownAccount,
            merchantKey = mapped?.merchantKey ?: MerchantKey.fromTitle(command.title)
        )

        database.withTransaction {
            val partner = findPartner(posting)
            val ownerTransfer = if (partner == null) ownerTransfer(posting) else null
            when {
                partner != null -> mergeWithPartner(posting, partner, smsObservationId, "POSTED")
                ownerTransfer != null ->
                    if (completeWaitingTransfer(ownerTransfer, posting)) {
                        database.smsObservationDao().updateStatus(smsObservationId, "MERGED")
                    } else {
                        recordInternal(ownerTransfer, smsObservationId, "POSTED")
                    }
                transferShape(posting)?.let { completeWaitingTransfer(it, posting) } == true ->
                    database.smsObservationDao().updateStatus(smsObservationId, "MERGED")
                else -> recordInternal(command, smsObservationId, "POSTED")
            }
        }
    }

    suspend fun markSmsIgnored(id: String) {
        val updated = database.smsObservationDao()
            .updateStatus(id, "IGNORED")

        check(updated == 1) {
            "Could not update the SMS review status."
        }
    }

    private suspend fun recordInternal(
        command: TransactionCommand,
        smsObservationId: String?,
        smsStatus: String
    ) {
        require(command.title.isNotBlank()) {
            "Description is required."
        }

        require(command.amountMinor > 0) {
            "Amount must be greater than zero."
        }

        val accountDao = database.accountDao()
        val transactionDao = database.transactionDao()
        val ledgerDao = database.ledgerDao()
        val smsDao = database.smsObservationDao()

        database.withTransaction {

            val from = command.fromAccountId?.let {
                accountDao.getAccount(it) ?: error("Source account not found.")
            }

            val to = command.toAccountId?.let {
                accountDao.getAccount(it) ?: error("Destination account not found.")
            }

            val category = command.categoryAccountId?.let {
                accountDao.getAccount(it) ?: error("Category account not found.")
            }

            when (command.type) {

                TransactionCommand.Type.EXPENSE -> {
                    require(from != null && category?.accountType == "EXPENSE") {
                        "Choose a payment account and expense category."
                    }

                    require(
                        from.accountType == "ASSET" ||
                                from.accountType == "LIABILITY"
                    ) {
                        "Pay from a bank account, cash or a credit card."
                    }
                }

                TransactionCommand.Type.INCOME -> {
                    require(
                        to?.accountType == "ASSET" &&
                                category?.accountType == "INCOME"
                    ) {
                        "Choose where the money came in and a category."
                    }
                }

                TransactionCommand.Type.REFUND -> {
                    require(
                        (to?.accountType == "ASSET" || to?.accountType == "LIABILITY") &&
                                category?.accountType == "EXPENSE"
                    ) {
                        "Choose where the refund went and a category."
                    }
                }

                TransactionCommand.Type.TRANSFER -> {
                    require(from != null && to != null) {
                        "Choose both accounts for the transfer."
                    }

                    require(from.id != to.id) {
                        "Transfer accounts must be different."
                    }

                    require(
                        from.accountType in listOf("ASSET", "LIABILITY") &&
                                to.accountType in listOf("ASSET", "LIABILITY")
                    ) {
                        "Transfers require asset or liability accounts."
                    }
                }
            }

            val transactionId = com.finvault.app.platform.randomId()
            val journalId = com.finvault.app.platform.randomId()

            transactionDao.insertTransaction(
                FinancialTransactionEntity(
                    id = transactionId,
                    title = command.title.trim(),
                    amountMinor = command.amountMinor,
                    type = command.type.name,
                    fromAccountId = command.fromAccountId,
                    toAccountId = command.toAccountId,
                    categoryAccountId = command.categoryAccountId,
                    occurredAt = command.occurredAt,
                    note = command.note.trim(),
                    sourceObservationId = smsObservationId
                )
            )

            ledgerDao.insertJournalEntry(
                JournalEntryEntity(
                    id = journalId,
                    transactionId = transactionId,
                    description = command.title.trim()
                )
            )

            val lines = when (command.type) {

                TransactionCommand.Type.EXPENSE -> listOf(
                    line(journalId, category!!.id, debit = command.amountMinor),
                    line(journalId, from!!.id, credit = command.amountMinor)
                )

                TransactionCommand.Type.INCOME -> listOf(
                    line(journalId, to!!.id, debit = command.amountMinor),
                    line(journalId, category!!.id, credit = command.amountMinor)
                )

                TransactionCommand.Type.TRANSFER -> listOf(
                    line(journalId, to!!.id, debit = command.amountMinor),
                    line(journalId, from!!.id, credit = command.amountMinor)
                )

                // Money back into the account, taken off the expense category.
                TransactionCommand.Type.REFUND -> listOf(
                    line(journalId, to!!.id, debit = command.amountMinor),
                    line(journalId, category!!.id, credit = command.amountMinor)
                )
            }

            ledgerDao.insertJournalLines(lines)

            check(ledgerDao.isEntryBalanced(journalId)) {
                "Ledger validation failed: Journal entry is not balanced."
            }

            if (smsObservationId != null) {
                val updated = smsDao.updateStatus(
                    id = smsObservationId,
                    status = smsStatus
                )

                check(updated == 1) {
                    "SMS was not found."
                }
            }
        }
    }

    private fun line(
        journalId: String,
        accountId: String,
        debit: Long = 0,
        credit: Long = 0
    ) = JournalLineEntity(
        id = com.finvault.app.platform.randomId(),
        journalEntryId = journalId,
        accountId = accountId,
        debitMinor = debit,
        creditMinor = credit
    )
}