package com.finvault.app.backup

import androidx.room.useReaderConnection
import com.finvault.app.data.local.FinVaultDatabase
import com.finvault.app.platform.Platform
import com.finvault.app.platform.keyValueStore
import com.finvault.app.platform.nowMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Which one-time Home card to show: "Restore local backup?" on an empty install,
 * "Keep a local backup" once there is data and backup isn't on. Nothing otherwise.
 */
object LocalBackup {
    enum class Offer { NONE, RESTORE, SETUP }

    private val prefs by lazy { keyValueStore("local_backup_offer") }
    private val _offer = MutableStateFlow(Offer.NONE)
    val offer: StateFlow<Offer> = _offer

    suspend fun refresh() {
        val hooks = Platform.hooks
        if (!hooks.localBackupSupported()) { _offer.value = Offer.NONE; return }
        val hasData = FinVaultDatabase.getInstance().useReaderConnection { c ->
            c.usePrepared(
                "SELECT (SELECT COUNT(*) FROM journal_entries) + (SELECT COUNT(*) FROM holdings) + (SELECT COUNT(*) FROM cards) + (SELECT COUNT(*) FROM personal_reports)"
            ) { it.step(); it.getLong(0) } > 0
        }
        if (hasData) prefs.putInt(RESTORE_DONE, 1)
        _offer.value = when {
            !hasData && prefs.getInt(RESTORE_DONE, 0) == 0 -> Offer.RESTORE
            hasData && !hooks.localBackupEnabled() && nowMillis() >= prefs.getLong(SNOOZE_UNTIL, 0L) -> Offer.SETUP
            else -> Offer.NONE
        }
    }

    fun startFresh() {
        prefs.putInt(RESTORE_DONE, 1)
        _offer.value = Offer.NONE
    }

    fun later() {
        prefs.putLong(SNOOZE_UNTIL, nowMillis() + 7L * 24 * 60 * 60 * 1000)
        _offer.value = Offer.NONE
    }

    suspend fun enable(password: String): Result<Unit> =
        Platform.hooks.enableLocalBackup(password).onSuccess { _offer.value = Offer.NONE }

    suspend fun restore(file: ByteArray, password: String): Result<Unit> {
        prefs.putInt(RESTORE_DONE, 1)
        return Platform.hooks.restoreLocalBackup(file, password)
    }

    private const val RESTORE_DONE = "restore_done"
    private const val SNOOZE_UNTIL = "snooze_until"
}
