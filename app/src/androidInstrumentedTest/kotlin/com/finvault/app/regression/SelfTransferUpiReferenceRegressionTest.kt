package com.finvault.app.regression

import android.content.Context
import androidx.room.Room
import androidx.room.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.platform.AndroidPlatform
import com.finvault.app.platform.Platform
import com.finvault.app.platform.PlatformHooks
import com.finvault.app.sms.SmsBodyCrypto
import com.finvault.app.sms.SmsIngestion
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneOffset
import java.time.LocalDateTime

/**
 * Regression: an Axis debit and an HDFC credit that quote the same UPI reference must become
 * exactly one SELF_TRANSFER (TRANSFER) with both SMS kept as evidence, two ledger lines, and no
 * income / expense. Runs the real ingestion path: buildObservation -> insertIfNew -> autoPostSms.
 */
class SelfTransferUpiReferenceRegressionTest {

    private val axisDebit = "INR 4500.00 debited\nA/c no. XX3911\n02-12-26, 12:15:24\n" +
        "UPI/P2A/618936339977/ASHUTOSH VERMA\nNot you? SMS BLOCKUPI Cust ID to 919951860002\nAxis Bank"
    private val hdfcCredit = "Credit Alert!\nRs.4500.00 credited to HDFC Bank A/c XX2397 on 02-12-26 " +
        "from VPA *52-2@axl (UPI 618936339977)"

    private val debitAt = LocalDateTime.of(2026, 12, 2, 12, 15, 24).toInstant(ZoneOffset.ofHoursMinutes(5, 30)).toEpochMilli()
    private val creditAt = debitAt + 20_000

    private lateinit var db: FinVaultDatabase
    private lateinit var repo: FinVaultRepository

    @Before fun setUp() = runBlocking {
        val context: Context = InstrumentationRegistry.getInstrumentation().context
        AndroidPlatform.context = context
        Platform.hooks = object : PlatformHooks { override fun decryptSms(body: String) = SmsBodyCrypto.decrypt(body) }
        db = Room.inMemoryDatabaseBuilder<FinVaultDatabase>(context).setDriver(BundledSQLiteDriver()).build()
        repo = FinVaultRepository(db)
        repo.seedDefaults()
        repo.setOwnerName("Ashutosh Verma")
    }

    @After fun tearDown() { db.close() }

    private suspend fun receive(sender: String, body: String, at: Long) {
        val observation = SmsIngestion.buildObservation(sender, body, at) ?: error("Not recognised as a transaction SMS")
        if (SmsIngestion.insertIfNew(db, observation, body)) repo.autoPostSms(observation)
    }

    private fun long(sql: String): Long = runBlocking {
        db.useReaderConnection { c -> c.usePrepared(sql) { st -> check(st.step()); st.getLong(0) } }
    }

    private fun text(sql: String): String = runBlocking {
        db.useReaderConnection { c -> c.usePrepared(sql) { st -> check(st.step()); st.getText(0) } }
    }

    private fun dump(): String = runBlocking {
        db.useReaderConnection { c ->
            val out = StringBuilder()
            c.usePrepared("SELECT type, amountMinor, fromAccountId, toAccountId, title, sourceObservationId IS NOT NULL FROM financial_transactions") { st ->
                while (st.step()) out.append("\n  TXN ${st.getText(0)} ${st.getLong(1)} ${st.getText(2)}->${if (st.isNull(3)) "-" else st.getText(3)} '${st.getText(4)}' sms=${st.getLong(5)}")
            }
            c.usePrepared("SELECT sender, status, linkedTransactionId IS NOT NULL FROM sms_observations") { st ->
                while (st.step()) out.append("\n  SMS ${st.getText(0)} ${st.getText(1)} linked=${st.getLong(2)}")
            }
            c.usePrepared("SELECT id, ownership FROM accounts WHERE id LIKE 'bank%' OR id LIKE 'account_other%'") { st ->
                while (st.step()) out.append("\n  ACC ${st.getText(0)} ${st.getText(1)}")
            }
            out.toString()
        }
    }

    private fun assertOneSelfTransfer() {
        assertEquals("Financial Activity Count" + dump(), 1, long("SELECT COUNT(*) FROM financial_transactions"))
        assertEquals("Classification", "TRANSFER", text("SELECT type FROM financial_transactions"))
        assertEquals("Amount", 450_000, long("SELECT amountMinor FROM financial_transactions"))

        val from = text("SELECT a.name FROM financial_transactions t JOIN accounts a ON a.id = t.fromAccountId")
        val to = text("SELECT a.name FROM financial_transactions t JOIN accounts a ON a.id = t.toAccountId")
        assertTrue("Source should be Axis XX3911 but was '$from'", from.contains("Axis", true) && from.contains("3911"))
        assertTrue("Destination should be HDFC XX2397 but was '$to'", to.contains("HDFC", true) && to.contains("2397"))

        assertEquals("Source Events kept", 2, long("SELECT COUNT(*) FROM sms_observations"))
        assertEquals("Source Events linked to the activity", 2, long(
            "SELECT COUNT(*) FROM sms_observations s, financial_transactions t " +
                "WHERE s.status IN ('AUTO_POSTED','POSTED','MERGED') AND (s.id = t.sourceObservationId OR s.linkedTransactionId = t.id)"
        ))

        assertEquals("Income", 0, long("SELECT COUNT(*) FROM financial_transactions WHERE type IN ('INCOME','REFUND')"))
        assertEquals("Expense", 0, long("SELECT COUNT(*) FROM financial_transactions WHERE type = 'EXPENSE'"))
        assertEquals("Duplicate Activities", 0, long(
            "SELECT COUNT(*) FROM (SELECT amountMinor FROM financial_transactions GROUP BY amountMinor, fromAccountId, toAccountId HAVING COUNT(*) > 1)"
        ))
        assertEquals("Ledger Entries", 2, long("SELECT COUNT(*) FROM journal_lines"))
        assertEquals("Journal balanced", 0, long("SELECT COALESCE(SUM(debitMinor) - SUM(creditMinor), 0) FROM journal_lines"))

        assertEquals("Axis balance", -450_000, long(
            "SELECT COALESCE(SUM(debitMinor - creditMinor), 0) FROM journal_lines WHERE accountId = (SELECT fromAccountId FROM financial_transactions)"
        ))
        assertEquals("HDFC balance", 450_000, long(
            "SELECT COALESCE(SUM(debitMinor - creditMinor), 0) FROM journal_lines WHERE accountId = (SELECT toAccountId FROM financial_transactions)"
        ))
        assertEquals("Net worth impact", 0, long(
            "SELECT COALESCE(SUM(l.debitMinor - l.creditMinor), 0) FROM journal_lines l JOIN accounts a ON a.id = l.accountId WHERE a.accountType = 'ASSET'"
        ))
    }

    @Test fun debitThenCredit_becomesOneSelfTransfer() = runBlocking {
        receive("AX-AXISBK", axisDebit, debitAt)
        receive("AD-HDFCBK", hdfcCredit, creditAt)
        assertOneSelfTransfer()
    }

    @Test fun creditThenDebit_becomesOneSelfTransfer() = runBlocking {
        receive("AD-HDFCBK", hdfcCredit, creditAt)
        receive("AX-AXISBK", axisDebit, debitAt)
        assertOneSelfTransfer()
    }

    @Test fun repeatedImports_doNotCreateDuplicates() = runBlocking {
        repeat(3) {
            receive("AX-AXISBK", axisDebit, debitAt)
            receive("AD-HDFCBK", hdfcCredit, creditAt)
        }
        assertOneSelfTransfer()
    }

    /** Reference alone is enough: no owner name known, the two alerts still pair on the exact UPI reference. */
    @Test fun referenceMatchAlone_pairsWithoutOwnerName() = runBlocking {
        repo.setOwnerName("")
        receive("AX-AXISBK", axisDebit, debitAt)
        receive("AD-HDFCBK", hdfcCredit, creditAt)
        assertOneSelfTransfer()
    }

    /** Name alone is enough: debit to the owner's own name is a transfer even before the other bank's alert arrives. */
    @Test fun ownerNameAlone_isTransferNotExpense() = runBlocking {
        receive("AX-AXISBK", axisDebit, debitAt)
        assertEquals("Expense", 0, long("SELECT COUNT(*) FROM financial_transactions WHERE type = 'EXPENSE'"))
        assertEquals("Transfers", 1, long("SELECT COUNT(*) FROM financial_transactions WHERE type = 'TRANSFER'"))
        assertEquals("Waiting for other bank", "account_other_own", text("SELECT toAccountId FROM financial_transactions"))
    }

    /** Neither signal: someone else's name and different references must stay a plain expense and a plain income. */
    @Test fun neitherReferenceNorName_isNotASelfTransfer() = runBlocking {
        val debit = axisDebit.replace("618936339977", "111111111111").replace("ASHUTOSH VERMA", "RAHUL SHARMA")
        val credit = hdfcCredit.replace("618936339977", "222222222222")
        receive("AX-AXISBK", debit, debitAt)
        receive("AD-HDFCBK", credit, creditAt)
        assertEquals("Transfers" + dump(), 0, long("SELECT COUNT(*) FROM financial_transactions WHERE type = 'TRANSFER'"))
        assertEquals("Expense", 1, long("SELECT COUNT(*) FROM financial_transactions WHERE type = 'EXPENSE'"))
        assertEquals("Income", 1, long("SELECT COUNT(*) FROM financial_transactions WHERE type = 'INCOME'"))
    }

    /** Data created by the old code (waiting transfer + separate income) is repaired by the one-time re-post. */
    @Test fun existingSplitPair_isRepairedByRepost() = runBlocking {
        val debit = SmsIngestion.buildObservation("AX-AXISBK", axisDebit, debitAt)!!
        val credit = SmsIngestion.buildObservation("AD-HDFCBK", hdfcCredit, creditAt)!!
        db.smsObservationDao().insert(debit)
        db.smsObservationDao().insert(credit)
        db.accountDao().insertAccounts(listOf(
            com.finvault.app.data.local.AccountEntity("bank_axis_3911", "Axis ••3911", "ASSET", ownership = "POSSIBLE"),
            com.finvault.app.data.local.AccountEntity("bank_hdfc_2397", "HDFC ••2397", "ASSET", ownership = "POSSIBLE")
        ))
        val type = com.finvault.app.domain.ledger.TransactionCommand.Type.entries.associateBy { it.name }
        repo.recordFromSms(com.finvault.app.domain.ledger.TransactionCommand(
            "Self transfer", 450_000, type.getValue("TRANSFER"), "bank_axis_3911", FinVaultRepository.OTHER_OWN, occurredAt = debitAt), debit.id)
        repo.recordFromSms(com.finvault.app.domain.ledger.TransactionCommand(
            "Money received", 450_000, type.getValue("INCOME"), null, "bank_hdfc_2397", FinVaultRepository.OTHER_INCOME, occurredAt = creditAt), credit.id)
        db.smsObservationDao().updateStatus(debit.id, "AUTO_POSTED")
        db.smsObservationDao().updateStatus(credit.id, "AUTO_POSTED")
        assertEquals("legacy state has 2 activities", 2, long("SELECT COUNT(*) FROM financial_transactions"))

        repo.remapAutoPostedSms()

        assertOneSelfTransfer()
    }
}
