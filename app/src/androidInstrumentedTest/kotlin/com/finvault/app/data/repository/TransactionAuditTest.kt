package com.finvault.app.data.repository

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.room.Room
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.finvault.app.data.local.AccountEntity
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.email.GmailSync
import com.finvault.app.platform.AndroidPlatform
import com.finvault.app.platform.Platform
import com.finvault.app.sms.SmsIngestion
import com.finvault.app.sms.SmsParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLStreamHandler
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/** Run in a dedicated instrumentation process. Only Gmail HTTPS responses are fixtures. */
private object GmailResponses {
    private val messages = mutableMapOf<String, ByteArray>()
    var downloads = 0

    init {
        URL.setURLStreamHandlerFactory { protocol ->
            if (protocol != "https") null else object : URLStreamHandler() {
                override fun openConnection(url: URL): HttpURLConnection {
                    require(url.host == "gmail.googleapis.com")
                    val bytes = messages.getValue(url.path.substringAfterLast('/'))
                    downloads++
                    return object : HttpURLConnection(url) {
                        override fun connect() = Unit
                        override fun disconnect() = Unit
                        override fun usingProxy() = false
                        override fun getResponseCode() = HTTP_OK
                        override fun getInputStream() = bytes.inputStream()
                    }
                }
            }
        }
    }

    fun put(id: String, domain: String, body: String, time: Long) {
        val data = Base64.encodeToString(body.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP)
        val headers = JSONArray()
            .put(JSONObject().put("name", "From").put("value", "Alerts <notify@$domain>"))
            .put(JSONObject().put("name", "Subject").put("value", "Account alert"))
        val payload = JSONObject().put("headers", headers).put("mimeType", "text/plain")
            .put("body", JSONObject().put("data", data))
        messages[id] = JSONObject().put("id", id).put("internalDate", time.toString())
            .put("payload", payload).toString().toByteArray()
    }
}

@RunWith(AndroidJUnit4::class)
class TransactionAuditTest {
    @get:Rule val name = TestName()
    private lateinit var db: FinVaultDatabase
    private lateinit var repo: FinVaultRepository
    private val trace = mutableListOf<String>()
    private val errors = mutableListOf<String>()
    private val month = LocalDate.of(2025, 12, 1)
    private fun millis(date: LocalDate) = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val time = millis(month.plusDays(10)) + 9 * HOUR

    @Before fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AndroidPlatform.context = context
        db = Room.inMemoryDatabaseBuilder(context, FinVaultDatabase::class.java)
            .setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        repo = FinVaultRepository(db)
        repo.seedDefaults()
        db.accountDao().insertAccounts(listOf(
            AccountEntity(BANK, "HDFC 1234", "ASSET", ownership = AccountEntity.CONFIRMED),
            AccountEntity(OTHER, "Kotak 5678", "ASSET", ownership = AccountEntity.CONFIRMED),
            AccountEntity(CARD, "HDFC card 9012", "LIABILITY", ownership = AccountEntity.CONFIRMED)
        ))
        Unit
    }

    @After fun close() = db.close()

    private suspend fun ids(table: String, column: String = "id") = db.useWriterConnection { connection ->
        connection.usePrepared("SELECT $column FROM $table ORDER BY rowid") { cursor ->
            buildList { while (cursor.step()) add(cursor.getText(0)) }
        }
    }

    private suspend fun observations() = ids("sms_observations").map { requireNotNull(db.smsObservationDao().getById(it)) }
    private suspend fun transactions() = ids("financial_transactions").map { requireNotNull(db.transactionDao().getTransaction(it)) }
    private suspend fun dashboard() = db.monthlyOverviewDao().observeMonthlySummary(
        millis(month), millis(month.plusMonths(1)), FinVaultRepository.INVESTMENTS
    ).first()

    private suspend fun snapshot(stage: String) {
        val alerts = observations().map {
            val parsed = SmsParser.parse(Platform.hooks.decryptSms(it.body))
            "${it.sender}:${it.suggestedType}/${parsed?.referenceId}/${it.status}"
        }
        val payments = transactions().map { "${it.type}/${it.amountMinor}/${it.fromAccountId}->${it.toAccountId}" }
        trace += "$stage $alerts tx=$payments journals=${ids("journal_entries").size} spend=${dashboard().expenseMinor}"
    }

    // The live receiver's public stages, injecting this test's Room instance instead of the app singleton.
    private suspend fun sms(body: String = DEBIT, at: Long = time, sender: String = "VM-HDFCBK-S") {
        val item = SmsIngestion.buildObservation(sender, body, at)
        repo.captureStatement(sender, body, at, isTransaction = item != null)
        if (item != null && SmsIngestion.insertIfNew(db, item, body)) {
            snapshot("SMS saved")
            repo.autoPostSms(item)
        }
        snapshot(if (item == null) "SMS rejected" else "SMS processed")
    }

    // Enter immediately after OAuth and the Gmail message-ID list. Exercise the private production
    // process method, including MIME decoding, cleaning, parsing, encryption and insertion.
    private suspend fun process(id: String): Pair<Int, Int> = suspendCoroutineUninterceptedOrReturn { done ->
        val method = GmailSync::class.java.declaredMethods.single { it.name == "process" }
        method.isAccessible = true
        method.invoke(GmailSync, "fixture", listOf(id), db, done)
    }

    private suspend fun email(body: String = MAIL, at: Long = time + MINUTE, domain: String = "hdfcbank.com", id: String = "m1") {
        GmailResponses.put(id, domain, body, at)
        val before = GmailResponses.downloads
        val (detected, stored) = process(id)
        trace += "Gmail fetch=${GmailResponses.downloads - before} parsed=$detected inserted=$stored"
        snapshot("Gmail saved")
        if (stored > 0) {
            repo.autoPostPendingSms()
            snapshot("Gmail posted")
        }
    }

    private fun expect(label: String, wanted: Any?, actual: Any?) {
        if (wanted != actual) errors += "$label expected=$wanted actual=$actual"
    }

    private suspend fun verify(
        count: Int = 1, types: List<String> = listOf("EXPENSE"), spend: Long = PRICE,
        bank: Long = -PRICE, other: Long = 0, card: Long = 0, cash: Long = 0, income: Long = 0,
        strongSender: String? = null, groups: List<Int> = List(types.size) { 1 }
    ) {
        val items = observations()
        val tx = transactions()
        val links = items.associate { item ->
            item.id to (item.linkedTransactionId ?: db.transactionDao().getTransactionIdForSms(item.id))
        }
        expect("observations", count, items.size)
        expect("transaction types", types.sorted(), tx.map { it.type }.sorted())
        expect("linked transactions", tx.map { it.id }.toSet(), links.values.toSet())
        expect("evidence counts", groups.sorted(), links.values.groupingBy { it }.eachCount().values.sorted())
        if (groups == listOf(2, 2)) {
            val refs = items.groupBy { links[it.id] }.values.map { evidence ->
                evidence.map { SmsParser.parse(Platform.hooks.decryptSms(it.body))?.referenceId }.distinct()
            }
            expect("one reference per payment", setOf(listOf(REF), listOf(SECOND)), refs.toSet())
        }
        val journals = ids("journal_entries")
        expect("one journal per payment", tx.map { it.id }.sorted(), ids("journal_entries", "transactionId").sorted())
        expect("journals", types.size, journals.size)
        expect("lines", types.size * 2, ids("journal_lines").size)
        journals.forEach { expect("balanced", true, db.ledgerDao().isEntryBalanced(it)) }
        val balances = mapOf(BANK to bank, OTHER to other, CARD to card, FinVaultRepository.CASH to cash)
        expect("unallocated bank balance", 0L, db.accountDao().getBalance(FinVaultRepository.BANK))
        val actual = balances.keys.associateWith { db.accountDao().getBalance(it) }
        expect("balances", balances, actual)
        expect("monthly spend", spend, dashboard().expenseMinor)
        expect("monthly income", income, dashboard().incomeMinor)
        if (strongSender != null) {
            val source = items.singleOrNull { it.id == tx.singleOrNull()?.sourceObservationId }
            expect("bank source", strongSender, source?.sender)
        }
        if (types.contains("REFUND")) expect("same category", 1, tx.map { it.categoryAccountId }.distinct().size)
        trace += "balances=$actual income=${dashboard().incomeMinor}"
        Log.i("RoomAudit", "${name.methodName} ${trace.joinToString(" ; ")} errors=$errors")
        if (errors.isNotEmpty()) throw AssertionError(errors.joinToString(" ; "))
    }

    private suspend fun onePayment(strong: String? = null) = verify(count = 2, groups = listOf(2), strongSender = strong)
    private suspend fun noPayment() = verify(0, emptyList(), 0, 0)
    private suspend fun twoPayments() = verify(2, listOf("EXPENSE", "EXPENSE"), 2 * PRICE, -2 * PRICE)

    @Test fun a01UpiMerchant() = runBlocking {
        sms()
        verify()
    }

    @Test fun a02DebitCard() = runBlocking {
        sms("Rs.499 spent on HDFC Bank Debit Card XX1234 at ZOMATO. Ref $REF")
        verify()
    }

    @Test fun a03CreditCard() = runBlocking {
        sms("Rs.499 spent on HDFC Bank Credit Card XX9012 at ZOMATO. Ref $REF")
        verify(bank = 0, card = PRICE)
    }

    @Test fun a04Atm() = runBlocking {
        sms("Rs.499 withdrawn at ATM from A/c XX1234. Ref $REF")
        verify(types = listOf("TRANSFER"), spend = 0, cash = PRICE)
    }

    @Test fun a05Refund() = runBlocking {
        sms()
        sms("Refund of Rs 499 from ZOMATO credited to your A/c XX1234. UPI Ref $REF", time + HOUR)
        verify(2, listOf("EXPENSE", "REFUND"), 0, 0)
    }

    @Test fun a06Reversal() = runBlocking {
        sms()
        sms("Your UPI txn of Rs 499 from A/c XX1234 failed. Amount has been reversed to your account. UPI Ref $REF", time + HOUR)
        verify(2, listOf("EXPENSE", "REFUND"), 0, 0)
    }

    @Test fun a07Failed() = runBlocking {
        sms("Your UPI transaction of Rs 499 from A/c XX1234 failed. UPI Ref $REF")
        noPayment()
    }

    @Test fun a08Pending() = runBlocking {
        sms("Your UPI transaction of Rs 499 from A/c XX1234 is pending. UPI Ref $REF")
        noPayment()
    }

    @Test fun a09OwnTransfer() = runBlocking {
        sms("Rs 499 debited from your A/c XX1234 via IMPS Ref $REF")
        sms("Rs 499 credited to your A/c XX5678 via IMPS Ref $REF", time + MINUTE, "VM-KOTAKB-S")
        verify(2, listOf("TRANSFER"), 0, -PRICE, PRICE, groups = listOf(2))
    }

    @Test fun a10UpiDr() = runBlocking {
        sms("HDFC A/c XX1234 INR 499.00 UPI/DR/$REF/ZOMATO")
        verify()
    }

    @Test fun b01SmsFirst() = runBlocking {
        sms()
        email()
        onePayment()
    }

    @Test fun b02EmailFirst() = runBlocking {
        email(at = time)
        sms(at = time + MINUTE)
        onePayment()
    }

    @Test fun b03EmailReplay() = runBlocking {
        sms()
        email()
        email()
        onePayment()
    }

    @Test fun b04SmsReplay() = runBlocking {
        sms()
        email()
        sms()
        onePayment()
    }

    @Test fun b05DifferentReferences() = runBlocking {
        sms()
        email(MAIL.replace(REF, SECOND))
        twoPayments()
    }

    @Test fun b06DifferentAccounts() = runBlocking {
        sms()
        email(MAIL.replace("XX1234", "XX5678"), domain = "kotak.com")
        verify(2, listOf("EXPENSE", "EXPENSE"), 2 * PRICE, -PRICE, -PRICE)
    }

    @Test fun b07DifferentAmounts() = runBlocking {
        sms()
        email(MAIL.replace("499.00", "500.00"))
        verify(2, listOf("EXPENSE", "EXPENSE"), 99900, -99900)
    }

    @Test fun b08ConflictingDirection() = runBlocking {
        sms()
        email("INR 499 credited to your account XX1234 via UPI. RRN: $REF")
        verify(2, listOf("EXPENSE", "INCOME"), PRICE, 0, income = PRICE)
    }

    @Test fun b09MissingMerchant() = runBlocking {
        sms()
        email("INR 499 debited from your A/c XX1234. RRN: $REF", time + 5 * HOUR)
        onePayment("VM-HDFCBK-S")
    }

    @Test fun b10RepeatedAmountSameDay() = runBlocking {
        sms()
        sms(DEBIT.replace(REF, SECOND), time + MINUTE)
        email(MAIL.replace(REF, SECOND), time + 2 * MINUTE, id = "m2")
        email(at = time + 3 * MINUTE)
        verify(4, listOf("EXPENSE", "EXPENSE"), 2 * PRICE, -2 * PRICE, groups = listOf(2, 2))
    }

    @Test fun b11SeparateReferenceRow() = runBlocking {
        sms()
        email("INR 499 debited from your account XX1234\nMerchant: Zomato\nMode: UPI\nReference number:\n$REF", time + 5 * HOUR)
        onePayment()
    }

    @Test fun b12WeakDifferentReference() = runBlocking {
        sms()
        email(MAIL.replace(REF, SECOND), time + 30 * MINUTE, domain = "payment.example")
        twoPayments()
    }

    @Test fun b13BankThenWeak() = runBlocking {
        sms()
        email("INR 499 paid via UPI. RRN: $REF", domain = "payment.example")
        onePayment("VM-HDFCBK-S")
    }

    @Test fun b14WeakThenBank() = runBlocking {
        email("INR 499 paid via UPI. RRN: $REF", time, "payment.example")
        sms(at = time + MINUTE)
        onePayment("VM-HDFCBK-S")
    }

    @Test fun b15SameTenDigitSuffix() = runBlocking {
        sms()
        sms(DEBIT.replace(REF, "992112345678"), time + MINUTE)
        twoPayments()
    }

    @Test fun b16SameReferenceDelayed() = runBlocking {
        sms()
        email(at = time + 5 * HOUR)
        onePayment()
    }

    @Test fun b17SharedReferenceAfterFourDays() = runBlocking {
        sms()
        email(at = time + 96 * HOUR)
        onePayment()
    }

    @Test fun b18IdenticalTextAcrossChannels() = runBlocking {
        sms("Account alert. $MAIL")
        email()
        onePayment()
    }

    @Test fun b19UpiTransactionIdLabel() = runBlocking {
        sms()
        email(MAIL.replace("RRN:", "UPI Transaction ID:"), time + 5 * HOUR)
        onePayment()
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val BANK = "bank_hdfc_1234"
        const val OTHER = "bank_kotak_5678"
        const val CARD = "card_hdfc_9012"
        const val PRICE = 49_900L
        const val REF = "432112345678"
        const val SECOND = "765432109876"
        const val DEBIT = "Sent Rs.499.00 From HDFC Bank A/C *1234 To zomato@hdfcbank On 11/12/25 Ref $REF"
        const val MAIL = "INR 499.00 debited from your account XX1234 towards ZOMATO via UPI. RRN: $REF"
    }
}
