package com.finvault.app.intelligence

import com.finvault.app.platform.toLocalDateTime
import com.finvault.app.sms.MerchantKey
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

internal const val DAY_MS = 86_400_000L
internal const val WEEK_MS = 7 * DAY_MS
internal const val WEEKS_PER_MONTH = 4.345

internal fun median(values: List<Long>): Long {
    if (values.isEmpty()) return 0L
    val s = values.sorted()
    val mid = s.size / 2
    return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
}

/**
 * Finds repeated spending behaviour from raw payments. Merchant names are used when they exist,
 * otherwise payments are grouped by amount band and time of day, so categories are never required.
 */
object SpendingBehaviourAnalyzer {

    private class Cluster(val key: String, val events: List<SpendEvent>, cfg: IntelligenceConfig) {
        val firstAt = events.first().occurredAt
        val lastAt = events.last().occurredAt
        val weeks = events.map { it.occurredAt.floorDiv(WEEK_MS) }.toSet()
        val span = (events.last().occurredAt.floorDiv(WEEK_MS) - events.first().occurredAt.floorDiv(WEEK_MS) + 1).toInt()
        val coverage = weeks.size.toDouble() / span
        val perWeek = events.size.toDouble() / span
        val hour = circularHour(events, cfg)
        val medianAmount = median(events.map { it.amountMinor })
    }

    fun findHabits(events: List<SpendEvent>, cfg: IntelligenceConfig): List<Habit> {
        val sorted = events.filter { it.amountMinor > 0 }.sortedBy { it.occurredAt }
        val clusters = sorted.groupBy { clusterKey(it, cfg) }
            .map { (key, list) -> Cluster(key, list, cfg) }
            .filter { isRecurring(it, cfg) }
            .sortedBy { it.firstAt }
        if (clusters.isEmpty()) return emptyList()

        // A habit can change merchant (metro -> bike taxi -> cab). Join a cluster to the one it replaced
        // when it starts as the other stops, at the same time of day, with a similar frequency.
        val parent = clusters.indices.associateWith { it }.toMutableMap()
        fun find(i: Int): Int { var x = i; while (parent[x] != x) x = parent[x]!!; return x }
        val joined = mutableSetOf<Int>()
        for (b in clusters.indices) {
            val cb = clusters[b]
            val predecessor = clusters.indices
                .filter { a -> a != b && clusters[a].firstAt < cb.firstAt }
                .filter { a ->
                    val ca = clusters[a]
                    val gap = cb.firstAt - ca.lastAt
                    val ratio = cb.perWeek / ca.perWeek
                    val amountRatio = (cb.medianAmount.toDouble() / ca.medianAmount.coerceAtLeast(1))
                    gap in -21 * DAY_MS..28 * DAY_MS &&
                        hourDistance(ca.hour, cb.hour) <= 2.5 &&
                        ratio in 0.5..2.0 &&
                        amountRatio in 0.125..8.0
                }
                .minByOrNull { abs(cb.firstAt - clusters[it].lastAt) }
            if (predecessor != null) {
                parent[find(b)] = find(predecessor)
                joined += b; joined += predecessor
            }
        }

        return clusters.indices.groupBy { find(it) }.values.map { members ->
            val group = members.map { clusters[it] }
            val merged = group.flatMap { it.events }.sortedBy { it.occurredAt }
            buildHabit(merged, group.map { it.key }, joinedByTiming = group.size > 1, cfg = cfg)
        }
    }

    private fun buildHabit(events: List<SpendEvent>, keys: List<String>, joinedByTiming: Boolean, cfg: IntelligenceConfig): Habit {
        val weeks = events.map { it.occurredAt.floorDiv(WEEK_MS) }.toSet()
        val span = (events.last().occurredAt.floorDiv(WEEK_MS) - events.first().occurredAt.floorDiv(WEEK_MS) + 1).toInt()
        val hour = circularHour(events, cfg)
        val latest = events.takeLast(events.size.coerceAtMost(12))
        val merchant = latest.mapNotNull { MerchantKey.fromTitle(it.title) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val category = latest.mapNotNull { it.categoryName }.groupingBy { it }.eachCount()
            .maxByOrNull { it.value }?.takeIf { it.value * 10 >= latest.size * 6 }?.key
        val label = when {
            joinedByTiming && category != null -> "$category around ${hourLabel(hour)}"
            merchant != null -> latest.first { MerchantKey.fromTitle(it.title) == merchant }.title
            category != null -> "$category payments around ${hourLabel(hour)}"
            else -> "Repeated payments around ${hourLabel(hour)}"
        }
        return Habit(
            key = keys.first(),
            label = label,
            categoryName = category,
            events = events,
            typicalHour = hour,
            perWeek = events.size.toDouble() / span,
            activeWeeks = weeks.size,
            spanWeeks = span,
            coverage = weeks.size.toDouble() / span,
            maturity = maturityOf(weeks.size),
            joinedByTiming = joinedByTiming
        )
    }

    fun maturityOf(activeWeeks: Int): DataMaturity = when {
        activeWeeks < 3 -> DataMaturity.INSUFFICIENT
        activeWeeks < 6 -> DataMaturity.EARLY
        activeWeeks < 12 -> DataMaturity.EMERGING
        else -> DataMaturity.ESTABLISHED
    }

    private fun isRecurring(c: Cluster, cfg: IntelligenceConfig) =
        c.events.size >= cfg.minOccurrences && c.weeks.size >= cfg.minActiveWeeks && c.coverage >= cfg.minWeeklyCoverage

    private fun clusterKey(e: SpendEvent, cfg: IntelligenceConfig): String {
        MerchantKey.fromTitle(e.title)?.let { return "m:$it" }
        val band = kotlin.math.floor(ln(e.amountMinor / 100.0 + 1) / ln(cfg.amountBandRatio)).toInt()
        val slot = e.occurredAt.toLocalDateTime(cfg.zone).hour / 4
        return "a:$band:$slot"
    }

    private fun circularHour(events: List<SpendEvent>, cfg: IntelligenceConfig): Int {
        var s = 0.0; var c = 0.0
        for (e in events) {
            val t = e.occurredAt.toLocalDateTime(cfg.zone)
            val angle = (t.hour + t.minute / 60.0) / 24.0 * 2 * PI
            s += sin(angle); c += cos(angle)
        }
        var h = atan2(s, c) / (2 * PI) * 24
        if (h < 0) h += 24
        return h.toInt() % 24
    }

    private fun hourDistance(a: Int, b: Int): Double {
        val d = abs(a - b).toDouble()
        return minOf(d, 24 - d)
    }

    fun hourLabel(hour: Int): String {
        val h = hour % 12
        return "${if (h == 0) 12 else h} ${if (hour < 12) "AM" else "PM"}"
    }

    /** Consecutive months with a similar typical payment are one stage: "₹35 -> ₹65 -> ₹115". */
    fun stages(events: List<SpendEvent>): List<Stage> {
        if (events.isEmpty()) return emptyList()
        val start = events.first().occurredAt
        val buckets = events.groupBy { ((it.occurredAt - start) / (30 * DAY_MS)).toInt() }.toSortedMap()
        val stages = mutableListOf<MutableList<Pair<Long, SpendEvent>>>()
        var groupMedian = 0L
        for ((_, list) in buckets) {
            val m = median(list.map { it.amountMinor })
            val sameStage = stages.isNotEmpty() && groupMedian > 0 && abs(m.toDouble() / groupMedian - 1) <= 0.25
            if (!sameStage) stages.add(mutableListOf())
            list.forEach { stages.last().add(m to it) }
            groupMedian = median(stages.last().map { it.second.amountMinor })
        }
        return stages.map { g ->
            Stage(g.minOf { it.second.occurredAt }, median(g.map { it.second.amountMinor }), g.size)
        }
    }
}
