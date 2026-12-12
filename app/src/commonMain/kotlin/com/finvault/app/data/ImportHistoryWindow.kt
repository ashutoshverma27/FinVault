package com.finvault.app.data

/** Shared SMS and Gmail initial-import lookback. */
object ImportHistoryWindow {
    const val DAYS = 3_650 // ten 365-day years
    const val MILLIS: Long = DAYS * 24L * 60 * 60 * 1_000
}
