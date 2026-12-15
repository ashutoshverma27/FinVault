package com.finvault.app.reality

import kotlin.math.abs
import kotlin.math.sign

/** A balance a bank printed for an account, produced by event [ref]. */
data class Checkpoint(val accountId: String, val at: Long, val balanceMinor: Long, val ref: String)

/** A signed change to an account's balance. [ref] is the event or ledger transaction behind it. */
data class Movement(
    val accountId: String,
    val at: Long,
    val deltaMinor: Long,
    val ref: String,
    val estimate: Boolean = false,
    val adjustment: Boolean = false
)

data class Gap(
    val accountId: String,
    val fromAt: Long,
    val toAt: Long,
    val expectedMinor: Long,
    val actualMinor: Long,
    val gapMinor: Long,
    val cause: String,
    val refId: String?
)

data class VerifyResult(val gaps: List<Gap>, val provenRefs: Set<String>, val pairs: Int, val cleanPairs: Int) {
    /** Share of consecutive balance pairs that the movements explain exactly; null with nothing to compare. */
    val coverage: Double? get() = if (pairs == 0) null else cleanPairs.toDouble() / pairs
}

/**
 * Checks the movements between two consecutive bank-reported balances against the change in balance.
 * A gap is explained (duplicate, missing, wrong direction, estimate, adjustment) instead of being plugged.
 */
object BalanceVerifier {

    fun verify(checkpoints: List<Checkpoint>, movements: List<Movement>): VerifyResult {
        val gaps = ArrayList<Gap>()
        val proven = HashSet<String>()
        var pairs = 0
        var clean = 0
        val movementsByAccount = movements.groupBy { it.accountId }
        checkpoints.groupBy { it.accountId }.forEach { (account, raw) ->
            val cps = raw.sortedWith(compareBy({ it.at }, { it.ref }))
            val moves = movementsByAccount[account].orEmpty().sortedBy { it.at }
            val times = LongArray(moves.size) { moves[it].at }
            fun upperBound(t: Long): Int {
                var lo = 0; var hi = times.size
                while (lo < hi) { val mid = (lo + hi) ushr 1; if (times[mid] <= t) lo = mid + 1 else hi = mid }
                return lo
            }
            for (k in 0 until cps.size - 1) {
                val a = cps[k]; val b = cps[k + 1]
                if (a.at == b.at) continue
                pairs++
                val window = moves.subList(upperBound(a.at), upperBound(b.at))
                val expected = window.sumOf { it.deltaMinor }
                val actual = b.balanceMinor - a.balanceMinor
                val gap = actual - expected
                if (gap == 0L) {
                    clean++
                    window.forEach { proven += it.ref }
                    proven += b.ref
                    continue
                }
                val (cause, ref) = explain(gap, window)
                gaps += Gap(account, a.at, b.at, expected, actual, gap, cause, ref)
            }
        }
        return VerifyResult(gaps, proven, pairs, clean)
    }

    private fun explain(gap: Long, window: List<Movement>): kotlin.Pair<String, String?> {
        window.firstOrNull { it.adjustment }?.let { return "ADJUSTMENT_IN_WINDOW" to it.ref }
        window.firstOrNull { it.estimate && abs(it.deltaMinor) == abs(gap) }?.let { return "ESTIMATE_IN_LEDGER" to it.ref }
        window.firstOrNull { abs(it.deltaMinor) == abs(gap) && sign(it.deltaMinor.toDouble()) == -sign(gap.toDouble()) }
            ?.let { return "DUPLICATE" to it.ref }
        window.firstOrNull { abs(it.deltaMinor) * 2 == abs(gap) && sign(it.deltaMinor.toDouble()) == -sign(gap.toDouble()) }
            ?.let { return "WRONG_DIRECTION" to it.ref }
        return (if (window.isEmpty()) "MISSING_EVENT" else "UNKNOWN") to null
    }
}
