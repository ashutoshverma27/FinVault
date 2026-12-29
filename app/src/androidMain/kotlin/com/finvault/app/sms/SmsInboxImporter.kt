
package com.finvault.app.sms

import android.content.Context
import com.finvault.app.data.local.withTransaction
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.SmsObservationEntity
import java.security.MessageDigest
import java.util.Locale

object SmsIngestion {

    /**
     * The live receiver and the inbox scan can report the same SMS with
     * timestamps that differ by seconds or minutes (network vs. device
     * clock). Messages with identical text inside this window are treated
     * as the same message.
     */
    private const val DUPLICATE_WINDOW_MILLIS = 30 * 60_000L

    fun isPersonalNumber(sender: String): Boolean = SmsRules.isPersonalNumber(sender)

    fun buildObservation(
        sender: String,
        body: String,
        receivedAt: Long
    ): SmsObservationEntity? {

        if (isPersonalNumber(sender)) return null

        val parsed = SmsParser.parse(body) ?: return null

        val normalizedSender = sender.trim().lowercase(Locale.ROOT)
        val normalizedBody = normalizeBody(body)

        // Keep the original, unencrypted text in the fingerprint.
        // This makes live SMS and historical import deduplicate.
        val canonical =
            "$normalizedSender|${receivedAt / 60_000L}|$normalizedBody"

        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        return SmsObservationEntity(
            id = fingerprint,
            sender = sender.take(100),
            body = SmsBodyCrypto.encrypt(body.take(3000)),
            receivedAt = receivedAt,
            suggestedAmountMinor = parsed.amountMinor,
            suggestedType = parsed.suggestedType,
            suggestedTitle = parsed.title,
            confidence = parsed.confidence,
            reviewNote = parsed.reviewNote,
            manualOnly = parsed.manualOnly,
            status = "NEEDS_REVIEW"
        )
    }

    /**
     * Inserts the observation unless the same message (same text, close
     * timestamp) is already stored in any status. Returns true if inserted.
     */
    suspend fun insertIfNew(
        database: FinVaultDatabase,
        observation: SmsObservationEntity,
        plainBody: String
    ): Boolean = database.withTransaction {
        val dao = database.smsObservationDao()
        val normalized = normalizeBody(plainBody)

        val email = observation.sender.startsWith("EMAIL:")
        val duplicate = dao.findNearby(
            fromMillis = observation.receivedAt - DUPLICATE_WINDOW_MILLIS,
            toMillis = observation.receivedAt + DUPLICATE_WINDOW_MILLIS,
            amountMinor = observation.suggestedAmountMinor
        ).any { existing ->
            existing.id == observation.id ||
                    (existing.sender.startsWith("EMAIL:") == email &&
                            normalizeBody(SmsBodyCrypto.decrypt(existing.body)) == normalized)
        }

        !duplicate && dao.insert(observation) != -1L
    }

    suspend fun storeIncoming(
        context: Context,
        sender: String,
        body: String,
        receivedAt: Long
    ) {
        if (!com.finvault.app.finance.Activation.isChosen()) return
        if (receivedAt < com.finvault.app.finance.Activation.firstLaunchMillis()) return
        val database = FinVaultDatabase.getInstance()
        val observation = buildObservation(sender, body, receivedAt)
        com.finvault.app.data.repository.FinVaultRepository(database)
            .captureStatement(sender, body, receivedAt, isTransaction = observation != null)
        if (observation == null) return
        if (insertIfNew(database, observation, body)) {
            com.finvault.app.data.repository.FinVaultRepository(database).autoPostSms(observation)
        }
    }

    suspend fun reclassifyPending(database: FinVaultDatabase): Int = SmsRules.reclassifyPending(database)

    private fun normalizeBody(body: String): String =
        body.trim()
            .replace(Regex("""\s+"""), " ")
            .lowercase(Locale.ROOT)
}

object SmsInboxImporter {

    fun enqueueFullImport(context: Context) {
        SmsImportScheduler.startOrResume(context)
    }
}
