package com.finvault.app.reports

import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.invest.Zip
import kotlin.math.roundToLong

private fun String.xmlText() = replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
private val textNode = Regex("<t(?: [^>]*)?>([\\s\\S]*?)</t>")
private fun String.content() = textNode.findAll(this).joinToString("") { it.groupValues[1].xmlText() }

internal fun worksheet(bytes: ByteArray, sheet: Int): List<List<String>> {
    fun xml(path: String) = Zip.firstEntry(bytes, 12_000_000) { it == "xl/$path.xml" }?.decodeToString().orEmpty()
    val shared = Regex("<si>([\\s\\S]*?)</si>").findAll(xml("sharedStrings")).map { it.value.content() }.toList()
    val styles = xml("styles")
    val percentFormats = Regex("""<numFmt\b[^>]*numFmtId="(\d+)"[^>]*%""").findAll(styles).map { it.groupValues[1] }.toSet() + setOf("9", "10")
    val percent = Regex("""<xf\b[^>]*>""").findAll(styles.substringAfter("<cellXfs").substringBefore("</cellXfs>"))
        .map { Regex("""numFmtId="(\d+)"""").find(it.value)?.groupValues?.get(1) in percentFormats }.toList()
    val cells = Regex("""<c\b([^>]*?)(?:/>|>([\s\S]*?)</c>)""")
    val column = Regex("""\br="([A-Z]+)\d+"""")
    val style = Regex("""\bs="(\d+)"""")
    return Regex("""<row\b[^>]*>([\s\S]*?)</row>""").findAll(xml("worksheets/sheet$sheet")).map { row ->
        val data = mutableListOf<String>()
        for (cell in cells.findAll(row.value)) {
            val (attributes, body) = cell.destructured
            val letters = column.find(attributes)?.groupValues?.get(1) ?: continue
            val index = letters.fold(0) { n, c -> n * 26 + (c - 'A' + 1) } - 1
            if (index !in 0..127 || body.isEmpty()) continue
            while (data.size <= index) data.add("")
            val value = body.substringAfter("<v>", "").substringBefore("</v>")
            val format = style.find(attributes)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            data[index] = when {
                "t=\"s\"" in attributes -> shared.getOrNull(value.toIntOrNull() ?: -1).orEmpty()
                "t=\"inlineStr\"" in attributes -> body.content()
                percent.getOrNull(format) == true && value.toDoubleOrNull() != null -> (value.toDouble() * 100).toString()
                else -> value.xmlText()
            }
        }
        data
    }.toList()
}

internal fun Report.fund(rows: List<List<String>>): Report {
    val start = rows.indexOfFirst { it.column("isin", "isincode") >= 0 }
    require(start >= 0)
    val header = rows[start]
    val isin = header.column("isin", "isincode")
    val name = header.column("name", "nameofinstrument", "instrument", "security", "securityname", "nameofthesecurity", "nameofissuer", "nameoftheinstrument")
    val weight = header.column("%ofnav", "%tonav", "%ofnetassets", "%tonetassets", "%ofnetasset", "weight", "weight%", "%ofassets", "percentageofnav")
    val sector = header.column("sector", "industry", "industryrating", "industrysector")
    require(name >= 0 && weight >= 0)
    val code = Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]")
    var skipped = 0
    val parsed = rows.drop(start + 1).mapNotNull { row ->
        val id = row.cell(isin).uppercase()
        val ratio = row.cell(weight).removeSuffix("%").trim().toDoubleOrNull()
        if (!code.matches(id) || ratio == null || ratio !in 0.0..100.0 || row.cell(name).isEmpty()) {
            if (id.isNotEmpty() || ratio != null) skipped++
            null
        } else Allocation(id, row.cell(name), ratio, row.cell(sector))
    }
    require(parsed.sumOf { it.weight } in 0.001..101.0)
    val allocations = parsed.groupBy { it.isin }.values.map { group -> group.first().copy(weight = group.sumOf { it.weight }) }
    return copy(allocations = allocations.sortedByDescending { it.weight }, skipped = skipped)
}

internal fun Report.overlap(other: Report): Double? {
    if (day != other.day || allocations.isEmpty() || other.allocations.isEmpty()) return null
    val weights = other.allocations.associate { it.isin to it.weight }
    return allocations.sumOf { minOf(it.weight, weights[it.isin] ?: 0.0) }
}

internal data class Exposure(val isin: String, val name: String, val sector: String, val amount: Long, val via: String)
internal fun exposures(holdings: List<HoldingEntity>, disclosures: List<Report>): List<Exposure> {
    val byFund = disclosures.associateBy { it.subject }
    val sectors = disclosures.flatMap { it.allocations }.filter { it.sector.isNotBlank() }.associate { it.isin to it.sector }
    return holdings.filter { it.valueMinor > 0 }.flatMap { holding ->
        if (holding.assetType == "STOCK") listOf(Exposure(holding.isin, holding.name, sectors[holding.isin].orEmpty(), holding.valueMinor, "Direct"))
        else byFund[holding.id]?.allocations.orEmpty().map {
            Exposure(it.isin, it.name, sectors[it.isin].orEmpty(), (holding.valueMinor * it.weight / 100).roundToLong(), holding.name)
        }
    }
}
