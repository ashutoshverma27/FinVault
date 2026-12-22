package com.finvault.app.reports

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.finvault.app.platform.nowMillis
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class ReportKind(val label: String, val hint: String) {
    BANK("Bank statement", "Date, description, debit and credit columns, or a signed amount. Include reference and balance when available."),
    CARD("Card statement", "Date, description and amount. Mark repayments and refunds CR. Select the matching card."),
    FUND("Fund holdings", "Select a fund and the disclosure date. Use an AMC worksheet or CSV with ISIN, security name and % of NAV."),
    CREDIT("Credit report", "Bureau score, sanctioned limits, balances, overdue amounts and enquiries. Use the report date."),
    TAX("Income and tax", "Form 16, AIS, 26AS or an interest certificate with labelled totals. Use the financial year end and a distinct name per source."),
    POLICY("Insurance", "Policy schedule with premium, sum insured and renewal or expiry date."),
    SALARY("Payslip", "Gross pay, deductions, reimbursements and take-home pay. Use the pay date."),
    LOAN("Loan statement", "Outstanding principal, interest rate, instalment and interest paid."),
    POWER("Electricity bill", "Units consumed, amount payable and due date."),
    INVOICE("Purchase receipt", "Total and warranty dates. Use the product name and purchase date."),
    MARKET("Rates and dividends", "Labelled repo rate, inflation rate, deposit rate, dividend per share or split ratio. Use the publication date.")
}

@Serializable
data class StatementLine(
    val day: String,
    val description: String,
    val delta: Long,
    val reference: String? = null,
    val balance: Long? = null
)

@Serializable
data class Allocation(val isin: String, val name: String, val weight: Double, val sector: String = "")

@Serializable
data class Report(
    val kind: ReportKind,
    val subject: String,
    val day: String,
    val name: String,
    val entries: List<StatementLine> = emptyList(),
    val allocations: List<Allocation> = emptyList(),
    val amounts: Map<String, Long> = emptyMap(),
    val values: Map<String, String> = emptyMap(),
    val skipped: Int = 0,
    val initialMatches: Int? = null,
    val initialEligible: Int? = null,
    val initialBalanceGap: Long? = null
) {
    val id get() = "${kind.name}/$day/$subject"
    fun stored() = StoredReport(id, Json.encodeToString(this))
}

@Entity(tableName = "personal_reports")
data class StoredReport(@PrimaryKey val id: String, val data: String, val importedAt: Long = nowMillis()) {
    fun read(): Report = Json.decodeFromString(data)
}

@Dao
interface ReportDao {
    @Query("SELECT * FROM personal_reports ORDER BY importedAt DESC")
    fun observe(): Flow<List<StoredReport>>

    // A retry must not replace the benchmark captured before the first correction.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun save(report: StoredReport): Long

    @Query("DELETE FROM personal_reports WHERE id = :id")
    suspend fun delete(id: String)
}
