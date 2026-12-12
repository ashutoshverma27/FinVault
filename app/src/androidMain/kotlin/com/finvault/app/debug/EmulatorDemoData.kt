package com.finvault.app.debug

import android.content.Context
import android.os.Build
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.data.local.HoldingEntity
import com.finvault.app.data.repository.FinVaultRepository
import com.finvault.app.domain.ledger.TransactionCommand
import kotlinx.coroutines.flow.first
import java.time.YearMonth
import java.time.ZoneId
import java.time.LocalDate

/** Seeds clearly labeled sample data only on a debuggable Android emulator with an empty ledger. */
object EmulatorDemoData {

    suspend fun seedIfEmpty(context: Context): Int {
        val emulator = Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
                Build.MODEL.contains("sdk_gphone", ignoreCase = true) ||
                Build.HARDWARE.contains("ranchu", ignoreCase = true)
        val debuggable = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!emulator || !debuggable) return 0
        val demoPrefs = context.getSharedPreferences("emulator_demo_data", Context.MODE_PRIVATE)
        if (demoPrefs.getBoolean("seeded_or_skipped", false)) return 0

        val database = FinVaultDatabase.getInstance()
        val repository = FinVaultRepository(database)
        repository.seedDefaults()
        if (repository.observeTransactions().first().isNotEmpty() ||
            database.smsObservationDao().getAllPending().isNotEmpty()
        ) {
            demoPrefs.edit().putBoolean("seeded_or_skipped", true).apply()
            return 0
        }

        val today = LocalDate.now()
        val currentMonth = YearMonth.from(today)
        fun at(month: YearMonth, day: Int, hour: Int): Long {
            val lastDay = if (month == currentMonth) today.dayOfMonth else month.lengthOfMonth()
            return month.atDay(day.coerceAtMost(lastDay)).atTime(hour, 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }

        var created = 0
        for (monthsAgo in 5 downTo 0) {
            val month = currentMonth.minusMonths(monthsAgo.toLong())
            val salary = 112_000L + (5 - monthsAgo) * 1_000L
            val monthExpenses = listOf(
                Triple("Demo: Rent", 30_000L, FinVaultRepository.HOUSING_EXPENSE),
                Triple("Demo: Groceries", 9_200L + (monthsAgo % 3) * 450L, FinVaultRepository.FOOD_EXPENSE),
                Triple("Demo: Transport", 4_300L + (monthsAgo % 2) * 300L, FinVaultRepository.TRANSPORT_EXPENSE),
                Triple("Demo: Utilities", 3_600L + (monthsAgo % 2) * 250L, FinVaultRepository.BILLS_EXPENSE),
                Triple("Demo: Dining", 4_800L + (monthsAgo % 3) * 350L, FinVaultRepository.FOOD_EXPENSE),
                Triple("Demo: Shopping", 5_200L + (monthsAgo % 4) * 500L, FinVaultRepository.SHOPPING_EXPENSE)
            )
            repository.record(
                TransactionCommand(
                    title = "Demo: Salary", amountMinor = salary * 100,
                    type = TransactionCommand.Type.INCOME,
                    toAccountId = FinVaultRepository.BANK,
                    categoryAccountId = FinVaultRepository.SALARY_INCOME,
                    note = "Sample emulator data", occurredAt = at(month, 1, 9)
                )
            )
            created++

            monthExpenses.forEachIndexed { index, (title, rupees, category) ->
                repository.record(
                    TransactionCommand(
                        title = title, amountMinor = rupees * 100,
                        type = TransactionCommand.Type.EXPENSE,
                        fromAccountId = FinVaultRepository.BANK,
                        categoryAccountId = category,
                        note = "Sample emulator data", occurredAt = at(month, 3 + index * 3, 12)
                    )
                )
                created++
            }

            repository.record(
                TransactionCommand(
                    title = "Demo: Monthly investment", amountMinor = 12_000L * 100,
                    type = TransactionCommand.Type.TRANSFER,
                    fromAccountId = FinVaultRepository.BANK,
                    toAccountId = FinVaultRepository.INVESTMENTS,
                    note = "Sample emulator data", occurredAt = at(month, 24, 10)
                )
            )
            created++

            repository.record(
                TransactionCommand(
                    title = "Demo: Card purchase", amountMinor = (2_400L + monthsAgo * 100L) * 100,
                    type = TransactionCommand.Type.EXPENSE,
                    fromAccountId = FinVaultRepository.CREDIT_CARD,
                    categoryAccountId = FinVaultRepository.ENTERTAINMENT_EXPENSE,
                    note = "Sample emulator data", occurredAt = at(month, 18, 17)
                )
            )
            created++
        }

        database.holdingDao().upsertAll(
            listOf(
                HoldingEntity(
                    id = "MF_DEMO_INDEX_01", isin = "DEMO00000001",
                    name = "Demo Nifty Index Fund", assetType = "MF",
                    units = 900.0, price = 100.0, priceDate = today.toString(),
                    source = "Demo", updatedAt = System.currentTimeMillis()
                )
            )
        )
        demoPrefs.edit().putBoolean("seeded_or_skipped", true).apply()
        return created
    }
}
