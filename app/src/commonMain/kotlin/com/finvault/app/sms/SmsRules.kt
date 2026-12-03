package com.finvault.app.sms

import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.platform.Platform

object SmsRules {

    /**
     * Banks, card issuers and wallets send from alphanumeric headers
     * (e.g. "VM-HDFCBK") or short codes. A full mobile number is a person,
     * whose "I paid 500" messages should not become ledger candidates.
     */
    fun isPersonalNumber(sender: String): Boolean {
        val digits = sender.filter { it.isDigit() }
        val hasLetters = sender.any { it.isLetter() }
        return !hasLetters && digits.length >= 10
    }

    /**
     * Re-runs the current parser on messages still waiting for review.
     * Messages the parser now rejects (promotions, OTPs, reminders, personal
     * chats) are dismissed; the rest get refreshed suggestions.
     */
    suspend fun reclassifyPending(database: FinVaultDatabase): Int {
        val dao = database.smsObservationDao()
        var dismissed = 0

        dao.getAllPending().forEach { item ->
            val plain = Platform.hooks.decryptSms(item.body)
            val parsed = if (isPersonalNumber(item.sender)) null else SmsParser.parse(plain)

            if (parsed == null) {
                dao.updateStatus(item.id, "IGNORED")
                dismissed++
            } else {
                dao.updateSuggestion(
                    id = item.id,
                    amountMinor = parsed.amountMinor,
                    type = parsed.suggestedType,
                    title = parsed.title,
                    confidence = parsed.confidence,
                    reviewNote = parsed.reviewNote,
                    manualOnly = parsed.manualOnly
                )
            }
        }

        return dismissed
    }
}
