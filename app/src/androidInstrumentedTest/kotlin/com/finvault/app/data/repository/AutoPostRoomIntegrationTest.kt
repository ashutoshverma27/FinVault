package com.finvault.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finvault.app.data.local.AccountEntity
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.SmsObservationEntity
import com.finvault.app.platform.AndroidPlatform
import com.finvault.app.reality.EventKind
import com.finvault.app.reality.Trust
import com.finvault.app.sms.SmsParser
import com.finvault.app.sms.SmsTransactionMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Small integration fixture: parser -> real FinVaultRepository -> Room ledger -> reality refresh. */
@RunWith(AndroidJUnit4::class)
class AutoPostRoomIntegrationTest {
    private lateinit var db: FinVaultDatabase
    private lateinit var repository: FinVaultRepository

    @Before fun openDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AndroidPlatform.context = context
        db = Room.inMemoryDatabaseBuilder(context, FinVaultDatabase::class.java)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        repository = FinVaultRepository(db)
    }

    @After fun closeDatabase() { db.close() }

    @Test fun confirmedOwnAccountsSameReference_becomesOneBalancedInternalTransfer() = runBlocking {
        assertHdfcKotakTransfer(debitFirst = true)
    }

    @Test fun confirmedOwnAccountsSameReference_creditArrivesBeforeDebit() = runBlocking {
        assertHdfcKotakTransfer(debitFirst = false)
    }

    @Test fun st003_possibleDestinationCannotBecomeVerifiedSelfTransfer() = runBlocking {
        assertUnownedPairStaysSeparate(AccountEntity.POSSIBLE, creditFirst = false, "st003")
    }

    @Test fun st004_notMineDestinationOwnershipIsPreserved() = runBlocking {
        assertUnownedPairStaysSeparate(AccountEntity.NOT_MINE, creditFirst = false, "st004")
    }

    @Test fun st003_possibleDestination_creditFirstIsNotPaired() = runBlocking {
        assertUnownedPairStaysSeparate(AccountEntity.POSSIBLE, creditFirst = true, "st003-reverse")
    }

    @Test fun st004_notMineDestination_creditFirstIsNotPaired() = runBlocking {
        assertUnownedPairStaysSeparate(AccountEntity.NOT_MINE, creditFirst = true, "st004-reverse")
    }

    @Test fun confirmedAndMineAccountsPair() = runBlocking {
        seedAccounts(kotakOwnership = AccountEntity.MINE)
        val pair = matchingPair("mine-pair", "612345678913")
        import(pair); post(pair)
        val events = refresh()
        assertVerifiedTransfer(events, HDFC, "bank_kotak_5678")
        assertEquals(1, transactions().size)
        assertEquals("TRANSFER", transactions().single().type)
        assertEvidence(pair.map { it.id }.toSet())
        assertEquals(AccountEntity.MINE, db.accountDao().getAccount("bank_kotak_5678")?.ownership)
        assertEveryJournalBalanced()
    }

    @Test fun userCanConfirmPreviouslyPossibleAccountThenPair() = runBlocking {
        seedAccounts(kotakOwnership = AccountEntity.POSSIBLE)
        repository.setAccountMine("bank_kotak_5678", mine = true)
        assertEquals(AccountEntity.MINE, db.accountDao().getAccount("bank_kotak_5678")?.ownership)
        val pair = matchingPair("mine-workflow", "612345678914")
        import(pair); post(pair)
        assertVerifiedTransfer(refresh(), HDFC, "bank_kotak_5678")
        assertEquals(1, transactions().count { it.type == "TRANSFER" })
        assertEveryJournalBalanced()
    }

    @Test fun userConfirmedTransactionIsNotRewrittenByUnownedCounterpart() = runBlocking {
        seedAccounts(kotakOwnership = AccountEntity.POSSIBLE)
        val pair = matchingPair("protected-posted", "612345678919")
        import(pair)
        assertTrue(repository.autoPostSms(pair.first()))
        val original = transactions().single()
        assertEquals("EXPENSE", original.type)
        assertEquals(1, db.smsObservationDao().updateStatus(pair.first().id, "POSTED"))
        assertTrue(repository.autoPostSms(pair.last()))
        refresh()

        val after = transactions().first { it.id == original.id }
        assertEquals(original.id, after.id)
        assertEquals(original.type, after.type)
        assertEquals(original.amountMinor, after.amountMinor)
        assertEquals(original.fromAccountId, after.fromAccountId)
        assertEquals(original.toAccountId, after.toAccountId)
        assertEquals(original.categoryAccountId, after.categoryAccountId)
        assertEquals(original.occurredAt, after.occurredAt)
        assertEquals(original.sourceObservationId, after.sourceObservationId)
        assertEquals("POSTED", db.smsObservationDao().getById(pair.first().id)?.status)
        assertEquals(AccountEntity.POSSIBLE, db.accountDao().getAccount("bank_kotak_5678")?.ownership)
        assertFalse(transactions().any { it.type == "TRANSFER" })
        assertEveryJournalBalanced()
    }

    @Test fun possibleAccountCannotCompleteWaitingTransferByReference() = runBlocking {
        seedAccounts(kotakOwnership = AccountEntity.POSSIBLE)
        val previous = FinVaultRepository.ownerName()
        try {
            repository.setOwnerName("Waiting Transfer Regression Owner")
            val debit = observation(
                "waiting-owner-debit", "VM-HDFCBK",
                "Sent Rs.10,000.00 From HDFC Bank A/C *1234 To WAITING TRANSFER REGRESSION OWNER On 16/12/25 Ref 612345679002",
                BASE_TIME
            )
            import(listOf(debit)); assertTrue(repository.autoPostSms(debit))
            val waitingTransfer = transactions().single()
            assertEquals(FinVaultRepository.OTHER_OWN, waitingTransfer.toAccountId)

            val credit = credit("waiting-possible-credit", "612345679002")
            import(listOf(credit)); assertTrue(repository.autoPostSms(credit))
            refresh()

            val after = transactions()
            assertEquals(2, after.size)
            assertEquals("TRANSFER", after.first { it.id == waitingTransfer.id }.type)
            assertEquals(FinVaultRepository.OTHER_OWN, after.first { it.id == waitingTransfer.id }.toAccountId)
            assertTrue(after.any { it.sourceObservationId == credit.id && it.type == "INCOME" })
            assertEquals(AccountEntity.POSSIBLE, db.accountDao().getAccount("bank_kotak_5678")?.ownership)
            assertEveryJournalBalanced()
        } finally {
            repository.setOwnerName(previous)
        }
    }

    @Test fun ambiguousSameSuffixDoesNotChooseCounterpartyByFirstMatch() = runBlocking {
        seedAccounts(hdfcSuffix = "5678", kotakSuffix = "1234")
        db.accountDao().insertAccounts(listOf(
            AccountEntity("bank_hdfc_1234", "HDFC ••1234", "ASSET", ownership = AccountEntity.CONFIRMED)
        ))
        val item = observation(
            "ambiguous-suffix", "VM-HDFCBK",
            "Rs 5,000.00 debited from A/c XX5678 for IMPS to A/c XX1234 on 16-12-25. IMPS Ref no 612345678915",
            BASE_TIME
        )
        import(listOf(item)); post(listOf(item))
        val events = refresh()
        assertFalse(events.any { it.kind == EventKind.SELF_TRANSFER })
        val tx = transactions().single()
        assertEquals("EXPENSE", tx.type)
        assertEquals("bank_hdfc_5678", tx.fromAccountId)
        assertEquals(null, tx.toAccountId)
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount("bank_hdfc_1234")?.ownership)
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount("bank_kotak_1234")?.ownership)
        assertEvidence(setOf(item.id))
        assertEveryJournalBalanced()
    }

    @Test fun mergedAccountAliasResolvesBeforeOwnershipAndPairing() = runBlocking {
        seedAccounts()
        db.accountDao().insertAccounts(listOf(
            AccountEntity("bank_hdfc_1111", "HDFC ••1111", "ASSET", ownership = AccountEntity.MINE)
        ))
        repository.mergeAccounts("bank_hdfc_1111", HDFC)
        assertEquals(null, db.accountDao().getAccount("bank_hdfc_1111"))
        val pair = matchingPair("alias-pair", "612345678916", hdfcSuffix = "1111")
        import(pair); post(pair)
        assertVerifiedTransfer(refresh(), HDFC, "bank_kotak_5678")
        assertEquals(HDFC, transactions().single().fromAccountId)
        assertEquals(1, transactions().size)
        assertEveryJournalBalanced()
    }

    @Test fun cardBillPaymentStillPairsToOwnedCard() = runBlocking {
        seedAccounts()
        db.accountDao().insertAccounts(listOf(
            AccountEntity("card_hdfc_4321", "HDFC Card ••4321", "LIABILITY", ownership = AccountEntity.CONFIRMED)
        ))
        val bankDebit = observation(
            "card-bill-bank", "VM-HDFCBK",
            "Rs 15,000.00 debited from HDFC Bank A/c XX1234 on 16-12-25 towards HDFC Bank Credit Card ending 4321. Ref 612345678917",
            BASE_TIME
        )
        val cardCredit = observation(
            "card-bill-card", "VM-HDFCBK",
            "Payment of Rs 15,000.00 has been received on your HDFC Bank Credit Card ending 4321. Thank you.",
            BASE_TIME + 2 * 60_000
        )
        import(listOf(bankDebit, cardCredit)); post(listOf(bankDebit, cardCredit))
        val events = refresh()
        val txs = transactions()
        assertEquals(1, txs.size)
        assertEquals("TRANSFER", txs.single().type)
        assertEquals(HDFC, txs.single().fromAccountId)
        assertEquals("card_hdfc_4321", txs.single().toAccountId)
        assertEquals(1, events.size)
        assertEquals(EventKind.CARD_BILL_PAYMENT, events.single().kind)
        assertEquals(2, db.realityDao().allEvidence().size)
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount("card_hdfc_4321")?.ownership)
        assertEveryJournalBalanced()
    }

    @Test fun ownerNameTransferStillUsesOwnedSourceAndWaitingAccount() = runBlocking {
        seedAccounts()
        val previous = FinVaultRepository.ownerName()
        try {
            repository.setOwnerName("Regression Test Owner")
            val item = observation(
                "owner-name", "VM-HDFCBK",
                "Sent Rs.10,000.00 From HDFC Bank A/C *1234 To REGRESSION TEST OWNER On 16/12/25 Ref 612345678918",
                BASE_TIME
            )
            import(listOf(item)); post(listOf(item))
            val events = refresh()
            val tx = transactions().single()
            assertEquals("TRANSFER", tx.type)
            assertEquals(HDFC, tx.fromAccountId)
            assertEquals(FinVaultRepository.OTHER_OWN, tx.toAccountId)
            assertEquals(EventKind.SELF_TRANSFER, events.single().kind)
            assertEquals(1, db.realityDao().allEvidence().size)
            assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount(HDFC)?.ownership)
            assertEveryJournalBalanced()
        } finally {
            repository.setOwnerName(previous)
        }
    }

    @Test fun st005_sameAmountDifferentReferencesRemainSeparateMovements() = runBlocking {
        seedAccounts()
        val a = debit("st005-a", "612345678903", "ALPHA STORES")
        val b = debit("st005-b", "612345678904", "BETA SERVICES", receivedAt = BASE_TIME + 2 * 60_000)
        import(listOf(a, b))
        post(listOf(a, b))
        val events = refresh()

        assertEquals(2, events.size)
        assertTrue(events.all { it.kind == EventKind.EXPENSE })
        assertEquals(2, transactions().size)
        assertEquals(2, transactions().count { it.type == "EXPENSE" })
        assertTrue(transactions().all { it.fromAccountId == HDFC && it.toAccountId == null })
        assertEquals(setOf(a.id, b.id), db.realityDao().allEvidence().map { it.observationId }.toSet())
        assertEquals(-2_000_000L, db.accountDao().getBalance(HDFC))
        assertEquals(2_000_000L, transactions().sumOf { it.amountMinor })
        assertEquals(0L, transactions().filter { it.type == "INCOME" }.sumOf { it.amountMinor })
        assertTrue(events.all { it.trust == Trust.PROBABLE && it.confidence == 75 })
        assertEveryJournalBalanced()
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount(HDFC)?.ownership)
    }

    @Test fun st006_sameLastFourAtDifferentBanksRetainsConcreteAccounts() = runBlocking {
        seedAccounts(hdfcSuffix = "1234", kotakSuffix = "1234")
        val pair = matchingPair("st006", "612345678905", hdfcSuffix = "1234", kotakSuffix = "1234")
        import(pair)
        post(pair)
        val events = refresh()

        assertEquals(1, events.size)
        assertEquals(EventKind.SELF_TRANSFER, events.single().kind)
        assertEquals(Trust.VERIFIED, events.single().trust)
        assertEquals("bank_hdfc_1234", events.single().fromAccountId)
        assertEquals("bank_kotak_1234", events.single().toAccountId)
        val tx = transactions().single()
        assertEquals("bank_hdfc_1234", tx.fromAccountId)
        assertEquals("bank_kotak_1234", tx.toAccountId)
        assertEvidence(setOf("st006-debit", "st006-credit"))
        assertEquals(-1_000_000L, db.accountDao().getBalance("bank_hdfc_1234"))
        assertEquals(1_000_000L, db.accountDao().getBalance("bank_kotak_1234"))
        assertEveryJournalBalanced()
    }

    @Test fun st007_smsAndGmailCopiesKeepEvidenceWithoutDuplicateLedgerPosting() = runBlocking {
        seedAccounts()
        val sms = debit("st007-sms", "612345678906", "ALPHA STORES")
        val email = observation("st007-email", "EMAIL:alerts.hdfcbank.com", sms.body, BASE_TIME + 30 * 60_000)
        import(listOf(sms, email))
        assertTrue(repository.autoPostSms(sms))
        assertTrue(repository.autoPostSms(email))
        val events = refresh()

        assertEquals(1, events.size)
        assertEquals(EventKind.EXPENSE, events.single().kind)
        assertEquals(1, transactions().size)
        assertEquals(setOf("st007-sms", "st007-email"), db.realityDao().allEvidence().map { it.observationId }.toSet())
        assertEquals(setOf("st007-sms", "st007-email"), db.realityDao().ledgerLinks().map { it.observationId }.toSet())
        assertEquals(1_000_000L, transactions().single().amountMinor)
        assertEquals(-1_000_000L, db.accountDao().getBalance(HDFC))
        assertEquals(0L, transactions().filter { it.type == "INCOME" }.sumOf { it.amountMinor })
        assertEquals(1_000_000L, transactions().filter { it.type == "EXPENSE" }.sumOf { it.amountMinor })
        assertEveryJournalBalanced()
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount(HDFC)?.ownership)
    }

    @Test fun st008_missingCounterpartRemainsUnverifiedDebitWithEvidence() = runBlocking {
        seedAccounts()
        val debit = debit("st008-debit", "612345678907", "ALPHA STORES")
        import(listOf(debit))
        post(listOf(debit))
        val events = refresh()

        assertEquals(1, events.size)
        assertEquals(EventKind.EXPENSE, events.single().kind)
        assertTrue(events.single().trust != Trust.VERIFIED)
        assertEquals(1, transactions().size)
        assertEquals("EXPENSE", transactions().single().type)
        assertEquals(HDFC, transactions().single().fromAccountId)
        assertEquals(null, transactions().single().toAccountId)
        assertEvidence(setOf(debit.id))
        assertEquals(-1_000_000L, db.accountDao().getBalance(HDFC))
        assertEquals(75, events.single().confidence)
        assertEquals(1_000_000L, transactions().filter { it.type == "EXPENSE" }.sumOf { it.amountMinor })
        assertEquals("AUTO_POSTED", db.smsObservationDao().getById(debit.id)?.status)
        assertEveryJournalBalanced()
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount(HDFC)?.ownership)
    }

    @Test fun conflictingReferencesDoNotPairOppositeSides() = runBlocking {
        seedAccounts()
        val d = debit("conflict-debit", "612345678908", "ALPHA STORES")
        val c = credit("conflict-credit", "612345678909")
        import(listOf(d, c)); post(listOf(d, c))
        val events = refresh()
        assertEquals(2, events.size)
        assertFalse(events.any { it.kind == EventKind.SELF_TRANSFER && it.trust == Trust.VERIFIED })
        assertEquals(2, transactions().size)
        assertEquals(setOf("EXPENSE", "INCOME"), transactions().map { it.type }.toSet())
        assertEvidence(setOf(d.id, c.id))
        assertEveryJournalBalanced()
    }

    @Test fun mismatchingAmountsDoNotPairEvenWithSameReference() = runBlocking {
        seedAccounts()
        val d = debit("amount-debit", "612345678910", "ALPHA STORES")
        val c = credit("amount-credit", "612345678910", amount = "9,999.00")
        import(listOf(d, c)); post(listOf(d, c))
        val events = refresh()
        assertEquals(2, events.size)
        assertFalse(events.any { it.kind == EventKind.SELF_TRANSFER && it.trust == Trust.VERIFIED })
        assertEquals(2, transactions().size)
        assertEvidence(setOf(d.id, c.id))
        assertEveryJournalBalanced()
    }

    @Test fun delayedMatchingCounterpartArrivingWithinThreeDaysPairs() = runBlocking {
        seedAccounts()
        val d = debit("delayed-debit", "612345678911", "ALPHA STORES")
        val c = credit("delayed-credit", "612345678911", receivedAt = BASE_TIME + 2 * DAY)
        import(listOf(d, c))
        assertTrue(repository.autoPostSms(d))
        assertTrue(repository.autoPostSms(c))
        val events = refresh()
        assertEquals(1, events.size)
        assertEquals(EventKind.SELF_TRANSFER, events.single().kind)
        assertEquals(Trust.VERIFIED, events.single().trust)
        assertEquals(1, transactions().size)
        assertEvidence(setOf(d.id, c.id))
        assertEveryJournalBalanced()
    }

    @Test fun weakGpayAlertWithSameReferenceMergesIntoRecordedBankPayment() = runBlocking {
        seedAccounts()
        val bank = debit("weak-bank", "612345678912", "ALPHA STORES")
        val app = observation("weak-gpay", "GPAY", bank.body, BASE_TIME + 60 * 60_000).copy(confidence = 45)
        import(listOf(bank, app))
        assertTrue(repository.autoPostSms(bank))
        assertTrue(repository.autoPostSms(app, includeWeak = true))
        val events = refresh()
        assertEquals(1, events.size)
        assertEquals(1, transactions().size)
        assertEquals(setOf("weak-bank", "weak-gpay"), db.realityDao().allEvidence().map { it.observationId }.toSet())
        assertEveryJournalBalanced()
    }

    private suspend fun assertHdfcKotakTransfer(debitFirst: Boolean) {
        val hdfc = "bank_hdfc_1234"
        val kotak = "bank_kotak_5678"
        db.accountDao().insertAccounts(listOf(
            AccountEntity(hdfc, "HDFC ••1234", "ASSET", ownership = AccountEntity.CONFIRMED),
            AccountEntity(kotak, "Kotak ••5678", "ASSET", ownership = AccountEntity.CONFIRMED),
            *listOf(
                "expense_general", "expense_food", "expense_housing", "expense_transport", "expense_shopping",
                "expense_bills", "expense_health", "expense_entertainment"
            ).map { AccountEntity(it, it, "EXPENSE", isSystem = true) }.toTypedArray(),
            *listOf("income_salary", "income_other").map { AccountEntity(it, it, "INCOME", isSystem = true) }.toTypedArray()
        ))
        val time = 1_765_000_000_000L
        val ref = "UTR 612345678901"
        val debitBody = "INR 10,000.00 debited from HDFC Bank A/c XX1234 on 16-12-25 by UPI to ALPHA STORES. $ref"
        val creditBody = "INR 10,000.00 credited to Kotak Mahindra Bank A/c XX5678 on 16-12-25 by NEFT from BETA SERVICES. $ref"
        val debit = observation("hdfc-debit", "VM-HDFCBK", debitBody, time)
        val credit = observation("kotak-credit", "VM-KOTAKB", creditBody, time)
        assertTrue("debit parser fixture", debit.confidence >= 70)
        assertTrue("credit parser fixture", credit.confidence >= 70)
        assertNotNull("debit mapping", SmsTransactionMapper.posting(debit, debit.body))
        assertNotNull("credit mapping", SmsTransactionMapper.posting(credit, credit.body))
        assertNotNull("HDFC sender", SmsTransactionMapper.knownBank(debit.sender))
        assertNotNull("Kotak sender", SmsTransactionMapper.knownBank(credit.sender))
        db.smsObservationDao().insertAll(listOf(debit, credit))

        val order = if (debitFirst) listOf(debit, credit) else listOf(credit, debit)
        order.forEach { item -> assertTrue("auto-post ${item.id}", repository.autoPostSms(item)) }

        val reality = RealityRepository(db)
        val report = reality.refresh()
        assertNotNull(report)
        val events = db.realityDao().allEvents()
        val transactions = db.realityDao().ledgerTransactions()
        val evidence = db.realityDao().allEvidence()

        assertEquals("one event for the paired movements", 1, events.size)
        assertEquals(EventKind.SELF_TRANSFER, events.single().kind)
        assertEquals(Trust.VERIFIED, events.single().trust)
        assertEquals(95, events.single().confidence)
        assertEquals(hdfc, events.single().fromAccountId)
        assertEquals(kotak, events.single().toAccountId)
        assertEquals(10_000_00L, events.single().amountMinor)

        assertEquals("ledger keeps each account-side movement once", 1, transactions.size)
        val transaction = transactions.single()
        assertEquals("TRANSFER", transaction.type)
        assertEquals(hdfc, transaction.fromAccountId)
        assertEquals(kotak, transaction.toAccountId)
        assertEquals(10_000_00L, transaction.amountMinor)
        assertEquals(0, transactions.count { it.type == "INCOME" || it.type == "EXPENSE" })
        assertEquals(setOf("hdfc-debit", "kotak-credit"), evidence.map { it.observationId }.toSet())
        assertEquals(setOf("hdfc-debit", "kotak-credit"), db.realityDao().ledgerLinks().map { it.observationId }.toSet())

        assertEquals(-10_000_00L, db.accountDao().getBalance(hdfc))
        assertEquals(10_000_00L, db.accountDao().getBalance(kotak))
        assertEquals(0L, db.accountDao().getBalance(hdfc) + db.accountDao().getBalance(kotak))

        val entryIds = db.useWriterConnection { connection ->
            connection.usePrepared("SELECT id FROM journal_entries WHERE transactionId = ?") { statement ->
                statement.bindText(1, transaction.id)
                buildList { while (statement.step()) add(statement.getText(0)) }
            }
        }
        assertEquals(1, entryIds.size)
        assertTrue(db.ledgerDao().isEntryBalanced(entryIds.single()))
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount(hdfc)?.ownership)
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount(kotak)?.ownership)
    }

    private fun seedAccounts(
        kotakOwnership: String = AccountEntity.CONFIRMED,
        hdfcSuffix: String = "1234",
        kotakSuffix: String = "5678"
    ) {
        val hdfc = "bank_hdfc_$hdfcSuffix"
        val kotak = "bank_kotak_$kotakSuffix"
        runBlocking {
            db.accountDao().insertAccounts(listOf(
                AccountEntity(hdfc, "HDFC ••$hdfcSuffix", "ASSET", ownership = AccountEntity.CONFIRMED),
                AccountEntity(kotak, "Kotak ••$kotakSuffix", "ASSET", ownership = kotakOwnership),
                AccountEntity(FinVaultRepository.BANK, "Bank", "ASSET", isSystem = true),
                AccountEntity(FinVaultRepository.CREDIT_CARD, "Card", "LIABILITY", isSystem = true),
                AccountEntity(FinVaultRepository.CASH, "Cash", "ASSET", isSystem = true),
                AccountEntity(FinVaultRepository.OTHER_OWN, "Other own accounts", "ASSET", isSystem = true),
                *listOf(
                    "expense_general", "expense_food", "expense_housing", "expense_transport", "expense_shopping",
                    "expense_bills", "expense_health", "expense_entertainment"
                ).map { AccountEntity(it, it, "EXPENSE", isSystem = true) }.toTypedArray(),
                *listOf("income_salary", "income_other").map { AccountEntity(it, it, "INCOME", isSystem = true) }.toTypedArray()
            ))
        }
    }

    private suspend fun assertUnownedPairStaysSeparate(ownership: String, creditFirst: Boolean, prefix: String) {
        seedAccounts(kotakOwnership = ownership)
        val pair = matchingPair(prefix, "612345679001")
        import(pair)
        post(if (creditFirst) pair.reversed() else pair)
        val events = refresh()

        assertEquals(2, events.size)
        assertEquals(1, events.count { it.kind == EventKind.EXPENSE })
        assertEquals(1, events.count { it.kind.startsWith("INCOME") })
        assertTrue(events.all { it.trust == Trust.PROBABLE && it.confidence == 75 })
        assertEquals(2, transactions().size)
        assertEquals(setOf("EXPENSE", "INCOME"), transactions().map { it.type }.toSet())
        assertTrue(transactions().any { it.type == "EXPENSE" && it.fromAccountId == HDFC && it.toAccountId == null })
        assertTrue(transactions().any { it.type == "INCOME" && it.fromAccountId == null && it.toAccountId == "bank_kotak_5678" })
        assertEquals(1_000_000L, transactions().filter { it.type == "EXPENSE" }.sumOf { it.amountMinor })
        assertEquals(1_000_000L, transactions().filter { it.type == "INCOME" }.sumOf { it.amountMinor })
        assertNoVerifiedSelfTransfer()
        assertEquals(AccountEntity.CONFIRMED, db.accountDao().getAccount(HDFC)?.ownership)
        assertEquals(ownership, db.accountDao().getAccount("bank_kotak_5678")?.ownership)
        assertFalse(requireNotNull(db.accountDao().getAccount("bank_kotak_5678")).isOwned)
        assertEvidence(pair.map { it.id }.toSet())
        assertEquals(-1_000_000L, db.accountDao().getBalance(HDFC))
        assertEquals(1_000_000L, db.accountDao().getBalance("bank_kotak_5678"))
        val visible = com.finvault.app.ui.visibleMoneyAccounts(db.accountDao().observeAccountBalances().first())
            .map { it.accountId }.toSet()
        assertTrue(HDFC in visible)
        assertFalse("non-owned destination must be excluded from personal accounts/net worth", "bank_kotak_5678" in visible)
        assertEveryJournalBalanced()
    }

    private fun assertVerifiedTransfer(events: List<com.finvault.app.data.local.FinancialEventEntity>, from: String, to: String) {
        assertEquals(1, events.size)
        assertEquals(EventKind.SELF_TRANSFER, events.single().kind)
        assertEquals(Trust.VERIFIED, events.single().trust)
        assertEquals(95, events.single().confidence)
        assertEquals(from, events.single().fromAccountId)
        assertEquals(to, events.single().toAccountId)
    }

    private fun matchingPair(prefix: String, reference: String, hdfcSuffix: String = "1234", kotakSuffix: String = "5678") = listOf(
        debit("$prefix-debit", reference, "ALPHA STORES", accountSuffix = hdfcSuffix),
        credit("$prefix-credit", reference, accountSuffix = kotakSuffix)
    )

    private fun debit(
        id: String, reference: String, narration: String,
        receivedAt: Long = BASE_TIME, accountSuffix: String = "1234"
    ) = observation(
        id, "VM-HDFCBK",
        "INR 10,000.00 debited from HDFC Bank A/c XX$accountSuffix on 16-12-25 by UPI to $narration. UTR $reference",
        receivedAt
    )

    private fun credit(
        id: String, reference: String, amount: String = "10,000.00",
        receivedAt: Long = BASE_TIME, accountSuffix: String = "5678"
    ) = observation(
        id, "VM-KOTAKB",
        "INR $amount credited to Kotak Mahindra Bank A/c XX$accountSuffix on 16-12-25 by NEFT from BETA SERVICES. UTR $reference",
        receivedAt
    )

    private suspend fun import(items: List<SmsObservationEntity>) { db.smsObservationDao().insertAll(items) }
    private suspend fun post(items: List<SmsObservationEntity>) { items.forEach { assertTrue("auto-post ${it.id}", repository.autoPostSms(it)) } }
    private suspend fun refresh() = requireNotNull(RealityRepository(db).refresh()).let { db.realityDao().allEvents() }
    private suspend fun transactions() = db.realityDao().ledgerTransactions()

    private suspend fun assertNoVerifiedSelfTransfer() {
        val events = db.realityDao().allEvents()
        assertFalse(events.any { it.kind == EventKind.SELF_TRANSFER && it.trust == Trust.VERIFIED })
    }

    private suspend fun assertEvidence(expected: Set<String>) {
        assertEquals(expected, db.realityDao().allEvidence().map { it.observationId }.toSet())
        assertEquals(expected, db.realityDao().ledgerLinks().map { it.observationId }.toSet())
    }

    private suspend fun assertEveryJournalBalanced() {
        val ids = db.useWriterConnection { connection ->
            connection.usePrepared("SELECT id FROM journal_entries") { statement ->
                buildList { while (statement.step()) add(statement.getText(0)) }
            }
        }
        ids.forEach { assertTrue("journal entry $it", db.ledgerDao().isEntryBalanced(it)) }
    }

    private fun observation(id: String, sender: String, body: String, receivedAt: Long): SmsObservationEntity {
        val parsed = requireNotNull(SmsParser.parse(body)) { "Parser rejected fixture: $body" }
        return SmsObservationEntity(
            id = id, sender = sender, body = body, receivedAt = receivedAt,
            suggestedAmountMinor = parsed.amountMinor, suggestedType = parsed.suggestedType,
            suggestedTitle = parsed.title, confidence = parsed.confidence,
            reviewNote = "", manualOnly = parsed.manualOnly
        )
    }

    private companion object {
        const val HDFC = "bank_hdfc_1234"
        const val BASE_TIME = 1_765_000_000_000L
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
