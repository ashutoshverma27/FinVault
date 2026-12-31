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
        listOf("ASHUTOSH KUMAR", "RAHUL VERMA", "ASHUTOSH", "ASHU", "Zomato")
            .forEach { assertFalse(it, MerchantKey.isOwnerName(it, me)) }
    }

    @Test
    fun beneficiaryAndStatusWords_extractOwnName() {
        val me = "Ashutosh Verma"
        listOf(
            "Rs.500.00 debited from A/c XX1234 on 12-11-26 to beneficiary ASHUTOSH VERMA. UPI Ref 432112345678",
            "IMPS of Rs 500.00 debited from A/c XX1234. Beneficiary Name: ASHUTOSH VERMA. Ref 432112345678",
            "Paid Rs.500.00 from A/c XX1234 to ASHUTOSH VERMA successfully. UPI Ref 432112345678",
            "Rs.500.00 credited to A/c XX1234 from ASHUTOSH VERMA successfully. UPI Ref 432112345678"
        ).forEach { body ->
            val sms = parsed(body)
            val merchant = sms.merchant
            assertTrue(body, MerchantKey.isOwnerName(merchant, me))
            assertFalse(body, merchant!!.contains("successfully", ignoreCase = true))
            assertFalse(body, merchant.contains("beneficiary", ignoreCase = true))
        }
    }

    @Test
    fun greetingIsNotThePayee_andTapriChStaysExpense() {
        val greetingOnly = parsed(
            "Dear ASHUTOSH VERMA, Rs.500.00 debited from A/c XX1234 on 12-11-26. UPI Ref 432112345678"
        )
        assertEquals("EXPENSE", greetingOnly.suggestedType)
        assertFalse(MerchantKey.isOwnerName(greetingOnly.merchant, "Ashutosh Verma"))

        val tapri = parsed(
            "Dear ASHUTOSH VERMA, Greetings! Your fund transfer request through UPI has been processed successfully. " +
                    "Transaction Details 1. Payee Name : Tapri Ch 2. Amount : Rs. 15.00 3. Channel : UPI " +
                    "4. Transaction ID/RRN : 678241399378 5. Transaction Status : Success " +
                    "6. Transaction Date and Time : 29-12-2026 20:31:55 7. Debit Account Number : *5589"
        )
        assertEquals("EXPENSE", tapri.suggestedType)
        assertEquals("Tapri Ch", tapri.merchant)
        assertFalse(MerchantKey.isOwnerName(tapri.merchant, "Ashutosh Verma"))
    }

    @Test
    fun completedDebit_survivesReminderOtpAndFeeFooters() {
        val reminder = parsed(
            "Rs.20.00 debited from A/c XX4821 to VPA chaiwala@ybl on 30-12-26. UPI Ref 621847362514. This is a reminder of your recent transaction."
        )
        assertEquals(2_000L, reminder.amountMinor)
        val otp = parsed(
            "Rs.20.00 debited from A/c XX4821 to VPA chaiwala@ybl on 30-12-26. UPI Ref 621847362514. OTP is not required for this payment."
        )
        assertEquals(2_000L, otp.amountMinor)
        val fee = parsed(
            "Rs.100.00 debited from A/c XX4821 towards UPI. Fee Rs.2.00 GST Rs.0.36. UPI Ref 621847362514."
        )
        assertEquals(10_000L, fee.amountMinor)
        assertNull(SmsParser.parse("Your OTP is 123456 for a payment of Rs 20.00"))
        assertNull(SmsParser.parse("UPI Autopay debit of Rs.100.00 for SAFE GOLD is scheduled on 31-12-26. Maintain balance in A/c XX8752."))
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

    @Test
    fun upiDrPath_withoutVerb_isExpense() {
        val sms = parsed("HDFC A/c XX1234 INR 499.00 UPI/DR/432112345678/ZOMATO")
        assertEquals(49_900L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals("432112345678", sms.referenceId)
        assertEquals("Zomato", sms.merchant)
    }

    @Test
    fun pendingUpi_isIgnored() {
        assertNull(SmsParser.parse("Your UPI transaction of Rs 499 from A/c XX1234 is pending. UPI Ref 432112345678"))
    }

    @Test
    fun upiTransactionIdLabel_extractsReference() {
        val sms = parsed("INR 499.00 debited from your account XX1234 towards ZOMATO via UPI. UPI Transaction ID: 432112345678")
        assertEquals("432112345678", sms.referenceId)
    }

    @Test
    fun hdfcChaiUpi_isTrackedAsFoodSpend() {
        val sms = parsed(
            "Rs.120.00 debited from a/c **4821 on 03-08-26 to VPA chaipoint@ybl (UPI Ref No 621847362514). Not you? Call 18002586161."
        )
        assertEquals(12_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals("4821", sms.accountHint)
        assertEquals("621847362514", sms.referenceId)
        assertEquals(FinVaultRepository.FOOD_EXPENSE, sms.suggestedCategoryId)
    }

    @Test
    fun upiPaymentSuccessful_withoutDebitVerb_isExpense() {
        val sms = parsed(
            "Your UPI payment of Rs.20.00 from A/c XX1234 to chaiwala@ybl is successful. UPI Ref No 412345678901"
        )
        assertEquals(2_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals("412345678901", sms.referenceId)
    }

    @Test
    fun bankDebitThatAlsoSaysPaymentSuccessful_isKept() {
        val sms = parsed(
            "Rs 20.00 paid to CHAIWALA. Payment successful. Avl Bal Rs 5000.00 A/c XX1234 UPI Ref 412345678901"
        )
        assertEquals(2_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
    }

    @Test
    fun phonePePaidToChai_isExpense() {
        val sms = parsed("Paid Rs.20.00 to CHAIWALA on PhonePe. UPI transaction ID 412345678901 from HDFC Bank a/c XX1234")
        assertEquals(2_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
    }

    @Test
    fun merchantReceiptWithoutBankDebit_isStillRejected() {
        assertNull(SmsParser.parse("Thank you for your payment of Rs 20 at CHAI POINT."))
    }

    @Test
    fun goldPurchase_isInvestmentTransfer() {
        val sms = parsed(
            "Dear Customer, Rs.500.00 has been debited from your A/c XX1234 for gold purchase on PhonePe. UPI Ref 412345678901"
        )
        assertEquals(50_000L, sms.amountMinor)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun goldLockerCredit_isInvestmentNotIncome() {
        val sms = parsed(
            "You have successfully purchased 0.0654 gm of 24K gold worth Rs.500. Txn ID T241229123456. Paid via UPI."
        )
        assertEquals(50_000L, sms.amountMinor)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun strayAmountInOrderEmail_isRejected() {
        assertNull(
            SmsParser.parse(
                "Your order is confirmed. Transaction ID 889977665544. Amount Rs 1,299.00. Track your package."
            )
        )
    }

    @Test
    fun paymentSuccessfulWithoutAccountOrUpi_isRejected() {
        assertNull(SmsParser.parse("Payment of Rs 499.00 is successful. Transaction ID 556677889900."))
    }

    @Test
    fun pluxeeMealSpend_isWalletExpenseNotCreditCard() {
        val sms = parsed(
            "Rs. 40.00 spent from Pluxee Meal wallet, card no.xx 1234 on 17-08-2026 16:03:14 at NEW SHAKTHI. Avl bal Rs.24342.81."
        )
        assertEquals(4_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals(FinVaultRepository.BANK, sms.suggestedAccountId)
        assertEquals("1234", sms.accountHint)
    }

    @Test
    fun completedGoldSip_keepsDebitEvenWhenNextDueIsNamed() {
        val sms = parsed(
            "INR 50.00 has been debited from your A/c XX1234 for gold purchase on PhonePe. UPI Ref 412345678901. Next SIP due on 31-12-26"
        )
        assertEquals(5_000L, sms.amountMinor)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun completedEmi_keepsDebitEvenWhenNextDueIsNamed() {
        val sms = parsed("EMI of Rs 5000 debited from A/c XX1234 towards home loan. Next EMI due on 05-01-27")
        assertEquals(500_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
    }

    @Test
    fun dailyGoldSipExecuted_isInvestment() {
        val sms = parsed("Daily Gold SIP of Rs.50 executed successfully. 0.006 gm added to your locker.")
        assertEquals(5_000L, sms.amountMinor)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun goldLockerCreditWithoutUpi_isInvestmentNotIncome() {
        val sms = parsed("0.006 gm of gold credited to your SafeGold locker. Amount Rs 50.")
        assertEquals(5_000L, sms.amountMinor)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun phonePePaidWithoutAccount_isExpense() {
        val sms = parsed("Paid Rs.20 to CHAIWALA on PhonePe")
        assertEquals(2_000L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
    }

    @Test
    fun phonePeGoldPaid_isInvestment() {
        val sms = parsed("PhonePe: Rs 50 paid for digital gold. Txn ID T241229999999")
        assertEquals(5_000L, sms.amountMinor)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun shallBeDebitedGoldSip_isRejected() {
        assertNull(
            SmsParser.parse(
                "Dear Customer, this is to inform you that Rs.50.00 shall be debited from your A/c XX1234 towards gold SIP"
            )
        )
    }

    @Test
    fun toBeDeductedSip_isRejected() {
        assertNull(SmsParser.parse("Rs 50 to be deducted from A/c XX1234 towards SIP"))
    }

    @Test
    fun preDebitShallBeDeducted_isRejected() {
        assertNull(
            SmsParser.parse("Pre-debit notification: Rs 50 shall be deducted from A/c XX1234 for gold SIP on 30-12-26")
        )
    }

    @Test
    fun goldSipDueToday_isRejected() {
        assertNull(
            SmsParser.parse("Gold SIP of Rs 50 is due today. Debit from A/c XX1234. Please ensure sufficient balance.")
        )
    }

    @Test
    fun mandateDue_isRejected() {
        assertNull(SmsParser.parse("Mandate due: Rs 50 gold SIP. A/c XX1234 will be debited tomorrow"))
    }

    @Test
    fun upcomingLoanDebit_isRejected() {
        assertNull(SmsParser.parse("Upcoming debit: INR 5000 from A/c XX1234 for loan EMI"))
    }

    @Test
    fun kotakSafeGoldScheduledNotice_isNotATransaction() {
        val scheduled =
            "UPI Autopay debit of Rs.100.00 for SAFE GOLD is scheduled on 31-12-26. " +
                    "Ref no.e1b0936edc244a8fbe75e90f37fb8cc0. Maintain balance in Kotak Bank A/c XX8752."
        assertNull(SmsParser.parse(scheduled))
        assertEquals("E1B0936EDC244A8FBE75E90F37FB8CC0", SmsParser.extractReference(scheduled))
    }

    @Test
    fun kotakSafeGoldCompletedDebit_isInvestmentOnce() {
        val completed =
            "Your Kotak Bank account has been successfully debited with Rs. 100.00 on 30-12-26 " +
                    "for UPI Autopay towards SAFE GOLD. Ref: UM no. e1b0936edc244a8fbe75e90f37fb8cc0. " +
                    "Regards, Kotak Bank."
        val sms = parsed(completed)
        assertEquals(10_000L, sms.amountMinor)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
        assertEquals("E1B0936EDC244A8FBE75E90F37FB8CC0", sms.referenceId)
        assertEquals("E1B0936EDC244A8FBE75E90F37FB8CC0", SmsParser.extractReference(completed))
    }

    @Test
    fun kotakAccountHint_isReadFromMaskedAccount() {
        val sms = parsed(
            "Your Kotak Bank account has been successfully debited with Rs. 100.00 on 30-12-26 " +
                    "for UPI Autopay towards SAFE GOLD. Ref: UM no. e1b0936edc244a8fbe75e90f37fb8cc0. " +
                    "Maintain balance in Kotak Bank A/c XX8752."
        )
        assertEquals("8752", sms.accountHint)
        assertEquals("TRANSFER", sms.suggestedType)
        assertEquals(FinVaultRepository.INVESTMENTS, sms.suggestedDestinationId)
    }

    @Test
    fun maintainBalancePreDebitNotice_isRejected() {
        assertNull(
            SmsParser.parse(
                "UPI Autopay debit of Rs.100.00 for SAFE GOLD on 31-12-26. " +
                        "Ref no.e1b0936edc244a8fbe75e90f37fb8cc0. Maintain balance in Kotak Bank A/c XX8752."
            )
        )
    }

    @Test
    fun smallUpiSpendSms_isTracked() {
        val hdfc = parsed(
            "Rs.20.00 debited from a/c **4821 on 30-12-26 to VPA chaiwala@ybl (UPI Ref No 621847362514)."
        )
        assertEquals(2_000L, hdfc.amountMinor)
        assertEquals("EXPENSE", hdfc.suggestedType)

        val icici = parsed("ICICI Bank Acct XX123 debited for Rs 35.00 on 30-Dec-26; CHAI POINT credited. UPI:412345678901.")
        assertEquals(3_500L, icici.amountMinor)
        assertEquals("EXPENSE", icici.suggestedType)

        val sbi = parsed("Dear UPI user A/C X1234 debited by 15.0 on date 30Dec26 trf to CHAIWALA Refno 412345678901. -SBI")
        assertEquals(1_500L, sbi.amountMinor)
        assertEquals("EXPENSE", sbi.suggestedType)
    }

    @Test
    fun bankUpiFundTransferEmail_isTrackedAsExpense() {
        val sms = parsed(
            "Dear ASHUTOSH VERMA, Greetings! Your fund transfer request through UPI has been processed successfully. " +
                    "Transaction Details 1. Payee Name : Tapri Ch 2. Amount : Rs. 15.00 3. Channel : UPI " +
                    "4. Transaction ID/RRN : 678241399378 5. Transaction Status : Success " +
                    "6. Transaction Date and Time : 29-12-2026 20:31:55 7. Debit Account Number : *5589"
        )
        assertEquals(1_500L, sms.amountMinor)
        assertEquals("EXPENSE", sms.suggestedType)
        assertEquals("678241399378", sms.referenceId)
        assertEquals("5589", sms.accountHint)
        assertEquals("Tapri Ch", sms.merchant)
        assertTrue(sms.confidence >= 70)
    }

    @Test
    fun duePendingFailedSmallSpends_areRejected() {
        assertNull(SmsParser.parse("UPI payment of Rs 20 from A/c XX1234 is pending. UPI Ref 412345678901"))
        assertNull(SmsParser.parse("Rs 20 will be debited from A/c XX1234 towards chai. Maintain sufficient balance."))
        assertNull(SmsParser.parse("UPI txn of Rs 20 from A/c XX1234 failed. UPI Ref 412345678901"))
        assertNull(SmsParser.parse("Your order total is Rs 20. Transaction ID 412345678901."))
    }
}
