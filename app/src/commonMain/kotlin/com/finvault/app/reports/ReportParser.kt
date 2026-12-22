package com.finvault.app.reports

import com.finvault.app.platform.parseMinorUnits
import com.finvault.app.platform.pdfText
import com.finvault.app.sms.SmsParser
import kotlinx.datetime.LocalDate
import kotlin.math.abs

private val datePattern = Regex("""\b(?:\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[-/. ](?:\d{1,2}|[A-Za-z]{3,9})[-/. ](?:\d{4}|\d{2}))\b""")
private val months = "jan feb mar apr may jun jul aug sep oct nov dec".split(' ')
private fun date(text: String): String? = runCatching {
    val (first, mid, last) = datePattern.find(text)!!.value.split('-', '/', '.', ' ')
    val month = mid.toIntOrNull() ?: (months.indexOf(mid.take(3).lowercase()) + 1)
    if (first.length == 4) LocalDate(first.toInt(), month, last.toInt())
    else LocalDate(if (last.length == 2) 2000 + last.toInt() else last.toInt(), month, first.toInt())
}.getOrNull()?.toString()

private val direction = Regex("""(?i)\s*(cr|dr|debit|credit)\.?$""")
private fun money(text: String): Long? {
    val raw = text.replace(Regex("(?i)₹|INR|Rs\\.?|,"), "").trim()
    val amount = parseMinorUnits(raw.replace(direction, "").trim()) ?: return null
    return when (direction.find(raw)?.groupValues?.get(1)?.lowercase()) {
        "dr", "debit" -> -abs(amount)
        "cr", "credit" -> abs(amount)
        else -> amount
    }
}

private fun splitRow(line: String, separator: Char): List<String> = buildList {
    var quoted = false
    val field = StringBuilder()
    for (ch in line) when {
        ch == '"' -> quoted = !quoted
        ch == separator && !quoted -> { add(field.toString().trim()); field.clear() }
        else -> field.append(ch)
    }
    if (!quoted) add(field.toString().trim()) else clear()
}

internal fun List<String>.column(vararg keys: String) = indexOfFirst { cell ->
    cell.lowercase().replace(Regex("[^a-z%]"), "") in keys
}
internal fun List<String>.cell(index: Int) = getOrNull(index).orEmpty().trim()

internal fun Report.parse(bytes: ByteArray, password: String, sheet: Int = 1): Report {
    LocalDate.parse(day)
    require(subject.isNotBlank() && name.isNotBlank())
    require(bytes.size in 1..20_000_000)
    val header = bytes.decodeToString(0, minOf(4, bytes.size))
    if (header.startsWith("PK")) {
        require(kind == ReportKind.FUND)
        return fund(worksheet(bytes, sheet))
    }
    val text = if (header == "%PDF") pdfText(bytes, password) else bytes.decodeToString().removePrefix("\uFEFF")
    return parseText(text)
}

internal fun Report.parseText(text: String): Report {
    if (kind !in listOf(ReportKind.BANK, ReportKind.CARD, ReportKind.FUND)) return fields(text)
    val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    val separator = listOf('\t',';',',').maxBy { sep -> lines.take(50).count { it.count { c -> c == sep } >= 2 } }
    val rows = lines.map { splitRow(it, separator) }
    if (kind == ReportKind.FUND) return fund(rows)
    val start = rows.indexOfFirst { it.dateColumn() >= 0 && it.size >= 3 }
    var skipped = 0
    val entries = if (start >= 0) {
        val columns = StatementColumns(rows[start])
        rows.drop(start + 1).filter { it.dateColumn() < 0 }.mapNotNull { row ->
            columns.read(row, kind)?.takeIf { it.day <= day } ?: run { skipped++; null }
        }
    } else lines.filter { datePattern.containsMatchIn(it) }.mapNotNull { line ->
        printedLine(line, kind)?.takeIf { it.day <= day } ?: run { skipped++; null }
    }
    require(entries.isNotEmpty())
    val statement = copy(entries = entries, skipped = skipped)
    if (kind != ReportKind.CARD) return statement
    val bill = SmsParser.parseStatement(text.take(6000), LocalDate.parse(day)) ?: return statement
    return statement.copy(amounts = buildMap {
        put("Statement due", bill.totalDueMinor)
        bill.minDueMinor?.let { put("Minimum due", it) }
        bill.creditLimitMinor?.let { put("Limit", it) }
    }, values = buildMap {
        bill.dueDate?.let { put("Due", it.toString()) }
        bill.statementDate?.let { put("Statement date", it.toString()) }
    })
}

private fun List<String>.dateColumn() = column("date", "txndate", "transactiondate", "postingdate", "trandate")
private class StatementColumns(header: List<String>) {
    val width = header.size
    val day = header.dateColumn()
    val description = header.column("description", "particulars", "narration", "transactiondetails", "remarks", "merchant")
    val debit = header.column("withdrawal", "withdrawalamt", "withdrawalamtdr", "withdrawalamount", "debit", "debitamount", "dr")
    val credit = header.column("deposit", "depositamt", "depositamtcr", "depositamount", "credit", "creditamount", "cr")
    val amount = header.column("amount", "amountinr", "amountrs", "transactionamount", "signedamount")
    val type = header.column("type", "debitcreditindicator", "drcr", "crdr", "debitcredit", "transactiontype")
    val ref = header.column("reference", "ref", "utr", "refno", "referenceno", "chqrefno", "transactionid")
    val balance = header.column("balance", "closingbalance", "runningbalance")

    fun read(row: List<String>, kind: ReportKind): StatementLine? {
        val raw = row.cell(amount)
        if (row.size != width) return null
        val marker = row.cell(type).lowercase().trimEnd('.')
        val delta = if (debit >= 0 || credit >= 0) {
            fun part(column: Int) = row.cell(column).let { if (it in listOf("", "-")) 0L else money(it) }
            val out = part(debit) ?: return null
            val incoming = part(credit) ?: return null
            if (out != 0L && incoming != 0L) return null
            abs(incoming) - abs(out)
        } else {
            val value = money(raw) ?: return null
            when {
                marker in listOf("dr", "debit", "d") -> -abs(value)
                marker in listOf("cr", "credit", "c") -> abs(value)
                direction.containsMatchIn(raw) -> value
                type >= 0 && marker.isNotEmpty() -> return null
                kind == ReportKind.CARD -> -abs(value)
                else -> value
            }
        }
        if (delta == 0L || row.cell(description).isBlank()) return null
        return StatementLine(date(row.cell(day)) ?: return null, row.cell(description), delta,
            row.cell(ref).takeUnless { it.isBlank() || it == "-" }, money(row.cell(balance)))
    }
}

// Text PDFs lose empty debit/credit columns. Require explicit direction for bank rows.
private val printed = Regex("""(?i)^(.+?)\s+(?:₹|INR|Rs\.?)?\s*([+-]?[\d,]+\.\d{2})\s*(CR|DR)?(?:\s+([+-]?[\d,]+\.\d{2}))?$""")
private fun printedLine(line: String, kind: ReportKind): StatementLine? {
    val prefix = datePattern.find(line)?.takeIf { it.range.first == 0 } ?: return null
    val (title, raw, sign, balance) = printed.matchEntire(line.substring(prefix.range.last + 1).trim())?.destructured ?: return null
    if (Regex("""\d+\.\d{2}$""").containsMatchIn(title)) return null
    val amount = money("$raw $sign") ?: return null
    if (kind == ReportKind.BANK && sign.isBlank() && raw.first() !in "+-") return null
    val delta = if (kind == ReportKind.CARD && sign.isBlank()) -abs(amount) else amount
    return StatementLine(date(prefix.value) ?: return null, title, delta, balance = money(balance)).takeIf { delta != 0L }
}

private fun labels(kind: ReportKind): Map<String, String> = when (kind) {
    ReportKind.CREDIT -> mapOf("Score" to "(?:cibil|experian|equifax|crif|credit)? *score", "Limit" to "(?:total )?credit limit|sanctioned limit", "Outstanding" to "(?:total )?(?:outstanding(?: balance)?|current balance)", "Overdue" to "(?:total )?(?:amount overdue|overdue amount)", "Enquiries" to "(?:total )?enquiries", "EMI" to "(?:total )?emi(?: amount)?")
    ReportKind.TAX -> mapOf("Taxable income" to "(?:total )?taxable income|total income", "Gross salary" to "gross salary", "TDS" to "(?:total )?(?:tds|tax deducted(?: at source)?)", "Interest" to "(?:total )?interest(?: paid| credited| income)?", "Tax payable" to "(?:net )?tax payable")
    ReportKind.POLICY -> mapOf("Premium" to "(?:annual |total |net )?premium(?: amount)?", "Cover" to "sum (?:insured|assured)", "Expiry" to "(?:policy )?expiry(?: date)?|valid until", "Renewal" to "renewal date|next premium due date")
    ReportKind.SALARY -> mapOf("Gross pay" to "gross (?:pay|earnings|salary)", "Net pay" to "net (?:pay|salary)|take home pay", "Deductions" to "total deductions", "Reimbursements" to "(?:total )?reimbursements?", "TDS" to "tds|income tax")
    ReportKind.LOAN -> mapOf("Principal" to "(?:principal outstanding|outstanding principal)", "Interest rate" to "rate of interest|interest rate", "EMI" to "emi(?: amount)?|monthly instalment", "Interest paid" to "(?:total )?interest paid")
    ReportKind.POWER -> mapOf("Units" to "units consumed|consumption", "Bill" to "(?:total )?(?:amount payable|bill amount|amount due)", "Due" to "(?:payment )?due date")
    ReportKind.INVOICE -> mapOf("Total" to "(?:grand |invoice )?total(?: amount)?|amount paid", "Warranty" to "warranty (?:valid until|expires|end date|expiry(?: date)?)")
    ReportKind.MARKET -> mapOf("Repo rate" to "(?:policy )?repo rate", "Inflation" to "inflation(?: rate)?", "Deposit rate" to "deposit rate", "Dividend per share" to "dividend per share", "Split" to "(?:stock )?split ratio")
    else -> emptyMap()
}

private fun Report.fields(text: String): Report {
    val amounts = mutableMapOf<String, Long>()
    val values = mutableMapOf<String, String>()
    var skipped = 0
    for ((key, pattern) in labels(kind)) {
        val matches = Regex("""(?im)(?:^|\t| {2,})[ \t"]*(?:$pattern)[ \t"=:,]*(?:(?:\(?INR\)?|Rs\.?|₹)[ \t:]*)?([^\r\n]+)""").findAll(text).toList()
        if (matches.isEmpty()) continue
        if (matches.size > 1) { skipped += matches.size; continue }
        val raw = matches.single().groupValues[1].trim(' ', '"')
        val number = Regex("""^[+-]?\d[\d,]*(?:\.\d+)?""").find(raw)?.value?.trimEnd(',')
        val value = when (key) {
            "Due", "Renewal", "Expiry", "Warranty" -> date(raw)
            "Split" -> Regex("""^\d+\s*:\s*\d+""").find(raw)?.value
            "Score" -> number?.toIntOrNull()?.takeIf { it in 300..900 }?.toString()
            "Enquiries", "Units" -> number
            "Repo rate", "Interest rate", "Deposit rate", "Inflation" -> number?.let { "$it%" }
            else -> {
                val amount = number?.let(::money)
                if (amount != null) amounts[key] = amount
                null
            }
        }
        if (value != null) values[key] = value else if (key !in amounts) skipped++
    }
    require(amounts.isNotEmpty() || values.isNotEmpty())
    return copy(amounts = amounts, values = values, skipped = skipped)
}
