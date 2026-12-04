package com.finvault.app.invest

/**
 * Forgiving name search for funds and stocks: typos ("motiwal" → Motilal), spacing
 * ("smallcap" ↔ "Small Cap"), word prefixes ("parag flexi") and common short forms.
 * Every word the user types must match something; 0 means no match.
 */
object FuzzySearch {

    private val ALIASES = mapOf(
        "ppfas" to "parag parikh",
        "mo" to "motilal oswal",
        "mosl" to "motilal oswal",
        "icici" to "icici prudential",
        "pru" to "prudential",
        "absl" to "aditya birla sun life",
        "birla" to "aditya birla",
        "nippon" to "nippon india",
        "reliance" to "nippon india",
        "idfc" to "bandhan",
        "lnt" to "l t",
        "elss" to "elss tax saver"
    )

    fun tokens(text: String): List<String> =
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    private fun nameTokens(name: String): List<String> {
        val t = tokens(name)
        return t + t.zipWithNext { a, b -> a + b }
    }

    fun score(query: String, name: String): Double {
        val q = tokens(query).flatMap { ALIASES[it]?.let(::tokens) ?: listOf(it) }
        if (q.isEmpty()) return 0.0
        val nt = nameTokens(name)
        var total = 0.0
        var i = 0
        while (i < q.size) {
            val best = nt.maxOf { tokenScore(q[i], it) }
            if (i + 1 < q.size) {
                // "mid cap" typed for "Midcap".
                val joined = nt.maxOf { tokenScore(q[i] + q[i + 1], it) }
                if (joined > best && joined >= 1.6) { total += joined * 1.5; i += 2; continue }
            }
            if (best == 0.0) return 0.0
            total += best
            i++
        }
        return total
    }

    private fun tokenScore(q: String, t: String): Double {
        if (q == t) return 3.0
        if (q.length >= 2 && t.startsWith(q)) return 2.5
        val cap = when { q.length < 4 -> return 0.0; q.length < 7 -> 1; else -> 2 }
        if (distance(q, t, cap) <= cap) return 1.6
        if (t.length > q.length && distance(q, t.substring(0, q.length), 1) <= 1) return 1.3
        return 0.0
    }

    /** Levenshtein distance, giving up (returns cap + 1) once it must exceed [cap]. */
    internal fun distance(a: String, b: String, cap: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > cap) return cap + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var rowBest = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                rowBest = minOf(rowBest, cur[j])
            }
            if (rowBest > cap) return cap + 1
            prev = cur
        }
        return prev[b.length]
    }
}
