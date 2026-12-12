package com.finvault.app.sms

import com.finvault.app.data.repository.FinVaultRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsParserTest {

    private fun parsed(body: String): ParsedSms {
        val result = SmsParser.parse(body)
        assertNotNull("Expected a transaction for: $body", result)
        return result!!
    }

    // ---- Accepted transactions -------------------------------------------------

    @Test
    fun creditCardSpend_usesCardAccountMerchantAndCategory() {
        val sms = parsed(
            "Rs.1,250.00 spent on HDFC Bank Card x1234 at SWIGGY on 2026-11-25:16:05:00. " +
                    "Avl Lmt: Rs 48,750.00. Not you? Call 18002586161"
        )
        assertEquals(125_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals("Swiggy", sms.merchant)
        assertEquals(FinVaultRepository.CREDIT_CARD, sms.suggestedAccountId)
        assertEquals(FinVaultRepository.FOOD_EXPENSE, sms.suggestedCategoryId)
        assertEquals("1234", sms.accountHint)
    }

    @Test
    fun upiDebit_withPayeeCreditedLater_isExpenseFromBank() {
        val sms = parsed(
            "ICICI Bank Acct XX123 debited for Rs 250.00 on 12-Nov-26; UBER INDIA credited. " +
                    "UPI:432112345678. Call 18002662 for dispute."
        )
        assertEquals(25_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals(FinVaultRepository.BANK, sms.suggestedAccountId)
        assertEquals(FinVaultRepository.TRANSPORT_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun sbiUpiDebit_withoutCurrencySymbol_usesContextualAmount() {
        val sms = parsed(
            "Dear UPI user A/C X1234 debited by 250.0 on date 12Nov26 trf to AMAZON PAY Refno 432112345678. " +
                    "If not u? call 1800111109. -SBI"
        )
        assertEquals(25_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals("Amazon Pay", sms.merchant)
        assertEquals(FinVaultRepository.SHOPPING_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun hdfcSentUpi_extractsVpaPayee() {
        val sms = parsed(
            "Sent Rs.499.00 From HDFC Bank A/C *1234 To zomato@hdfcbank On 12/11/26 Ref 432112345678 " +
                    "Not You? Call 18002586161/SMS BLOCK UPI to 7308080808"
        )
        assertEquals(49_900L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals("zomato", sms.merchant)
        assertEquals(FinVaultRepository.FOOD_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun balanceBeforeAmount_isNotUsedAsTransactionAmount() {
        val sms = parsed(
            "Your A/c XX9876 has Avl Bal of INR 10,000.00. INR 750.00 debited on 12-11-26 via UPI Ref 1234567."
        )
        assertEquals(75_000L, sms.amountMinor)
    }

    @Test
    fun incomingUpiCredit_isIncome() {
        val sms = parsed(
            "Rs.2,000.00 credited to your A/c XX1234 on 12-11-26 by A/c linked to VPA john.doe@okaxis (UPI Ref No 432112345678)."
        )
        assertEquals(200_000L, sms.amountMinor)
        assertEquals("INCOME", sms.suggestedType)
        assertEquals(FinVaultRepository.OTHER_INCOME, sms.suggestedCategoryId)
        assertEquals(FinVaultRepository.BANK, sms.suggestedAccountId)
    }

    @Test
    fun salaryCredit_suggestsSalaryCategory() {
        val sms = parsed(
            "INR 85,000.00 credited to A/c no. XX4321 on 01-11-26 by NEFT from ACME CORP - SALARY NOV. Avl Bal INR 92,100.50"
        )
        assertEquals(8_500_000L, sms.amountMinor)
        assertEquals("INCOME", sms.suggestedType)
        assertEquals(FinVaultRepository.SALARY_INCOME, sms.suggestedCategoryId)
        assertEquals("Salary", sms.title)
    }

    @Test
    fun atmWithdrawal_isTransferToCash() {
        val sms = parsed(
            "Rs 5,000.00 withdrawn at ATM from A/c XX1234 on 12-11-26. Avl Bal Rs 20,000.00"
        )
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.BANK, sms.suggestedAccountId)
        assertEquals(FinVaultRepository.CASH, sms.suggestedDestinationId)
    }

    @Test
    fun creditCardBillPayment_isTransferFromBankToCard() {
        val sms = parsed(
            "Payment of Rs 15,000.00 has been received on your HDFC Bank Credit Card ending 1234. Thank you."
        )
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.BANK, sms.suggestedAccountId)
        assertEquals(FinVaultRepository.CREDIT_CARD, sms.suggestedDestinationId)
    }

    @Test
    fun mutualFundSip_isTransferToInvestments() {
        val sms = parsed(
            "Rs.5,000.00 debited from A/c XX1234 towards SIP for Groww mutual fund on 05-11-26. Ref 998877."
        )
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun refund_isPostedAsRefundInItsCategory() {
        val sms = parsed(
            "Refund of Rs 799.00 from AMAZON has been credited to your card XX1234 on 12-11-26."
        )
        assertEquals("REFUND", sms.suggestedType)
        assertFalse(sms.manualOnly)
        assertEquals(FinVaultRepository.CREDIT_CARD, sms.suggestedAccountId)
        assertEquals(FinVaultRepository.SHOPPING_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun failedUpiWithMoneyBack_isRefund() {
        val sms = parsed(
            "Your UPI txn of Rs 450.00 from A/c XX1234 failed. Amount has been reversed to your account. UPI Ref 432112345678"
        )
        assertEquals("REFUND", sms.suggestedType)
        assertEquals("432112345678", sms.referenceId)
    }

    @Test
    fun failedUpiStillPending_isRejected() {
        assertNull(
            SmsParser.parse("Your UPI txn of Rs 450.00 from A/c XX1234 failed. Amount will be reversed within 48 hrs.")
        )
    }

    // ---- Categories --------------------------------------------------------------

    @Test
    fun legalEntityNames_areFood() {
        listOf("BUNDL TECHNOLOGIES", "GROFERS INDIA", "KIRANAKART TECHNOLOGIES", "ZOMATO LTD", "RAMESH GENERAL STORE",
            "SHREE SWEETS", "CHAI POINT", "SAGAR RATNA RESTAURANT").forEach { name ->
            val sms = parsed("Rs.320.00 spent on HDFC Bank Card x1234 at $name on 2026-11-25:16:05:00. Avl Lmt: Rs 48,750.00")
            assertEquals(name, FinVaultRepository.FOOD_EXPENSE, sms.suggestedCategoryId)
        }
    }

    @Test
    fun upiVpaHandles_areFood() {
        val sms = parsed(
            "Sent Rs.250.00 From HDFC Bank A/C *1234 To swiggyupi@axb On 12/11/26 Ref 432112345678 Not You? Call 18002586161"
        )
        assertEquals(FinVaultRepository.FOOD_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun axisUpiPath_extractsMerchantAndReference() {
        val sms = parsed(
            "INR 250.00 debited A/c no. XX1234 12-11-26 10:00:00 UPI/P2M/432112345678/ZOMATO LTD Not you? SMS BLOCK 1234 to 919951860002 Axis Bank"
        )
        assertEquals("Zomato Ltd", sms.merchant)
        assertEquals("432112345678", sms.referenceId)
        assertEquals(FinVaultRepository.FOOD_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun icici_payeeBeforeCredited_isMerchant() {
        val sms = parsed(
            "ICICI Bank Acct XX123 debited for Rs 250.00 on 12-Nov-26; UBER INDIA credited. UPI:432112345678. Call 18002662 for dispute."
        )
        assertEquals("Uber India", sms.merchant)
        assertEquals("432112345678", sms.referenceId)
    }

    @Test
    fun otherCategories() {
        fun cat(name: String) = parsed("Rs.500.00 spent on HDFC Bank Card x1234 at $name on 2026-11-25. Avl Lmt: Rs 100.00").suggestedCategoryId
        assertEquals(FinVaultRepository.ENTERTAINMENT_EXPENSE, cat("NETFLIX"))
        assertEquals(FinVaultRepository.BILLS_EXPENSE, cat("BESCOM"))
        assertEquals(FinVaultRepository.HEALTH_EXPENSE, cat("APOLLO PHARMACY"))
        assertEquals(FinVaultRepository.TRANSPORT_EXPENSE, cat("INDIAN OIL"))
    }

    @Test
    fun wordsDoNotMatchInsideOtherWords() {
        // "tea" must not match "TEAM", "cab" must not match "CABLE".
        val sms = parsed("Rs 300.00 debited from your a/c XX1234 at TEAM CABLES on 12-11-26. Ref 12345678")
        assertEquals(FinVaultRepository.GENERAL_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun airtelPaymentsBankBoilerplate_isNotBills() {
        val sms = parsed("Rs 120.00 sent to RAMU from your Airtel Payments Bank a/c XX1234 on 12-11-26. Ref 123456789")
        assertEquals(FinVaultRepository.GENERAL_EXPENSE, sms.suggestedCategoryId)
    }

    // ---- Transfers between own accounts ----------------------------------------------

    @Test
    fun bothSidesOfTransfer_shareReference() {
        val debit = parsed("Sent Rs.10,000.00 From HDFC Bank A/C *1234 To ASHUTOSH VERMA On 12/11/26 Ref 432112345678")
        val credit = parsed(
            "Rs.10,000.00 credited to your A/c XX5678 on 12-11-26 by A/c linked to VPA ashutosh@okhdfc (UPI Ref No 432112345678)."
        )
        assertEquals("432112345678", debit.referenceId)
        assertEquals(debit.referenceId, credit.referenceId)
    }

    @Test
    fun impsToMaskedAccount_reportsOtherAccount() {
        val sms = parsed("Rs 5,000.00 debited from A/c XX1234 for IMPS to A/c XX5678 on 12-11-26. IMPS Ref no 432112345678")
        assertEquals("1234", sms.accountHint)
        assertEquals(listOf("5678"), sms.otherAccountHints)
        assertEquals("432112345678", sms.referenceId)
    }

    @Test
    fun merchantKey_normalisesTitles() {
        assertEquals("amazon", MerchantKey.fromTitle("Refund · Amazon"))
        assertEquals("swiggy", MerchantKey.fromTitle("SWIGGY"))
        assertNull(MerchantKey.fromTitle("UPI payment"))
        assertNull(MerchantKey.fromTitle("paytmqr2810050501011"))
    }

    @Test
    fun rentKeywordDoesNotMatchInsideOtherWords() {
        val sms = parsed(
            "Rs 300.00 debited from your current a/c XX1234 at PARENT SHOP on 12-11-26. Ref 12345"
        )
        assertEquals(FinVaultRepository.GENERAL_EXPENSE, sms.suggestedCategoryId)
    }

    // ---- Rejected messages -----------------------------------------------------

    @Test
    fun otpMessage_isRejected() {
        assertNull(
            SmsParser.parse(
                "123456 is your OTP for txn of INR 2,500.00 at AMAZON on HDFC Bank card ending 1234. Do not share."
            )
        )
    }

    @Test
    fun promotionalMessage_isRejected() {
        assertNull(
            SmsParser.parse(
                "Congratulations! You are eligible for a pre-approved loan of Rs 5,00,000 credited instantly to your account. Apply now: http://x.y"
            )
        )
    }

    @Test
    fun wordEndingInRs_isNotAnAmount() {
        assertNull(SmsParser.parse("Dear customers 500 upi payments were processed today"))
    }

    @Test
    fun collectRequest_isRejected() {
        assertNull(
            SmsParser.parse(
                "JOHN has requested money from you on Google Pay. On approving, INR 500.00 will be debited from your A/c XX1234."
            )
        )
    }

    @Test
    fun upcomingAutoDebit_isRejected() {
        assertNull(
            SmsParser.parse(
                "Rs 649.00 will be debited from your A/c XX1234 on 15-11-26 towards NETFLIX mandate."
            )
        )
    }

    @Test
    fun cardStatementReminder_isRejected() {
        assertNull(
            SmsParser.parse(
                "Your HDFC Bank Credit Card XX1234 statement is generated. Total amount due Rs 12,345.00, payment due by 05-12-26."
            )
        )
    }

    @Test
    fun failedTransaction_isRejected() {
        assertNull(
            SmsParser.parse(
                "Your transaction of Rs 1,200.00 on card XX1234 at FLIPKART was declined due to insufficient balance."
            )
        )
    }

    @Test
    fun balanceOnlyMessage_isRejected() {
        assertNull(
            SmsParser.parse("Avl Bal in your A/c XX1234 is INR 12,000.00 as on 12-11-26. Txn details on the app.")
        )
    }

    @Test
    fun casualChat_isRejected() {
        assertNull(SmsParser.parse("I paid 500 for the movie tickets, send me later"))
    }

    @Test
    fun hdfcSentToOwnName_andKotakReceivedFromOwnName() {
        val sent = parsed(
            "Sent Rs.2100.00\nFrom HDFC Bank A/C *2397\nTo ASHUTOSH VERMA\nOn 25/11/26\nRef 544462711967\n" +
                    "Not You?\nCall 18002586161/SMS BLOCK UPI to 7308080808\n"
        )
        assertEquals(210_000L, sent.amountMinor)
        assertEquals("EXPENSE", sent.suggestedType)
        assertEquals("2397", sent.accountHint)
        assertEquals("544462711967", sent.referenceId)
        assertEquals("ashutoshverma", MerchantKey.fromMerchant(sent.merchant))

        val received = parsed(
            "Received Rs.5000.00 in your Kotak Bank AC 8752 from ASHUTOSH VERMA on 19-11-26.UPI Ref:200910414853"
        )
        assertEquals(500_000L, received.amountMinor)
        assertEquals("INCOME", received.suggestedType)
        assertEquals("8752", received.accountHint)
        assertEquals("200910414853", received.referenceId)
        assertEquals("ashutoshverma", MerchantKey.fromMerchant(received.merchant))
    }

    @Test
    fun ownerName_matchesBankVariants() {
        val me = "Ashutosh Verma"
        listOf("ASHUTOSH VERMA", "Mr ASHUTOSH VERMA", "ASHUTOSH V", "ASHUTOSH VERM", "VERMA ASHUTOSH", "ashutoshverma@okhdfc")
            .forEach { assertTrue(it, MerchantKey.isOwnerName(it, me)) }
        listOf("ASHUTOSH KUMAR", "RAHUL VERMA", "ASHU", "Zomato")
            .forEach { assertFalse(it, MerchantKey.isOwnerName(it, me)) }
    }

    @Test
    fun ownNameIsExtractedAcrossBankFormats() {
        val me = "Ashutosh Verma"
        listOf(
            "Dear UPI user A/C X1234 debited by 500.0 on date 12Nov26 trf to ASHUTOSH VERMA Refno 432112345678. -SBI",
            "ICICI Bank Acct XX123 debited for Rs 500.00 on 12-Nov-26; ASHUTOSH VERMA credited. UPI:432112345678.",
            "INR 500.00 debited A/c no. XX1234 12-11-26 10:00:00 UPI/P2A/432112345678/ASHUTOSH V Not you? Axis Bank",
            "Rs.500.00 credited to your A/c XX1234 on 12-11-26 by A/c linked to VPA ashutoshverma@okicici (UPI Ref No 432112345678)."
        ).forEach { body ->
            assertTrue(body, MerchantKey.isOwnerName(parsed(body).merchant, me))
        }
    }

    @Test
    fun debitCardSpend_isBankNotCreditCard() {
        val sms = parsed("Rs.450.00 spent using HDFC Bank Debit Card xx1234 at DMART on 12-11-26. Avl bal: Rs 10,000.00")
        assertEquals(FinVaultRepository.BANK, sms.suggestedAccountId)
    }

    @Test
    fun creditCardSpendWithLimit_isCreditCard() {
        val sms = parsed("INR 999.00 spent on ICICI Bank Card XX9876 on 12-Nov-26 at AMAZON. Avl Limit: INR 1,20,000.00")
        assertEquals(FinVaultRepository.CREDIT_CARD, sms.suggestedAccountId)
        assertEquals("9876", sms.accountHint)
    }

    @Test
    fun upiOnRupayCreditCard_isCreditCard() {
        val sms = parsed("Rs 250.00 debited from your HDFC Bank RuPay Credit Card XX4455 to swiggy@icici on 12-11-26. UPI Ref 432112345678")
        assertEquals(FinVaultRepository.CREDIT_CARD, sms.suggestedAccountId)
        assertEquals(FinVaultRepository.FOOD_EXPENSE, sms.suggestedCategoryId)
    }

    // ---- Which masked number is the user's own account ----------------------------

    @Test
    fun debitToSomeoneElsesAccount_ownAccountIsTheSender() {
        val sms = parsed("Rs 5,000.00 transferred to A/c XX5678 from your A/c XX1234 via IMPS. Ref 412345678901")
        assertEquals("1234", sms.accountHint)
        assertTrue("5678" in sms.otherAccountHints)
    }

    @Test
    fun creditFromSomeoneElsesAccount_ownAccountIsTheReceiver() {
        val sms = parsed("Rs 2,500 credited to A/c XX1234 by A/c XX9999 on 20-11-26. Avl Bal Rs 10,000.00")
        assertEquals("1234", sms.accountHint)
    }

    @Test
    fun onlyThePayeesNumber_noOwnAccountGuessed() {
        val sms = parsed("Rs 1,000 debited for IMPS to beneficiary A/c XX7777. Ref 412345678902")
        assertNull(sms.accountHint)
        assertTrue("7777" in sms.otherAccountHints)
    }

    @Test
    fun debitCardSpend_isMarkedAsDebitCard() {
        val sms = parsed("Rs 450.00 spent on your Debit Card XX4321 at DMART on 20-11-26. Avl Bal Rs 9,550.00")
        assertEquals("4321", sms.accountHint)
        assertTrue(sms.accountIsDebitCard)
    }
}

class SalaryAndReferenceTest {
    @org.junit.Test fun salaryEmailWithoutAccountNumberIsIncome() {
        val p = SmsParser.parse("Salary credited. Your net pay for November 2026 of INR 1,20,000.00 has been credited to your bank account.")!!
        org.junit.Assert.assertEquals("INCOME", p.suggestedType)
        org.junit.Assert.assertEquals("Salary", p.title)
        org.junit.Assert.assertEquals(12_000_000L, p.amountMinor)
    }

    @org.junit.Test fun payslipNetPayIsUsedNotGross() {
        val p = SmsParser.parse("Payslip for November. Gross pay: Rs 1,50,000. Net pay: Rs 1,20,000 credited to your account.")!!
        org.junit.Assert.assertEquals(12_000_000L, p.amountMinor)
    }

    @org.junit.Test fun futureOrReminderSalaryIsIgnored() {
        org.junit.Assert.assertNull(SmsParser.parse("Reminder: salary of Rs 1,20,000 will be credited on 1st. Submit your declaration."))
    }

    @org.junit.Test fun smsUtrAndEmailOrderIdShareAnId() {
        val sms = SmsParser.extractReference("Rs 450 debited from A/c XX1234 via UPI Ref 412345678901 to SWIGGY")
        val email = SmsParser.extractReference("Order ID: ODR998877665. Payment of Rs 450 successful. UPI Ref No: 412345678901")
        org.junit.Assert.assertEquals(true, SmsParser.referencesOverlap(sms, email))
        val other = SmsParser.extractReference("Order ID: ODR111222333 Payment Rs 450 UPI Ref 999999999999")
        org.junit.Assert.assertEquals(false, SmsParser.referencesOverlap(sms, other))
        org.junit.Assert.assertNull(SmsParser.referencesOverlap(sms, null))
    }
}

class SalaryDetectorTest {
    private val day = 86_400_000L
    private fun credit(id: String, payer: String, rupees: Long, dayNo: Long) =
        SalaryDetector.Credit(id, payer, rupees * 100, 1_767_571_200_000L + dayNo * day)
    private fun at(year: Int, month: Int, day: Int) =
        java.time.LocalDate.of(year, month, day).atTime(12, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()

    @org.junit.Test fun monthlyCreditFromACompanyIsSalary() {
        val ids = SalaryDetector.salaryCredits(
            listOf(
                credit("1", "From ACME TECHNOLOGIES PVT LTD", 120_000, 0),
                credit("2", "From ACME TECHNOLOGIES PVT LTD", 120_000, 31),
                credit("3", "From ACME TECHNOLOGIES PVT LTD", 122_000, 59)
            )
        )
        org.junit.Assert.assertEquals(setOf("1", "2", "3"), ids)
    }

    @org.junit.Test fun twoMonthsAreEnough() {
        val ids = SalaryDetector.salaryCredits(listOf(credit("1", "From Globex Solutions Ltd", 90_000, 0), credit("2", "From Globex Solutions Ltd", 90_000, 30)))
        org.junit.Assert.assertEquals(2, ids.size)
    }

    @org.junit.Test fun personsBanksAndOneOffsAreNotSalary() {
        org.junit.Assert.assertTrue(SalaryDetector.salaryCredits(listOf(credit("1", "From Rahul Sharma", 50_000, 0), credit("2", "From Rahul Sharma", 50_000, 30))).isEmpty())
        org.junit.Assert.assertTrue(SalaryDetector.salaryCredits(listOf(credit("1", "From HDFC Bank Ltd", 900, 0), credit("2", "From HDFC Bank Ltd", 900, 30))).isEmpty())
        org.junit.Assert.assertTrue(SalaryDetector.salaryCredits(listOf(credit("1", "From ACME TECHNOLOGIES PVT LTD", 120_000, 0))).isEmpty())
        org.junit.Assert.assertTrue(SalaryDetector.salaryCredits(listOf(credit("1", "From ACME TECHNOLOGIES PVT LTD", 120_000, 0), credit("2", "From ACME TECHNOLOGIES PVT LTD", 120_000, 5))).isEmpty())
    }

    @org.junit.Test fun companyCreditEmailExtractsPayer() {
        val p = SmsParser.parse("Rs 1,20,000.00 credited to A/c XX1234 on 01-12-26 by NEFT from ACME TECHNOLOGIES PVT LTD. Ref No N123456789012")!!
        org.junit.Assert.assertEquals("INCOME", p.suggestedType)
        org.junit.Assert.assertTrue(p.merchant, p.merchant!!.contains("ACME", ignoreCase = true))
    }

    @org.junit.Test fun hdfcEmailReferenceDetailsIdentifiesEmployerAsSalary() {
        val formats = listOf(
            "Reference Details: NEFT Cr-SCBL0036001-TAVANT TECHNOLOGIES INDIA PRIVATE L-Ashutosh Verma-SCBLH33401214180",
            "Narration: NEFT/CR/SCBL0036001/TAVANT TECHNOLOGIES INDIA PRIVATE LIMITED/ASHUTOSH VERMA/SCBLH33401214180"
        )
        formats.forEach { reference ->
            val p = SmsParser.parse(
                "Dear Customer, You have received a credit in your HDFC Bank account. " +
                    "Details of the transaction: Amount received: INR 83,411.00 " +
                    "Account: XX2397 Date: 30-NOV-2026 $reference " +
                    "Available Balance: INR 83,758.83"
            )!!
            org.junit.Assert.assertEquals("INCOME", p.suggestedType)
            org.junit.Assert.assertEquals(FinVaultRepository.SALARY_INCOME, p.suggestedCategoryId)
            org.junit.Assert.assertTrue(p.merchant, p.merchant!!.contains("TAVANT", ignoreCase = true))
            val existingOtherIncome = SalaryDetector.Credit(
                id = "hdfc-email",
                title = "From ${p.merchant}",
                amountMinor = p.amountMinor,
                occurredAt = at(2026, 11, 30),
                organizationHint = p.merchant,
                salaryEvidence = p.suggestedCategoryId == FinVaultRepository.SALARY_INCOME
            )
            org.junit.Assert.assertEquals(setOf("hdfc-email"), SalaryDetector.salaryCredits(listOf(existingOtherIncome)))
        }
    }

    @org.junit.Test fun fillsOnlyEnclosedCompanySalaryGapsUsingLatestPriorPay() {
        val credits = listOf(
            SalaryDetector.Credit("mar", "Salary", 120_000_00, at(2026, 3, 30), organizationDomain = "acme.example.com", salaryEvidence = true),
            SalaryDetector.Credit("apr", "Salary", 123_000_00, at(2026, 4, 30), organizationDomain = "acme.example.com", salaryEvidence = true),
            SalaryDetector.Credit("jul", "Salary", 123_000_00, at(2026, 7, 30), organizationDomain = "acme.example.com", salaryEvidence = true)
        )

        val gaps = SalaryDetector.missingMonthlyCredits(credits)

        org.junit.Assert.assertEquals(listOf(5, 6), gaps.map { it.month })
        org.junit.Assert.assertTrue(gaps.all { it.year == 2026 })
        org.junit.Assert.assertTrue(gaps.all { it.amountMinor == 123_000_00L })
        org.junit.Assert.assertTrue(gaps.all { it.previousAt == at(2026, 4, 30) })
    }

    @org.junit.Test fun employerDomainClassifiesOtherIncomeAsSalaryAndFillsGaps() {
        val credits = listOf(
            SalaryDetector.Credit("mar", "Other income", 120_000_00, at(2026, 3, 30), organizationDomain = "acme.com"),
            SalaryDetector.Credit("apr", "Other income", 123_000_00, at(2026, 4, 30), organizationDomain = "acme.com"),
            SalaryDetector.Credit("jul", "Other income", 123_000_00, at(2026, 7, 30), organizationDomain = "acme.com")
        )

        org.junit.Assert.assertEquals(setOf("mar", "apr", "jul"), SalaryDetector.salaryCredits(credits))
        val gaps = SalaryDetector.missingMonthlyCredits(credits)
        org.junit.Assert.assertEquals(listOf(5, 6), gaps.map { it.month })
        org.junit.Assert.assertTrue(gaps.all { it.amountMinor == 123_000_00L })
    }

    @org.junit.Test fun salaryFromPersonalEmailDomainDoesNotCreateCompanyGaps() {
        val credits = listOf(
            SalaryDetector.Credit("apr", "Other income", 100_000_00, at(2026, 4, 30), organizationDomain = "gmail.com"),
            SalaryDetector.Credit("jul", "Other income", 100_000_00, at(2026, 7, 30), organizationDomain = "gmail.com")
        )

        org.junit.Assert.assertTrue(SalaryDetector.missingMonthlyCredits(credits).isEmpty())
    }

    @org.junit.Test fun existingEstimateOccupiesItsMonthButNeverBecomesEvidence() {
        val credits = listOf(
            SalaryDetector.Credit("mar", "Salary", 120_000_00, at(2026, 3, 30), organizationDomain = "acme.com", salaryEvidence = true),
            SalaryDetector.Credit("apr", "Salary", 123_000_00, at(2026, 4, 30), organizationDomain = "acme.com", salaryEvidence = true),
            SalaryDetector.Credit(
                "may-estimate", "Estimated salary · Acme", 123_000_00, at(2026, 5, 30),
                organizationKeyOverride = "org:acme", organizationNameOverride = "Acme", estimated = true
            ),
            SalaryDetector.Credit("jul", "Salary", 123_000_00, at(2026, 7, 30), organizationDomain = "acme.com", salaryEvidence = true)
        )

        val gaps = SalaryDetector.missingMonthlyCredits(credits)

        org.junit.Assert.assertEquals(listOf(6), gaps.map { it.month })
    }

    @org.junit.Test fun companyIdentityMatchesBankPayerAndEmployerEmailDomain() {
        val credits = listOf(
            SalaryDetector.Credit("mar", "From ACME TECHNOLOGIES PVT LTD", 120_000_00, at(2026, 3, 30)),
            SalaryDetector.Credit("apr", "From ACME TECHNOLOGIES PVT LTD", 123_000_00, at(2026, 4, 30)),
            SalaryDetector.Credit("jul", "Salary", 123_000_00, at(2026, 7, 30), organizationDomain = "acme.com", salaryEvidence = true)
        )

        val gaps = SalaryDetector.missingMonthlyCredits(credits)

        org.junit.Assert.assertEquals(listOf(5, 6), gaps.map { it.month })
    }
}
