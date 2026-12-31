package com.finvault.app.sms

import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.platform.isBefore
import com.finvault.app.platform.localDateOf
import com.finvault.app.platform.minusMonths
import com.finvault.app.platform.parseMinorUnits
import com.finvault.app.platform.plusYears
import com.finvault.app.platform.today
import kotlinx.datetime.LocalDate

data class ParsedSms(
    val amountMinor: Long,
    val suggestedType: String,
    val title: String,
    val confidence: Int,
    val reviewNote: String,
    val manualOnly: Boolean,
    /** Merchant / payee / payer extracted from the message, if any. */
    val merchant: String? = null,
    /** Masked account or card suffix such as "1234". */
    val accountHint: String? = null,
    /** Best-guess category account id (expense or income category). */
    val suggestedCategoryId: String? = null,
    /** Best-guess source account (expense / transfer) or receiving account (income). */
    val suggestedAccountId: String = FinVaultRepository.BANK,
    /** Best-guess destination account for transfers. */
    val suggestedDestinationId: String? = null,
    /** UPI RRN / IMPS / NEFT UTR / bank reference. Both banks in a transfer quote the same one. */
    val referenceId: String? = null,
    /** Other masked account / card suffixes in the message (e.g. the account money went to). */
    val otherAccountHints: List<String> = emptyList(),
    /** [accountHint] is a debit card number (belongs to a bank account, isn't one itself). */
    val accountIsDebitCard: Boolean = false,
    /** Account balance after this transaction, as printed by the bank (bank accounts only). */
    val balanceAfterMinor: Long? = null,
    /** Transaction date written in the message, if any. */
    val transactionDate: LocalDate? = null
)

/** "Statement generated … total due ₹X … due by DATE" for a credit card. */
data class ParsedStatement(
    val cardHint: String?,
    val totalDueMinor: Long,
    val minDueMinor: Long?,
    val dueDate: LocalDate?,
    /** Bill (statement) date printed in the message, if any. */
    val statementDate: LocalDate? = null,
    /** A "bill of ₹X is due on …" reminder rather than the statement alert itself. */
    val isReminder: Boolean = false,
    /** Says "statement generated / bill is ready" (not just an amount and "outstanding"). */
    val isStatementAlert: Boolean = false,
    /** Billing period printed on the bill. */
    val periodStart: LocalDate? = null,
    val periodEnd: LocalDate? = null,
    val creditLimitMinor: Long? = null,
    val availableLimitMinor: Long? = null
)

/**
 * Heuristic parser for Indian bank / card / UPI transaction SMS.
 *
 * Only past, completed money movements are accepted. OTPs, promotions,
 * payment requests, reminders, failed transactions and balance-only
 * messages are rejected so that they never reach the review queue.
 */
object SmsParser {

    private val otpPattern = Regex(
        """(?i)\b(otp|one[\s-]?time[\s-]?password|verification code|security code|authentication code|passcode)\b"""
    )

    // A completed money movement verb. Required for every accepted message.
    private val transactionVerbPattern = Regex(
        """(?i)\b(debited|credited|withdrawn|deposited|deposit|spent|paid|purchased?|transferred|received|sent|deducted|charged|refunded|reversed|txn|transaction|invested|executed|processed|credit(?!\s*card)|debit(?!\s*card))\b"""
    )

    /** Compact UPI paths such as UPI/DR/ref/merchant, which often omit a verb. */
    private val upiPathPattern = Regex("""(?i)\bUPI/(?:P2[AM]|DR|CR|MOB)/""")

    /** "UPI payment of Rs 20 is successful" — completed, even without debited/paid. */
    private val completedPaymentPattern = Regex(
        """(?i)\b(?:upi|online)\s+payment\b.{0,48}\b(?:successful|successfully|completed|done)\b""" +
                """|\b(?:made|done)\s+(?:an?\s+)?(?:upi|online)\s+payment\s+of\b""" +
                """|\b(?:upi|online)\s+payment\s+of\b"""
    )

    /** Daily gold SIP / locker credit that often names neither a bank verb nor UPI. */
    private val completedGoldPattern = Regex(
        """(?i)(?:(?:purchased|bought|invested|executed|credited|processed).{0,40}gold|gold.{0,40}(?:purchased|bought|invested|credited|locker)|(?:daily\s+)?(?:gold\s+)?sip.{0,48}(?:successful(?:ly)?|executed|completed|invested|processed))"""
    )

    // A reference to an account / card / payment rail. A bare txn / transaction id is not enough.
    private val instrumentPattern = Regex(
        """(?i)(\ba/?c\b|\bacct?\b|\baccount\b|\bcard\b|\bupi\b|\bvpa\b|\bwallet\b|\bneft\b|\bimps\b|\brtgs\b|\bref(?:\s*no)?\b|\butr\b|\batm\b|\bpos\b|\bpluxee\b|\bsodexo\b|\bphonepe\b|\bgpay\b|\bgoogle pay\b|\bpaytm\b|\bgold\b|\bsafegold\b|\bmmtc\b|\baugmont\b|[x*]{1,}\d{3,6})"""
    )

    private val mealWalletPattern = Regex("""(?i)\b(pluxee|sodexo|meal wallet)\b""")

    private val maskedAccountPattern = Regex(
        """(?i)(?:a/?c|acct?|account|card|ending)(?:\s*(?:no\.?|number))?\s*[:\-]?\s*(?:[x*.]+\s*)?(\d{3,6})\b|[x*]{1,}(\d{3,6})\b"""
    )

    /** Just before a masked number: it's the user's own ("your a/c XX12"). */
    private val ownBefore = Regex("""(?i)\byour\W+(?:\w+\W+){0,4}$""")
    /** Debits: the account the money went to ("to A/c XX12", "beneficiary A/c XX12") is someone else's. */
    private val otherBeforeDebit = Regex(
        """(?i)\b(?:to|beneficiary|payee|favou?r of|towards)\W+(?:\w+\W+){0,3}$"""
    )
    /** The payee whatever the direction: "transferred / sent / paid to A/c XX12", "beneficiary A/c XX12". */
    private val otherAlways = Regex(
        """(?i)\b(?:(?:transferred|sent|paid|remitted)\s+to|beneficiary|payee|favou?r of)\W+(?:\w+\W+){0,3}$"""
    )
    /** Credits: the account the money came from ("from A/c XX12", "by A/c XX12") is someone else's. */
    private val otherBeforeCredit = Regex("""(?i)\b(?:from|by|sender|remitter)\W+(?:\w+\W+){0,3}$""")

    /**
     * The masked number that is the user's own account / card: "your …" always is; the payee of a
     * debit and the payer of a credit are not. Null when every number is the other party's.
     */
    private fun ownAccountMatch(message: String, isDebit: Boolean, isCredit: Boolean): MatchResult? =
        maskedAccountPattern.findAll(message).firstOrNull { m ->
            val before = message.substring(maxOf(0, m.range.first - 30), m.range.first)
            ownBefore.containsMatchIn(before) ||
                    !(otherAlways.containsMatchIn(before) ||
                            (isDebit && otherBeforeDebit.containsMatchIn(before)) ||
                            (isCredit && otherBeforeCredit.containsMatchIn(before)))
        }

    private val promotionalPattern = Regex(
        """(?i)\b(offer|offers|cashback of upto|win|winner|congratulations|apply now|pre-?approved|eligible for|get upto|get up to|upto \d+% off|limited period|hurry|voucher|coupon|lucky draw|click here to claim|loan of|instant loan|credit limit increase|shop now|sale)\b"""
    )

    // Payment requests, reminders and scheduled debits are not completed transactions.
    private val requestOrFuturePattern = Regex(
        """(?i)(has requested|requested money|collect request|request(?:ed)? (?:of|for) (?:rs|inr|₹)|(?:will|shall|would|may)\s+be\s+(?:debited|charged|deducted|auto[\s-]?debited)|(?:to be|going to be)\s+(?:debited|charged|deducted)|is due|due (?:on|by|today|tomorrow|in \d+)|due date|payment due|amount due|(?:sip|emi|mandate|installment|instalment|loan|gold) due|bill (?:is )?generated|statement (?:is )?generated|please pay|pay now|kindly pay|to be debited|scheduled for|is scheduled|debit scheduled|reminder|overdue|last date|recharge (?:now|today|immediately)|(?:plan|pack|validity|subscription) (?:will )?(?:expire|expires|expiring|expired|ends|ending)|expir(?:es|ing) (?:on|today|tomorrow|in)|pending (?:bill|payment|amount)|upcoming (?:bill|payment|debit|sip)|(?:is|are|still|currently) pending|status:\s*pending|in process|pre-?debit|please (?:ensure|maintain) sufficient balance|maintain balance)"""
    )

    /** Future / pending / request wording: never a completed payment, even if "debited" appears. */
    private val incompleteAlertPattern = Regex(
        """(?i)(has requested|requested money|collect request|request(?:ed)? (?:of|for) (?:rs|inr|₹)|(?:will|shall|would|may)\s+be\s+(?:debited|charged|deducted|credited|auto[\s-]?debited)|(?:to be|going to be)\s+(?:debited|charged|deducted)|please pay|pay now|kindly pay|scheduled for|is scheduled|debit scheduled|reminder|overdue|upcoming (?:bill|payment|debit|sip)|(?:is|are|still|currently) pending|status:\s*pending|in process|pre-?debit|pending (?:bill|payment|amount)|bill (?:is )?generated|statement (?:is )?generated)"""
    )

    /** Past-tense money movement. Bare "debit" / "due" reminders do not count. */
    private val completedPastPattern = Regex(
        """(?i)\b(debited|credited|withdrawn|spent|paid|purchased|deducted|charged|refunded|reversed|invested|executed|processed|sent|received|transferred)\b"""
    )

    private fun hasCompletedMovement(message: String): Boolean {
        if (incompleteAlertPattern.containsMatchIn(message) &&
            Regex("""(?i)(?:will|shall|would|may)\s+be\s+(?:debited|charged|deducted|credited)|(?:to be|going to be)\s+(?:debited|deducted|charged)""").containsMatchIn(message)
        ) return false
        return upiPathPattern.containsMatchIn(message) ||
                completedPaymentPattern.containsMatchIn(message) ||
                completedGoldPattern.containsMatchIn(message) ||
                completedPastPattern.containsMatchIn(message)
    }

    /**
     * Due / pending / future alerts are not transactions. A completed debit that
     * also prints the next SIP / EMI due date is still a real payment.
     */
    private val unsettledPattern = Regex(
        """(?i)(has requested|requested money|collect request|request(?:ed)? (?:of|for) (?:rs|inr|₹)|(?:will|shall|would|may)\s+be\s+(?:debited|charged|deducted|credited|auto[\s-]?debited)|(?:to be|going to be)\s+(?:debited|charged|deducted)|please pay|pay now|kindly pay|scheduled for|is scheduled|debit scheduled|(?:is|are|still|currently) pending|status:\s*pending|upcoming (?:bill|payment|debit|sip)|pre-?debit)"""
    )

    /** Past debit / credit, or an explicitly successful UPI payment. Bare "UPI payment of" is not enough. */
    private fun hasSettledMovement(message: String): Boolean {
        return upiPathPattern.containsMatchIn(message) ||
                completedGoldPattern.containsMatchIn(message) ||
                completedPastPattern.containsMatchIn(message) ||
                Regex("""(?i)\b(?:upi|online)\s+payment\b.{0,48}\b(?:successful|successfully|completed|done)\b""")
                    .containsMatchIn(message) ||
                Regex("""(?i)\b(?:made|done)\s+(?:an?\s+)?(?:upi|online)\s+payment\s+of\b""").containsMatchIn(message)
    }

    private fun isIncompleteAlert(message: String): Boolean {
        // Pending / scheduled / future wording stays rejected, even if it says "UPI payment of".
        // A completed debit is kept when the only extra wording is a reminder footer or subject.
        if (unsettledPattern.containsMatchIn(message) && !hasSettledMovement(message)) return true
        if (incompleteAlertPattern.containsMatchIn(message) && !hasCompletedMovement(message)) return true
        return requestOrFuturePattern.containsMatchIn(message) && !hasCompletedMovement(message)
    }

    private val failedPattern = Regex(
        """(?i)\b(failed|declined|unsuccessful|was not successful|could not be processed|rejected|insufficient (?:funds|balance))\b"""
    )

    // ₹ / INR / Rs not preceded by a letter, so "Customers 500" is not an amount.
    private val currencyAmountPattern = Regex(
        """(?i)(?<![A-Za-z])(?:₹|INR|Rs\.?)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)"""
    )

    private val contextualAmountPattern = Regex(
        """(?i)\b(?:debited|credited|withdrawn|deposited|spent|paid|purchased|transferred|received|sent)\s+(?:by|with|of|for)?\s*(?:₹|INR|Rs\.?)?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)"""
    )

    // Words that, just before an amount, mean the amount is a balance / limit rather than the transaction.
    private val balanceContextPattern = Regex(
        """(?i)\b(bal|balance|avl|avail|available|limit|lmt|outstanding|o/s|due|min\.?)\W*(?:is|of|:|-)?\W*$"""
    )

    private val balanceKeywordPattern = Regex(
        """(?i)\b(avl|avail|available|bal|balance|limit|lmt|outstanding)\b"""
    )

    private val feeAmountPattern = Regex(
        """(?i)\b(fee|fees|gst|cgst|sgst|igst|charge|charges|tax|surcharge)\b"""
    )

    /** Fee / GST figures printed beside the debit are not the payment amount. */
    private fun isFeeAmount(message: String, amountStart: Int): Boolean {
        val from = maxOf(0, amountStart - 18)
        return feeAmountPattern.containsMatchIn(message.substring(from, amountStart))
    }

    private val debitPattern = Regex(
        """(?i)\b(debited|withdrawn|spent|paid|purchased?|sent|deducted|charged|processed|successful(?:ly)?|dr|debit(?!\s*card))\b"""
    )

    private val creditPattern = Regex(
        """(?i)\b(credited|received|deposited|deposit|cr|credit(?!\s*card|\s*limit))\b"""
    )

    private val refundPattern = Regex(
        """(?i)\b(refund|refunded|reversal|reversed|chargeback)\b"""
    )

    private val merchantReceiptPattern = Regex(
        """(?i)(we have received|we've received|we received|received your payment|received (?:a |the )?payment (?:of|for)|payment (?:of .{0,30})?(?:has been |is |was )?(?:received|successful|successfully)|thank you for (?:your |the |making )?payment|thanks for (?:your |the )?payment|recharge (?:of .{0,40})?(?:is |was |has been )?(?:successful|successfully|done|completed)|successfully recharged|has been recharged|recharge done|(?:plan|pack) .{0,30}activated|bill (?:payment )?.{0,40}(?:successful|received|paid|done)|order (?:is )?(?:placed|confirmed)|booking (?:is )?confirmed)"""
    )

    /** Wording that does mean money arrived in the user's own account. */
    private val ownAccountCreditPattern = Regex(
        """(?i)(credited to|credited in|credited with|is credited|has been credited|deposited (?:in|to)|received in your|in your (?:a/?c|acct|account|bank)|to your (?:a/?c|acct|account|bank)|your (?:a/?c|acct|account) .{0,25}(?:is |has been )?credited)"""
    )

    private val reversalDonePattern = Regex(
        """(?i)\b(reversed|refunded|credited back|has been credited|is credited|amount credited)\b"""
    )

    private val reversalPendingPattern = Regex(
        """(?i)\b(will be|shall be|would be)\s+(reversed|refunded|credited)|\bwithin \d+"""
    )

    /** Masked numbers only (XX1234, *1234), so reference / phone numbers are not mistaken for accounts. */
    private val counterpartyAccountPattern = Regex(
        """(?i)(?:a/?c|acct?|account|card)(?:\s*(?:no\.?|number))?\s*[:\-]?\s*[x*.]+\s*(\d{3,6})\b|[x*]{1,}(\d{3,6})\b"""
    )

    private val referencePatterns = listOf(
        Regex("""(?i)\bUPI/(?:P2[AM]|DR|CR|MOB)/(\d{9,18})"""),
        Regex("""(?i)\b(?:UPI\s*)?(?:Transaction|Txn)\s*ID\s*[:#-]?\s*([A-Z0-9]{6,40})\b"""),
        Regex("""(?i)\bReference\s*(?:number|no\.?|id)?\s*[:#-]?\s*([A-Z0-9]{6,40})\b"""),
        Regex(
            """(?i)\b(?:upi\s*ref(?:erence)?|imps\s*ref|neft\s*ref|ref(?:erence)?|utr|rrn|upi|imps|neft|txn|transaction)""" +
                    """\s*(?:no|num|number|id)?\.?\s*[:#-]?\s*(?:um\s*(?:no\.?|number)?\s*)?(?:is\s*)?([A-Z0-9]{6,40})\b"""
        ),
        Regex("""(?i)\bum\s*(?:no\.?|number)\s*[:#-]?\s*([A-Z0-9]{6,40})\b""")
    )

    private val salaryPattern = Regex("""(?i)\b(salary|sal cr|payroll)\b""")

    private val atmPattern = Regex("""(?i)\b(atm|cash withdrawal|withdrawn at|cash wdl)\b""")

    private val creditCardPattern = Regex("""(?i)\b(credit card|cc\b|card (?:no\.? )?(?:ending|xx|\*{2}))""")

    private val debitCardPattern = Regex("""(?i)\b(debit card|dc\b|atm card|rupay debit)""")

    /** Issuers / phrasings that only exist for credit cards. */
    private val explicitCreditCardPattern = Regex(
        """(?i)\b(credit card|creditcard|cc\s*(?:no|xx|ending|\*)|amex|american express|onecard|one card|slice card|avl\.? (?:cr\.? )?l(?:i)?mt|available (?:credit )?limit|credit limit)"""
    )

    private val cardPattern = Regex("""(?i)\bcard\b""")

    /** Money that lands on a credit card without being a bill payment. */
    private val cardCashbackPattern = Regex("""(?i)\b(cash ?back|reward|rewards|points|waiver|waived)\b""")

    private val cardBillPaymentPattern = Regex(
        """(?i)(payment\b.{0,60}?(?:received|credited|posted|processed|successful)|received (?:a |your |the )?payment|thank you for (?:your |the )?payment).{0,80}card|card.{0,80}(payment\b.{0,60}?(?:received|credited|posted|processed)|thank you for (?:your |the )?payment)"""
    )

    // Bank-side SMS for paying a credit card bill.
    private val cardBillDebitPattern = Regex(
        """(?i)((credit card|\bcc\b)\s*(bill|payment|pymt|dues|a/c)|towards .{0,40}(credit card|\bcard\b)|card (bill )?payment|payment to .{0,30}credit card|billdesk.{0,20}card|\bcred\b|cred\.club|credclub|card bill|bbps.{0,40}card|(?:phonepe|paytm|amazon ?pay|gpay|google pay|mobikwik|cheq|onecard app).{0,40}credit card|credit card.{0,40}(?:phonepe|paytm|amazon ?pay|gpay|google pay))"""
    )

    private val investmentPattern = Regex(
        """(?i)\b(mutual fund|mf\b|sip\b|zerodha|groww|upstox|kuvera|coin by|indmoney|paytm money|nps\b|ppf\b|etmoney|angel ?one|smallcase|bse star|nse clearing|iccl|cams|kfin|safe ?gold|digital gold|augmont|mmtc|sovereign gold|gold (?:savings|purchase|bought|sip|investment)|(?:bought|purchased|buy).{0,24}gold|gold.{0,24}(?:bought|purchased|locker|credited)|(?:\d+(?:\.\d+)?\s*)?(?:gm|gms|gram|grams)\b.{0,20}gold|gold.{0,20}(?:gm|gms|gram|grams)|myjar|jar app|\bjar\b|vested ?finance|\bdhan\b|fyers|5 ?paisa|motilal|icici ?direct|hdfc ?sec|kotak ?sec|sharekhan|wint ?wealth|goldenpi|gullak|stable ?money|recurring deposit|fixed deposit|\bfd (?:booked|opened|created)|\brd (?:installment|instalment)|apy\b|atal pension|lic (?:premium|policy)|\bwazirx|coindcx|coinswitch|mudrex|zebpay|binance)"""
    )

    /** Grams credited to a gold locker are the investment, not money arriving in the bank. */
    internal fun isGoldInvestment(message: String): Boolean =
        investmentPattern.containsMatchIn(message) &&
                Regex("""(?i)\b(gold|silver|safegold|mmtc|augmont)\b""").containsMatchIn(message)

    private val selfTransferPattern = Regex(
        """(?i)\b(self transfer|own account|to self|transfer to your)\b"""
    )

    private val merchantPatterns = listOf(
        // Bank fund-transfer email: "Payee Name : Tapri Ch" or a table cell pair.
        Regex("""(?i)\bpayee(?:\s*name)?\s*[:\-]?\s+([A-Za-z0-9@&'._\- ]{2,40}?)(?=\s+\d{1,2}\.|\s+(?:amount|channel|transaction|debit)\b|\s+(?:successful(?:ly)?|completed|success)\b|\s*[.,;]|$)"""),
        // IMPS / NEFT: "Beneficiary Name: ASHUTOSH VERMA" or "to beneficiary ASHUTOSH VERMA".
        Regex("""(?i)\bbeneficiary(?:\s*name)?\s*[:\-]?\s+([A-Za-z0-9@&'._\- ]{2,40}?)(?=\s+\d{1,2}\.|\s+(?:amount|channel|transaction|debit|account|a/?c|ifsc)\b|\s+(?:successful(?:ly)?|completed|success)\b|\s*[.,;]|$)"""),
        // Axis / Kotak style: "UPI/P2M/432112345678/ZOMATO LTD/..."
        Regex("""(?i)\bUPI/(?:P2[AM]|DR|CR)/\d{6,}/([A-Za-z0-9&'._\- ]{2,40}?)(?=/|\s+not you|\s*[.,;]|\s+\d|$)"""),
        // ICICI style: "Acct XX123 debited for Rs 250.00 on 12-Nov-26; UBER INDIA credited."
        Regex("""(?i);\s*([A-Za-z0-9&'._\- ]{2,40}?)\s+credited\b"""),
        Regex("""(?i)\bat\s+([A-Za-z0-9&'._\- ]{2,40}?)(?=\s+on\b|\s+for\b|\s+via\b|\s+ref|\s+txn|\s+avl|\s+(?:successful(?:ly)?|completed|success)\b|\s*[.,;(]|\s+\d{1,2}[-/]|$)"""),
        Regex("""(?i)\b(?:trf to|paid to|sent to|transferred to|towards|to vpa|to)\s+(?:(?:the\s+)?beneficiary(?:\s*name)?\s*[:\-]?\s+)?(?:vpa\s+)?([A-Za-z0-9@&'._\- ]{2,40}?)(?=\s+on\b|\s+from\b|\s+ref|\s+upi|\s+via\b|\s+avl|\s+not you|\s+(?:successful(?:ly)?|completed|success)\b|\s*[.,;(]|\s+\d{1,2}[-/]|$)"""),
        Regex("""(?i)\b(?:from|by)\s+(?:vpa\s+)?([A-Za-z0-9@&'._\- ]{2,40}?)(?=\s+on\b|\s+ref|\s+upi|\s+via\b|\s+avl|\s+(?:successful(?:ly)?|completed|success)\b|\s*[.,;(]|\s+\d{1,2}[-/]|$)"""),
        Regex("""(?i)\binfo[:\s]+([A-Za-z0-9&'._\-/ ]{2,40}?)(?=\s+(?:successful(?:ly)?|completed|success)\b|\s*[.,;]|\s+avl|$)""")
    )

    // Phrases that look like a merchant capture but are actually the user's own account or boilerplate.
    private val merchantStopWords = Regex(
        """(?i)^(your|you|a/?c\b|acct?\b|account|bank\b|card|the\b|ur\b|my\b|self\b|beneficiary|upi\b|imps|neft|rtgs|atm\b|pos\b|xx|rs\b|inr\b|block|report|dispute|stop|unsubscribe|know|check|view|avoid|call|sms\b|customer|help|reach|contact|ensure|protect|secure|\d)"""
    )

    private class CategoryRule(
        val categoryId: String,
        /** Brand names. Matched as a prefix so UPI handles like "swiggyupi" or "zomato-order" match. */
        brands: List<String>,
        /** Generic words. Matched as whole words so "tea" doesn't match "team". */
        words: List<String> = emptyList()
    ) {
        val pattern: Regex = run {
            val parts = buildList {
                if (brands.isNotEmpty()) add("""(?<![a-z0-9])(?:${brands.joinToString("|")})""")
                if (words.isNotEmpty()) add("""(?<![a-z0-9])(?:${words.joinToString("|")})(?![a-z0-9])""")
            }
            Regex(parts.joinToString("|"), RegexOption.IGNORE_CASE)
        }
    }

    /**
     * Order matters: the first matching rule wins. Card / UPI SMS often show
     * the merchant's legal name (e.g. Swiggy = "Bundl Technologies",
     * Blinkit = "Grofers" / "Blink Commerce", Zepto = "KiranaKart"), so those
     * are listed alongside the brand.
     */
    private val categoryRules = listOf(
        CategoryRule(
            FinVaultRepository.FOOD_EXPENSE,
            brands = listOf(
                // Delivery and quick commerce
                "swiggy", "bundl", "zomato", "eternal ltd", "blinkit", "blink commerce", "grofers", "zepto",
                "kiranakart", "instamart", "bigbasket", "big basket", "bbnow", "innovative retail",
                "supermarket grocery", "jiomart", "dunzo", "eatclub", "eatsure", "box8", "faasos",
                "rebel foods", "behrouz", "ovenstory", "magicpin", "licious", "freshtohome", "country delight",
                "milkbasket", "otipy",
                // Chains
                "dominos", "domino's", "jubilant food", "pizza", "mcdonald", "hardcastle", "westlife",
                "kfc", "devyani", "burger", "subway", "taco bell", "starbucks", "third wave", "blue tokai",
                "chaayos", "chai point", "chaipoint", "chaiwala", "cafe coffee day", "coffee day", "barista", "costa coffee",
                "haldiram", "bikanervala", "barbeque nation", "wow momo", "wow! momo", "theobroma",
                "baskin", "keventers", "naturals ice", "cream stone", "mad over donuts", "krispy kreme",
                "biryani", "haldirams",
                // Grocery chains
                "dmart", "d mart", "avenue supermarts", "more retail", "spencer", "nature's basket",
                "natures basket", "ratnadeep", "reliance fresh", "reliance smart", "smart bazaar",
                "star bazaar", "mother dairy"
            ),
            words = listOf(
                "restaurants?", "resto", "cafe", "café", "dhaba", "amul", "food", "foods", "foodworks",
                "eats", "eatery", "dining", "diner", "bakery", "bakers", "bakes", "cakes?", "sweets",
                "mithai", "kitchen", "canteen", "tiffin", "mess", "juice", "juices", "tea", "chai",
                "coffee", "snacks", "grocer", "grocery", "groceries", "kirana", "supermarket",
                "super market", "provision", "provisions", "general store", "dairy", "milk", "fruits?",
                "vegetables?", "sabzi", "fresh", "meat", "chicken", "mutton", "icecream", "ice cream"
            )
        ),
        CategoryRule(
            FinVaultRepository.ENTERTAINMENT_EXPENSE,
            brands = listOf(
                "netflix", "spotify", "hotstar", "disney", "jiocinema", "jiohotstar", "prime video",
                "amazon prime", "primevideo", "youtube", "google play", "googleplay", "play store",
                "apple.com", "itunes", "icloud", "bookmyshow", "book my show", "pvr", "inox", "cinepolis",
                "zee5", "sonyliv", "sony liv", "steam", "playstation", "xbox", "audible"
            ),
            words = listOf("cinemas?", "movies?", "multiplex")
        ),
        CategoryRule(
            FinVaultRepository.BILLS_EXPENSE,
            brands = listOf(
                "bescom", "msedcl", "mseb", "tata power", "adani electricity", "bses", "tneb", "tangedco",
                "kseb", "cesc", "torrent power", "tpddl", "uhbvn", "dhbvn", "jvvnl", "pspcl", "wbsedcl",
                "jio fiber", "jiofiber", "airtel", "vodafone", "bsnl", "act fibernet", "hathway",
                "excitel", "tata play", "tatasky", "tata sky", "dish tv", "d2h", "sun direct",
                "indraprastha gas", "mahanagar gas", "gujarat gas", "indane", "hp gas", "bharat gas"
            ),
            words = listOf(
                "electricity", "power bill", "water bill", "broadband", "jio", "vi", "igl", "mgl",
                "piped gas", "lpg", "recharge", "postpaid", "prepaid", "dth", "wifi"
            )
        ),
        CategoryRule(
            FinVaultRepository.HEALTH_EXPENSE,
            brands = listOf(
                "apollo", "medplus", "netmeds", "1mg", "pharmeasy", "practo", "dr lal", "lal path",
                "thyrocare", "healthians", "metropolis", "cult.fit", "cultfit", "curefit", "wellness forever",
                "truemeds", "manipal", "fortis", "narayana", "max health"
            ),
            words = listOf(
                "pharmacy", "pharma", "medical", "medicals", "medicos?", "chemists?", "druggists?",
                "hospitals?", "clinic", "diagnostics?", "pathology", "dental", "gym", "fitness"
            )
        ),
        CategoryRule(
            FinVaultRepository.TRANSPORT_EXPENSE,
            brands = listOf(
                "uber", "olacabs", "ani technologies", "rapido", "roppen", "namma yatri", "irctc",
                "indian railway", "hpcl", "hp pay", "iocl", "indianoil", "indian oil", "bpcl",
                "bharat petroleum", "nayara", "fastag", "netc", "redbus", "abhibus", "indigo",
                "interglobe", "air india", "vistara", "akasa", "spicejet", "makemytrip", "goibibo",
                "cleartrip", "ixigo", "easemytrip", "yatra", "yulu", "blusmart", "dmrc", "bmrcl"
            ),
            words = listOf(
                "ola", "metro", "railways?", "fuel", "fuels", "petrol", "petroleum", "diesel", "shell",
                "filling station", "service station", "parking", "toll", "cab", "cabs", "taxi"
            )
        ),
        CategoryRule(
            FinVaultRepository.SHOPPING_EXPENSE,
            brands = listOf(
                "amazon", "amzn", "flipkart", "myntra", "ajio", "nykaa", "meesho", "croma",
                "reliance digital", "reliance retail", "vijay sales", "decathlon", "ikea", "lifestyle",
                "westside", "pantaloons", "zudio", "max fashion", "shoppers stop", "tata cliq",
                "snapdeal", "lenskart", "firstcry", "uniqlo", "zara", "h&m", "purplle", "mamaearth"
            ),
            words = listOf("mall", "store", "stores", "mart", "retail", "fashion", "garments", "footwear", "electronics")
        ),
        CategoryRule(
            FinVaultRepository.HOUSING_EXPENSE,
            brands = listOf("nobroker", "mygate", "nestaway", "cred rent"),
            words = listOf("rent", "house rent", "maintenance", "society", "housing", "apartments?")
        )
    )

    /** Bank boilerplate that would otherwise match a category (e.g. "Airtel Payments Bank"). */
    private val categoryNoisePattern = Regex(
        """(?i)\b\w+ payments? bank\b|(?:google )?play ?store|app ?store|https?://\S+|\bwww\.\S+"""
    )

    fun parse(body: String): ParsedSms? {

        val message = body.trim().replace(Regex("""\s+"""), " ")

        if (message.isBlank()) return null

        // Never store OTP or verification messages. A completed debit whose footer
        // says "OTP is not required" is still a payment.
        if (otpPattern.containsMatchIn(message) &&
            !(hasCompletedMovement(message) &&
                    (instrumentPattern.containsMatchIn(message) || isGoldInvestment(message)))
        ) return null

        if (!transactionVerbPattern.containsMatchIn(message) &&
            !upiPathPattern.containsMatchIn(message) &&
            !completedPaymentPattern.containsMatchIn(message) &&
            !completedGoldPattern.containsMatchIn(message)
        ) return null
        if (!instrumentPattern.containsMatchIn(message) && !isGoldInvestment(message)) return null

        if (isIncompleteAlert(message)) return null

        // A failed transaction whose money has already come back is a reversal of
        // an earlier debit, which must be cancelled out. A plain decline moved no money.
        val isFailedReversal = failedPattern.containsMatchIn(message) &&
                reversalDonePattern.containsMatchIn(message) &&
                !reversalPendingPattern.containsMatchIn(message)
        if (failedPattern.containsMatchIn(message) && !isFailedReversal) return null

        val hasMaskedAccount = maskedAccountPattern.containsMatchIn(message)

        // Marketing messages rarely reference a masked account number.
        if (!hasMaskedAccount && promotionalPattern.containsMatchIn(message)) return null

        // A merchant / biller confirming it received your payment ("We have received a payment
        // of Rs 589 for your Airtel WiFi", "Recharge successful") is not money in or out of your
        // account; the bank's own debit alert records the payment. Card bill receipts are kept
        // (they are the card side of a bill payment). A bank / UPI / wallet alert that also says
        // "payment successful" still counts when it names the account, card, wallet or UPI ref.
        val ownMoneyMoved = (debitPattern.containsMatchIn(message) ||
                creditPattern.containsMatchIn(message) ||
                upiPathPattern.containsMatchIn(message) ||
                completedPaymentPattern.containsMatchIn(message) ||
                completedGoldPattern.containsMatchIn(message)) &&
                (hasMaskedAccount ||
                        mealWalletPattern.containsMatchIn(message) ||
                        isGoldInvestment(message) ||
                        Regex("""(?i)\b(?:a/?c|acct?|account|upi|vpa|wallet|phonepe|gpay|google pay|paytm)\b""").containsMatchIn(message))
        if (merchantReceiptPattern.containsMatchIn(message) &&
            !ownAccountCreditPattern.containsMatchIn(message) &&
            !cardBillPaymentPattern.containsMatchIn(message) &&
            !ownMoneyMoved
        ) return null

        val (amountMinor, fromCurrencySymbol) = extractAmount(message) ?: return null
        if (!amountLooksLikeThisPayment(message, amountMinor)) return null

        val direction = detectDirection(message)
        val isCredit = direction == Direction.CREDIT
        val isDebit = direction == Direction.DEBIT
        // Money coming back for an earlier purchase. A debit that mentions "reversal" is not one.
        val isRefund = isFailedReversal || (refundPattern.containsMatchIn(message) && !isDebit)

        val ownMatch = ownAccountMatch(message, isDebit, isCredit)
        val accountHint = ownMatch?.let { match -> match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }
        val accountIsDebitCard = ownMatch != null &&
                debitCardPattern.containsMatchIn(message.substring(maxOf(0, ownMatch.range.first - 25), ownMatch.range.last + 1))
        val otherAccountHints = counterpartyAccountPattern.findAll(message)
            .mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }
            .filter { it != accountHint }
            .distinct()
            .toList()
        val referenceId = extractReference(message)

        // "Debit Card xx1234" is the bank account; only an explicit or implied credit card is a card account.
        val isCreditCard = isCreditCard(message)

        val merchant = extractMerchant(message)
        val categoryId = suggestCategory(message, merchant, isCredit && !isRefund)

        // A credit on a credit card is never income: it is the bill being paid.
        val isCardBillPayment = (isCredit && cardBillPaymentPattern.containsMatchIn(message)) ||
                (isCredit && isCreditCard && !isRefund && !cardCashbackPattern.containsMatchIn(message)) ||
                (isDebit && cardBillDebitPattern.containsMatchIn(message))
        val isAtm = isDebit && atmPattern.containsMatchIn(message)
        val isInvestment = (isDebit && investmentPattern.containsMatchIn(message)) ||
                isGoldInvestment(message)
        val isSelfTransfer = selfTransferPattern.containsMatchIn(message)
        val isSalary = isCredit && salaryPattern.containsMatchIn(message)

        val type: String
        val accountId: String
        var destinationId: String? = null
        val title: String
        val note: String

        when {
            isRefund -> {
                type = "REFUND"
                accountId = if (isCreditCard) FinVaultRepository.CREDIT_CARD else FinVaultRepository.BANK
                title = merchant?.let { "Refund · $it" } ?: if (isFailedReversal) "Failed payment reversed" else "Refund"
                note = "Refund or reversal — reduces your spending in its category instead of counting as income."
            }

            isCardBillPayment -> {
                type = "TRANSFER"
                accountId = FinVaultRepository.BANK
                destinationId = FinVaultRepository.CREDIT_CARD
                title = "Credit card bill payment"
                note = "Looks like a credit card bill payment — recorded as a transfer from your bank to the card."
            }

            isAtm -> {
                type = "TRANSFER"
                accountId = FinVaultRepository.BANK
                destinationId = FinVaultRepository.CASH
                title = "ATM withdrawal"
                note = "Cash withdrawal — recorded as a transfer from your bank to your cash wallet."
            }

            isInvestment -> {
                type = "TRANSFER"
                accountId = FinVaultRepository.BANK
                destinationId = FinVaultRepository.INVESTMENTS
                title = merchant?.let { "Investment · $it" } ?: "Investment"
                note = "Looks like an investment — recorded as a transfer to Investments so it shows under 'Invested'."
            }

            isSelfTransfer -> {
                type = "TRANSFER"
                accountId = FinVaultRepository.BANK
                destinationId = FinVaultRepository.BANK
                title = "Self transfer"
                note = "Looks like a transfer between your own accounts. Pick the right accounts."
            }

            isCredit -> {
                type = "INCOME"
                accountId = FinVaultRepository.BANK
                title = when {
                    isSalary -> "Salary"
                    merchant != null -> "From $merchant"
                    else -> "Money received"
                }
                note = if (isSalary) {
                    "Salary credit detected."
                } else {
                    "Incoming payment. Confirm whether this is income or a transfer from your own account."
                }
            }

            else -> {
                type = "EXPENSE"
                accountId = if (isCreditCard) FinVaultRepository.CREDIT_CARD else FinVaultRepository.BANK
                title = merchant ?: when {
                    isCreditCard -> "Card payment"
                    Regex("""(?i)\bupi\b""").containsMatchIn(message) -> "UPI payment"
                    else -> "Payment"
                }
                note = "Outgoing payment. Check the account and category before adding it."
            }
        }

        var confidence = 45
        if (fromCurrencySymbol) confidence += 20
        if (hasMaskedAccount) confidence += 15
        if (direction != Direction.UNKNOWN) confidence += 10
        if (merchant != null) confidence += 5

        return ParsedSms(
            amountMinor = amountMinor,
            suggestedType = type,
            title = title.take(60),
            confidence = confidence.coerceAtMost(95),
            reviewNote = note,
            manualOnly = false,
            merchant = merchant,
            accountHint = accountHint,
            suggestedCategoryId = when (type) {
                "INCOME" -> if (isSalary) FinVaultRepository.SALARY_INCOME else FinVaultRepository.OTHER_INCOME
                "EXPENSE", "REFUND" -> categoryId
                else -> null
            },
            suggestedAccountId = accountId,
            suggestedDestinationId = destinationId,
            referenceId = referenceId,
            otherAccountHints = otherAccountHints,
            accountIsDebitCard = accountIsDebitCard,
            balanceAfterMinor = if (isCreditCard) null else extractBalance(message),
            transactionDate = extractDate(message)
        )
    }

    private enum class Direction { DEBIT, CREDIT, UNKNOWN }

    /**
     * Uses whichever direction keyword appears first. Messages such as
     * "A/c XX12 debited for Rs 250; JOHN credited" mention both, and the
     * first keyword describes what happened to the user's account.
     */
    private fun detectDirection(message: String): Direction {
        val debit = debitPattern.find(message)?.range?.first
        val credit = creditPattern.find(message)?.range?.first
        return when {
            debit == null && credit == null -> Direction.UNKNOWN
            debit == null -> Direction.CREDIT
            credit == null -> Direction.DEBIT
            debit <= credit -> Direction.DEBIT
            else -> Direction.CREDIT
        }
    }

    /** Returns the transaction amount and whether it was introduced by a currency symbol. */
    private fun extractAmount(message: String): Pair<Long, Boolean>? {
        for (match in currencyAmountPattern.findAll(message)) {
            if (isBalanceAmount(message, match.range.first) || isFeeAmount(message, match.range.first)) continue
            val minor = toMinor(match.groupValues[1]) ?: continue
            if (minor > 0) return minor to true
        }
        val contextual = contextualAmountPattern.find(message)?.groupValues?.get(1) ?: return null
        val minor = toMinor(contextual) ?: return null
        return if (minor > 0) minor to false else null
    }

    /**
     * A real alert puts the spent / received amount next to the movement.
     * Order mails and statements often mention several unrelated rupee figures.
     */
    private fun amountLooksLikeThisPayment(message: String, amountMinor: Long): Boolean {
        val amounts = currencyAmountPattern.findAll(message)
            .filter { !isBalanceAmount(message, it.range.first) && !isFeeAmount(message, it.range.first) }
            .mapNotNull { toMinor(it.groupValues[1]) }
            .filter { it > 0 }
            .distinct()
            .toList()
        if (amounts.size >= 3) return false
        val movement = Regex(
            """(?i)\b(debited|credited|withdrawn|deposited|spent|paid|purchased?|transferred|received|sent|deducted|charged|refunded|reversed|processed|payment|transaction|upi)\b"""
        )
        for (match in currencyAmountPattern.findAll(message)) {
            if (toMinor(match.groupValues[1]) != amountMinor) continue
            val from = maxOf(0, match.range.first - 48)
            val to = minOf(message.length, match.range.last + 49)
            if (movement.containsMatchIn(message.substring(from, to))) return true
        }
        return contextualAmountPattern.containsMatchIn(message) ||
                upiPathPattern.containsMatchIn(message) ||
                isGoldInvestment(message)
    }

    /**
     * True when the amount belongs to a balance / limit / due clause, e.g.
     * "Avl Bal: Rs 500" or "Avl Bal in your A/c XX12 is INR 500".
     */
    private fun isBalanceAmount(message: String, amountStart: Int): Boolean {
        val before = message.substring(maxOf(0, amountStart - 48), amountStart)
        if (balanceContextPattern.containsMatchIn(before)) return true
        val keyword = balanceKeywordPattern.findAll(before).lastOrNull() ?: return false
        val afterKeyword = before.substring(keyword.range.last + 1)
        return !debitPattern.containsMatchIn(afterKeyword) &&
                !creditPattern.containsMatchIn(afterKeyword) &&
                !afterKeyword.contains('.') &&
                !afterKeyword.contains(';')
    }

    private fun toMinor(text: String): Long? = parseMinorUnits(text.replace(",", "").trimEnd('.'))

    internal fun extractMerchant(message: String): String? {
        for (pattern in merchantPatterns) {
            for (match in pattern.findAll(message)) {
                val cleaned = cleanMerchant(match.groupValues[1]) ?: continue
                return cleaned
            }
        }
        return null
    }

    private fun cleanMerchant(raw: String): String? {
        var value = raw.trim().trim('.', '-', ':', ',', '/')
        if (value.contains('@')) {
            // UPI VPA such as "swiggy.instamart@icici" -> "swiggy.instamart"
            value = value.substringBefore('@')
        }
        value = value.replace(Regex("""\s+"""), " ")
        value = value.replace(Regex("""(?i)\s+(?:successful(?:ly)?|completed|success)$"""), "")
        if (value.length < 2) return null
        if (merchantStopWords.containsMatchIn(value)) return null
        if (value.count { it.isDigit() } > value.length / 2) return null
        return prettify(value)
    }

    private fun prettify(value: String): String {
        val isShouting = value == value.uppercase()
        val text = if (isShouting) {
            value.lowercase().split(' ').joinToString(" ") { word ->
                word.replaceFirstChar { it.titlecase() }
            }
        } else {
            value
        }
        return text.take(32)
    }

    /**
     * The merchant name is the most reliable signal, so it is checked first.
     * The full message is only a fallback, with bank boilerplate removed.
     */
    internal fun suggestCategory(message: String, merchant: String?, isCredit: Boolean = false): String {
        if (isCredit) return FinVaultRepository.OTHER_INCOME
        categoryFor(merchant)?.let { return it }
        val cleaned = categoryNoisePattern.replace(message, " ")
        return categoryRules.firstOrNull { it.pattern.containsMatchIn(cleaned) }?.categoryId
            ?: FinVaultRepository.GENERAL_EXPENSE
    }

    /** Category for a merchant / payee name, or null if nothing matches. */
    fun categoryFor(merchant: String?): String? {
        if (merchant.isNullOrBlank()) return null
        return categoryRules.firstOrNull { it.pattern.containsMatchIn(merchant) }?.categoryId
    }

    private val balancePattern = Regex(
        """(?i)\b(?:avl\.?|avail(?:able)?\.?|clr\.?|clear(?:ed)?|net|total|a/c)?\s*bal(?:ance)?\b[^0-9₹]{0,30}?(?:INR|Rs\.?|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)"""
    )

    /** "Avl Bal: Rs 12,345.00", "Available balance in your account is INR 12,345". */
    fun extractBalance(message: String): Long? =
        balancePattern.find(message)?.groupValues?.get(1)?.let(::toMinor)

    private val monthNames = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val numericDate = Regex("""(?<![0-9])([0-9]{1,2})[-/.]([0-9]{1,2})[-/.]([0-9]{2,4})(?![0-9])""")
    private val namedDate = Regex("""(?i)(?<![0-9])([0-9]{1,2})[-\s]?(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[-\s,]*([0-9]{2,4})(?![0-9])""")
    private val isoDate = Regex("""(?<![0-9])([0-9]{4})-([0-9]{2})-([0-9]{2})(?![0-9])""")

    /** First date in the message (Indian day-first order). */
    fun extractDate(message: String): LocalDate? {
        fun build(d: Int, m: Int, y: Int) = runCatching {
            localDateOf(if (y < 100) 2000 + y else y, m, d)
        }.getOrNull()
        val candidates = buildList {
            isoDate.findAll(message).forEach { add(it.range.first to build(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt())) }
            numericDate.findAll(message).forEach { add(it.range.first to build(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt())) }
            namedDate.findAll(message).forEach {
                add(it.range.first to build(it.groupValues[1].toInt(), monthNames.indexOf(it.groupValues[2].lowercase()) + 1, it.groupValues[3].toInt()))
            }
        }
        return candidates.filter { it.second != null }.minByOrNull { it.first }?.second
    }

    /** Confirms money already moved ("received", "paid", "debited"), so it isn't a reminder. */
    private val transactionDonePattern = Regex(
        """(?i)\b(received|credited|debited|has been paid|was paid|successful(?:ly)?|thank you for (?:your )?payment)\b"""
    )

    private val statementPattern = Regex(
        """(?i)(statement\b.{0,60}(generated|is ready|ready|has been sent|e-?mailed)|e-?statement|bill (?:is |has been )?generated|bill .{0,20}is ready)"""
    )
    /** "Rs 12,345.00" / "₹12,345", or a bare figure that clearly is money ("12,345.00", "12,345"). */
    private const val STATEMENT_AMOUNT =
        """(?:(?:INR|Rs\.?|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)|([0-9]{1,3}(?:,[0-9]{2,3})+(?:\.[0-9]{1,2})?|[0-9]+\.[0-9]{2})(?![0-9/-]))"""

    // Never inside "Minimum amount due" / "Min. Amt Due".
    private val totalDuePattern = Regex(
        """(?i)(?<!min\.\s|min\s|minimum\s)(?:total (?:amount |amt\.? |payment )?(?:due|payable)|total outstanding|total dues?|amount (?:due|payable)|amt\.? (?:due|payable)|bill amount|statement (?:balance|amount)|outstanding (?:amount|balance))\b[^0-9₹]{0,25}?""" + STATEMENT_AMOUNT
    )
    private val minDuePattern = Regex(
        """(?i)min(?:imum)?\.? (?:amount |amt\.? |payment )?due\b[^0-9₹]{0,20}?""" + STATEMENT_AMOUNT
    )
    private val dueDateKeyword = Regex(
        """(?i)(?:payment )?due (?:date|by|on)|pay(?:able)? (?:by|before|on or before)|due dt|is due"""
    )
    /** Reminder wording: "Payment of Rs X for your Credit Card XX12 is due on 05-Dec", "Card bill of INR X due by …". */
    private val reminderAmountPattern = Regex(
        """(?i)(?:bill|payment|dues?|outstanding)\s*(?:amount\s*)?(?:of|:|is)?\s*(?:INR|Rs\.?|₹)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)"""
    )
    private val statementDateKeyword = Regex(
        """(?i)statement (?:date|dt\.?)|(?:statement|bill) (?:is |has been )?generated on|statement (?:for the )?period.{0,25}?\bto\b|billing (?:date|cycle).{0,25}?\bto\b"""
    )

    private val periodStartKeyword = Regex("""(?i)(?:statement|billing)(?: for the)? (?:period|cycle)(?: from)?\W{0,3}""")
    private val periodEndKeyword = Regex("""(?i)(?:statement|billing)(?: for the)? (?:period|cycle).{0,30}?(?:\bto\b|\s[-–]\s?)""")
    private val creditLimitPattern = Regex(
        """(?i)(?:total )?credit (?:card )?limit\b(?! (?:is )?(?:low|exceed))[^0-9₹]{0,15}?""" + STATEMENT_AMOUNT
    )
    private val availableLimitPattern = Regex(
        """(?i)\b(?:avl|avbl|avail|available)\.? ?(?:credit |cr\.? )?(?:lmt|limit|bal(?:ance)?)\b[^0-9₹]{0,12}?""" + STATEMENT_AMOUNT
    )
    /** "Total amount due: NIL" / "no payment due": a bill with nothing to pay. */
    private val nilDuePattern = Regex(
        """(?i)(?:total (?:amount |amt\.? )?(?:due|payable)|amount due|outstanding)\W{0,5}(?:nil|zero)\b|no (?:payment|amount|dues?) (?:is )?(?:due|payable)"""
    )

    private fun isCreditCard(message: String): Boolean =
        !mealWalletPattern.containsMatchIn(message) &&
        !debitCardPattern.containsMatchIn(message) && (
                explicitCreditCardPattern.containsMatchIn(message) ||
                        creditCardPattern.containsMatchIn(message) ||
                        (cardPattern.containsMatchIn(message) &&
                                Regex("""(?i)\bspent\b""").containsMatchIn(message) &&
                                !Regex("""(?i)\b(a/?c|account)\b""").containsMatchIn(message)))
                || explicitCreditCardPattern.containsMatchIn(message)

    /** "Avl Lmt: Rs 1,23,456" in a credit card alert → (masked card, available limit). */
    fun parseAvailableLimit(body: String): Pair<String?, Long>? {
        val message = body.trim().replace(Regex("""\s+"""), " ")
        if (otpPattern.containsMatchIn(message) || !isCreditCard(message)) return null
        val available = amountOf(availableLimitPattern.find(message)) ?: return null
        val hint = maskedAccountPattern.find(message)?.let { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }
        return hint?.takeLast(4) to available
    }

    private fun amountOf(match: MatchResult?): Long? =
        match?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.let(::toMinor)

    private val monthWord = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?"
    private val dayMonthYear = Regex("""(?i)(?<![0-9])([0-9]{1,2})(?:st|nd|rd|th)?[\s\-/,']*$monthWord(?:[\s\-/,']*([0-9]{4}|[0-9]{2})(?![0-9:]))?""")
    private val monthDayYear = Regex("""(?i)\b$monthWord\s*([0-9]{1,2})(?:st|nd|rd|th)?(?![0-9])(?:,?\s*([0-9]{4}))?""")
    private val numericDayMonth = Regex("""(?<![0-9/.-])([0-9]{1,2})[-/.]([0-9]{1,2})(?:[-/.]([0-9]{4}|[0-9]{2}))?(?![0-9/-]|\.[0-9])""")
    private val moneyBefore = Regex("""(?i)(?:rs\.?|inr|₹)\s*[0-9,]*$""")
    private val isoDateNear = Regex("""(?<![0-9])([0-9]{4})-([0-9]{2})-([0-9]{2})(?![0-9])""")

    /**
     * The first date right after a keyword (within a few words), in any form banks use:
     * "05-12-26", "05/12", "05th Dec 2026", "Dec 05, 2026", "05 Dec". A missing year is
     * the one that puts the date nearest after [ref] (bills are about the coming weeks).
     */
    internal fun dateNear(text: String, ref: LocalDate): LocalDate? {
        val window = text.take(40)
        fun build(d: Int, m: Int, y: String?): LocalDate? {
            if (m !in 1..12 || d !in 1..31) return null
            if (!y.isNullOrEmpty()) {
                val year = y.toInt().let { if (it < 100) 2000 + it else it }
                return runCatching { localDateOf(year, m, d) }.getOrNull()
            }
            val guess = runCatching { localDateOf(ref.year, m, d) }.getOrNull() ?: return null
            return if (guess.isBefore(ref.minusMonths(2))) guess.plusYears(1) else guess
        }
        fun month(name: String) = monthNames.indexOf(name.lowercase().take(3)) + 1
        val found = buildList {
            isoDateNear.findAll(window).forEach { add(it.range.first to build(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1])) }
            dayMonthYear.findAll(window).forEach { add(it.range.first to build(it.groupValues[1].toInt(), month(it.groupValues[2]), it.groupValues[3])) }
            monthDayYear.findAll(window).forEach { add(it.range.first to build(it.groupValues[2].toInt(), month(it.groupValues[1]), it.groupValues[3])) }
            numericDayMonth.findAll(window)
                .filterNot { m -> moneyBefore.containsMatchIn(window.substring(maxOf(0, m.range.first - 6), m.range.first)) }
                .forEach { add(it.range.first to build(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3])) }
        }
        return found.filter { it.second != null }.minByOrNull { it.first }?.second
    }

    /** Credit card statement alert, or null if this isn't one. */
    fun parseStatement(body: String, receivedOn: LocalDate = today()): ParsedStatement? {
        val message = body.trim().replace(Regex("""\s+"""), " ")
        if (otpPattern.containsMatchIn(message)) return null
        val isCard = Regex("""(?i)\bcard\b""").containsMatchIn(message)
        val due = dueDateKeyword.findAll(message).firstNotNullOfOrNull { dateNear(message.substring(it.range.last + 1), receivedOn) }
        val statementTotal = amountOf(totalDuePattern.find(message))
        val reminderTotal = if (statementTotal == null && isCard && due != null && !transactionDonePattern.containsMatchIn(message)) {
            reminderAmountPattern.find(message)?.groupValues?.get(1)?.let(::toMinor)
        } else null
        val isStatementAlert = statementPattern.containsMatchIn(message)
        val nil = statementTotal == null && reminderTotal == null && isStatementAlert && nilDuePattern.containsMatchIn(message)
        val total = statementTotal ?: reminderTotal ?: if (nil) 0L else return null
        if (total < 0 || (total == 0L && !isStatementAlert)) return null
        if (!isStatementAlert && !isCard) return null
        val hint = maskedAccountPattern.find(message)?.let { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }
        val statementDate = statementDateKeyword.findAll(message)
            .firstNotNullOfOrNull { dateNear(message.substring(it.range.last + 1), receivedOn.minusMonths(1)) }
            ?.takeIf { d -> due == null || d.isBefore(due) }
        return ParsedStatement(
            cardHint = hint?.takeLast(4),
            totalDueMinor = total,
            minDueMinor = amountOf(minDuePattern.find(message)),
            dueDate = due,
            statementDate = statementDate,
            isReminder = statementTotal == null && !nil && !isStatementAlert,
            isStatementAlert = isStatementAlert,
            periodStart = periodStartKeyword.findAll(message)
                .firstNotNullOfOrNull { dateNear(message.substring(it.range.last + 1), receivedOn.minusMonths(2)) }
                ?.takeIf { d -> statementDate == null || d.isBefore(statementDate) },
            periodEnd = periodEndKeyword.findAll(message)
                .firstNotNullOfOrNull { dateNear(message.substring(it.range.last + 1), receivedOn.minusMonths(1)) }
                ?.takeIf { d -> due == null || d.isBefore(due) },
            creditLimitMinor = amountOf(creditLimitPattern.find(message)),
            availableLimitMinor = amountOf(availableLimitPattern.find(message))
        )
    }

    internal fun extractReference(message: String): String? {
        for (pattern in referencePatterns) {
            for (match in pattern.findAll(message)) {
                val ref = match.groupValues[1].uppercase()
                if (ref.count { it.isDigit() } >= 6) return ref
            }
        }
        return null
    }
}
