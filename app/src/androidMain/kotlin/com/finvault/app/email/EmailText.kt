package com.finvault.app.email

import java.util.Locale

/** Turns a bank alert email into SMS-like text the SMS parser understands. */
object EmailText {

    private val tag = Regex("""(?is)<(script|style)[^>]*>.*?</\1>|<[^>]+>""")
    private val entity = mapOf("&nbsp;" to " ", "&amp;" to "&", "&#8377;" to "₹", "&rupee;" to "₹", "&lt;" to "<", "&gt;" to ">", "&#39;" to "'", "&quot;" to "\"")

    /** Footer / safety boilerplate that would trip the OTP or promotion filters. */
    private val noise = Regex(
        """(?i)(otp|one time password|never share|do not share|password|pin\b|offer|cashback|apply now|click here|unsubscribe|download|disclaimer|this is a system generated|do not reply|privacy)"""
    )

    /** Bill facts: never dropped as noise, even next to "offer" / "download your statement". */
    private val billFact = Regex(
        """(?i)(total (?:amount |amt\.? )?(?:due|payable)|min(?:imum)?\.? (?:amount |amt\.? )?due|amount (?:due|payable)|payment due date|due (?:date|by|on)|statement (?:date|period|balance)|billing (?:period|cycle)|credit limit|available (?:credit )?limit)"""
    )

    private val numericEntity = Regex("""&#(x?)([0-9a-fA-F]+);""")
    private val moneyOrVerb = Regex(
        """(?i)(₹|\bINR\b|\bRs\.?\s*\d|debited|credited|spent|refund|reversed|withdrawn|received|sent|paid|processed)"""
    )

    /** Numbered bank-email rows such as "2. Amount : Rs. 15.00" or a table label "Payee Name". */
    private val paymentFact = Regex(
        """(?i)(processed|payee(?:\s*name)?|beneficiary|channel|debit\s+account|account\s+(?:number|no\.?)|transaction\s+status|\bupi\b)"""
    )
    private val numberedItem = Regex("""^\d{1,2}\.\s+\S""")

    /** Reference labels and the value on the next line, which banks often split across rows. */
    private val refFact = Regex(
        """(?i)(reference(?:\s*(?:number|no\.?|id))?|ref(?:erence)?\s*(?:no|number|id)|rrn|utr|upi\s*(?:ref|transaction)|txn\s*id|transaction\s*id|um\s*(?:no\.?|number))"""
    )
    private val refValue = Regex("""^[A-Z0-9]{6,40}$""", RegexOption.IGNORE_CASE)

    private val blockTag = Regex("""(?i)<\s*(br|/p|/div|/tr|/li|/td|/h[1-6]|/table)\b[^>]*>""")

    fun htmlToText(html: String): String {
        var text = blockTag.replace(html, "\n")
        text = tag.replace(text, " ")
        entity.forEach { (k, v) -> text = text.replace(k, v, ignoreCase = true) }
        text = numericEntity.replace(text) { m ->
            val code = m.groupValues[2].toIntOrNull(if (m.groupValues[1].isNotEmpty()) 16 else 10)
            code?.let { String(Character.toChars(it)) } ?: " "
        }
        return text
    }

    /**
     * The sentences that describe the transaction (plus one either side for
     * the account / reference), without headers, footers and safety text.
     */
    fun clean(subject: String, body: String): String {
        // Split on line / block breaks first, then sentences, so page headers and
        // navigation links don't get glued to the transaction sentence.
        val sentences = body
            .replace('\u00A0', ' ')
            .split('\n', '\r', '|')
            .flatMap { line ->
                val normalized = line.replace(Regex("""\s+"""), " ").trim()
                // "1. Payee Name" is a list row, not the end of a sentence.
                if (numberedItem.containsMatchIn(normalized)) listOf(normalized)
                else normalized.split(Regex("""(?<=[.!?;])\s+(?=[A-Za-z₹])"""))
            }
            .map { it.trim() }
            .filter { it.isNotEmpty() && (billFact.containsMatchIn(it) || paymentFact.containsMatchIn(it) || !noise.containsMatchIn(it)) }
        val hits = sentences.indices.filter {
            moneyOrVerb.containsMatchIn(sentences[it]) || billFact.containsMatchIn(sentences[it]) ||
                    refFact.containsMatchIn(sentences[it]) || paymentFact.containsMatchIn(sentences[it])
        }
        val keep = if (hits.isEmpty()) sentences.indices.toMutableSet()
        else hits.flatMap { listOf(it - 1, it, it + 1) }.filter { it in sentences.indices }.toMutableSet()
        sentences.indices.forEach { i ->
            if (refFact.containsMatchIn(sentences[i]) || refValue.matches(sentences[i])) keep += i
            if (i > 0 && refFact.containsMatchIn(sentences[i - 1]) && sentences[i].any { it.isDigit() }) keep += i
        }
        val text = keep.sorted().joinToString(" ") { sentences[it] }
        val cleanSubject = subject.takeUnless { noise.containsMatchIn(it) }.orEmpty()
        return "$cleanSubject. $text".trim().take(1500)
    }

    /**
     * Some banks send a plain stub such as "Please view this email in HTML"
     * and put the real debit only in the HTML part.
     */
    fun preferredBody(subject: String, plain: String, html: String, snippet: String): String {
        val plainText = plain.trim()
        val htmlText = html.trim()
        if (plainText.isNotEmpty() && com.finvault.app.sms.SmsParser.parse(clean(subject, plainText)) != null) {
            return plainText
        }
        if (htmlText.isNotEmpty() && com.finvault.app.sms.SmsParser.parse(clean(subject, htmlText)) != null) {
            return htmlText
        }
        return plainText.ifBlank { htmlText.ifBlank { snippet } }
    }

    /** "HDFC Bank InstaAlerts <alerts@hdfcbank.net>" -> "EMAIL:hdfcbank.net" */
    fun sender(fromHeader: String): String {
        val address = Regex("""<([^>]+)>""").find(fromHeader)?.groupValues?.get(1) ?: fromHeader
        val domain = address.substringAfter('@').trim().lowercase(Locale.ROOT)
            .removePrefix("mail.").removePrefix("email.").removePrefix("alerts.")
        return "$PREFIX$domain"
    }

    const val PREFIX = "EMAIL:"
}
