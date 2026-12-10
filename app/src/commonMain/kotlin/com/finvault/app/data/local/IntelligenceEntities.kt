package com.finvault.app.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** A savings goal. [kind] is a [com.finvault.app.intelligence.GoalKind] name. */
@Entity(tableName = "goals")
data class GoalEntity(
    @PrimaryKey val id: String,
    val name: String,
    val kind: String,
    val targetMinor: Long,
    val targetDateMillis: Long?,
    val savedMinor: Long,
    val monthlyContributionMinor: Long,
    val createdAt: Long = com.finvault.app.platform.nowMillis()
)

/** What the user said about a detected pattern. [status]: CONFIRMED (keep tracking) or DISMISSED (hide). */
@Entity(tableName = "insight_feedback")
data class InsightFeedbackEntity(
    @PrimaryKey val insightKey: String,
    val status: String,
    val label: String?,
    val updatedAt: Long = com.finvault.app.platform.nowMillis()
) {
    companion object {
        const val CONFIRMED = "CONFIRMED"
        const val DISMISSED = "DISMISSED"
    }
}

/** One row (id = 1). Zero means "work it out from my history". */
@Entity(tableName = "intelligence_settings")
data class IntelligenceSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val expectedReturnBp: Int = 1100,
    val inflationBp: Int = 600,
    val withdrawalRateBp: Int = 400,
    val monthlyExpenseOverrideMinor: Long = 0,
    val monthlyInvestMinor: Long = 0
)

/** What the app predicted for a month, kept so the forecast can be checked against what happened. */
@Entity(tableName = "forecast_log")
data class ForecastLogEntity(
    @PrimaryKey val monthKey: String,
    val predictedMinor: Long,
    val lowMinor: Long,
    val highMinor: Long,
    val createdAt: Long = com.finvault.app.platform.nowMillis()
)

@Dao
interface IntelligenceDao {

    @Query("SELECT * FROM goals ORDER BY createdAt")
    fun observeGoals(): Flow<List<GoalEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGoal(goal: GoalEntity)

    @Query("DELETE FROM goals WHERE id = :id")
    suspend fun deleteGoal(id: String)

    @Query("SELECT * FROM insight_feedback")
    fun observeFeedback(): Flow<List<InsightFeedbackEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFeedback(feedback: InsightFeedbackEntity)

    @Query("DELETE FROM insight_feedback WHERE insightKey = :key")
    suspend fun deleteFeedback(key: String)

    @Query("SELECT * FROM intelligence_settings WHERE id = 1")
    fun observeSettings(): Flow<IntelligenceSettingsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSettings(settings: IntelligenceSettingsEntity)

    @Query("SELECT * FROM forecast_log ORDER BY monthKey")
    fun observeForecasts(): Flow<List<ForecastLogEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun logForecast(forecast: ForecastLogEntity)
}

/** An email already read at this [version] of the parser, so later syncs skip downloading it again. */
@Entity(tableName = "mail_seen")
data class MailSeenEntity(
    @PrimaryKey val id: String,
    val version: Int,
    val seenAt: Long = com.finvault.app.platform.nowMillis()
)

@Dao
interface MailSeenDao {
    @Query("SELECT id FROM mail_seen WHERE version = :version AND id IN (:ids)")
    suspend fun seen(ids: List<String>, version: Int): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markSeen(items: List<MailSeenEntity>)
}
