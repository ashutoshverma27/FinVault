package com.finvault.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.finvault.app.data.repository.FinVaultRepository

@Entity(tableName = "wealth_snapshots")
data class WealthSnapshot(
    @PrimaryKey val day: String,
    val cash: Long,
    val investments: Long,
    val marketValued: Boolean,
    val epf: Long,
    val cards: Long,
    val loans: Long
) {
    @get:Ignore val netWorth: Long get() = cash + investments + epf - cards - loans
}

data class WealthChange(val previous: WealthSnapshot, val latest: WealthSnapshot)

fun List<AccountBalance>.withCardDues(health: Map<String, AccountHealth>) = map { balance ->
    val due = health[balance.accountId]?.dueNowMinor
    if (balance.accountType == "LIABILITY" && due != null) balance.copy(balanceMinor = due) else balance
}

/** Balances include the current card dues calculated by accountHealth. */
fun wealthSnapshot(day: String, balances: List<AccountBalance>, holdings: Long, epf: Long): WealthSnapshot {
    val owned = balances.filter { it.isOwned }
    val invested = owned.firstOrNull { it.accountId == FinVaultRepository.INVESTMENTS }?.balanceMinor ?: 0L
    val cash = owned.filter { it.accountType == "ASSET" && it.accountId != FinVaultRepository.INVESTMENTS }
        .sumOf { it.balanceMinor }
    val (loans, cards) = owned.filter { it.accountType == "LIABILITY" }.partition { it.accountId.startsWith("loan_") }
    return WealthSnapshot(day, cash, holdings.takeIf { it > 0 } ?: invested, holdings > 0, epf,
        cards.sumOf { it.balanceMinor }, loans.sumOf { it.balanceMinor })
}

@Dao
interface WealthSnapshotDao {
    @Upsert suspend fun save(snapshot: WealthSnapshot)

    @Query("SELECT * FROM wealth_snapshots WHERE day < :day ORDER BY day DESC LIMIT 1")
    suspend fun previous(day: String): WealthSnapshot?
}
